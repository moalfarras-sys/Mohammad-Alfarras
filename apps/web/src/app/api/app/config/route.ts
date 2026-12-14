import { NextResponse } from "next/server";

import { migratePublicLink, SITE_URL } from "@/content/site";
import { readAppEcosystem } from "@/lib/app-ecosystem";
import { releaseAssetDownloadUrl, selectReleaseAsset } from "@/lib/release-asset-selection";
import { createSupabaseDataClient, hasSupabasePublicEnv } from "@/lib/supabase/client";
import { resolveManagedAppSlug } from "@moalfarras/shared/app-products";
import { currentAppReleases, tvDownloaderEntry } from "@moalfarras/shared/app-releases";

const classicRelease = currentAppReleases.moplayer;
const proRelease = currentAppReleases.moplayer2;

const fallbackConfigs = {
  moplayer: {
    enabled: true,
    maintenanceMode: false,
    forceUpdate: false,
    minimumVersionCode: 18,
    latestVersionName: classicRelease.versionName,
    latestVersionCode: classicRelease.versionCode,
    downloaderCode: tvDownloaderEntry("moplayer"),
    message: "",
    accentColor: "#00e5ff",
    logoUrl: "/images/moplayer-brand-logo-final.png",
    backgroundUrl: "/images/moplayer-tv-banner-final.png",
    widgets: { weather: true, football: true },
    update: {
      latestVersionName: classicRelease.versionName,
      latestVersionCode: classicRelease.versionCode,
      downloadUrl: "/api/app/download/latest?product=moplayer",
      apkSizeBytes: classicRelease.asset.fileSizeBytes,
      checksumSha256: classicRelease.asset.checksumSha256,
      releaseNotes: classicRelease.updateNotes,
    },
    supportUrl: `${SITE_URL}/en/contact`,
    privacyUrl: `${SITE_URL}/privacy`,
  },
  moplayer2: {
    enabled: true,
    maintenanceMode: false,
    forceUpdate: false,
    minimumVersionCode: 50,
    latestVersionName: proRelease.versionName,
    latestVersionCode: proRelease.versionCode,
    downloaderCode: tvDownloaderEntry("moplayer2"),
    appName: "MoPlayer Pro",
    packageName: "com.moalfarras.moplayerpro",
    message: "",
    accentColor: "#ff9248",
    logoUrl: "/images/moplayer-pro-hero.webp",
    backgroundUrl: "/images/moplayer-pro-home.webp",
    syncIntervalMinutes: 60,
    sourceProtocolFallback: true,
    trailerPreviewEnabled: true,
    footballProviderMode: "auto",
    footballLeagueIds: [39, 140, 135, 78, 61, 2, 3, 848, 1, 15],
    footballLeagueKeywords: ["world cup", "fifa", "champions league", "europa", "premier", "la liga", "serie a", "bundesliga", "ligue 1"],
    footballNewsMessage: "",
    allowFootballFallback: false,
    allowWeatherFallback: false,
    homeNotification: {
      mode: "auto",
      type: "world_cup_2026",
      title: "World Cup 2026 is coming",
      message: "MoPlayer Pro is ready for live football nights, match widgets, and cinematic TV browsing.",
      startDate: "2026-06-11",
      ctaLabel: "Open football hub",
      ctaUrl: "/football",
    },
    campaignWidgets: {
      worldCup: true,
      liveSports: true,
      announcement: true,
      promoTitle: "MoPlayer Pro live season",
      promoMessage: "Weather, football, posters, and premium TV surfaces are controlled from Admin.",
      promoUrl: `${SITE_URL}/en/apps/moplayer2`,
    },
    widgets: { weather: true, football: true, weatherCity: "Berlin", footballMaxMatches: 8 },
    update: {
      latestVersionName: proRelease.versionName,
      latestVersionCode: proRelease.versionCode,
      downloadUrl: "/api/app/download/latest?product=moplayer2",
      apkSizeBytes: proRelease.asset.fileSizeBytes,
      checksumSha256: proRelease.asset.checksumSha256,
      releaseNotes: proRelease.updateNotes,
    },
    ios: {
      enabled: true,
      status: "coming_soon",
      storeUrl: "/en/apps/moplayer-ios#app-store-coming-soon",
      activationUrl: "/en/activate?product=moplayer2&platform=ios",
      buttonLabel: "App Store soon",
      heroImageUrl: "/images/moplayer-pro-home.webp",
      note: "Temporary public page link until the App Store listing is live.",
    },
    weatherBackgroundMode: "city_daily",
    weatherBackgroundUrl: "",
    supportUrl: `${SITE_URL}/en/support`,
    privacyUrl: `${SITE_URL}/privacy`,
  },
} as const;

const legacyFallbackConfig = {
  enabled: true,
  maintenanceMode: false,
  forceUpdate: false,
  minimumVersionCode: 18,
  latestVersionName: classicRelease.versionName,
  latestVersionCode: classicRelease.versionCode,
  downloaderCode: tvDownloaderEntry("moplayer"),
  message: "",
  accentColor: "#00e5ff",
  logoUrl: "/images/moplayer-brand-logo-final.png",
  backgroundUrl: "/images/moplayer-tv-banner-final.png",
  widgets: { weather: true, football: true },
  update: {
    latestVersionName: classicRelease.versionName,
    latestVersionCode: classicRelease.versionCode,
    downloadUrl: "/api/app/download/latest?product=moplayer",
    apkSizeBytes: classicRelease.asset.fileSizeBytes,
    checksumSha256: classicRelease.asset.checksumSha256,
    releaseNotes: classicRelease.updateNotes,
  },
  supportUrl: `${SITE_URL}/en/contact`,
  privacyUrl: `${SITE_URL}/privacy`,
};

function updateFallback(config: object): Record<string, unknown> {
  return "update" in config && typeof config.update === "object" && config.update
    ? (config.update as Record<string, unknown>)
    : {};
}

type LatestRelease = {
  slug?: string | null;
  version_name?: string | null;
  version_code?: number | string | null;
  release_notes?: string | null;
  assets?: Array<{
    id?: string | null;
    abi?: string | null;
    external_url?: string | null;
    file_size_bytes?: number | string | null;
    checksum_sha256?: string | null;
    is_primary?: boolean | null;
    created_at?: string | null;
  }> | null;
};

// Size, checksum and download URL all come from the one asset the download route serves; the URL
// pins that asset so the file always matches the SHA-256 the app verifies.
function releaseUpdate(product: string, fallbackConfig: object, latestRelease: LatestRelease | null): Record<string, unknown> {
  if (!latestRelease) return {};
  const versionCode = Number(latestRelease.version_code) || Number((fallbackConfig as { minimumVersionCode?: number }).minimumVersionCode) || 0;
  const updateAsset = selectReleaseAsset(latestRelease.assets);
  return {
    latestVersionName: String(latestRelease.version_name ?? ""),
    latestVersionCode: versionCode,
    update: {
      ...updateFallback(fallbackConfig),
      latestVersionName: String(latestRelease.version_name ?? ""),
      latestVersionCode: versionCode,
      downloadUrl: releaseAssetDownloadUrl(product, updateAsset?.id),
      apkSizeBytes: updateAsset?.file_size_bytes ? Number(updateAsset.file_size_bytes) : undefined,
      checksumSha256: updateAsset?.checksum_sha256 ?? undefined,
      releaseNotes: latestRelease.release_notes ?? undefined,
    },
  };
}

export async function GET(request: Request) {
  const params = new URL(request.url).searchParams;
  const product = resolveManagedAppSlug(params.get("app") ?? params.get("product"));
  const settingsKey = `${product}_public_config`;
  const fallbackConfig = fallbackConfigs[product] ?? legacyFallbackConfig;

  if (!hasSupabasePublicEnv()) {
    const response = NextResponse.json({ source: "fallback", product, config: fallbackConfig });
    response.headers.set("Cache-Control", "no-store");
    return response;
  }

  const supabase = createSupabaseDataClient();
  const [settingsRes, legacySettingsRes, ecosystem] = await Promise.all([
    supabase.from("app_settings").select("value, updated_at").eq("key", settingsKey).maybeSingle(),
    supabase.from("site_settings").select("value_json").eq("key", settingsKey).maybeSingle(),
    readAppEcosystem(product),
  ]);

  const { data, error } = settingsRes;
  const legacyData = legacySettingsRes.error ? null : legacySettingsRes.data;
  const settingsRecord = data?.value ? { value: data.value, updatedAt: data.updated_at, source: "supabase" } : legacyData?.value_json ? { value: legacyData.value_json, updatedAt: null, source: "legacy-site-settings" } : null;
  const latestRelease = (ecosystem.releases[0] ?? null) as LatestRelease | null;

  if ((error && !legacyData) || !settingsRecord) {
    const response = NextResponse.json({
      product,
      source: latestRelease ? "release" : "fallback",
      config: {
        ...fallbackConfig,
        ...releaseUpdate(product, fallbackConfig, latestRelease),
      },
    });
    response.headers.set("Cache-Control", "no-store");
    return response;
  }

  const settingsValue =
    typeof settingsRecord.value === "object" && settingsRecord.value ? (settingsRecord.value as Record<string, unknown>) : {};
  const releaseConfig = releaseUpdate(product, fallbackConfig, latestRelease);
  const configuredMinimum = Number(settingsValue.minimumVersionCode ?? fallbackConfig.minimumVersionCode);
  const config: Record<string, unknown> = {
    ...fallbackConfig,
    ...settingsValue,
    ...releaseConfig,
    minimumVersionCode: Number.isSafeInteger(configuredMinimum) && configuredMinimum > 0
      ? configuredMinimum : fallbackConfig.minimumVersionCode,
    ...(latestRelease
      ? {
          latestVersionName: String(latestRelease.version_name ?? ""),
          latestVersionCode: Number(latestRelease.version_code) || fallbackConfig.minimumVersionCode,
          update: {
            ...updateFallback(fallbackConfig),
            ...(typeof settingsValue.update === "object" && settingsValue.update ? settingsValue.update : {}),
            // Release values (pinned downloadUrl, size, checksum) always win over saved settings.
            ...(releaseConfig.update as Record<string, unknown>),
            latestVersionName: String(latestRelease.version_name ?? ""),
            latestVersionCode: Number(latestRelease.version_code) || fallbackConfig.minimumVersionCode,
          },
        }
      : {}),
  };
  // Installed apps print this as their Downloader hint: a live code, else the short link.
  config.downloaderCode = tvDownloaderEntry(product, config.downloaderCode);
  // Saved app settings can still point to the previous public website.
  config.supportUrl = migratePublicLink(config.supportUrl);
  config.privacyUrl = migratePublicLink(config.privacyUrl);
  const campaignWidgets = config.campaignWidgets;
  if (campaignWidgets && typeof campaignWidgets === "object" && "promoUrl" in campaignWidgets) {
    config.campaignWidgets = { ...campaignWidgets, promoUrl: migratePublicLink(campaignWidgets.promoUrl) };
  }
  if (String(config.backgroundUrl ?? "") === "/images/moplayer-tv-banner.png") {
    config.backgroundUrl = "/images/moplayer-tv-banner-final.png";
  }
  const response = NextResponse.json({ source: settingsRecord.source, product, updatedAt: settingsRecord.updatedAt, config });
  response.headers.set("Cache-Control", "no-store");
  return response;
}
