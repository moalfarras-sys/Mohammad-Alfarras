# MoPlayer Classic Live TV

## 3.1.1 development candidate

Classic Android owns the provider connection, local Room catalogue and Live TV experience. Build 40 is the baseline for the 3.1.2 player update. The public sideload release remains 3.1.0, code 38.

- **Source import.** Xtream live, movie and series responses are read in 400-row batches. If a provider rejects the bulk VOD or series endpoint, the app requests one category at a time and closes each response before opening another. It can index the complete batches from a partial response and skips stale-row deletion when the response is incomplete. Keep large-library tests for both bulk and per-category endpoints, including invalid rows, interrupted responses and category filters ignored by the server.
- **Back and focus.** From playback, Back opens Live TV with the current channel focused. The next Back goes to the category rail. A further Back leaves Live TV. The HLS player returns its channel ID to the same browser. Category changes and catalogue refreshes update browsing state without tuning. Recycled rows preserve their OK handlers across catalogue updates and discard pending key actions when they lose focus or are recycled.
- **Source changes.** Live TV keeps channel and category view pools inside each screen. In the repeated HLS-to-TS test, an application-wide pool could hand a newly opened guide a row with callbacks pointing to the previous, destroyed guide. The list could still receive focus while the OK press reached the old screen.
- **Playback.** Default Classic playback uses LibVLC for compatible transport streams. HLS-only channels launch Media3 on the supported device path. The selected engine and external-player preference now apply when playing through Live TV. After a transport startup retry fails, an eligible Xtream channel tries HLS in Media3 using the same account and channel. Non-Xtream URLs and transport-only providers keep their existing routes. No parallel test stream is needed on a single-connection account.
- **Live guide presentation.** Channel counts are pluralized in English and Arabic. The EPG card stays hidden until guide data is available, so favorite, guide and options controls remain closer to the channel details.
- **Live filters.** Room applies text and Favorites filters before the 400-row list window. The channel count reports all matching channels in the selected group. Clearing the filter restores the regular group window, with a directly opened channel available even when it is outside that window.
- **Device acceptance.** Send Android D-pad events on the TV emulator and verify the phone separately. Assert playing state or advancing video before navigating back. Check selected channel and category, then Home. Repeat with PiP enabled, changing channels, opening Favorites and Guide, a dead channel, and opening another app while playback is active.

## Product comparison

| Reference | Published behavior | Classic decision |
| --- | --- | --- |
| [Smarters Pro for Android TV](https://play.google.com/store/apps/details?id=com.smarterspro.smartersprotv) and [publisher's 2.1.5 release notes](https://smarterspro.com/smarters-pro-v2-1-5-update-explore-the-latest-android-tv-features/) | Separate phone and TV builds, multiple playlists, provider catalogue support, player switching and EPG reminders | Keep source types and playback diagnostics accessible from the player. Compare both engines with the same controlled Xtream, M3U, HLS and MPEG-TS fixtures. |
| [Channels](https://getchannels.com/docs/apps/remote-control/general/) | Quick Guide and a remote shortcut for the previously watched channel | Keep the return path anchored to the channel and keep the native TS video running under the browser. Add an explicit previous-channel action after validating the focus path. |
| [Plex](https://support.plex.tv/articles/navigating-the-big-screen-apps/) | In-guide mini-player on supported platforms | Share one playback session between the HLS browser and fullscreen player in a follow-up so guide browsing does not reopen a stream. |
| [TiviMate](https://tivimate.com/) | TV-first guide, playlist management, favorites and catch-up | Retain Classic's independent interface. Improve filtering and provide an immediately reachable guide and favorite action in both layout directions. |

The publisher's [Samsung USB artifact](https://smarterspro.com/samsung-tv-usb-installation/) was inspected offline. Its manifest identifies `tv-samsung` and version `1.0.5`. The archive contains separately named Live AVPlayer, Live Video.js, stream-format, TV guide and search components. Their `.spm` payloads are opaque in this inspection, so the file names establish component boundaries only. The Android emulator's Play Store required sign-in to install the Android TV build. A publisher-signed Android artifact is still needed for a direct dependency inventory or playback comparison. Source types such as Xtream and M3U are distinct from transport formats such as HLS and MPEG-TS. Device support also depends on the video and audio codecs.

## Next implementation stages

1. **Verify the large-library path under refresh.** Build 43 queries a bounded, ordered channel neighborhood for the full-screen drawer. Test late direct tune and rapid switching during catalogue refresh on the TCL.
2. **Unify Live playback ownership.** Run fullscreen, guide and quick switch on one lifecycle-aware player session. Persist source, channel, group and filter across process recreation. Verify one-connection providers, cancellation during rapid zapping, engine fallback, renderer loss, retry exhaustion, 404/503, HLS discontinuities and dropped Wi-Fi.
3. **Polish the controls by input.** Keep D-pad focus visible in Arabic and English and restore it from tracks, captions and settings. Give phones a touch-friendly channel sheet and keep controls within the shortest landscape viewport. Show artwork, current programme and next programme without waiting on the provider. On low-memory TVs, use a still backdrop and at most one decoder.
4. **Broaden the playback matrix.** Test HLS with MPEG-TS and fMP4 segments, raw TS, RTSP and RTMP on the engines that support them. Separate parser support from decoder capability and verify H.264, HEVC, AAC and AC-3 across Android 24, Android 11 ARMv7, and current Android TV and phone. Include data and decoder troubleshooting that omits provider credentials. [Media3 format matrix](https://developer.android.com/media/media3/exoplayer/supported-formats)
5. **Measure and ship.** Record complete catalogue counts, peak process memory, first-frame median and p90, tune success, and failed-stream recovery on the same fixtures before and after each change. Check visual results on TV and phone and test an in-place signed upgrade without clearing personal data. Build and verify ABI-specific sideload APKs, and handle the Play bundle as a separate release. [Android TV navigation](https://developer.android.com/training/tv/get-started/navigation)

## Workspace and APK size

Measure source, dependencies, Gradle intermediates, APKs and archived worktrees separately. Classic's source and resources are roughly 15 MiB in this checkout. Local copies of dependencies and build outputs explain most workspace usage. In the APK, native libraries and ABI combinations dominate the difference between universal and split artifacts. Validate both ARM architectures before removing a dependency or changing release packaging. Git history, local signing materials, release rollback copies and development device images have separate retention needs.

## Media and search work in build 40

- Treat an M3U/M3U8 catalogue as a collection of sources and an HLS manifest as a single stream. Detect HLS content in a bounded prefix and keep relative variant/segment resolution on the original manifest URL. Recognize direct MPEG-TS, DASH, SmoothStreaming and conventional video URLs, with application-level routing separate from device codec support. Validate the server's allowed formats before applying an Xtream URL's output preference.
- Build the category and extension rules independently from stream transport. An M3U movie remains a movie if its provider uses HLS for delivery. Series episode URLs and explicit title markers remain eligible for grouping. For a live source advertised through XMLTV, keep the guide bound to the local playlist and its channel ID. [XMLTV schema](https://github.com/XMLTV/xmltv/blob/master/xmltv.dtd)
- Search channels, films and series through the local index. Apply the type constraint before the result limit, rank exact and prefix title matches first, and use literal substring matching for mid-word queries. Search keywords can be entered in either order. Commit the query when a result opens or the search is submitted, and expose a clear-history action.
- The local media matrix covers MPEG-TS and HLS live, HLS/fMP4 on demand, DASH/fMP4, MP4 and Matroska with H.264/AAC, WebM with VP9/Opus, and source and guide import. A local MediaMTX stream with two tracks exercises RTSP over TCP with Media3 and RTMP with LibVLC on both emulators. Media3 retries once over TCP after an RTSP server explicitly rejects UDP. Multicast, SmoothStreaming, DRM and device-specific codec profiles still need separate qualification. [Media3 RTSP](https://developer.android.com/media/media3/exoplayer/rtsp), [Media3 format matrix](https://developer.android.com/media/media3/exoplayer/supported-formats)

## Workspace audit on 2026-12-12

The workspace measured approximately 55 GiB before cleanup. Archived worktree directories accounted for 37 GiB and measured about 12 GiB after cleanup. Removed 74 reproducible dependency, Next.js cache and Android intermediate directories within the archived worktrees. The three cleanup passes increased free space by about 23 GiB. Keep archived source, signing material, test-device images, release APKs, and native licensing/source artifacts available.

## Repeat the large-source and navigation checks

Run the two local fixtures in separate terminals. The HLS fixture serves 13,500 channels, 70,000 movies and 42,000 series and rejects unfiltered movie and series requests. Both fixtures use the synthetic `qa` account.

```bash
python3 scripts/qa/mock_xtream_server.py --port 18901 --catalog-by-category --formats m3u8 \
  --epg-channels 80 --dead-every 10000000 --vod 70000 --series 42000 --latency-ms 0
python3 scripts/qa/mock_xtream_server.py --port 18902 --formats ts --live 12 \
  --vod 10 --series 10 --epg-channels 12 --latency-ms 0
```

With the debug app and its Android test APK installed, use the selected emulator serial for each run.

```bash
adb -s "$classic_emulator" reverse tcp:18901 tcp:18901
adb -s "$classic_emulator" reverse tcp:18902 tcp:18902
adb -s "$classic_emulator" shell am instrument -w \
  -e class com.mo.moplayer.ClassicLiveNavigationTest \
  -e hlsPort 18901 -e tsPort 18902 -e vodCount 70000 -e seriesCount 42000 \
  com.mo.moplayer.debug.test/androidx.test.runner.AndroidJUnitRunner
```

In the Android 16 debug runs, full sync logged all three expected counts. The warm TV emulator completed the sync stages in roughly 35 seconds and the phone emulator in roughly 29 seconds. Across those runs, three-second PSS samples peaked at roughly 273 MiB on TV and 286 MiB on the phone. A cold TV emulator run alongside the release build took about 101 seconds. Re-run with an equivalent baseline to measure a performance change.

Both emulators passed the three-scenario Live suite in one app process, covering HLS import and return, the next TS source, and search and Favorites beyond the first window. Both passed TS-to-HLS recovery with the discontinuity fixture. The cold TV emulator run reported a VLC video-output failure in the RTMP portion of the format suite. An isolated repeat confirmed RTSP and RTMP decoding on the same emulator. Keep cold renderer and engine switching in the release regression checks.

The signed candidate uses the existing release certificate. The ARM64 APK is about 39 MiB, ARMv7 about 35 MiB, and the universal ARM APK about 58 MiB. An in-place upgrade from code 34 on the TV emulator and from code 39 on the phone emulator kept the original install timestamp. Both opened Home and rendered changing video frames from the HLS fixture after the upgrade. This candidate remains local.

Additional Android 16 phone samples rendered changing frames in MOV, AVI, FLV, HEVC in Matroska, and AV1 in WebM. These samples cover the tested encodes and the emulator's decoder path. The device matrix still needs older Android and ARMv7 execution tests.

Final Play and sideload verification passed 138 unit tests per flavor. Both debug Lint reports and the sideload release Lint check completed without errors.
