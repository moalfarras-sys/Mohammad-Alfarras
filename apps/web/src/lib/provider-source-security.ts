import { createCipheriv, createDecipheriv, createHash, createHmac, randomBytes } from "node:crypto";

export type ProviderSourceType = "xtream" | "m3u";

export type ProviderSourcePayload =
  | {
      type: "xtream";
      name: string;
      serverUrl: string;
      username: string;
      password: string;
    }
  | {
      type: "m3u";
      name: string;
      playlistUrl: string;
      epgUrl?: string;
    };

export type ProviderSourceTestResult = {
  ok: boolean;
  message: string;
  code?:
    | "ok"
    | "auth_failed"
    | "expired"
    | "forbidden"
    | "http_error"
    | "invalid_response"
    | "network_error"
    | "timeout"
    | "unreachable";
  details?: Record<string, unknown>;
  normalizedSource?: ProviderSourcePayload;
};

export type ProviderSourceQueueStatus = "pending" | "fetched" | "imported" | "failed" | "revoked";

export type ProviderSourceQueueValue = {
  id: string;
  publicDeviceId: string;
  sourceType: ProviderSourceType;
  displayName: string;
  encryptedPayload?: string;
  encryptionVersion: "aes-256-gcm:v1";
  status: ProviderSourceQueueStatus;
  lastTestStatus: "success" | "failed";
  lastTestMessage: string;
  createdAt: string;
  updatedAt: string;
  expiresAt?: string;
  pulledAt?: string;
  importedAt?: string;
  failedAt?: string;
  failureMessage?: string;
  productSlug?: string;
};

const ENCRYPTION_PREFIX = "aes-256-gcm:v1";
const MAX_TEST_BYTES = 192 * 1024;
const PENDING_SOURCE_TTL_MS = 20 * 60 * 1000;
// Long enough for the device's first library sync, which runs before it acknowledges the import.
const FETCHED_SOURCE_RECEIPT_TTL_MS = 15 * 60 * 1000;
// Lets the activation page show "Imported on your TV" or the device's error after the ack.
const ACKNOWLEDGED_SOURCE_RECEIPT_TTL_MS = 10 * 60 * 1000;
const DEVICE_IMPORT_MESSAGE_MAX_LENGTH = 200;
const DEVICE_IMPORT_MESSAGE_INPUT_LIMIT = 1000;

function serverSecret() {
  const dedicated = process.env.MOPLAYER_PROVIDER_ENCRYPTION_KEY;
  if (dedicated) return dedicated;
  // Fail closed in production: never silently fall back to the Supabase
  // service-role key. That key already has full read access to the ciphertext
  // rows, so reusing it as the encryption secret gives no real defense-in-depth.
  if (process.env.NODE_ENV === "production") {
    throw new Error("MOPLAYER_PROVIDER_ENCRYPTION_KEY is required in production.");
  }
  const devFallback = process.env.SUPABASE_SERVICE_ROLE_KEY;
  if (!devFallback) {
    throw new Error("Missing MOPLAYER_PROVIDER_ENCRYPTION_KEY (or SUPABASE_SERVICE_ROLE_KEY for local dev).");
  }
  return devFallback;
}

function encryptionKey() {
  return createHash("sha256").update(serverSecret()).digest();
}

// SSRF guard: reject provider URLs that point at loopback / link-local / private
// ranges. Real IPTV providers are always public hosts, so this cannot block a
// legitimate source, but it stops the server-side "test source" fetch from being
// abused to reach internal services or the cloud metadata endpoint (169.254.169.254).
const PRIVATE_HOST_PATTERNS = [
  /^localhost$/i,
  /^0\./,
  /^127\./,
  /^10\./,
  /^192\.168\./,
  /^172\.(1[6-9]|2\d|3[0-1])\./,
  /^169\.254\./,
  /^::1$/i,
  /^fc[0-9a-f]{2}:/i,
  /^fd[0-9a-f]{2}:/i,
  /^fe80:/i,
];

function isPrivateHostname(hostname: string) {
  const host = hostname.replace(/^\[|\]$/g, "").toLowerCase();
  return PRIVATE_HOST_PATTERNS.some((pattern) => pattern.test(host));
}

function normalizeHttpUrl(value: unknown, fieldName: string) {
  let raw = String(value ?? "").trim();
  if (raw && !/^[a-z][a-z0-9+.-]*:\/\//i.test(raw)) {
    raw = `http://${raw}`;
  }
  let url: URL;
  try {
    url = new URL(raw);
  } catch {
    throw new Error(`${fieldName} must be a valid URL.`);
  }

  if (url.protocol !== "http:" && url.protocol !== "https:") {
    throw new Error(`${fieldName} must start with http:// or https://.`);
  }

  if (!url.hostname) {
    throw new Error(`${fieldName} must include a host.`);
  }

  if (isPrivateHostname(url.hostname)) {
    throw new Error(`${fieldName} points to a private or local address, which is not allowed.`);
  }

  return url.toString().replace(/\/$/, "");
}

function normalizeXtreamServerUrl(value: unknown) {
  const normalized = normalizeHttpUrl(value, "Server URL");
  const url = new URL(normalized);
  const path = url.pathname.replace(/\/+$/, "");
  const endpointMatch = path.match(/^(.*)\/(?:player_api|get|xmltv)\.php$/i);
  if (endpointMatch) {
    url.pathname = endpointMatch[1] || "/";
  }
  url.search = "";
  url.hash = "";
  return url.toString().replace(/\/$/, "");
}

function cleanText(value: unknown, fallback: string, max = 160) {
  return String(value ?? fallback).trim().slice(0, max) || fallback;
}

export function normalizeProviderSource(input: unknown): ProviderSourcePayload {
  const body = (input ?? {}) as Record<string, unknown>;
  const type = String(body.type ?? "").toLowerCase();

  if (type === "xtream") {
    const serverUrl = normalizeXtreamServerUrl(body.serverUrl);
    const username = cleanText(body.username, "", 240);
    const password = cleanText(body.password, "", 240);
    if (!username || !password) {
      throw new Error("Xtream username and password are required.");
    }
    return {
      type: "xtream",
      name: cleanText(body.name, new URL(serverUrl).hostname),
      serverUrl,
      username,
      password,
    };
  }

  if (type === "m3u") {
    const playlistUrl = normalizeHttpUrl(body.playlistUrl, "Playlist URL");
    const epgUrl = String(body.epgUrl ?? "").trim();
    return {
      type: "m3u",
      name: cleanText(body.name, new URL(playlistUrl).hostname || "M3U playlist"),
      playlistUrl,
      epgUrl: epgUrl ? normalizeHttpUrl(epgUrl, "EPG URL") : undefined,
    };
  }

  throw new Error("Source type must be xtream or m3u.");
}

export function encryptProviderSource(payload: ProviderSourcePayload) {
  const iv = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", encryptionKey(), iv);
  const encrypted = Buffer.concat([
    cipher.update(JSON.stringify(payload), "utf8"),
    cipher.final(),
  ]);
  const tag = cipher.getAuthTag();

  return [
    ENCRYPTION_PREFIX,
    iv.toString("base64url"),
    tag.toString("base64url"),
    encrypted.toString("base64url"),
  ].join(":");
}

export function decryptProviderSource(value: string): ProviderSourcePayload {
  const [prefix, version, ivRaw, tagRaw, encryptedRaw] = value.split(":");
  const actualPrefix = `${prefix}:${version}`;
  if (actualPrefix !== ENCRYPTION_PREFIX || !ivRaw || !tagRaw || !encryptedRaw) {
    throw new Error("Unsupported provider source encryption format.");
  }

  const decipher = createDecipheriv("aes-256-gcm", encryptionKey(), Buffer.from(ivRaw, "base64url"));
  decipher.setAuthTag(Buffer.from(tagRaw, "base64url"));
  const decrypted = Buffer.concat([
    decipher.update(Buffer.from(encryptedRaw, "base64url")),
    decipher.final(),
  ]).toString("utf8");

  return normalizeProviderSource(JSON.parse(decrypted));
}

export function hashSourcePullToken(token: string) {
  return createHmac("sha256", serverSecret()).update(token).digest("hex");
}

export function normalizePublicDeviceId(value: unknown) {
  return String(value ?? "")
    .trim()
    .toUpperCase()
    .replace(/[^A-Z0-9-]/g, "")
    .slice(0, 48);
}

export function isValidPublicDeviceId(value: string) {
  return /^MO-D-[A-Z0-9-]{8,40}$/.test(value);
}

function deviceSettingHash(publicDeviceId: string) {
  return createHash("sha256").update(publicDeviceId).digest("hex").slice(0, 48);
}

export function deviceSourceAuthSettingKey(publicDeviceId: string) {
  return `moplayer_device_auth:${deviceSettingHash(publicDeviceId)}`;
}

export function deviceSourceQueueSettingKey(publicDeviceId: string) {
  return `moplayer_device_source:${deviceSettingHash(publicDeviceId)}`;
}

export function providerSourceQueueBelongsToProduct(
  queue: Partial<ProviderSourceQueueValue> | null | undefined,
  productSlug: string,
) {
  const queueProduct = queue?.productSlug ?? "moplayer";
  return queueProduct === productSlug;
}

export function pendingProviderSourceExpiresAt(now = Date.now()) {
  return new Date(now + PENDING_SOURCE_TTL_MS).toISOString();
}

export function fetchedProviderSourceReceiptExpiresAt(now = Date.now()) {
  return new Date(now + FETCHED_SOURCE_RECEIPT_TTL_MS).toISOString();
}

export function providerSourceQueueExpired(queue: Partial<ProviderSourceQueueValue> | null | undefined, now = Date.now()) {
  if (!queue?.expiresAt) return false;
  return new Date(queue.expiresAt).getTime() <= now;
}

/** What stays server-side once the device has the source: delivery status only, never source details. */
export type ProviderSourceReceipt = Pick<
  ProviderSourceQueueValue,
  "id" | "publicDeviceId" | "sourceType" | "status" | "createdAt" | "updatedAt"
> &
  Partial<
    Pick<
      ProviderSourceQueueValue,
      "productSlug" | "lastTestStatus" | "expiresAt" | "pulledAt" | "importedAt" | "failedAt" | "failureMessage"
    >
  >;

type ReceiptSource = Pick<ProviderSourceQueueValue, "id" | "publicDeviceId" | "sourceType" | "createdAt"> &
  Partial<Pick<ProviderSourceQueueValue, "productSlug" | "lastTestStatus" | "pulledAt">>;

// Allowlist, so the encrypted payload, the source label (it defaults to the provider host) and
// provider-written test messages can never be carried into a receipt.
function receiptBase(queue: ReceiptSource) {
  return {
    id: queue.id,
    publicDeviceId: queue.publicDeviceId,
    productSlug: queue.productSlug ?? "moplayer",
    sourceType: queue.sourceType,
    lastTestStatus: queue.lastTestStatus,
    createdAt: queue.createdAt,
    pulledAt: queue.pulledAt,
  };
}

export function fetchedProviderSourceReceipt(queue: ReceiptSource, now = Date.now()): ProviderSourceReceipt {
  const at = new Date(now).toISOString();
  return {
    ...receiptBase(queue),
    status: "fetched",
    pulledAt: at,
    updatedAt: at,
    expiresAt: fetchedProviderSourceReceiptExpiresAt(now),
  };
}

export function acknowledgedProviderSourceReceipt(
  queue: ReceiptSource,
  result: { status: "imported" | "failed"; message?: unknown },
  now = Date.now(),
): ProviderSourceReceipt {
  const at = new Date(now).toISOString();
  const failed = result.status === "failed";
  return {
    ...receiptBase(queue),
    status: result.status,
    updatedAt: at,
    expiresAt: new Date(now + ACKNOWLEDGED_SOURCE_RECEIPT_TTL_MS).toISOString(),
    importedAt: failed ? undefined : at,
    failedAt: failed ? at : undefined,
    failureMessage: failed ? sanitizeDeviceImportMessage(result.message) : undefined,
  };
}

/**
 * The device's import error is shown on the public activation page and kept briefly server-side, so
 * anything that could identify the provider or its credentials is removed before it is stored.
 */
export function sanitizeDeviceImportMessage(value: unknown): string | undefined {
  // The ack body is client-controlled, so the regex work below is bounded. A word cut off by the
  // limit could be half a credential, so it is dropped rather than kept.
  const raw = String(value ?? "");
  const bounded =
    raw.length > DEVICE_IMPORT_MESSAGE_INPUT_LIMIT ? raw.slice(0, DEVICE_IMPORT_MESSAGE_INPUT_LIMIT).replace(/\S*$/, "") : raw;
  const printable = Array.from(bounded, (char) => {
    const code = char.charCodeAt(0);
    return code < 32 || code === 127 ? " " : char;
  }).join("");
  const text = printable
    .replace(/[a-z][a-z0-9+.-]*:\/\/\S*/gi, "[link]")
    .replace(/[^\s@/:]+:[^\s@/]+@\S*/g, "[link]")
    .replace(/\b(username|user|password|pass|token|key)(?:\s*=\s*|:)\S+/gi, "$1=***")
    .replace(/\b(?:\d{1,3}\.){3}\d{1,3}(?::\d+)?\S*/g, "[host]")
    .replace(/\b(?:[a-z0-9-]+\.)+[a-z]{2,}(?::\d+)?(?:\/\S*)?/gi, "[host]")
    .replace(/\s+/g, " ")
    .trim();
  return text ? text.slice(0, DEVICE_IMPORT_MESSAGE_MAX_LENGTH) : undefined;
}

export function normalizeSourcePullToken(value: unknown) {
  return String(value ?? "")
    .trim()
    .replace(/[^A-Za-z0-9._~-]/g, "")
    .slice(0, 160);
}

function withTimeout(ms: number) {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), ms);
  return { controller, done: () => clearTimeout(timeout) };
}

/**
 * Detect if an M3U URL is actually an Xtream get.php endpoint.
 * Returns extracted credentials or null.
 */
function extractXtreamFromM3uUrl(raw: string): { serverUrl: string; username: string; password: string } | null {
  try {
    const url = new URL(raw);
    const username = url.searchParams.get("username") ?? "";
    const password = url.searchParams.get("password") ?? "";
    if (!username || !password || !url.pathname.toLowerCase().includes("get.php")) return null;
    return {
      serverUrl: `${url.protocol}//${url.host}`,
      username,
      password,
    };
  } catch {
    return null;
  }
}

function xtreamApiUrl(serverUrl: string, username: string, password: string) {
  const base = normalizeXtreamServerUrl(serverUrl);
  const url = new URL(`${base}/player_api.php`);
  url.searchParams.set("username", username);
  url.searchParams.set("password", password);
  return url;
}

async function readLimitedText(response: Response, maxBytes = MAX_TEST_BYTES) {
  if (!response.body) {
    return response.text();
  }

  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  while (total < maxBytes) {
    const { done, value } = await reader.read();
    if (done || !value) break;
    const available = Math.min(value.length, maxBytes - total);
    chunks.push(value.slice(0, available));
    total += available;
    if (available < value.length) break;
  }
  await reader.cancel().catch(() => undefined);
  return Buffer.concat(chunks).toString("utf8");
}

function errorText(error: unknown) {
  if (!(error instanceof Error)) return "";
  const cause = "cause" in error ? String(error.cause ?? "") : "";
  return `${error.name} ${error.message} ${cause}`.trim();
}

function xtreamFetchFailure(error: unknown): ProviderSourceTestResult {
  const message = errorText(error);
  if (error instanceof Error && error.name === "AbortError") {
    return { ok: false, code: "timeout", message: "Server timeout. Check the address and try again." };
  }
  if (/ENOTFOUND|EAI_AGAIN|getaddrinfo|could not resolve|unable to resolve/i.test(message)) {
    return { ok: false, code: "unreachable", message: "Server host could not be resolved. Check the domain name, for example m3mlink.site, then try again." };
  }
  if (/ECONNREFUSED|ECONNRESET|ETIMEDOUT|fetch failed|network/i.test(message)) {
    return { ok: false, code: "network_error", message: "The website could not reach this Xtream server. Check the server URL or try sending it to the device for local validation." };
  }
  if (/certificate|SSL|TLS/i.test(message)) {
    return { ok: false, code: "network_error", message: "SSL/TLS failed for this server. Check the provider certificate and address." };
  }
  return { ok: false, code: "network_error", message: "Could not test Xtream connection from the website." };
}

export function providerSourceTestAllowsHandoff(result: ProviderSourceTestResult) {
  return !result.ok && result.code !== "auth_failed" && result.code !== "expired" && result.code !== "forbidden";
}

export async function testProviderSource(payload: ProviderSourcePayload): Promise<ProviderSourceTestResult> {
  if (payload.type === "xtream") {
    const timeout = withTimeout(12_000);
    try {
      // The URL contains credentials. Never retry HTTPS over cleartext or follow a redirect.
      const response = await fetch(xtreamApiUrl(payload.serverUrl, payload.username, payload.password), {
        signal: timeout.controller.signal,
        headers: { accept: "application/json", "user-agent": "MoPlayer-Website-Activation/1.0" },
        cache: "no-store",
        redirect: "error",
      });
      if (!response.ok) {
        await response.body?.cancel().catch(() => undefined);
        const rejected = response.status === 401 || response.status === 403;
        return {
          ok: false,
          code: rejected ? "forbidden" : "http_error",
          message: rejected
            ? "Xtream server rejected the request. Check username and password."
            : `Server responded with HTTP ${response.status}.`,
        };
      }
      const text = await readLimitedText(response);
      let json: { user_info?: { auth?: unknown; status?: string; exp_date?: string } };
      try {
        json = JSON.parse(text) as typeof json;
      } catch {
        return { ok: false, code: "invalid_response", message: "Invalid Xtream player_api response." };
      }
      const userInfo = json?.user_info;
      const status = String(userInfo?.status ?? "").trim().toLowerCase();
      if (status === "expired") {
        return { ok: false, code: "expired", message: "Xtream account appears to be expired." };
      }
      if (["disabled", "banned", "blocked", "suspended"].includes(status)) {
        return { ok: false, code: "forbidden", message: "Xtream account is unavailable. Contact your provider." };
      }
      if (!userInfo || userInfo.auth == null) {
        return { ok: false, code: "invalid_response", message: "Missing Xtream account information." };
      }
      const auth = userInfo.auth;
      if (!(auth === true || auth === 1 || (typeof auth === "string" && ["1", "true", "yes"].includes(auth.trim().toLowerCase())))) {
        return { ok: false, code: "auth_failed", message: "Xtream credentials were not accepted." };
      }
      return {
        ok: true,
        code: "ok",
        message: "Xtream connection works.",
        normalizedSource: payload,
        details: { status: userInfo.status ?? "active", expDate: userInfo.exp_date ?? null },
      };
    } catch (error) {
      return xtreamFetchFailure(error);
    } finally {
      timeout.done();
    }
  }

  // For M3U type: check if this is actually an Xtream get.php URL and try the API first
  const xtreamFromUrl = extractXtreamFromM3uUrl(payload.playlistUrl);
  if (xtreamFromUrl) {
    const xtreamPayload: ProviderSourcePayload = {
      type: "xtream",
      name: payload.name,
      serverUrl: xtreamFromUrl.serverUrl,
      username: xtreamFromUrl.username,
      password: xtreamFromUrl.password,
    };
    const xtreamResult = await testProviderSource(xtreamPayload);
    if (xtreamResult.ok) {
      // The Xtream API works — return success but keep the original M3U payload
      return {
        ok: true,
        message: xtreamResult.message,
        normalizedSource: payload,
        details: xtreamResult.details,
      };
    }
    if (!providerSourceTestAllowsHandoff(xtreamResult)) return xtreamResult;
  }

  const timeout = withTimeout(15_000);
  try {
    const response = await fetch(payload.playlistUrl, {
      redirect: "error",
      signal: timeout.controller.signal,
      headers: {
        accept: "application/vnd.apple.mpegurl,audio/mpegurl,text/plain,*/*",
        range: `bytes=0-${MAX_TEST_BYTES - 1}`,
        "user-agent": "MoPlayer-Website-Activation/1.0",
      },
      cache: "no-store",
    });

    if (response.status === 401 || response.status === 403) {
      return { ok: false, code: "forbidden", message: "الرابط مرفوض من السيرفر (خطأ في الصلاحيات). تأكد من اسم المستخدم وكلمة المرور. / Server rejected the request (authorization error). Check username and password." };
    }
    if (!response.ok) {
      return { ok: false, message: `الرابط أرجع خطأ HTTP ${response.status}. تأكد من صحة العنوان. / Playlist responded with HTTP ${response.status}.` };
    }

    const sample = await readLimitedText(response);

    if (!sample || sample.trim().length === 0) {
      return { ok: false, message: "الرابط أرجع رداً فارغاً. تأكد من السيرفر واسم المستخدم وكلمة المرور. / The server returned an empty response." };
    }

    // Strip BOM and leading whitespace for header detection
    const cleaned = sample.replace(/^\uFEFF/, "").trimStart();

    // Check for HTML responses (login pages, error pages)
    const looksLikeHtml = /^\s*<(!DOCTYPE|html|head|body)/i.test(cleaned) || cleaned.includes("<html") || cleaned.includes("<!DOCTYPE");
    if (looksLikeHtml) {
      return { ok: false, message: "الرابط لا يرجع ملف M3U صالح — يبدو أنه يعرض صفحة ويب. تأكد من السيرفر واسم المستخدم وكلمة المرور. / The URL returned an HTML page instead of an M3U file. Check server, username, and password." };
    }

    const hasM3uHeader = cleaned.includes("#EXTM3U");
    const hasExtinf = cleaned.includes("#EXTINF");

    // Accept if: has #EXTM3U header OR has #EXTINF entries
    if (hasM3uHeader || hasExtinf) {
      return {
        ok: true,
        message: "M3U playlist is reachable.",
        normalizedSource: payload,
        details: {
          sampleBytes: sample.length,
          hasM3uHeader,
        },
      };
    }

    // Last resort: check if response is binary/compressed (some servers gzip M3U)
    const hasBinarySignature = sample.charCodeAt(0) === 0x1f && sample.charCodeAt(1) === 0x8b; // gzip
    if (hasBinarySignature) {
      return {
        ok: true,
        message: "M3U playlist appears to be compressed but reachable.",
        normalizedSource: payload,
        details: { sampleBytes: sample.length, compressed: true },
      };
    }

    return { ok: false, message: "الرابط لا يرجع ملف M3U صالح. تأكد من السيرفر واسم المستخدم وكلمة المرور. / The playlist did not look like a playable M3U file. Check server, username, and password." };
  } catch (error) {
    if (error instanceof Error && error.name === "AbortError") {
      return { ok: false, message: "انتهت مهلة الاتصال بالسيرفر. تأكد من العنوان واتصال الإنترنت. / Server timeout. Check the address and your connection." };
    }
    const msg = error instanceof Error ? error.message : "";
    if (msg.includes("ECONNREFUSED") || msg.includes("ENOTFOUND")) {
      return { ok: false, message: "تعذّر الاتصال بالسيرفر. تأكد من صحة العنوان. / Could not connect to the server. Check the address." };
    }
    if (msg.includes("certificate") || msg.includes("SSL") || msg.includes("TLS")) {
      return { ok: false, message: "مشكلة في شهادة SSL للسيرفر. تحقق من عنوان السيرفر. / SSL certificate error. Check the provider address." };
    }
    return { ok: false, message: "تعذّر اختبار رابط M3U. تأكد من العنوان واتصال الإنترنت. / Could not test M3U playlist. Check the address and your connection." };
  } finally {
    timeout.done();
  }
}

export function publicProviderSource(source: ProviderSourcePayload) {
  if (source.type === "xtream") {
    return {
      type: source.type,
      name: source.name,
      serverUrl: source.serverUrl,
      username: source.username,
      password: source.password,
    };
  }

  return {
    type: source.type,
    name: source.name,
    playlistUrl: source.playlistUrl,
    epgUrl: source.epgUrl ?? "",
  };
}
