import type { ManagedAppSlug } from "./app-products";

/**
 * The verified current Android release of each managed app.
 *
 * This is the single offline fallback used by the public site (config API,
 * product pages, download routes) and the admin control center whenever the
 * database has no release rows. Keep it in sync with the GitHub Release that
 * actually hosts the APK: version, size and SHA-256 must match the file, and
 * `publishedAt` is the GitHub Release publish time (never "now").
 */
export type CurrentAppRelease = {
  productSlug: ManagedAppSlug;
  releaseId: string;
  releaseSlug: string;
  versionName: string;
  versionCode: number;
  /** ISO-8601 publish time of the GitHub Release. */
  publishedAt: string;
  minSdk: number;
  targetSdk: number;
  releaseNotes: string;
  /** One-paragraph notes shown in the in-app update prompt. */
  updateNotes: string;
  compatibilityNotes: string;
  asset: {
    id: string;
    label: string;
    abi: "universal";
    url: string;
    fileSizeBytes: number;
    checksumSha256: string;
  };
};

export const currentAppReleases: Record<ManagedAppSlug, CurrentAppRelease> = {
  moplayer: {
    productSlug: "moplayer",
    releaseId: "release-moplayer-3-1-0",
    releaseSlug: "moplayer-3.1.0",
    versionName: "3.1.0",
    versionCode: 38,
    publishedAt: "2026-12-08T07:12:24Z",
    minSdk: 24,
    targetSdk: 36,
    releaseNotes:
      "MoPlayer Classic 3.1.0 improves live playback and remote navigation, updates the Home shelves and Cinema artwork, and shows the current and next programs in the live player.",
    updateNotes:
      "MoPlayer Classic 3.1.0 improves live playback and remote navigation, updates the Home shelves and Cinema artwork, and shows the current and next programs in the live player.",
    compatibilityNotes:
      "Recommended universal TV APK for Android 7.0+ with arm64-v8a and armeabi-v7a native code included.",
    asset: {
      id: "asset-moplayer-3-1-0-universal",
      label: "Recommended TV APK",
      abi: "universal",
      url: "https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-android-3.1.0/app-sideload-universal-release.apk",
      fileSizeBytes: 60879448,
      checksumSha256:
        "35242798fcf473b6bfd2453454619f607f640dd6f95a99a5018b6be2dda6fc3d",
    },
  },
  moplayer2: {
    productSlug: "moplayer2",
    releaseId: "release-moplayer2-v2-7-11",
    releaseSlug: "moplayer2-2.7.11",
    versionName: "2.7.11",
    versionCode: 81,
    publishedAt: "2026-12-16T13:03:21Z",
    minSdk: 23,
    targetSdk: 36,
    releaseNotes:
      "MoPlayer Pro 2.7.11 streamlines Home and keeps Favorites in its own tab. History now waits for playback. TV grids use fewer layers on lower-power devices. Small growing sections refresh sooner, large libraries sync in smaller batches, search can find programmes on air and suggest recent spellings, and the player remembers a working alternate live format. Direct installs can prepare verified updates on unmetered connections. Installation remains manual.",
    updateNotes:
      "MoPlayer Pro 2.7.11 streamlines Home and keeps Favorites in its own tab. History now waits for playback. TV grids use fewer layers on lower-power devices. Small growing sections refresh sooner, large libraries sync in smaller batches, search can find programmes on air and suggest recent spellings, and the player remembers a working alternate live format. Direct installs can prepare verified updates on unmetered connections. Installation remains manual.",
    compatibilityNotes:
      "Recommended universal MoPlayer Pro APK for Android 6.0+ and Android TV devices with ARM 32-bit or 64-bit processors.",
    asset: {
      id: "asset-moplayer2-v2-7-11-universal",
      label: "MoPlayer Pro Universal Android TV APK",
      abi: "universal",
      url: "https://github.com/moalfarras-sys/Mohammad-alfarras/releases/download/moplayer-pro-v2.7.11/app-universal-release.apk",
      fileSizeBytes: 56007424,
      checksumSha256:
        "52f943c576fd90eea9e0c8c9c2a8d0cce967f07a66d66bc8870db13b597872d1",
    },
  },
};

/**
 * How a TV owner installs each Android app without a browser: the numeric
 * code typed into the AFTVnews "Downloader" app and the short, remote-typeable
 * link that always redirects to the latest APK of that product.
 *
 * Downloader codes (go.aftvnews.com) are numeric, permanent and cannot be
 * edited after creation. When the owner registers new codes that point at the
 * short links, change ONLY `downloaderCode` here; every product page, the /tv
 * page and the install sections read it from this record. An empty code hides
 * the code and pages show the short link instead (Downloader accepts links).
 *
 * The 2026-10 codes (2418397, 4608937) open pages on moalfarras.space, which
 * expired on 2026-11-16; they are listed in `retiredDownloaderCodes` and must
 * not be shown again. Register new codes that point at
 * https://moalfarras.de/mp and https://moalfarras.de/mp2.
 */
export type AppTvInstall = {
  productSlug: ManagedAppSlug;
  /** Numeric Downloader (AFTVnews) code; empty while no working code exists. */
  downloaderCode: string;
  /** Short path served by the public site, e.g. "/mp". Always lowercase. */
  shortPath: string;
  /** Short link without scheme, for typing with a remote: "moalfarras.de/mp". */
  shortUrl: string;
};

export const tvInstallHost = "moalfarras.de";

/** The TV-first download page (no locale prefix). */
export const tvInstallPagePath = "/tv";

export const appTvInstall: Record<ManagedAppSlug, AppTvInstall> = {
  moplayer: {
    productSlug: "moplayer",
    downloaderCode: "",
    shortPath: "/mp",
    shortUrl: `${tvInstallHost}/mp`,
  },
  moplayer2: {
    productSlug: "moplayer2",
    downloaderCode: "",
    shortPath: "/mp2",
    shortUrl: `${tvInstallHost}/mp2`,
  },
};

/** Downloader codes that open the expired moalfarras.space; never show them again. */
export const retiredDownloaderCodes: ReadonlySet<string> = new Set([
  "2418397",
  "4608937",
]);

/**
 * The Downloader code to publish, or "" when the value is missing, malformed or retired. Saved
 * admin settings may still hold an old code, so every reader passes it through here.
 */
export function activeDownloaderCode(code: unknown): string {
  const value = String(code ?? "").trim();
  return /^\d{4,10}$/.test(value) && !retiredDownloaderCodes.has(value)
    ? value
    : "";
}

/**
 * What a TV owner types into Downloader for [product]: an active numeric code when one is registered
 * (a saved admin value first), otherwise the short link, which Downloader accepts in the same
 * field. Apps show this value as their Downloader hint, so it must never be empty or retired.
 */
export function tvDownloaderEntry(product: ManagedAppSlug, savedCode?: unknown): string {
  return (
    activeDownloaderCode(savedCode) ||
    activeDownloaderCode(appTvInstall[product].downloaderCode) ||
    appTvInstall[product].shortUrl
  );
}

const androidVersionByApi: Record<number, string> = {
  21: "5.0",
  22: "5.1",
  23: "6.0",
  24: "7.0",
  25: "7.1",
  26: "8.0",
  27: "8.1",
  28: "9",
  29: "10",
  30: "11",
  31: "12",
  32: "12L",
  33: "13",
  34: "14",
  35: "15",
  36: "16",
};

/** Marketing Android version for an API level, e.g. 24 -> "7.0". */
export function androidVersionForApi(apiLevel: number): string | null {
  return androidVersionByApi[apiLevel] ?? null;
}

/** Human-readable minimum requirement, e.g. "Android 7.0+ (API 24)". */
export function androidRequirementLabel(minSdk: number): string {
  const version = androidVersionForApi(minSdk);
  return version
    ? `Android ${version}+ (API ${minSdk})`
    : `Android API ${minSdk}+`;
}
