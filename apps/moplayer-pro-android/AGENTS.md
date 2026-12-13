# Agent Guide: MoPlayer Pro Android

This folder is the MoPlayer Pro Android/Android TV app. It is not an independent product. It is connected to the public website, admin control center, Supabase-backed activation/config/release data, and the classic MoPlayer app.

## Ecosystem Context

- Product slug: `moplayer2`.
- Public product name: **MoPlayer Pro**.
- Android package/applicationId: `com.moalfarras.moplayerpro`.
- Public website/API: `../web`, deployed at `https://moalfarras.de`.
- Admin control center: `../admin`, deployed at `https://admin.moalfarras.de`.
- Classic sibling app: `../moplayer-android`, slug `moplayer`, package `com.mo.moplayer`.
- Shared product slug metadata: `../../packages/shared`.
- Database migrations: `../../supabase/migrations`.

## What This App Owns

- MoPlayer Pro Android TV first experience using Kotlin and Jetpack Compose.
- Media3/ExoPlayer playback with LibVLC fallback where needed.
- Activation QR/code flow that talks to `https://moalfarras.de/activate?product=moplayer2`.
- Runtime config, provider source handling, playlist parsing, widgets, and TV/mobile UI.

## Critical Product Rules

- Keep slug `moplayer2` in API calls, database rows, release metadata, and BuildConfig.
- UI may say **MoPlayer Pro**; code paths must not switch to `moplayer-pro` unless shared slug mapping supports it.
- Do not share Classic package names, release assets, or activation assumptions.
- Do not load provider/server credentials directly from Supabase tables. Pro source import must go through a fresh website QR handoff, save the source locally, acknowledge it, and then rely on local app storage plus the provider server.
- Do not add permissions unless the feature actually needs them and runtime request behavior is handled.

## Where To Edit

Paths below are under `app/src/main/java/com/moalfarras/moplayer/`.

- Player (split in 2.7.0; keep `PlayerScreen` itself small, it is near the API 23 ART verifier method-size limit noted in its comments):
  - `ui/player/PlayerScreen.kt`: the composable, remote keys, overlays wiring, zap coalescing, fallback chain.
  - `ui/player/Media3Session.kt`, `Media3Playback.kt`: one persistent ExoPlayer per player session (reused across zaps, stale events dropped by per-load media id), sources, LoadControl, IPTV retry policy, FFmpeg audio renderer factory, MediaSession.
  - `ui/player/LibVlcPlayerView.kt`, `VlcCore.kt`: LibVLC fallback; every native call runs on a serial worker, never on main.
  - `ui/player/PlayerPolicies.kt`, `PlaybackEnginePolicies.kt`: pure, unit-tested decisions (failure classification, retry/reconnect delays, zap keys, channel numbers, format swap, buffer sizing).
  - `ui/player/PlayerState.kt`, `PlayerOverlays.kt`, `NextEpisodeOffer.kt`: state holders and overlay UI.
- Main navigation/state: `ui/MainViewModel.kt` (+ pure helpers in `ui/MainPolicies.kt`), app shell in `MainActivity.kt` (Back goes through the OnBackPressedDispatcher once per key release).
- Sync: `data/repository/IptvRepository.kt`, `CatalogWriter.kt` (batched writes that keep favorites/progress), `XtreamSupport.kt`, `SyncErrors.kt` (typed, localized errors); streaming parsers in `data/parser` (`JsonStreamReader`, `M3uParser`, `XmltvStreamParser`).
- QR activation: `IptvRepository` activation functions + `data/repository/ActivationSupport.kt`, `DeviceStateStore.kt` (stable device id, sealed one-time source). Keep the QR-only credential rule below.
- Database: `data/db` (Room v9, FTS4 search via `SearchText`, whitelisted raw queries in `MediaQueries`). Never destructive migrations; export the schema.
- Updates and remote config: `core/UpdateManager.kt`, `data/repository/UpdateRepository.kt`, `AppRemoteConfigService.kt`.
- Web origins: `data/network/WebApiEndpoint.kt` + `EndpointManifest.kt`. Trust comes only from built-in origins and the owner-signed manifest (`packages/shared/src/moplayer-endpoints.*`, served at `/.well-known/moplayer-endpoints.json` and mirrored on GitHub/jsDelivr). A config response may choose among trusted origins but never introduce a host, use cleartext or revive a retired one (moalfarras.space). Move domains by editing the manifest source and running `node scripts/release/moplayer-endpoints.mjs sign`; the private key lives outside git.
- Search: `data/db/SearchText.kt` (Arabic/Latin folding, aliases) and `MediaQueries.search`. Android's FTS4 uses the standard query syntax, where OR binds tighter than the implicit AND: never put two spellings in one MATCH; union one MATCH per spelling. Voice search goes through `ui/screens/VoiceSearch.kt` and is offered only when a recognizer exists.
- Phone layouts: Live, Movies and Series show groups in the vertical, filterable `CategoryRail` beside the content (TV uses the same rail without the filter). The dock appears only on Home, so other phone screens must not reserve `bottomBarHeight`.
- Strings: never add fields to `ui/i18n/Strings.kt`; each area has its own file (`PlayerStrings`, `HomeStrings`, `LoginStrings`, `SettingsStrings`, `SyncStrings`, `AppStrings`, `UpdateStrings`) with English and Arabic. Wrap LTR data in Arabic text with `ltr()`/`isolate()` from `ui/i18n/Bidi.kt`.
- TV/home UI: `ui/screens`, `ui/components` (`FocusGlow`, `TvTextField`, `Cards`, `Dock`), `ui/theme` (`TvScale`).
- Build/version/API config: `app/build.gradle.kts`.

## Modern Skills Required

For Kotlin, Compose, Android TV, Media3/ExoPlayer, LibVLC, Gradle, permissions, and Play readiness, verify current Android Developers and relevant library release notes before changing architecture. Use IPTV/OTT product practices: predictable remote focus, stable player state, clear retry/error overlays, fast zapping, lifecycle-safe playback, and Arabic/RTL-safe text.

## Verification

Run from repo root:

```powershell
npm run verify:android:pro
```

Build when release packaging changed:

```powershell
apps/moplayer-pro-android/gradlew.bat assembleDebug
```

If player behavior changed, test Media3 startup, LibVLC fallback, live stream error and retry, fast channel zapping, back/home/PIP/background lifecycle, Arabic error copy, and TV remote focus restoration.

## Do Not Do

- Do not commit `.gradle`, `.kotlin`, `app/build`, generated APKs, keystores, or `local.properties`.
- Do not remove Media3/LibVLC fallback protection without replacing it with tested behavior.
- Do not use Classic `moplayer` slug or package in Pro code.
- Do not expose Supabase service role keys or provider secrets in the app.

## Device regression gates

`verify:android:pro` includes `lintDebug`. Run `node scripts/run-gradle.mjs pro connectedDebugAndroidTest` for Android-backed persistence, Keystore, updater and Media3 checks. Keep fixtures synthetic and local. Never interpret `serverOrder` as a display channel number without resolving the complete channel list: M3U imports may store zero-based ordering. Release publication must retain the existing signing certificate and publish exact SHA-256/size metadata.

## TV typography and motion

Use the bundled static Manrope/Cairo Medium/SemiBold/Bold instances. Registering the original variable file under multiple weights does not select its weight axis on all supported Android versions. Keep both font licenses in APK assets. TV dock labels remain visible; preserve RTL remote direction and reduced-motion behavior. Run connected UI tests after navigation changes and visually inspect English/Arabic at TV resolutions.

## Media actions and personalized shelves

Use `MediaActionButton` for labeled media tools: TV uses the installed Compose for
TV Surface with explicit product state colors; phone uses the established touch
wrapper. Keep the keyed `PlayerTools` strip scrollable and test narrow Arabic
layouts as well as English remote traversal. Do not replace it with an icon-only
fixed row. Home shelf identity includes server, content type and item id; dedupe
before limiting and preserve dedicated full catalogs. TV Home has no leading
Smart picks shelf, so update restoration offsets if its leading items change.

Prepare FFmpeg native availability on IO before creating the main-thread Media3 engine. Keep the asynchronous Compose owner lifecycle tested; native preparation must not create a player after disposal.


## Catalog freshness and series resume

Keep foreground age checks separate from actual download TTLs. Check again after
long-running sessions, but respect source identity, busy jobs, playback and failure
backoff. Resolve series episode keys with the same seriesId-or-id fallback as the
repository. Continue watching selects one latest played episode per source/series
before paging and must never delete older progress to hide duplicate cards. Run
Room and local HTTP refresh integration tests after changing catalog queries.

## Play / sideload boundaries

Run unit tests and Lint for both flavors with the root verification command.
Use explicit `bundlePlayRelease` for Google Play, in a separate invocation from
split APK tasks. Play must never run an external APK installer, request unknown
sources, or register its installer components. Store update UI opens Google Play;
keep remote configuration/activation operational. Never change product identity,
rotate the existing signing key, assume Console version codes, or claim a local
bundle is a published app. See `../../docs/google-play-readiness.md`.

Store screenshots must wait for Compose semantics and committed UI, not just a
view-model section change. Use a file:-identified local fixture with sync state;
never create a fake network source that produces a misleading sync-failed notice.
