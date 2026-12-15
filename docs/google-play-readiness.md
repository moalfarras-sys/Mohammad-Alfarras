# MoPlayer Google Play readiness

Play Console snapshot from 2026-11-13. Pro 2.7.6/76 closed Alpha and TV opt-in were submitted to Google for review;
Classic remains a separate candidate. The historical Console state is recorded in
`artifacts/google-play/pro-2026-11-12/console-progress.json`. Neither a local build
nor an accepted draft is a published Play Store app.

| Product | Package | Candidate | Target | Store artifact |
| --- | --- | --- | --- | --- |
| MoPlayer Classic | `com.mo.moplayer` | 3.1.0 / 36 | 36 | `bundlePlayRelease` AAB (built and preflighted locally; no Console app record observed yet) |
| MoPlayer Pro | `com.moalfarras.moplayerpro` | 2.7.6 / 76 | 36 | `bundlePlayRelease` AAB |

On 2026-12-15 the public sideload releases were [Classic 3.1.0/38](https://moalfarras.de/api/app/releases/latest?product=moplayer)
and [Pro 2.7.9/79](https://moalfarras.de/api/app/releases/latest?product=moplayer2).
The table above records the earlier Play candidates. A Play upload needs its own qualified bundle. Do not change the public version
constants or release rows just because a local AAB was built. Inspect Console's
existing version codes and signing history before uploading either candidate.

## Actual distribution boundaries

Both apps have `distribution=play|sideload` flavors. Play declares no
`REQUEST_INSTALL_PACKAGES`, APK FileProvider or installation receiver. Its update
screen opens Google Play; configuration/activation/source services still operate.
The sideload edition retains its verified APK downloader/installer. Existing
package IDs, product slugs, Room schemas and release signing certificate are kept.
Both Play manifests expose phone + TV launchers with optional touchscreen/leanback
hardware and no broad media/storage/GPS permissions. Sources are user supplied;
no IPTV servers, provider accounts or content subscriptions ship with the app.

Pro Play requires API24+ for Google's automatic protection of paid downloads;
sideload keeps API23. Play disables optional network widgets and legacy YouTube
preview lookup/WebViews. Its LibVLC and FFmpeg native dependencies have pinned
source builds, exclusions, notices and verified public corresponding-source
releases. Sideload's upstream LibVLC/legacy integrations are independently scoped.

Classic targets API 36. Since 3.1.0 its Play flavor links the same audited LGPL LibVLC
3.7.6 AAR as Pro's Play flavor (`apps/moplayer-pro-android/app/libs/libvlc-moplayer-lgpl-3.7.6.aar`,
sources and notices in `apps/moplayer-pro-android/third_party/libvlc/`); the upstream
`libvlc-all` binary it replaced contains GPL native modules. Classic sideload keeps upstream
`libvlc-all` 3.7.8. The 3.1.0/36 Play bundle's ARM `libvlc.so` hashes match the AAR, its
30 VLC/live playback instrumentation tests pass on the API 36 TV emulator, and the
preflight passed (AAB SHA-256 `eef6ad8d…1ddbf`, 98.9 MB). Classic's old
3.5.1 ARM64 ELF libraries used 4KB alignment. The new native libraries and Pro's
existing 3.7.6 are verified at 16KB LOAD alignment. Play native packaging is
uncompressed/page-aligned. Pro disables APK splitting for AAB builds, resolving a
real resource-shrinking failure. Play bundles include ARM32/64 and x86/64, with
Google Play delivering the matching ABI instead of all native libraries to every
device. Classic's common+ARM AAB budget remains 90 MiB and its ARM64 APK budget
remains 55 MiB; separately delivered x86 libraries do not consume the ARM budget.

## Build and verify

From the repository root (Node 24, JDK 17, Android SDK 36):

```sh
npm run verify:android
node scripts/run-gradle.mjs classic bundlePlayRelease --max-workers=2
node scripts/run-gradle.mjs pro bundlePlayRelease --max-workers=2
```

Build APKs in separate invocations from AABs. The bundle invocation disables APK
splits globally, as required by Android's resource shrinker. Play AAB paths:

- Classic: `apps/moplayer-android/build-output/app/outputs/bundle/playRelease/app-play-release.aab`
- Pro: `apps/moplayer-pro-android/app/build/outputs/bundle/playRelease/app-play-release.aab`

With official [bundletool](https://github.com/google/bundletool/releases) 1.18.3:

```sh
python3 scripts/android-play-preflight.py classic <classic.aab> --bundletool <bundletool.jar> --report <verification.json>
python3 scripts/android-play-preflight.py pro <pro.aab> --bundletool <bundletool.jar> --report <verification.json>
```

Use JDK 17's `--java`, `--keytool`, `--jarsigner` paths if they are not on PATH.
Preflight validates the actual AAB, package/target/launchers, forbidden permissions,
non-debug signing certificate, 16KB bundle config and every 64-bit native ELF LOAD
segment, plus a limited secret-material scan. It is not a malware certification,
Play pre-launch report, device-codec qualification or publication receipt.

## Store materials

- Finished EN/AR metadata: [`google-play/listings`](google-play/listings).
- Source-based disclosure worksheet: [Data safety](google-play/DATA_SAFETY.md).
- Account/app-access/testing/rollback steps: [review handoff](google-play/APP_REVIEW.md).
- `node scripts/prepare-google-play-assets.mjs <output-dir>` exports existing brand
  artwork: 512px RGBA icon, 1024×500 RGB feature graphic and 320×180 RGB TV banner.
  Uses the repository's installed Sharp. `--write-tv-banner` also regenerates Pro's
  bundled named TV launcher banner from its native SVG layout. No app screenshot
  is synthesized by this exporter.
- Capture the real product with only original synthetic art/catalogs; no owner's
  provider screenshots or credentials. `StoreSurfaceInstrumentedTest` checks the
  actual Pro shell and Compose semantics, not only a view-model field. Classic's
  Home/surface fixtures cover the real Room-to-View path. Local captures stay out
  of Git and should be verified visually before selection for Console.
- Privacy URLs: `https://moalfarras.space/en/privacy` and `/ar/privacy`. Their
  updated text covers both apps, local sources, QR transfer, activation IDs,
  weather, Cast, support, retention and deletion. Verify the deployed content
  before entering the URL into the store form.

## Evidence and unfinished gates

The Pro follow-up is recorded in
[_audit/MOPLAYER_PRO_PLAY_2026-11-12.md](_audit/MOPLAYER_PRO_PLAY_2026-11-12.md).
Pro Play now disables optional network weather/geolocation and football services
with a flavor boundary, retains offline effects/clock, preserves explicit HTTPS,
and keeps provider artwork out of the first-party proxy. Its launcher icon was
polished without replacing the Compose screen design. The GPL-labelled Jellyfin
AAR was replaced by a reproducible LGPL-configured FFmpeg audio build with the
documented Apache JNI TrueHD correction. Exact source/relink materials and an
original review fixture are public GitHub assets; neither is a Play app release.

Record exact test results, artifact hashes, source commit and publication state in
[the current preparation audit](_audit/GOOGLE_PLAY_PREPARATION_2026-11-07.md).
CI runs unit/Lint for both distributions and API29 phone / API36 TV device suites
for both flavors. A successful local build is not a successful Console upload.

At the last connection attempt, Work reported local browser access disabled. The
owner plans to enable it; no authenticated Play Console account/app state has yet
been observed. App records, prior upload certificates, rating/audience/pricing,
Data safety forms, testing eligibility and Google review are still Console gates.
Do not invent these answers, accept new legal terms silently, transfer private
signing keys, or announce a Play Store listing before verifying the real result.

Primary sources checked 2026-11-07:

- [Target API policy](https://support.google.com/googleplay/android-developer/answer/11926878?hl=en): phone new/update submissions now require API36; TV has a separate lower floor.
- [TV distribution and quality](https://developer.android.com/training/tv/publishing/distribute), [TV quality checklist](https://developer.android.com/docs/quality-guidelines/tv-app-quality).
- [Native 16KB guidance](https://developer.android.com/guide/practices/page-sizes).
- [Play device/network abuse policy](https://support.google.com/googleplay/android-developer/answer/16559646?hl=en): Play must manage app updates.
- [Store asset requirements](https://support.google.com/googleplay/android-developer/answer/9866151?hl=en).
- [Android16 Back behavior](https://developer.android.com/about/versions/16/behavior-changes-16#predictive-back).
