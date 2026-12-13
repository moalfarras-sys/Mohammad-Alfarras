#!/usr/bin/env node
/**
 * Signs the MoPlayer endpoint manifest: the ordered list of website origins the Android apps may
 * use for QR activation, runtime config and updates, plus the origins they must never contact
 * again (for example a domain that expired).
 *
 * The apps verify the signature with the public key they ship with, so the signed file can be
 * served by the website and mirrored on hosts that do not depend on the domain (GitHub, a CDN)
 * without trusting any of them. Moving to a new domain is: add it to `origins`, retire the old one,
 * sign, deploy. Installed apps learn the change from whichever copy they can still reach.
 *
 *   node scripts/release/moplayer-endpoints.mjs keygen        # once; private key stays outside git
 *   node scripts/release/moplayer-endpoints.mjs sign          # after editing the source JSON
 *   node scripts/release/moplayer-endpoints.mjs verify        # CI-friendly check of the signed file
 *
 * The private key path is MOPLAYER_ENDPOINTS_KEY or ~/.config/moalfarras/moplayer-endpoints-signing.pem.
 * Back it up together with the APK keystore. Without it a new key must ship in an app update first.
 */
import { createHash, createPrivateKey, createPublicKey, generateKeyPairSync, sign, verify } from "node:crypto";
import { chmodSync, existsSync, mkdirSync, readFileSync, writeFileSync } from "node:fs";
import { homedir } from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

const root = fileURLToPath(new URL("../../", import.meta.url));
const sharedDir = path.join(root, "packages/shared/src");
const SOURCE_FILE = path.join(sharedDir, "moplayer-endpoints.source.json");
const SIGNED_FILE = path.join(sharedDir, "moplayer-endpoints.signed.json");
const PUBLIC_KEY_FILE = path.join(sharedDir, "moplayer-endpoints.public-key.txt");
const KEY_FILE = process.env.MOPLAYER_ENDPOINTS_KEY || path.join(homedir(), ".config/moalfarras/moplayer-endpoints-signing.pem");

const FORMAT = "moalfarras-endpoints";
const ENVELOPE_VERSION = 1;
const SCHEMA = 1;
const KNOWN_PRODUCTS = new Set(["moplayer", "moplayer2"]);

function fail(message) {
  console.error(`moplayer-endpoints: ${message}`);
  process.exit(1);
}

function base64url(buffer) {
  return Buffer.from(buffer).toString("base64url");
}

function readJson(file) {
  try {
    return JSON.parse(readFileSync(file, "utf8"));
  } catch (error) {
    fail(`cannot read ${path.relative(root, file)}: ${error.message}`);
  }
}

function publicKeyDer() {
  if (!existsSync(PUBLIC_KEY_FILE)) fail(`missing ${path.relative(root, PUBLIC_KEY_FILE)}; run keygen first`);
  return Buffer.from(readFileSync(PUBLIC_KEY_FILE, "utf8").trim(), "base64");
}

function keyIdOf(spkiDer) {
  return createHash("sha256").update(spkiDer).digest("hex").slice(0, 16);
}

/** `https://host[:port]`, lowercase, no path; anything else is rejected. */
function normalizeOrigin(value, field) {
  let url;
  try {
    url = new URL(String(value));
  } catch {
    fail(`${field}: "${value}" is not a URL`);
  }
  if (url.protocol !== "https:") fail(`${field}: "${value}" must use https`);
  if (url.username || url.password || (url.pathname && url.pathname !== "/") || url.search || url.hash) {
    fail(`${field}: "${value}" must be a bare origin such as https://moalfarras.de`);
  }
  return url.origin.toLowerCase();
}

function validatedPayload(source, serial) {
  if (source.schema !== SCHEMA) fail(`source schema must be ${SCHEMA}`);
  const products = Array.isArray(source.products) ? source.products.map(String) : [];
  if (!products.length || products.some((product) => !KNOWN_PRODUCTS.has(product))) {
    fail(`products must list known slugs (${[...KNOWN_PRODUCTS].join(", ")})`);
  }
  const origins = [...new Set((source.origins ?? []).map((origin) => normalizeOrigin(origin, "origins")))];
  if (!origins.length) fail("origins must contain at least one https origin");
  const retiredOrigins = [...new Set((source.retiredOrigins ?? []).map((origin) => normalizeOrigin(origin, "retiredOrigins")))];
  const overlap = origins.filter((origin) => retiredOrigins.includes(origin));
  if (overlap.length) fail(`origins and retiredOrigins overlap: ${overlap.join(", ")}`);
  // Fixed key order: the signature covers these exact bytes.
  return {
    schema: SCHEMA,
    serial,
    issuedAt: new Date().toISOString().replace(/\.\d{3}Z$/, "Z"),
    products,
    origins,
    retiredOrigins,
    ...(source.note ? { note: String(source.note).slice(0, 500) } : {}),
  };
}

function decodeEnvelope(envelope) {
  if (envelope?.format !== FORMAT || envelope?.version !== ENVELOPE_VERSION) fail("signed file has an unknown format");
  const payload = Buffer.from(String(envelope.payload ?? ""), "base64url");
  const signature = Buffer.from(String(envelope.signature ?? ""), "base64url");
  return { payload, signature };
}

function verifyEnvelope(envelope, spkiDer) {
  const { payload, signature } = decodeEnvelope(envelope);
  const key = createPublicKey({ key: spkiDer, format: "der", type: "spki" });
  if (!verify("sha256", payload, { key, dsaEncoding: "der" }, signature)) fail("signature does not verify with the public key");
  if (envelope.keyId !== keyIdOf(spkiDer)) fail("keyId does not match the public key");
  return JSON.parse(payload.toString("utf8"));
}

function nextSerial() {
  const today = Number(new Date().toISOString().slice(0, 10).replaceAll("-", "")) * 100;
  const previous = existsSync(SIGNED_FILE) ? Number(verifyEnvelope(readJson(SIGNED_FILE), publicKeyDer()).serial) || 0 : 0;
  return Math.max(previous + 1, today + 1);
}

function keygen() {
  if (existsSync(KEY_FILE) && !process.argv.includes("--force")) {
    fail(`${KEY_FILE} already exists; refusing to replace the signing key (use --force only for a planned rotation)`);
  }
  const { privateKey, publicKey } = generateKeyPairSync("ec", { namedCurve: "P-256" });
  mkdirSync(path.dirname(KEY_FILE), { recursive: true, mode: 0o700 });
  writeFileSync(KEY_FILE, privateKey.export({ format: "pem", type: "pkcs8" }), { mode: 0o600 });
  chmodSync(KEY_FILE, 0o600);
  const spkiDer = publicKey.export({ format: "der", type: "spki" });
  writeFileSync(PUBLIC_KEY_FILE, `${spkiDer.toString("base64")}\n`);
  console.log(`Private key: ${KEY_FILE} (back it up with the APK keystore; never commit it)`);
  console.log(`Public key:  ${path.relative(root, PUBLIC_KEY_FILE)} keyId=${keyIdOf(spkiDer)}`);
  console.log("Embed the same public key in the apps before signing a manifest they should trust.");
}

function signManifest() {
  if (!existsSync(KEY_FILE)) fail(`signing key not found at ${KEY_FILE}`);
  const source = readJson(SOURCE_FILE);
  const spkiDer = publicKeyDer();
  const privateKey = createPrivateKey(readFileSync(KEY_FILE));
  const derivedPublic = createPublicKey(privateKey).export({ format: "der", type: "spki" });
  if (!derivedPublic.equals(spkiDer)) fail("the signing key does not belong to the committed public key");
  const payloadObject = validatedPayload(source, nextSerial());
  const payload = Buffer.from(JSON.stringify(payloadObject), "utf8");
  const signature = sign("sha256", payload, { key: privateKey, dsaEncoding: "der" });
  const envelope = {
    format: FORMAT,
    version: ENVELOPE_VERSION,
    keyId: keyIdOf(spkiDer),
    payload: base64url(payload),
    signature: base64url(signature),
  };
  verifyEnvelope(envelope, spkiDer);
  writeFileSync(SIGNED_FILE, `${JSON.stringify(envelope, null, 2)}\n`);
  console.log(`Signed serial ${payloadObject.serial}: ${payloadObject.origins.join(", ")}`);
  if (payloadObject.retiredOrigins.length) console.log(`Retired: ${payloadObject.retiredOrigins.join(", ")}`);
  console.log(`Wrote ${path.relative(root, SIGNED_FILE)}`);
}

function verifySigned() {
  const payload = verifyEnvelope(readJson(SIGNED_FILE), publicKeyDer());
  if (payload.schema !== SCHEMA || !Number.isSafeInteger(payload.serial) || payload.serial <= 0) fail("payload is malformed");
  console.log(JSON.stringify(payload, null, 2));
}

const command = process.argv[2];
if (command === "keygen") keygen();
else if (command === "sign") signManifest();
else if (command === "verify") verifySigned();
else fail("usage: moplayer-endpoints.mjs <keygen|sign|verify>");
