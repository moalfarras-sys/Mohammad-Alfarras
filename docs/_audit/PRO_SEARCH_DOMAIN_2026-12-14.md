# MoPlayer Pro 2.7.7 candidate: domain resilience, search and phone groups (2026-12-14)

Scope: orange Pro only (`moplayer2`, `com.moalfarras.moplayerpro`). Branch
`feat/pro-search-playback-polish`, which continues the Codex search/playback work on top of the
published 2.7.6 (`aadcda31`). Tested on emulators only; the physical TCL TV was not used.

## Why

- `moalfarras.space` expired on 2026-11-16 and is parked by the registrar (valid TLS). Pro 2.7.5 and
  older call it first for config, QR activation, trailers and posters; they still work only because
  the Vercel alias answers after it fails. Both AFTVnews Downloader codes (2418397, 4608937) also
  open moalfarras.space pages.
- 2.7.6 learned a new origin from any config response and trusted it permanently, including http.
  A host that served the config could therefore move QR activation (and the provider login behind
  it) anywhere.

## What changed

- **Signed endpoint manifest.** `packages/shared/src/moplayer-endpoints.*` is signed offline with
  ECDSA P-256 (`scripts/release/moplayer-endpoints.mjs`). The site serves it at
  `/.well-known/moplayer-endpoints.json`; GitHub raw and jsDelivr mirror it from `main`. Pro verifies
  it with a shipped key, refuses older serials, and reads it at start, once a day, and whenever every
  known origin fails (config and activation then retry the newly published origins).
- **Trust rules.** Only built-in origins, manifest origins and their subdomains are used; https only;
  retired origins (moalfarras.space) are never contacted. Config may choose among trusted origins
  and can no longer introduce a host. Redirects to an untrusted host are rejected.
- **Search.** Each spelling of a query gets its own FTS `MATCH`, combined with `UNION`. Android's
  FTS4 standard syntax binds `OR` tighter than the implicit `AND`, so 2.7.6's single
  `"bein* sports* OR بي* ان*"` expression fell back to a full `LIKE` scan. Measured on the QA
  catalog: "mbc" via both spellings returns 65 hits (52 Latin + 13 Arabic) through the index.
- **Search layout on phones.** The dock appears only on Home; Search and Settings no longer reserve
  its height. Landscape phones use an inline heading, so results get the screen (previously one row
  of 52 matches was visible).
- **Voice search.** Short-phrase model, Arabic preference for Arabic UI, dictation punctuation
  stripped, mic shown only when a recognizer exists (many TV boxes have none). The remote's Search
  key opens MoPlayer search.
- **Phone groups.** Live, Movies and Series show groups in the vertical rail used on TV, with a
  "find a group" box that folds Arabic/Latin spellings. The horizontal pill strip is removed.

## Verification

- Unit tests: 435+ sideload, both flavors in `verify:android:pro`, plus Lint for both flavors.
- Emulator suites (Android 16): TV 45/45. Phone: the store-surface, Room search and first-frame
  tests pass when run on a quiet machine. Running two lavapipe emulators in parallel on this host
  (29 GB RAM) hung QEMU and produced timing failures; run one emulator at a time.
- Manual phone checks with the mock Xtream catalog (1,350 live / 700 films / 420 series / 243
  groups): vertical rail, group filter ("kids"), group selection, Movies rail grid, search results.

## Release 2.7.7 (code 77) — not yet published

Follow `docs/PRODUCTION_GUIDE.md` (MoPlayer Pro): build `assembleSideloadRelease
-PincludeX86Abis=false`, confirm the signing certificate equals 2.7.6
(`97dad776…593d`), publish the universal and two ARM APKs under `moplayer-pro-v2.7.7`, compare the
public downloads' SHA-256/size, then apply the release migration and update
`packages/shared/src/app-releases.ts`. Do not merge release metadata before the GitHub assets exist.

## Owner actions

1. Renew `moalfarras.space` at Namecheap while it is in the renewal grace period and point it back
   to Vercel; the site already 308-redirects it to moalfarras.de. That alone repairs every 2.7.5 and
   older install and both Downloader codes.
2. Otherwise register new Downloader codes for `https://moalfarras.de/mp` and `/mp2` and put them in
   `appTvInstall`; the retired codes are filtered everywhere.
3. Back up `~/.config/moalfarras/moplayer-endpoints-signing.pem` with the APK keystore.

## Follow-up (same day)

- Phones: the cutout/system-bar inset is now painted with the app's base color and screens are
  clipped to the safe area, so scaled backdrops no longer spill a sliver of image beside the camera.
- Store-surface stability A/B on a clean phone emulator (no Gradle running, `am instrument`):
  Codex's pre-change commit `3e2dd888` passed 2 of 3 runs (one Arabic Search-heading timeout); this
  branch passed 3 of 3. Earlier failures came from memory pressure: a Gradle daemon (~5 GB) plus
  the VS Code Java servers left no free RAM and the lavapipe emulator hung.
- PR CI: the API 29 device jobs failed before any test ran because Maven Central answered 429 while
  resolving Gradle plugins; the failed jobs were re-run.

## Comparison with IBO Player and IPTV Smarters Pro

Sources are the App Store listings; most other pages about these apps are reseller marketing.

| Capability | IBO Player / ibo Pro Player | IPTV Smarters Pro | MoPlayer Pro |
| --- | --- | --- | --- |
| Getting the playlist onto a TV | Upload on the vendor website against a device MAC/key; paid per-device activation | Type Xtream/M3U details | QR on the TV, phone sends a one-time sealed source; nothing stays on the server; Xtream/M3U typing also possible |
| Players | VLC | Built-in + external | Media3 with FFmpeg audio and LibVLC fallback, external players |
| EPG / catch-up | Provider dependent | XMLTV EPG; catch-up from the EPG when the provider supports it | XMLTV/short EPG, current/next in the player, catch-up badge |
| Parental control | Yes | PIN, lock and hide content | PIN, adult filter, settings lock |
| Multi-screen | Not listed | Listed (up to four channels per guides; unverified) | Not available |
| Search | Basic | Basic | Arabic/Latin folding, network aliases, type filters, voice |

Gaps worth considering next: a multi-view for two to four live channels (decoder limits on TV boxes
must be measured first) and hiding or locking individual groups.

## 2.7.8 candidate (2026-12-14, afternoon)

Real TCL TV (Android 11, armeabi-v7a, 2 GB) with the owner's one-connection Xtream line, 2.7.7
installed in place over 2.7.6 with data kept: cold start 0.8-1.9 s; live first video decoder ~3.6 s,
zaps ~1.8 s with the player reused; Back from the player returns to the channel list on the
played channel; movie and episode playback advance without errors (decoder 4.4 s / 3.7 s).
Findings fixed in 2.7.8: a 403 on a quick zap back (the panel still counted the closed channel;
manual retry played) now gets three spaced retries; search history kept half-typed fragments; one
unreproduced "preparing your library" stall now leaves a log naming the source that never answered.
Codex fixed theme presets that saved without changing colors, the missing TV search focus frame
and first-press-on-mic, provider output hints for stream types, and the Android 10 CI test.

Emulator gates for 2.7.8: unit tests 444 per flavor, Lint 0 errors, device suites Android 10 phone
47/47 and Android 16 TV 45/45, signed in-place upgrade 2.7.6 -> 2.7.8. Signed APKs, SHA256SUMS and a
draft release migration are in `artifacts/moplayer-pro-2.7.8/` (not committed). Publishing still
needs the GitHub release upload and the database migration.

