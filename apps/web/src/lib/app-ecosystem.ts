import { getSiteSetting, readSiteSetting, readSnapshot, upsertSiteSetting } from "@/lib/content/store";
import { selectReleaseAsset } from "@/lib/release-asset-selection";
import { hasDatabaseUrl, queryRows } from "@/lib/server-db";
import { createSupabaseAdminClient, createSupabaseDataClient, hasSupabasePublicEnv } from "@/lib/supabase/client";
import { managedApps, resolveManagedAppSlug, type ManagedAppSlug } from "@moalfarras/shared/app-products";
import { activeDownloaderCode, appTvInstall, currentAppReleases } from "@moalfarras/shared/app-releases";
import type {
  AppEcosystemData,
  AppFaq,
  AppFeatureItem,
  AppProduct,
  AppRelease,
  AppReleaseAsset,
  AppScreenshot,
  AppStepItem,
  AppSupportRequest,
} from "@/types/app-ecosystem";

const now = new Date().toISOString();
// APK binaries are served from GitHub Releases: free, with unlimited bandwidth
// for a public repo, so downloads can never exhaust a paid quota.
// NOTE: production download URLs come from Supabase (app_release_assets) when the
// tables exist; otherwise this offline fallback is built from the verified
// release constants in @moalfarras/shared/app-releases (shared with admin).
function fallbackReleaseFor(slug: ManagedAppSlug): AppRelease {
  const release = currentAppReleases[slug];
  return {
    id: release.releaseId,
    product_slug: release.productSlug,
    slug: release.releaseSlug,
    version_name: release.versionName,
    version_code: release.versionCode,
    release_notes: release.releaseNotes,
    compatibility_notes: release.compatibilityNotes,
    published_at: release.publishedAt,
    is_published: true,
    created_at: release.publishedAt,
    updated_at: release.publishedAt,
    assets: [
      {
        id: release.asset.id,
        release_id: release.releaseId,
        asset_type: "apk",
        label: release.asset.label,
        abi: release.asset.abi,
        storage_bucket: null,
        storage_path: null,
        external_url: release.asset.url,
        mime_type: "application/vnd.android.package-archive",
        file_size_bytes: release.asset.fileSizeBytes,
        checksum_sha256: release.asset.checksumSha256,
        is_primary: true,
        created_at: release.publishedAt,
      },
    ],
  };
}

function parseFeatureList(value: unknown, fallback: AppFeatureItem[]): AppFeatureItem[] {
  if (!Array.isArray(value)) return fallback;
  const items: AppFeatureItem[] = [];
  for (const item of value) {
    if (!item || typeof item !== "object") continue;
    const record = item as Record<string, unknown>;
    const title = String(record.title ?? "").trim();
    const body = String(record.body ?? "").trim();
    const icon = String(record.icon ?? "").trim();
    if (!title || !body) continue;
    items.push({ title, body, icon: icon || undefined });
  }
  return items.length ? items : fallback;
}

function parseStepsList(value: unknown, fallback: AppStepItem[]): AppStepItem[] {
  if (!Array.isArray(value)) return fallback;
  const items: AppStepItem[] = [];
  for (const item of value) {
    if (!item || typeof item !== "object") continue;
    const record = item as Record<string, unknown>;
    const title = String(record.title ?? "").trim();
    const body = String(record.body ?? "").trim();
    if (!title || !body) continue;
    items.push({ title, body });
  }
  return items.length ? items : fallback;
}

function parseStringList(value: unknown, fallback: string[]): string[] {
  if (!Array.isArray(value)) return fallback;
  const items = value.map((item) => String(item ?? "").trim()).filter(Boolean);
  return items.length ? items : fallback;
}

const fallbackProduct: AppProduct = {
  id: "moplayer-product",
  slug: "moplayer",
  product_name: "MoPlayer",
  hero_badge: "Android TV + Android media player",
  tagline: "Live TV, movies and series from your own Xtream or M3U source, built for the remote.",
  short_description:
    "MoPlayer Classic is a player only: it reads the Xtream Codes account or M3U link you already have and organises it into Live TV, Movies and Series. It runs on Android 7.0 or newer and keeps your source on the device.",
  long_description:
    "MoPlayer Classic plays your own Xtream Codes or M3U source on Android TV boxes, TVs, phones and tablets in landscape: Live TV with an EPG guide, Movies, Series, Favorites and Search. Add your source by scanning a QR code with your phone at moalfarras.de/activate.",
  support_email: "Mohammad.Alfarras@gmail.com",
  support_whatsapp: "https://wa.me/4917623419358",
  support_url: null,
  privacy_path: "/privacy",
  play_store_url: null,
  package_name: "com.mo.moplayer",
  android_min_sdk: currentAppReleases.moplayer.minSdk,
  android_target_sdk: currentAppReleases.moplayer.targetSdk,
  android_tv_ready: true,
  default_download_label: "Download APK",
  feature_highlights: [
    { title: "Live TV with EPG", body: "Channel groups, quick zapping and a programme guide for your Xtream or M3U source.", icon: "tv" },
    { title: "Movies and Series", body: "Browse your provider's video library with posters, details, seasons and episodes.", icon: "zap" },
    { title: "QR activation", body: "Scan the QR code on the TV and add your source from your phone at moalfarras.de/activate instead of typing long links with the remote.", icon: "shield" },
    { title: "Favorites and Search", body: "Pin channels and titles to Favorites and search across Live TV, Movies and Series.", icon: "box" },
  ],
  how_it_works: [
    { title: "Install the APK", body: "Download the universal APK from this page on any Android 7.0+ TV, box, phone or tablet." },
    { title: "Add your source", body: "Scan the QR code shown in the app and send your Xtream or M3U details from moalfarras.de/activate." },
    { title: "Watch", body: "Browse Live TV with the EPG guide, Movies and Series with the remote or touch." },
  ],
  install_steps: [
    { title: "Download the APK", body: "Download the latest universal APK from this page. It runs on Android 7.0 or newer." },
    { title: "Allow installation", body: "If Android asks, allow installs from your browser or file manager for this download." },
    { title: "Activate with QR (recommended)", body: "Open MoPlayer Classic, scan the QR code on screen with your phone and add your Xtream or M3U source at moalfarras.de/activate. The source is sent to the TV once and saved only on the device." },
    { title: "Or sign in on the TV", body: "You can also type your Xtream details or M3U link directly in the app." },
  ],
  compatibility_notes: [
    "Android 7.0 or newer (API 24+)",
    "Android TV, Google TV and Android boxes with a remote; phones and tablets in landscape",
    "One universal APK for ARM 64-bit and 32-bit devices",
  ],
  legal_notes: [
    "MoPlayer is a playback interface. It does not provide channels, playlists, or copyrighted media.",
    "Users are responsible for the legality of the content sources they connect.",
    "A source added through QR activation is delivered to your TV once and is not kept on the website.",
  ],
  changelog_intro: "Release notes for each MoPlayer Classic version.",
  logo_path: "/images/moplayer-brand-logo-final.png",
  hero_image_path: "/images/moplayer-tv-hero.png",
  tv_banner_path: "/images/moplayer-tv-banner-final.png",
  status: "published",
  last_updated_at: now,
  created_at: now,
  updated_at: now,
};

// Real, compressed in-app screenshots for the Classic 3D gallery.
const fallbackScreenshots: AppScreenshot[] = [
  { id: "moplayer-screen-1", product_slug: "moplayer", title: "Home", alt_text: "MoPlayer Classic home screen with content rows", image_path: "/images/apps/classic/classic-home-after.webp", device_frame: "tv", sort_order: 1, is_featured: true, created_at: now },
  { id: "moplayer-screen-2", product_slug: "moplayer", title: "Live TV", alt_text: "MoPlayer Classic live channel playback", image_path: "/images/apps/classic/classic-live-playing-after.webp", device_frame: "tv", sort_order: 2, is_featured: false, created_at: now },
  { id: "moplayer-screen-3", product_slug: "moplayer", title: "Movies", alt_text: "MoPlayer Classic movies library", image_path: "/images/apps/classic/classic-movies-cyan-after.webp", device_frame: "tv", sort_order: 3, is_featured: false, created_at: now },
  { id: "moplayer-screen-4", product_slug: "moplayer", title: "Settings", alt_text: "MoPlayer Classic settings and update screen", image_path: "/images/apps/classic/classic-settings-update-ahead-fixed.webp", device_frame: "tv", sort_order: 4, is_featured: false, created_at: now },
  { id: "moplayer-screen-5", product_slug: "moplayer", title: "Activation", alt_text: "MoPlayer Classic device activation screen", image_path: "/images/apps/classic/classic-activation-before.webp", device_frame: "tv", sort_order: 5, is_featured: false, created_at: now },
  { id: "moplayer-screen-6", product_slug: "moplayer", title: "Sign in", alt_text: "MoPlayer Classic modern login screen", image_path: "/images/apps/classic/classic-modern-api36-login-final.webp", device_frame: "tv", sort_order: 6, is_featured: false, created_at: now },
  { id: "moplayer-screen-7", product_slug: "moplayer", title: "Add source", alt_text: "MoPlayer Classic add M3U source screen", image_path: "/images/apps/classic/classic-m3u-before.webp", device_frame: "tv", sort_order: 7, is_featured: false, created_at: now },
];

const fallbackFaqs: AppFaq[] = [
  {
    id: "faq-1",
    product_slug: "moplayer",
    question: "Does MoPlayer include channels or playlists?",
    answer: "No. MoPlayer is a player shell only. You connect your own supported source.",
    sort_order: 1,
    created_at: now,
  },
  {
    id: "faq-2",
    product_slug: "moplayer",
    question: "Is the app built for Android TV?",
    answer: "Yes. MoPlayer Classic is built for Android TV and remote navigation, and also runs on Android phones and tablets in landscape. It needs Android 7.0 or newer.",
    sort_order: 2,
    created_at: now,
  },
  {
    id: "faq-3",
    product_slug: "moplayer",
    question: "Is MoPlayer on Google Play?",
    answer: "No. MoPlayer Classic is distributed as an APK from this page only.",
    sort_order: 3,
    created_at: now,
  },
  {
    id: "faq-4",
    product_slug: "moplayer",
    question: "How do I add my Xtream or M3U source?",
    answer: "Open the app, scan the QR code on the TV with your phone and enter your source at moalfarras.de/activate. You can also type it directly in the app.",
    sort_order: 4,
    created_at: now,
  },
];

const fallbackSupportRequests: AppSupportRequest[] = [];

const fallbackReleases: AppRelease[] = [fallbackReleaseFor("moplayer")];

const fallbackProductBySlug: Record<string, AppProduct> = {
  moplayer: fallbackProduct,
  moplayer2: {
    ...fallbackProduct,
    id: "moplayer2-product",
    slug: "moplayer2",
    product_name: "MoPlayer Pro",
    hero_badge: "Next Android TV Media Experience",
    tagline: "Premium Android TV media playback with QR activation and receiver-style Live IPTV controls.",
    short_description:
      "MoPlayer Pro is the new Android and Android TV app line in the Moalfarras ecosystem, separated from the classic MoPlayer release channel.",
    long_description:
      "A premium warm-glass interface, remote-first navigation, and a powerful playback engine bring live TV, movies, and series into one elegant surface — without clutter.",
    package_name: "com.moalfarras.moplayerpro",
    android_min_sdk: currentAppReleases.moplayer2.minSdk,
    android_target_sdk: currentAppReleases.moplayer2.targetSdk,
    default_download_label: "Download MoPlayer Pro APK",
    feature_highlights: [
      { title: "Android TV Optimized", body: "Full D-Pad navigation, large focus states, and a lean-back interface designed for remote control.", icon: "tv" },
      { title: "Private Playlist Support", body: "Add your own playlist link or file, then browse clean categories without clutter.", icon: "list" },
      { title: "Provider Account Login", body: "Connect your provider details once and enjoy organized live TV, movies, and series.", icon: "key" },
      { title: "QR Code Activation", body: "Display a QR code on your TV and activate the app from your phone or computer.", icon: "qr" },
      { title: "Smooth Playback", body: "A fast player surface with clear controls, stable playback, and a helpful external-player fallback.", icon: "zap" },
      { title: "Favorites & Continue", body: "Save your favorite channels and pick up where you left off with continue watching.", icon: "heart" },
      { title: "Smart Search", body: "Find channels, movies, and series quickly with a TV-optimized search experience.", icon: "search" },
      { title: "Multi-Playlist", body: "Manage multiple playlists and switch between providers seamlessly.", icon: "layers" },
    ],
    how_it_works: [
      { title: "Install MoPlayer Pro", body: "Download the universal APK from this page on any Android 6.0+ TV, box or phone." },
      { title: "Activate with QR", body: "Scan the QR code shown in the app and add your source from moalfarras.de/activate." },
      { title: "Watch", body: "Browse live TV, movies and series with the remote." },
    ],
    install_steps: [
      { title: "Download MoPlayer Pro", body: "Use the MoPlayer Pro release card on this page." },
      { title: "Allow installation", body: "Enable install from trusted sources if Android asks." },
      { title: "Activate with QR", body: "Open MoPlayer Pro, scan the QR code with your phone and add a source you are allowed to use at moalfarras.de/activate." },
    ],
    compatibility_notes: [
      "Android 6.0 or newer (API 23+)",
      "Designed for Android TV and remote-first navigation",
      "One universal APK for ARM 64-bit and 32-bit devices",
    ],
    changelog_intro: "MoPlayer Pro releases are tracked separately from the classic MoPlayer app.",
    logo_path: "/images/moplayer-icon-512.png",
    hero_image_path: "/images/moplayer-pro-hero.webp",
    tv_banner_path: "/images/moplayer-pro-hero.webp",
  },
};

const fallbackScreenshotsBySlug: Record<string, AppScreenshot[]> = {
  moplayer: fallbackScreenshots,
  moplayer2: [
    { id: "moplayer2-screen-1", product_slug: "moplayer2", title: "Home", alt_text: "MoPlayer Pro home screen with content rows", image_path: "/images/apps/pro/05-home-after-real-source.webp", device_frame: "tv", sort_order: 1, is_featured: true, created_at: now },
    { id: "moplayer2-screen-2", product_slug: "moplayer2", title: "Sign in", alt_text: "MoPlayer Pro clean login screen", image_path: "/images/apps/pro/01-login-clean.webp", device_frame: "tv", sort_order: 2, is_featured: false, created_at: now },
    { id: "moplayer2-screen-3", product_slug: "moplayer2", title: "Live TV", alt_text: "MoPlayer Pro live channel list", image_path: "/images/apps/pro/09-live-list-temp-m3u.webp", device_frame: "tv", sort_order: 3, is_featured: false, created_at: now },
    { id: "moplayer2-screen-4", product_slug: "moplayer2", title: "Player", alt_text: "MoPlayer Pro player overlay controls", image_path: "/images/apps/pro/13-player-ok-overlay.webp", device_frame: "tv", sort_order: 4, is_featured: false, created_at: now },
    { id: "moplayer2-screen-5", product_slug: "moplayer2", title: "Now playing", alt_text: "MoPlayer Pro live playback", image_path: "/images/apps/pro/18-player-ok-30s.webp", device_frame: "tv", sort_order: 5, is_featured: false, created_at: now },
    { id: "moplayer2-screen-6", product_slug: "moplayer2", title: "Search", alt_text: "MoPlayer Pro search screen", image_path: "/images/apps/pro/22-search.webp", device_frame: "tv", sort_order: 6, is_featured: false, created_at: now },
    { id: "moplayer2-screen-7", product_slug: "moplayer2", title: "Settings", alt_text: "MoPlayer Pro settings screen", image_path: "/images/apps/pro/28-settings.webp", device_frame: "tv", sort_order: 7, is_featured: false, created_at: now },
  ],
};

const fallbackFaqsBySlug: Record<string, AppFaq[]> = {
  moplayer: fallbackFaqs,
  moplayer2: [
    { question: "Does MoPlayer Pro include channels or playlists?", answer: "No. MoPlayer Pro is a private player only. You connect your own authorized sources; the app does not provide channels or media." },
    { question: "How do I activate MoPlayer Pro?", answer: "Open the app on your TV, show the QR / activation code, then finish activation from your phone or from this website." },
    { question: "Which Android version do I need?", answer: "Android 6.0 or newer. MoPlayer Pro is built for Android TV and also runs on Android phones." },
    { question: "Is it on Google Play?", answer: "No. Download the official APK directly from this page." },
  ].map((item, index) => ({
    ...item,
    id: `moplayer2-faq-${index + 1}`,
    product_slug: "moplayer2",
    sort_order: index + 1,
    created_at: now,
  })),
};

const fallbackReleasesBySlug: Record<string, AppRelease[]> = {
  moplayer: fallbackReleases,
  moplayer2: [fallbackReleaseFor("moplayer2")],
};

function fallbackFor(productSlug: string) {
  const slug = resolveManagedAppSlug(productSlug);
  return {
    product: fallbackProductBySlug[slug],
    screenshots: fallbackScreenshotsBySlug[slug],
    faqs: fallbackFaqsBySlug[slug],
    releases: fallbackReleasesBySlug[slug],
  };
}

function getRuntimeConfigKey(productSlug: string) {
  return `${resolveManagedAppSlug(productSlug)}_public_config`;
}

function fallbackDownloaderCode(productSlug: string) {
  return appTvInstall[resolveManagedAppSlug(productSlug)].downloaderCode;
}

function runtimeConfigSummary(value: unknown, productSlug: string): AppEcosystemData["runtimeConfig"] {
  const record = value && typeof value === "object" ? (value as Record<string, unknown>) : {};
  const downloaderCode = activeDownloaderCode(record.downloaderCode ?? fallbackDownloaderCode(productSlug));
  const iosRecord = record.ios && typeof record.ios === "object" ? (record.ios as Record<string, unknown>) : null;
  const fallbackIos =
    resolveManagedAppSlug(productSlug) === "moplayer2"
      ? {
          enabled: true,
          status: "coming_soon",
          storeUrl: "/en/apps/moplayer-ios#app-store-coming-soon",
          activationUrl: "/en/activate?product=moplayer2&platform=ios",
          buttonLabel: "App Store soon",
          heroImageUrl: "/images/moplayer-pro-home.webp",
          note: "Temporary public page link until the App Store listing is live.",
        }
      : undefined;
  return {
    enabled: record.enabled === false ? false : true,
    maintenanceMode: record.maintenanceMode === true,
    message: typeof record.message === "string" ? record.message : "",
    downloaderCode,
    ...(fallbackIos || iosRecord
      ? {
          ios: {
            ...(fallbackIos ?? {}),
            ...(iosRecord
              ? {
                  enabled: iosRecord.enabled === false ? false : true,
                  status: typeof iosRecord.status === "string" ? iosRecord.status : fallbackIos?.status,
                  storeUrl: typeof iosRecord.storeUrl === "string" ? iosRecord.storeUrl : fallbackIos?.storeUrl,
                  activationUrl: typeof iosRecord.activationUrl === "string" ? iosRecord.activationUrl : fallbackIos?.activationUrl,
                  buttonLabel: typeof iosRecord.buttonLabel === "string" ? iosRecord.buttonLabel : fallbackIos?.buttonLabel,
                  heroImageUrl: typeof iosRecord.heroImageUrl === "string" ? iosRecord.heroImageUrl : fallbackIos?.heroImageUrl,
                  note: typeof iosRecord.note === "string" ? iosRecord.note : fallbackIos?.note,
                }
              : {}),
          },
        }
      : {}),
  };
}

function asSiteSettingValue<T>(value: T): Record<string, unknown> {
  return value as unknown as Record<string, unknown>;
}

function normalizeProduct(row: Partial<AppProduct> | null | undefined, productSlug = "moplayer"): AppProduct {
  const fallback = fallbackFor(productSlug).product;
  if (!row) return fallback;
  const merged = {
    ...fallback,
    ...row,
    feature_highlights: parseFeatureList(row.feature_highlights, fallback.feature_highlights),
    how_it_works: parseStepsList(row.how_it_works, fallback.how_it_works),
    install_steps: parseStepsList(row.install_steps, fallback.install_steps),
    compatibility_notes: parseStringList(row.compatibility_notes, fallback.compatibility_notes),
    legal_notes: parseStringList(row.legal_notes, fallback.legal_notes),
  };
  if (resolveManagedAppSlug(productSlug) === "moplayer2") {
    return {
      ...merged,
      logo_path: normalizeProAssetPath(merged.logo_path, fallback.logo_path),
      hero_image_path: normalizeProAssetPath(merged.hero_image_path, fallback.hero_image_path),
      tv_banner_path: normalizeProAssetPath(merged.tv_banner_path, fallback.tv_banner_path),
    };
  }
  return merged;
}

function normalizeProAssetPath(value: string | null | undefined, fallback: string | null) {
  const path = String(value ?? "").trim();
  if (!path) return fallback;
  const classicOnly = [
    "/images/moplayer-icon-512.png",
    "/images/moplayer-brand-logo-final.png",
    "/images/moplayer-tv-banner.png",
    "/images/moplayer-tv-banner-final.png",
    "/images/moplayer-tv-hero.png",
    "/images/moplayer-hero-3d-final.png",
    "/images/moplayer-app-cover.jpeg",
  ];
  return classicOnly.includes(path) ? fallback : path;
}

function normalizeScreenshots(items: AppScreenshot[], productSlug: string): AppScreenshot[] {
  const slug = resolveManagedAppSlug(productSlug);
  if (slug !== "moplayer2") return items;
  const classicOnly = ["/images/moplayer-tv-banner.png", "/images/moplayer-tv-banner-final.png", "/images/moplayer_ui_now_playing.png", "/images/moplayer_ui_playlist.png"];
  const filtered = items.filter((item) => !classicOnly.includes(item.image_path));
  return filtered.length ? filtered : fallbackFor(slug).screenshots;
}

function normalizeAppEcosystemData(data: AppEcosystemData, productSlug: string): AppEcosystemData {
  return {
    ...data,
    product: normalizeProduct(data.product, productSlug),
    screenshots: normalizeScreenshots(data.screenshots, productSlug),
  };
}

function normalizeAsset(row: Record<string, unknown>): AppReleaseAsset {
  const rawExternalUrl = row.external_url ? String(row.external_url) : null;
  return {
    id: String(row.id),
    release_id: String(row.release_id),
    asset_type: "apk",
    label: String(row.label ?? "APK"),
    abi: row.abi ? String(row.abi) : null,
    storage_bucket: row.storage_bucket ? String(row.storage_bucket) : null,
    storage_path: row.storage_path ? String(row.storage_path) : null,
    external_url: normalizeReleaseAssetUrl(rawExternalUrl),
    mime_type: String(row.mime_type ?? "application/vnd.android.package-archive"),
    file_size_bytes: typeof row.file_size_bytes === "number" ? row.file_size_bytes : Number(row.file_size_bytes ?? 0) || null,
    checksum_sha256: row.checksum_sha256 ? String(row.checksum_sha256) : null,
    is_primary: Boolean(row.is_primary),
    created_at: String(row.created_at ?? now),
  };
}

function normalizeReleaseAssetUrl(url: string | null) {
  if (!url) return null;
  if (url.includes("raw.githubusercontent.com/moalfarras-sys/Mohammad-alfarras/")) return null;
  return url;
}

function normalizeRelease(row: Record<string, unknown>, assets: AppReleaseAsset[]): AppRelease {
  return {
    id: String(row.id),
    product_slug: String(row.product_slug ?? "moplayer"),
    slug: String(row.slug),
    version_name: String(row.version_name),
    version_code: Number(row.version_code),
    release_notes: String(row.release_notes ?? ""),
    compatibility_notes: String(row.compatibility_notes ?? ""),
    published_at: String(row.published_at ?? now),
    is_published: Boolean(row.is_published),
    created_at: String(row.created_at ?? now),
    updated_at: String(row.updated_at ?? now),
    assets,
  };
}

async function readLegacyAppSettings(productSlug = "moplayer"): Promise<AppEcosystemData> {
  const slug = resolveManagedAppSlug(productSlug);
  const fallback = fallbackFor(slug);
  const prefix = `${slug}_app`;
  const [product, screenshots, faqs, releases] = await Promise.all([
    readSiteSetting(`${prefix}_product`, fallback.product),
    readSiteSetting(`${prefix}_screenshots`, asSiteSettingValue(fallback.screenshots)),
    readSiteSetting(`${prefix}_faqs`, asSiteSettingValue(fallback.faqs)),
    readSiteSetting(`${prefix}_releases`, asSiteSettingValue(fallback.releases)),
  ]);

  return normalizeAppEcosystemData({
    product: normalizeProduct(product as Partial<AppProduct>, slug),
    screenshots: (Array.isArray(screenshots) ? screenshots : fallback.screenshots) as AppScreenshot[],
    faqs: (Array.isArray(faqs) ? faqs : fallback.faqs) as AppFaq[],
    releases: (Array.isArray(releases) ? releases : fallback.releases) as AppRelease[],
    runtimeConfig: runtimeConfigSummary(null, slug),
  }, slug);
}

export async function readAppEcosystem(productSlug = "moplayer"): Promise<AppEcosystemData> {
  const slug = resolveManagedAppSlug(productSlug);
  const fallback = fallbackFor(slug);
  if (!hasSupabasePublicEnv()) {
    return readLegacyAppSettings(slug);
  }

  try {
    const supabase = createSupabaseDataClient();
    const [productRes, screenshotsRes, faqRes, releasesRes, settingsRes, legacySettingsRes] = await Promise.all([
      supabase.from("app_products").select("*").eq("slug", slug).maybeSingle(),
      supabase.from("app_screenshots").select("*").eq("product_slug", slug).order("sort_order"),
      supabase.from("app_faqs").select("*").eq("product_slug", slug).order("sort_order"),
      supabase.from("app_releases").select("*").eq("product_slug", slug).eq("is_published", true).order("published_at", { ascending: false }),
      supabase.from("app_settings").select("value").eq("key", getRuntimeConfigKey(slug)).maybeSingle(),
      supabase.from("site_settings").select("value_json").eq("key", getRuntimeConfigKey(slug)).maybeSingle(),
    ]);

    if (productRes.error && !String(productRes.error.message).includes("does not exist")) throw productRes.error;
    if (screenshotsRes.error && !String(screenshotsRes.error.message).includes("does not exist")) throw screenshotsRes.error;
    if (faqRes.error && !String(faqRes.error.message).includes("does not exist")) throw faqRes.error;
    if (releasesRes.error && !String(releasesRes.error.message).includes("does not exist")) throw releasesRes.error;
    if (settingsRes.error && !String(settingsRes.error.message).includes("does not exist")) throw settingsRes.error;
    if (legacySettingsRes.error && !String(legacySettingsRes.error.message).includes("does not exist")) throw legacySettingsRes.error;

    const releases = releasesRes.data ?? [];
    const releaseIds = releases.map((item) => item.id);
    const assetsMap = new Map<string, AppReleaseAsset[]>();

    if (releaseIds.length) {
      const assetsRes = await supabase.from("app_release_assets").select("*").in("release_id", releaseIds).order("created_at");
      if (assetsRes.error && !String(assetsRes.error.message).includes("does not exist")) throw assetsRes.error;

      for (const row of assetsRes.data ?? []) {
        const normalized = normalizeAsset(row);
        const current = assetsMap.get(normalized.release_id) ?? [];
        current.push(normalized);
        assetsMap.set(normalized.release_id, current);
      }
    }

    const data = normalizeAppEcosystemData({
      product: normalizeProduct(productRes.data as Partial<AppProduct> | null, slug),
      screenshots:
        (screenshotsRes.data as AppScreenshot[] | null)?.length
          ? ((screenshotsRes.data as AppScreenshot[]) ?? [])
          : fallback.screenshots,
      faqs: (faqRes.data as AppFaq[] | null)?.length ? ((faqRes.data as AppFaq[]) ?? []) : fallback.faqs,
      releases: releases.map((row) => normalizeRelease(row, assetsMap.get(row.id) ?? [])),
      runtimeConfig: runtimeConfigSummary(settingsRes.data?.value ?? legacySettingsRes.data?.value_json, slug),
    }, slug);

    if (!data.releases.length) {
      const legacy = await readLegacyAppSettings(slug);
      return { ...data, releases: legacy.releases };
    }

    return data;
  } catch {
    return readLegacyAppSettings(slug);
  }
}
export async function readAppSupportContacts() {
  const slugs = ["moplayer2", "moplayer"] as const;
  const result = hasSupabasePublicEnv()
    ? await createSupabaseDataClient()
      .from("app_products")
      .select("slug, support_email, support_whatsapp")
      .in("slug", [...slugs])
      .abortSignal(AbortSignal.timeout(2500))
    : null;

  const contacts = result?.data ?? [];
  const snapshot = contacts.length < slugs.length ? await readSnapshot() : null;
  const [pro, classic] = slugs.map((slug) => {
    const fallback = fallbackFor(slug).product;
    return contacts.find((product) => product.slug === slug)
      ?? (snapshot ? getSiteSetting(snapshot, `${slug}_app_product`, fallback) : fallback);
  });

  return {
    email: pro.support_email || classic.support_email || fallbackFor("moplayer2").product.support_email,
    whatsapp: pro.support_whatsapp || classic.support_whatsapp,
  };
}

export async function readManagedAppEcosystems(): Promise<AppEcosystemData[]> {
  return Promise.all(managedApps.map((app) => readAppEcosystem(app.slug)));
}

export async function saveSupportRequest(input: {
  id?: string;
  product_slug: string;
  name: string;
  email: string;
  message: string;
}): Promise<{ requestId: string; stored: "db" | "fallback" | false }> {
  const requestId = input.id || crypto.randomUUID();
  const fallbackPayload: AppSupportRequest = {
    id: requestId,
    product_slug: input.product_slug,
    name: input.name,
    email: input.email,
    message: input.message,
    status: "new",
    created_at: new Date().toISOString(),
  };

  try {
    const supabase = createSupabaseAdminClient();
    const { error } = await supabase.from("app_support_requests").insert({
      id: requestId,
      product_slug: input.product_slug,
      name: input.name,
      email: input.email,
      message: input.message,
      status: "new",
    });
    if (error) throw error;
    return { requestId, stored: "db" };
  } catch {
    if (hasDatabaseUrl()) {
      const inserted = await queryRows(
        `insert into contact_messages
          (name, email, phone, subject, message, budget, locale, project_types)
         values ($1, $2, null, $3, $4, null, 'en', $5::jsonb)`,
        [input.name, input.email, "MoPlayer support", input.message, JSON.stringify(["moplayer-support"])],
      ).then(() => true).catch(() => false);

      if (inserted) {
        return { requestId, stored: "db" };
      }
    }

    // Last-resort store in site_settings. If even this fails, report it so the
    // caller can surface an error instead of a false "received" success.
    try {
      const slug = resolveManagedAppSlug(input.product_slug);
      const current = await readSiteSetting(`${slug}_app_support_requests`, asSiteSettingValue(fallbackSupportRequests));
      const next = [fallbackPayload, ...(Array.isArray(current) ? (current as AppSupportRequest[]) : fallbackSupportRequests)].slice(0, 100);
      await upsertSiteSetting(`${slug}_app_support_requests`, asSiteSettingValue(next));
      return { requestId, stored: "fallback" };
    } catch {
      return { requestId, stored: false };
    }
  }
}

// An explicit asset id (from the config's downloadUrl) pins the exact file whose checksum was
// advertised; it only counts when it belongs to this release.
function pickReleaseAsset(assets: AppReleaseAsset[], preferredAbi?: string | null, assetId?: string | null) {
  const pinned = assetId ? assets.find((item) => item.id === assetId) : undefined;
  return pinned ?? selectReleaseAsset(assets, preferredAbi);
}

export async function resolveDownloadBySlug(slug: string, preferredAbi?: string | null, assetId?: string | null) {
  try {
    const supabase = createSupabaseAdminClient();
    const { data: release, error: releaseError } = await supabase
      .from("app_releases")
      .select("*")
      .eq("slug", slug)
      .eq("is_published", true)
      .maybeSingle();

    if (releaseError || !release) throw releaseError ?? new Error("Release not found");

    const { data: assetRows, error: assetError } = await supabase
      .from("app_release_assets")
      .select("*")
      .eq("release_id", release.id)
      .order("is_primary", { ascending: false });

    if (assetError || !assetRows?.length) throw assetError ?? new Error("Release asset not found");

    const normalizedAssets = assetRows.map((item) => normalizeAsset(item));
    const primary = pickReleaseAsset(normalizedAssets, preferredAbi, assetId);
    if (!primary) return null;
    if (primary.external_url) {
      return {
        filename: `${release.slug}.apk`,
        redirectUrl: primary.external_url,
        release,
        asset: primary,
      };
    }

    if (!primary.storage_bucket || !primary.storage_path) return null;

    const signed = await supabase.storage.from(primary.storage_bucket).createSignedUrl(primary.storage_path, 60);
    if (signed.error || !signed.data?.signedUrl) return null;

    return {
      filename: `${release.slug}.apk`,
      redirectUrl: signed.data.signedUrl,
      release,
      asset: normalizeAsset(primary),
    };
  } catch {
    const legacySets = await Promise.all(managedApps.map((app) => readLegacyAppSettings(app.slug)));
    const release = legacySets.flatMap((set) => set.releases).find((item) => item.slug === slug);
    if (!release) return null;
    const asset = pickReleaseAsset(release.assets, preferredAbi, assetId);
    if (!asset?.external_url) return null;
    return {
      filename: `${release.slug}.apk`,
      redirectUrl: asset.external_url,
      release,
      asset,
    };
  }
}
