# MoPlayer Classic 3.0 — development plan and handoff

Owner app: `apps/moplayer-android` (slug `moplayer`, package `com.mo.moplayer`).
MoPlayer Pro (`apps/moplayer-pro-android`, slug `moplayer2`) is a separate product and is
out of scope here. Read `apps/moplayer-android/AGENTS.md` before editing; it holds the
binding engineering rules. This file is the product plan: where 3.0 stands, what is next,
and how to verify it.

Last updated: 2026-12-18. **Classic 3.3.1 / code 58 is the published sideload release**.
The [GitHub release](https://github.com/moalfarras-sys/Mohammad-alfarras/releases/tag/moplayer-android-3.3.1)
hosts the signed universal, arm64-v8a and armeabi-v7a APKs. Migration
`supabase/migrations/20261218160757_moplayer_classic_331_release.sql` records the release
and its three assets. The previous 3.3.0 / code 57 release remains available for recovery.

## Classic 3.3.1 discovery and detail pass

When recent searches exist they take priority. With no query or search
history the active local library supplies at most 12 candidates per type.
Order within a type follows the existing provider date or import order.
Round-robin selection keeps smaller series catalogs visible. Clearing
history restores discovery. Typing cancels any in-flight discovery work.
Discovery hides flagged adult items and categories. Explicit content
blocks also apply to typed search. Unlabelled titles from a provider
cannot be classified reliably. These controls are local to the device.

Series group episodes once in display order. Both layouts use one
season card, with the current season marked independently of remote
focus. Check OK versus focus, the progress bar on handhelds and season
navigation after returning from playback. Keep a single count by the
episode header. Verify Arabic dual and plural forms and the four source
totals on short screens. See [Android plural resources](https://developer.android.com/guide/topics/resources/string-resource)
and [TV typography](https://developer.android.com/design/ui/tv/guides/styles/typography).

### Next product milestones and acceptance criteria

1. **Remote and playback reliability.** Keep first press, rapid reversal,
   page boundary and resume tests in every release. Measure the 95th
   percentile on the same TCL, with warm and cold poster caches. Profile
   expensive series frames before enabling new motion. Record playback
   startup and stalls in 30-minute legal test streams, including loss of
   network and recovery. No provider URLs in traces.
2. **Discovery and accessibility.** Preserve the compact Home layout
   and dedicated favorites screen. Add optional local suggestions from
   unfinished episodes, pinned channels and current guide slots. Show
   the reason, allow dismissal, respect parental rules, and fall back to
   the current library. Review every theme in Arabic and English with
   long text, larger fonts, reduced motion and screen-reader labels.
3. **Household profiles.** Design local isolation for history, searches,
   recommendations, favorites and parental rules before enabling a
   switcher. Upgrade an existing library into a default profile. Verify
   PIN checks and isolation through deep links, recent searches and
   Android TV recommendations. Provide a reversible migration.
4. **Screen migration.** Move a screen to Compose only when focus,
   startup and frame timing match the current view on older hardware.
   Keep the working player surface and navigation contract. Validate
   upgrades from both of the previous signed builds.

## Classic 3.3.0 guide, search and controls

The native live surface docks in the browser without opening a second
preview. The caption identifies the audible channel while guide information
follows the cursor. OK on the same station restores full screen. Media3
and external playback still use the separate player and return to the guide.
Test the identity of the VLC instance with the local TS fixture, then check
the actual video on hardware. Check both RTL and LTR with a remote.

Player settings now start with the profile, live previews and picture in
picture. Advanced controls expand on demand. On handhelds, the action
beside the keyboard moves between editors or uses the original submit
handler. Large playlist imports show the parser count. Search tries up
to 240 local prefix matches after a miss. Correction is optional for
repository callers. Resume within a season follows recent watch history.
An explicit VOD pause shows remaining time and any available synopsis.

Poster cards in movies, series, favorites and search share a two-tone
selection plate. Readability depends on title contrast as well as the
poster outline. Check both kinds of cards on Home, all seven themes,
and low-memory TVs with focus scaling disabled.

The TCL measured an intermediate 5000 px wide grid between layouts at
998 px. That changed six columns to ten and selected the previous row.
All four grids use fixed parent constraints. Keep child measurement out
of speculative layout passes. ClassicLibraryLayoutTest now exercises the
observed AT_MOST pass, direction reversals, caption contrast and a burst
across a 50-item paging boundary. Keep an outstanding row only while the
adapter can append data and clear it on navigation away.
See [RecyclerView measurement](https://developer.android.com/reference/androidx/recyclerview/widget/RecyclerView.LayoutManager#isAutoMeasureEnabled())
and [Paging load states](https://developer.android.com/topic/libraries/architecture/paging/load-state).

A narrow strip of the following row can already be attached at the
viewport edge. Scroll that row into view on the next animation frame.
Do not resolve a pending movement to the closest old poster. Test one
Down at a time, then burst and reverse. Compare actual content IDs, even
when the cursor appears in the same part of the screen. Verify focus
before and after resizing, leaving the activity and resuming it.

Burst navigation accumulates both directions until the next grid layout.
The first row still hands Up to the header. Check a reversal mid-burst and
return from a detached card on Android 10. For Media3, a confirmed HTTP 407
or Android's wrapped HTTP_PROXY_AUTH protocol exception stops automatic
retries and decoder fallback. Retry remains under viewer control. Keep
timeouts and format recovery separate. A 407 alone cannot establish
subscription expiry. See [Media3 playback errors](https://developer.android.com/media/media3/exoplayer/listening-to-player-events)
and [HTTP 407](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.8).

Run ClassicSettingsNavigationTest, ClassicLiveNavigationTest,
ClassicFormatsAndSearchTest, ClassicPlayerVisualTest and the visual suites.
Check the phone IME manually because test keyboards differ. See
[TV navigation](https://developer.android.com/training/tv/get-started/navigation)
and [keyboard insets](https://developer.android.com/develop/ui/views/layout/sw-keyboard).

## Classic 3.2.4 library window size

The Android 10 stop and resume test exposed a four-to-three column change
when the system bars returned. Position 7 was no longer attached in a grid
with six visible cards. Use a stable immersive area on both library screens.
If the title still matches but is outside the viewport, reposition the remote
cursor once and request focus after layout. A tap or key cancels the request.

Run ClassicLibraryLayoutTest on the API 29 Pixel 2 with standard interface
size and the API 36 TV. Keep the rapid Down and last-row checks in Arabic
and English. Force the last poster off screen before requesting its return
so the regression check is independent of system bar timing. See
[WindowCompat](https://developer.android.com/reference/androidx/core/view/WindowCompat)
and [LinearLayoutManager](https://developer.android.com/reference/androidx/recyclerview/widget/LinearLayoutManager#scrollToPositionWithOffset(int,int)).

## Classic 3.2.3 sign-in and remote return

The entry screen uses persistent field labels, scalable controls and a separate
password reveal button. A user-initiated paste previews the account, server
or playlist locally before connecting. Never read the clipboard on resume.
Keep the URL left to right, the password hidden by default and the cursor
where the viewer is editing. Back restores the method the viewer selected.

Run ClassicLoginVisualTest in Arabic and English with large type on the
phone and TV. Check the landscape keyboard, the reveal button, the error
message and a long signed playlist URL. Use only synthetic links for captures.
Repeat ClassicLibraryLayoutTest after window reattachment on API 29. The
short pre-draw restoration is cancelled by new input or a different title.

## Classic 3.2.2 library focus on older Android devices

On Android 10 the window can return with the category rail focused after a
stop and restart. Remember the poster key and position while the activity is
paused. Consume the return once the window has focus and skip it after new
input or a change of title. Reproduce with ClassicLibraryLayoutTest using
the API 29 Pixel 2 and API 36 TV configurations in both reading directions.

## Classic 3.2.1 focus on return and playback recovery

A poster ID is shared by many RecyclerView rows. Reusing the first match after
playback could move the cursor from film 78 to 71. Keep the existing focused
view on resume and ignore old preferences for repeated controls. Settings owns
its category and panel focus independently. On a TV remote, select a poster
away from the first column, open playback or series details, then press Back.
Check the title as well as the column. Repeat with the interface in Arabic and
English. See [Android view lookup](https://developer.android.com/reference/android/view/View#findViewById(int))
and [RecyclerView focus](https://developer.android.com/reference/androidx/recyclerview/widget/RecyclerView#setPreserveFocusAfterLayout(boolean)).

If the legacy VLC path times out opening an HTTP movie or episode on Android
8 or later, try Media3 once with the same resume point. Preserve the engine
preference. A failure during recovery must end that attempt. Keep the existing
Live retry policy separate. Check [Media3 playback errors](https://developer.android.com/media/media3/exoplayer/listening-to-player-events)
and [supported formats](https://developer.android.com/media/media3/exoplayer/supported-formats).

## Classic 3.2.0 remote and library update

The blue Classic app keeps the existing Home shelves, separate Favorites page and all
six settings sections. For the Live and library work, see the [Live TV roadmap](MOPLAYER_CLASSIC_LIVE_ROADMAP.md).

- **Settings**. The bright outline follows Up and Down. The short accent bar stays with
  the open section. OK, a tap or an arrow toward the content opens the highlighted
  section. Back returns to that section in the rail, and another Back leaves Settings.
  The last control in each panel is remembered while the screen stays open. PIN entry
  takes priority. Test both Arabic and English with a pause on each section and bursts
  of repeated keys. Waiting alone must never open another panel.
- **Movies and Series**. Four composite indexes in Room 10 support server and category
  order. Look ahead by one record instead of counting and sorting the full catalogue.
  An observer per collected pager detaches on cancellation. In the preview, the text
  scrolls independently of Play and Favorite. Bring the destination row into view
  before requesting focus and bound any recovery after layout. Test repeated Down past
  row 13, then leave the remote untouched and verify that poster binding stops.
- **Live**. Recognize provider section labels during initial selection and zapping.
  A moving clock that stalls or sustained buffering can trigger recovery after 18 s.
  Missing timestamps alone do not trigger recovery. Discard callbacks from previous
  tunes, leave the guide accessible with Back and retain all manual engine choices.
- **Controls and themes**. Home filters, the dock, forecast and player shortcuts share
  a high-contrast cursor with dark text and icons. Selection has its own accent rim.
  Check all seven appearances, both reading directions and a landscape phone. Weather
  blends behind the header. Each cloud texture is baked once for the current renderer.
- **Forecast**. Opening weather shows current conditions plus up to five forecast days.
  Select a day by touch or the remote to see the date, condition and temperature range.
  Keep current conditions separate from the forecast. Reuse tiles on refresh and preserve
  the chosen date. Back closes the overlay and cancels outstanding requests for details.
  Verify that a delayed response cannot open a closed overlay.

The product references are [TiviMate](https://play.google.com/store/apps/details?id=ar.tvplayer.tv)
for TV-first browsing and [Plex](https://support.plex.tv/articles/225877387-program-guide/)
for guide navigation. These are design references. Performance numbers below come from
Classic. Follow [Android TV focus](https://developer.android.com/design/ui/tv/guides/styles/focus-system),
[Room invalidation](https://developer.android.com/reference/kotlin/androidx/room/InvalidationTracker)
and [SQLite query planning](https://www.sqlite.org/queryplanner.html) when extending this work.

### Historical measurements

On the Android 11 ARMv7 TCL, the in-place 3.1.2 update kept the existing library.
The saved source produced advancing Live TV frames. A read-only sample during
the owner's use of build 42 reported 40 ms median and 93 ms p90 for Home, and
31 ms median and 69 ms p90 for Movies. Use an identical remote sequence for
the next physical comparison. [Android rendering diagnostics](https://developer.android.com/tools/dumpsys)

The physical TCL reproduced focus leaving Movies for categories by Down press
8 in build 42 and by press 12 in builds 43 and 44. Small-catalogue emulator
tests passed while the TCL still reproduced the escape near the first 50-item
paging boundary. Build 45 kept focus out of categories, but the physical test
observed focus move to the header's Back button by press 16. Build 46 observes
focus changes during Down navigation and returns any off-grid focus to the
last poster, including after layout. Another key or a touch restores normal
access to the category rail. The regression covers 97 titles per library in
both layout directions and explicitly checks recovery from a header focus change.

On low-tier devices, focus indicators update immediately, the library skips the
extra full-window backdrop, and the Live browser opens and closes without large
panel animations. Library previews wait briefly for focus to settle during
rapid movement. Full-screen Live loads at most 41 neighboring channel rows
per tune and cancels older channel and guide lookups during rapid zapping.
SQLite returned 41 rows around a late channel in a 13,500-channel catalogue on
the development host.

Build 43 rendered advancing video on the TCL for all 15 local fixtures, including
HLS with TS and fMP4, raw MPEG-TS, DASH, RTSP, RTMP, AVC in MP4 and MKV, VP9 and AV1
in WebM, MOV, AVI, FLV, HEVC with AC-3, and a 3840 × 2160 HEVC Main 10 file.

The signed build 46 upgraded the TCL in place. All 24 Down presses in the physical
Movies grid stayed on posters. The physical Series follow-up lost its UIAutomator
trace before completion. A film and a series episode from the saved source
rendered advancing video. Live switched channels and Back restored the guide
row; the sustained run lost its advancing surface after six samples. The seven
transport and 4K samples on build 46 rendered advancing video. These results
qualify the Movies focus fix and individual playback paths. Repeat the longer
Live soak and Series navigation before treating the whole candidate as stable.

Classic 3.1.2 puts transport controls at the center of the video, keeps audio and captions
one press away, and moves picture sizing, speed and the external player under playback
settings. Live playback also exposes the channel drawer. The selected engine and the
running video dimensions are visible while playing. Media3 exposes Automatic and
resolution caps when the source provides supported adaptive variants. Apply a cap
within that source and clear it when switching to a different stream. A quality change
reopens playback at the current VOD position or the default live offset. Reset the
decoder before reopening to clear buffered frames and the previous output size.

The Android TV playback guidance informs D-pad navigation, [Channels](https://getchannels.com/docs/apps/remote-control/general/)
informs the live channel shortcut, and [VLC](https://docs.videolan.me/vlc-user/android/3.X/en/video/video_player.html)
informs the separation between picture size and tracks. The quality control is bounded
by the variants the source supplies. [Android TV playback](https://developer.android.com/training/tv/playback/controls),
[Media3 track selection](https://developer.android.com/media/media3/exoplayer/track-selection),
[Plex playback quality](https://support.plex.tv/articles/settings-android-tv/)

The visual regression used an HLS playlist with 480 × 270 and 1280 × 720 renditions
on the Android 16 TV and phone emulators. It observed 720p, applied the 270p cap,
then restored 720p with Automatic. It checked the VOD position after the change,
verified that focus returned through both settings levels, and captured the player
in Arabic on TV and in English on the phone. The Arabic quality check also passed
with a 1280 × 720 landscape phone viewport.

Both Android 16 emulators installed the signed ARM64 upgrade in place and rendered
advancing HLS video. The signed TV player switched a moving HLS window from 720p
to 270p and back to 720p using the remote. The signed phone opened the settings
sheet by touch. The debug login tests imported 13,500 channels, 70,000 films and
42,000 series per emulator, then opened a channel and returned to the tuned row.
The transport and search suite passed on both emulators. Play and sideload passed
138 unit tests per flavor and both debug Lint checks.

Classic 3.1.0 introduced the following Live performance and appearance work.

- Live crash: upstream LibVLC 3.6+ is built with assertions, and
  `demux/adaptive/playlist/SegmentList.cpp` `assert(duration)` aborts the whole app when a
  refreshed live HLS playlist skips media-sequence numbers (a late refresh on a slow TV).
  `ui/player/engine/LiveStreamRouting.kt` sends Xtream live `.m3u8` to LibVLC as `.ts`
  when the provider allows TS, and HLS-only providers to Media3. Reproduce with
  `scripts/qa/mock_xtream_server.py --hls-jump-every 3`.
- Xtream short EPG titles and descriptions arrive base64-encoded; `XtreamEpgText` decodes
  them only when most of a response decodes to readable UTF-8.
- Live TV opens with focus on the playing channel; movie details no longer wait behind a
  spinner for the provider; LOW-tier TVs get a still sky under "Auto" effects
  (`SkyQualityPolicy`), no endless spotlight drift and a background LibVLC preload.
- Movies and Series browser: hero preview (backdrop, overlapping poster, rating, year and
  runtime chips, plot, credits), ambient backdrop, real per-category counts.
- Seven looks (Cinema, Living, Glass, Pure, Noir, Sunset, Neon). Each look defines palette,
  corner radius, edge strength, sky behaviour and a sky grade (`ClassicAppearance`); Home
  cards, spotlight, dock, panels and the weather sky read these properties, so a new look
  needs no special cases. Room is at version 9 (migrations 7→8→9 adopted from the agent WIP).
- Living screensaver (`ui/living/screensaver`): after `TvUiPreferences.screensaverMinutes` idle
  on Home (default 5, Settings > Interface) the scene shows Home's sky and weather, a large
  clock and new titles (backdrop fade or floating poster). OK opens details; other keys return
  with focus kept (Home is set to alpha 0, never INVISIBLE, so focus survives). Text drifts
  every minute for OLED. `LivingDreamService` offers the same scene as the system screensaver;
  start it on the TV emulator with `adb shell settings put secure screensaver_components
  com.mo.moplayer.debug/com.mo.moplayer.ui.living.screensaver.LivingDreamService` and
  `adb shell am start -a com.google.android.pano.action.SLEEP`, then delete the setting again.

## 1. Product direction

MoPlayer Classic 3.0 "Living Experience" is a TV-first IPTV/OTT player that should feel
like a complete entertainment system, not a list of settings:

- One living environment: Home, Login and setup share a real-weather sky (sun, moon by
  real phase, clouds, rain, snow, fog, lightning, glass drops, wiper).
- One design system: every surface follows the saved accent and appearance mode
  (Cinema, Living, Glass, Pure). No hard-coded colors in new work.
- Remote first: every action reachable with the D-pad, clear focus states, Back always
  closes the top-most layer first.
- Arabic and English as equals: RTL layout, `textAlignment="viewStart"` for provider
  titles, clock digits LTR.
- Real features only: no fake data, no buttons without behavior.
- Runs on 2 GB ARMv7 TVs (API 24+): low tiers get calm, cached visuals automatically.

### Design continuation, December 7, 2026

The local 3.1.0 worktree extends the seven appearances across Home, the libraries,
Live TV, the guide, Archive, Search, Favorites, Settings, Login and QR activation.
The existing surface helpers carry a shared palette, edge treatment and remote
focus states through those screens. Cinema and Noir also use featured artwork
behind Home. A fitted shelf shows the resume row above the navigation dock, and
the billboard follows the same selection as the spotlight. The movie detail
screen keeps playback actions close to short descriptions and bounds the
scrolling description on smaller screens. The full-screen live player shows
the program in progress, its elapsed time and the next title when guide data
is present.

The Views layouts use the measured viewport and keep the TV focus outline
visible while the viewer browses. These changes use the existing Android SDK
and focus system. [Android TV focus](https://developer.android.com/design/ui/tv/guides/styles/focus-system)
[Immersive lists](https://developer.android.com/design/ui/tv/guides/components/immersive-list)
[Responsive Android Views](https://developer.android.com/develop/ui/views/layout/responsive-adaptive-design-with-views)

The final local debug APK passed on Android 36 emulators for 1080p TV and a
landscape phone. Each emulator passed the Home, screen layout, media fixture
and screenshot suites, plus 20 regression tests. The phone touch pass opened
the M3U setup form and selected the Movies search filter. Both distribution
flavors passed 134 unit tests and Lint with zero errors.

The signed ARMv7 build 37 updated build 36 in place on the TCL Smart TV Pro
with Android 11. The APK digest matched the installed package and the
existing Home library showed all three shelves. D-pad navigation reached
Movies, Series, Favorites, Search, Settings and Live TV. The tour opened
movie and series details and the program guide. A local MP4 played, paused
and resumed with decoded frames visible. In the repeated dock sweep, the
median frame time was 17 ms compared with 19 ms on build 36. The 90th
percentile was 31 ms in both runs.

Build 38 incorporates one more detail-screen fix from the physical tour.
When the provider supplies a title and poster alone, the screen keeps Play
and Favorite visible and hides the empty synopsis and metadata separators.
The signed in-place update passed that check on the TCL. MPEG-TS and HLS
test patterns moved on the physical display. HLS frames also advanced in
SurfaceFlinger while the ADB capture showed a black video surface.

#### Design stages

1. Qualify the current screens on the TV and phone emulators in Arabic and English.
   Walk the three Home lenses, browse and search, open details, start playback
   and use Back to return to the same selection. Exercise the shorter landscape
   phone viewport and each TV interface size.
2. Refine the library and discovery flows with real catalog relationships.
   Use the existing saved progress, favorites, season/episode and EPG data as
   the basis for recommendations and useful empty states.
3. Polish the active-source, playback and accessibility sections of Settings.
   Keep existing stored choices, and make the common actions reachable directly
   by touch and remote. Keep advanced controls reachable in their own section.
4. Repeat the signed upgrade, remote tour and playback checks on the TCL after
   later changes. Include sustained viewing, channel switching and background
   transitions before public distribution.

## 2. Architecture map (where things live)

| Area                    | Code                                                          | Notes                                                                                                              |
| ----------------------- | ------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------ |
| Living Sky              | `ui/living/sky/*`                                             | Pure model (`SkyModel.kt`, unit tested), cached static layer + dynamic particles. `LivingSkyView` hosts it in XML. |
| Compose design system   | `ui/living/LivingDesign.kt`                                   | `LivingTheme`, `LivingPanel`, `LivingOption`, `LivingButton`, `LivingSwitch`.                                      |
| View design system      | `util/FocusStyleHelper.kt`, `ui/common/BaseThemedActivity.kt` | Tags `living_control`, `accent_button`, `appearance_panel`, `appearance_card` are repainted from the accent.       |
| First-run setup         | `ui/setup/*`                                                  | Nine-step Compose for TV wizard with theme packs; writes the same stores as Settings.                              |
| Appearance quick editor | `ui/appearance/*`                                             | Compose screen reachable from Settings > Interface.                                                                |
| Home                    | `ui/home/*`, `activity_home.xml`                              | Controllers own chrome, focus, spotlight, ambience. Sky decision in `HomeChromeController.applyLivingSky`.         |
| Login / activation      | `ui/login/*`, `ui/activation/*`                               | Living Sky backdrop, brand lockup (`drawable-nodpi/moplayer_brand_mark.webp` + white wordmark).                    |
| Player                  | `ui/player/*`, `ui/player/engine/*`                           | Media3 and LibVLC behind `PlayerEngine`; dock floats on a cinema fade; error card owns the screen.                 |
| Settings                | `ui/settings/*`, `activity_settings.xml`                      | Up and Down move the cursor. OK or the inward arrow enters the highlighted section.                                                    |
| Weather icons           | `scripts/design/classic_weather_icons.py`                     | Generates the eight gradient vector icons.                                                                         |

## 3. Screen status (TV audit on TCL Android 11 + Android TV emulator)

Legend: Done = redesigned and verified; Polish = works, visual/UX debt listed; Next = planned.

| Screen                   | Status | Remaining work                                                                                                                                                                                                                                                                                            |
| ------------------------ | ------ | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Home                     | Done   | Consider a gentle animated sky on LOW tier when the user enables motion. The football widget now loads on a cold start (it stayed on "Loading" until Home was resumed).                                                                                                                                   |
| Login                    | Done   | Large brand mark and wordmark, Living Sky. Optional: poster wall or city photo behind the sky when the provider is known.                                                                                                                                                                                 |
| Activation (QR)          | Done   | —                                                                                                                                                                                                                                                                                                         |
| Living setup             | Done   | Add "Profiles" when multi-profile lands.                                                                                                                                                                                                                                                                  |
| Player                   | Done   | Pause shows remaining time and the available synopsis. Keep live guide data separate from VOD controls. |
| Live TV                  | Done   | Shares the library backdrop; the Arabic UI uses Latin digits everywhere (`DisplayScale.appLocale`, `ar-u-nu-latn`).                                                                                                                                                                                       |
| EPG / Archive            | Done   | Guide shares the library backdrop; Archive grammar fixed.                                                                                                                                                                                                                                                 |
| Movies / Series grids    | Done   | Titles without artwork get a branded gradient poster (`PosterPlaceholderDrawable`), not a clapperboard icon.                                                                                                                                                                                              |
| Movie / Series details   | Done   | Movie actions stay available while long plots scroll. The season rail shares remote and touch styles. Count episodes once in the header and show the suggested episode in the selected season. |
| Search                   | Done   | Recent searches are first. A screen with no history offers up to 12 items from this source, filtered by content type. |
| Favorites                | Done   | Crash on open fixed; accent chips.                                                                                                                                                                                                                                                                        |
| Settings                 | Done   | Open sections explicitly. Keep the active server separate from other saved servers. Four totals replace the clipped count line. Advanced playback options expand independently. |
| Weather / match overlays | Done   | Weather details require selection. Show a short OK hint on focus with data available. Ignore stale matches. |

## 4. Backlog by priority

P0 — correctness on real devices

1. Run the full TV instrumentation suite after changes, including the opt-in provider fixtures.
2. Re-measure Home navigation frames on the TCL TV after each visual change
   (`adb shell dumpsys gfxinfo com.mo.moplayer` around a D-pad sweep). Last: median 22 ms,
   p90 44 ms.
3. Keep both Classic API 36 TV jobs on the tested Lavapipe mode. The SwiftShader
   emulator process ended with a segmentation fault after two tests in both
   Classic TV jobs on [December 8](https://github.com/moalfarras-sys/Mohammad-alfarras/actions/runs/48000739661).
   A headless 1080p API 36 TV emulator completed all 56 sideload tests locally
   with `-gpu lavapipe`, including the Home and Login visual tests.
   [Android Emulator graphics modes](https://developer.android.com/studio/run/emulator-acceleration)

P1 — the next user-visible improvements

1. Profile the remaining slow series frames on the TCL during repeated presses.
2. Keep delivery of guide entries independent of station changes and qualify extended playback.
3. Validate larger text with every appearance and integrate optional discovery explanations.

P2 — platform

1. Continue the Compose for TV migration screen by screen (Settings and Search are the
   best next candidates). Keep XML playback and navigation until each replacement passes
   the D-pad tests in Arabic and English.
2. Extend Arabic plural forms beyond library, guide, favorites, episode and search counts.
3. Profiles and per-profile parental rules.

## 5. How to verify

Run from the repository root. The repository path contains Arabic characters, so always
compile Kotlin in-process:

```bash
node scripts/run-gradle.mjs classic testSideloadDebugUnitTest testPlayDebugUnitTest lintSideloadDebug lintPlayDebug -Pkotlin.compiler.execution.strategy=in-process
node scripts/run-gradle.mjs classic assembleSideloadDebug assembleSideloadDebugAndroidTest -Pkotlin.compiler.execution.strategy=in-process
```

Build release APKs in a separate Gradle invocation from debug tasks. The Gradle JVM is
pinned to `-Duser.language=en -Duser.country=US` in `apps/moplayer-android/gradle.properties`:
with the Arabic system locale Room generated `RoomOpenDelegate(٧, ...)` and release builds
failed. If a resource merge reports "no data file for changedFile", rerun only the failing
task with `--rerun` (for example `:app:mergePlayDebugResources --rerun`). Install with
`adb install -r` from `apps/moplayer-android/build-output/app/outputs/apk/...`
(`connectedAndroidTest` uninstalls the app and deletes screenshots). Debug package is
`com.mo.moplayer.debug`; its runner is
`com.mo.moplayer.debug.test/androidx.test.runner.AndroidJUnitRunner`.

Visual suites (pass `-e screenshots true`, pull `/sdcard/Android/data/com.mo.moplayer.debug/files/`):
`ClassicHomeVisualTest` (`-e weatherGallery true`), `ClassicLoginVisualTest`,
`ClassicLivingSetupTest` (`-e language en|ar`), `ClassicPlayerVisualTest` (push a
credential-free H.264 clip to `/data/local/tmp/classic-player-fixture.mp4`),
`ClassicSurfaceVisualTest` (every library and settings screen; `-e appearance NEON` captures
one look, `-e screens movies,live` limits the screens), `ClassicComposeAppearanceTest`
(Appearance preview of every look) and `ClassicHomeVisualTest -e themeGallery true` (Home
in every look).

Large-provider QA: `python3 scripts/qa/mock_xtream_server.py --port 18900` serves a
deterministic Xtream catalog (13,500 channels, 21,000 movies, 11,000 series, XMLTV, real
HLS/TS/MP4 media). `adb reverse tcp:18900 tcp:18900`, then sign in at
`http://127.0.0.1:18900` with `qa` / `qa`. Options: `--latency-ms`, `--bandwidth-kbps`,
`--formats m3u8` (HLS-only provider), `--hls-jump-every N` (late playlist refreshes).

Real TV: the TCL test set is reachable with `adb connect 192.168.3.80:5555`
(armeabi-v7a, 2 GB, Android 11). Before installing a release APK, compare
`apksigner verify --print-certs` of the installed and new APK; install only with
`adb install -r` so the user's sources and history survive. Never uninstall.
`ANDROID_SERIAL=192.168.3.80:5555 python3 scripts/qa/classic_tv_tour.py <out>` captures
every main screen with real data.

## 6. Working with several agents

Claude and Codex have both worked on this branch in the same checkout.

- One agent per area at a time. Before editing, run `git status` and read uncommitted
  diffs; never overwrite another agent's unsaved work. Save a backup ref first:
  `git update-ref refs/backup/<name> $(git stash create)`.
- Commit small, coherent steps with a message that explains why.
- Never run two Gradle builds against this checkout at once; concurrent builds corrupt
  packaging and KSP outputs.
- Do not publish (website release rows, Play Console, GitHub releases) without explicit
  approval. Bump `versionCode` for every build installed on a real TV.

## 7. Release runbook (used for 3.0.0)

Publish only when the owner asks. Each step is checked before the next one starts.

1. Branch `release/moplayer-classic-<version>` from `main`; bump `versionCode` and
   `versionName` in `apps/moplayer-android/app/build.gradle.kts`.
2. Build `assembleSideloadRelease -PincludeX86Abis=false` on its own. Check every APK with
   `aapt2 dump badging` (version, `minSdkVersion:'24'`, ARM ABIs only) and
   `apksigner verify --print-certs`: the certificate SHA-256 must be
   `97dad77680a62c4ead62634f59b4d4a44315dba6687bde9cb4576a6a527a593d`, the key of every
   public Classic release, or existing installs cannot update.
3. Upgrade test: on an emulator (both have arm64 translation), install the previous public
   APK from its GitHub release, import a playlist with live, `/movie/` and `/series/` entries
   (serve it with `python3 -m http.server` and `adb reverse`), then `adb install -r` the new
   universal APK. The app must open without a Room migration error and keep the library.
   Room is at version 10; add a `Migration` for every schema change.
4. Section 5 verification, the full instrumentation suite and the release tour on the TV
   emulator (`classic_tv_tour.py`), then `adb install -r` on the TCL TV and its tour.
5. `gh release create moplayer-android-<version>` with the three sideload APKs, the notes and
   a SHA256 block, `--latest=false` (the repository also hosts Pro releases). Download each
   asset again and compare SHA-256.
6. Add a migration like `20261206120000_moplayer_classic_300_release.sql` (release row,
   three asset rows, unpublish older Classic rows, `moplayer_public_config` in
   `app_settings` and `site_settings`, `app_products` SDK levels) and apply it to the hosted
   database. Update `currentAppReleases.moplayer` in `packages/shared/src/app-releases.ts`.
7. PR, full CI, squash merge. Then check production on `https://moalfarras.de` (the domain
   the app calls first; `moalfarras.space` is not this site):
   `/api/app/releases/latest?product=moplayer`, `/api/app/config?product=moplayer`,
   `/api/app/download/latest?product=moplayer` (redirects to the GitHub APK) and `/mp`.
8. Play: build `bundlePlayRelease` separately and follow `docs/google-play-readiness.md`; a
   local AAB is not a Play release.
