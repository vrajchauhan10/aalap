# Technical changelog

Significant technical changes only (user-facing notes stay in `/CHANGELOG.md`). Newest first.
Template: date · change · files/modules · decisions · tests run (actual result) ·
performance implications · known limitations.

- 2027-01-01 · Liquid Glass on Android without the backdrop library (it needs Kotlin 2.3.21 +
  Compose 1.11; the app is on 2.2.0 / 1.6.8, so the user chose our own). `ui/theme/LiquidGlass.kt`:
  `liquidSource` records the pages into a `RenderNode` (redirecting `drawContext.canvas`, as Haze
  0.7 did) and draws, per pane, a node that re-draws the piece under it with
  `RenderEffect.createChainEffect(runtimeShader LENS, blur)`: SDF of the rounded rect, rim samples
  outward along the normal with a circular profile (refraction), chromatic split at the rim,
  vibrancy, tint, top-left/bottom-right specular, AA edge. API 33+ full; 31–32 blur + outline clip
  + Compose rim; <31 the fill glass. Bars: tint ~55% near-black (`barTint`, readability over
  covers, asked for by the user after 16% was unreadable), blur 8 dp. `Modifier.glass` (78 uses)
  → `ClearGlassNode`: in place, clear body + `RIM` shader brush (same rim maths), no sampling — a
  deferred "draw contents after the page" design was written and dropped: it drew over sticky
  headers (z-order) and ignored page-transition alpha. Tab bar: `ui/navigation/LiquidTabBar.kt`
  (labels, drag drop = a pane over the tab row's own layer with magnify 1.16 and `cutOut`, CLOCK_TICK
  haptic per tab, spring snap, cancel on system cancel or release >64 dp off the bar). Haze removed.
  Measured on the vivo (release, same Liked Songs scroll, 4 up + 4 down flings): 9.14.0 Haze 628
  frames, 3.34% janky, p50 15 ms, p90 19, p99 31; Liquid Glass 605 frames, 2.31%, p50 11, p90 16,
  p99 25. Checked on the vivo: tap, slow drag, fast swipe, cancelled drag (released far above),
  Back, scrolling behind the bars. Not checked: Android 12 and older paths (no device), the haptic
  (can't be felt over adb). iOS: `.tint(Theme.tabOrange)` on the system TabView (iOS 26 = Liquid
  Glass tab bar with drag), pages keep `Theme.accent`; builds, iPhone not connected.
- 2027-01-01 · ✕ on Search's Recently played rows. Android: `HomeMixes.hideFromRecentlyPlayed`
  stores song key → time in prefs `aalap_recent_hidden` (max 200); `recentlyPlayed()` skips a song
  unless it was played after that time (YouTube history has no times: stays hidden). The listening
  history itself is untouched (stats, recommendations). `SearchSongRow(onRemove, modifier)`.
  iOS: `History.remove` (that list only backs Recently played and mix seeds; a new play re-adds it).
  Tested: vivo release build, ✕ removed the row, still gone after leaving and reopening Search;
  app unit tests pass; iOS Release build compiles (iPhone not connected, not tried on it).

## 2026-12-23 — Motion and minimal fronts (9.11.0)
- Player grows out of the mini player: the mini player stores its on-screen box in
  `SheetCover.miniOnScreen` (on layout only); `SheetLayer(growFromMini = true)` for `Routes.Player` animates
  one `graphicsLayer` (uniform scale, translation, rounded clip) from that box to full screen, 420 ms open /
  360 ms close, cover-coloured fill first, player fading in from d 0.85. No box known → old slide.
- `BackdropTint` (Glass.kt): an `Animatable<Color>` set by the mini player once per song (1.2 s tween),
  read inside `aalapBackdrop`'s draw lambda, so the drift repaints only the backdrop.
- Tabs: `tabEnter/tabExit` slide ±1/8 width by tab order, plus the old fades.
- Home: `HomeSections.minimal` (prefs `home_sections/minimal`, default true), first 3 shown sections, then
  a glass "More for you" button (`rememberSaveable`). Switch at the top of the Edit Home list.
- Player: 64 px cover copy, `Modifier.blur(56.dp)` on API 31+, colour wash on top; SteerRow, quick actions
  and the signature moved into a second LazyColumn item (below the first screen).
- Profile/Settings: transparent Scaffold over `aalapBackdrop`.
- vivo V2648: the player's dialog window ends at 2542 of 2750 px (Compose sizes it without the gesture bar);
  the wash now ends in solid `ImmersiveBackground`, the colour MainActivity paints under an open sheet, so
  there is no edge. Verified on the device.
- iPhone: `CoverTint` (CIAreaAverage, once per song) feeds `Backdrop`; zoom transition from the mini player
  (`matchedTransitionSource` / `.navigationTransition(.zoom)`, iOS 18+, one id per tab); `Settings.minimalHome`
  + "More for you"; player wash and "More controls" for steer/action rows.
- Performance: no new per-frame or background work; the tint animates once per song while the UI shows.
- iPhone Aaj ka Aalap: `iosApp/core/AalapToday.kt` ports `HomeMixes.todayPlaylist` on the shared engine
  (`QueueEngine.freshPicks/rerank`, `LanguageFilter/Feedback.keepBy`, `Diversifier.spreadArtists`,
  `MixClean`), charts via `AalapCore.open` (cached per day), list kept per day in Kv `aalap_today`.
  Swift `TodayView.swift`: `TodayStore`, `TodayCard` (Home, pinned, not counted in Minimal Home),
  `TodayView`. Simulator: 30 songs built (8 trending, 6 top hit, 15 taste, 1 liked: one like on it).
- Posters on iPhone: `tools/poster-export` (Compose for desktop, Skia, reads `PosterDesign*.kt` +
  `CraftArt.kt` from `app/`) renders all 100 at 704×424 (352×212 pt @2x, JPEG 86, 3.6 MB) into
  `Assets.xcassets/PosterNNN` + `Posters.dataset`; run `scripts/export-posters.sh` after a poster changes.
  `PosterRotation` (Swift) = Android's: new design per open (≥5 min away), shuffle = next, no repeats per round.
- iPhone: `CraftArt.swift` (port of CraftArt.kt; moods + Explore tiles), `EditHomeView` (Settings
  `home.order`/`home.hidden`), `Signature` (fonts bundled via UIAppFonts), `LikeEffects.swift` (TimelineView
  only while an effect plays), player as `fullScreenCover`.
- iPhone playback: `Player.skip(by:)` + `SeekRipple` (thirds, as Android's `SEEK_STEP_MS`); `OutputLabel`
  (route name from `currentRoute`, refreshed on `routeChangeNotification`, invisible `AVRoutePickerView`
  over it); `oldDeviceUnavailable` → `pause()`; `mediaServicesWereReset` → session set up again; now-playing
  adds media type, default rate, queue index/count; next song's `AVURLAsset` opened ahead (one, dropped
  when used) for a near-gapless switch (not with Sound settings on, whose tap builds its own item).
  Search's pinned header uses `PinnedBackdrop` (the page glow lined up by global offset) instead of a
  second `Backdrop` that drew its own gradient as a band.
- iPhone launch: `UILaunchScreen` (LaunchBackground #120C22 + LaunchLogo, the mark keyed out of Logo.png
  so no square shows), generation off; `LaunchHandoff` overlay fades the same picture out after 0.45 s.
  iOS caches launch screens: a changed one may need the app reopened twice or the phone restarted.
- Player double tap moved from the cover image to the whole cover area (it was missing whenever a
  Canvas video replaced the cover); ripple clipped to the cover. Checked with an XCUITest on the
  simulator: 0:00 → 0:10 → 0:30 (taps add up) → 0:20, middle likes.
- `PlayerQueue.start` (shared, Android too): `startAt` is found again by id after `distinctBy`, so a list
  with a repeat above the tapped song no longer starts its neighbour (test `tappedSongPlaysEvenWhenTheListHasRepeats`).
- iPhone "nothing plays, wrong song": the phone had the old Offline-mode switch on, so every
  non-downloaded song was skipped (`link=none` → next) until five failures. Measured on the iPhone with
  the silent check (`devicectl … launch --console … -- -checkPlayback`, player muted, `.ambient` +
  mixWithOthers): JioSaavn found 0.4–1.7 s, ready ~1 s, sound ~1–2.5 s; YouTube ready 3–5 s. Offline is
  now `Connectivity` (NWPathMonitor, event-driven); the switch and its saved value are removed.
- iPhone player watches each item: `.failed` or no sound after 15 s → `streamAvoiding(track, source)`
  (new in `AalapCore`) once, then skip with a toast. `trace()` lines in Console (subsystem com.music.aalap.ios).
- iPhone song-change lag: `CoverCache` (NSCache, 150 items / 48 MB, sizes bucketed 64…1400 px, one
  download per address, decoded with `byPreparingThumbnail`) behind `Artwork`/`CoverImage` (keeps the old
  picture until the new is ready); the player backdrop is a pre-blurred 64 px copy (was a live
  `.blur(60)` over the full cover); `CoverTint` and the lock-screen art reuse the cache; `prefetchNext`
  warms the next song's covers. `AalapCore.streamAvoiding` and `smartNextEach` run on
  `Dispatchers.Default.limitedParallelism(1)` (everything in ios-core ran on the main thread). Measured on
  the iPhone 11 with the check's frame-gap probe: change 2–3 ms; worst frame gap 42–93 ms before moving
  the lookup off the main thread.
- iPhone mini player: horizontal `DragGesture` (72 pt; left = `next()`, right = new `previousSong()`
  without Back's restart; up = open), slide-out/slide-in as Android's `MiniPlayer`. Checked muted
  (`-muted` launch argument) on the simulator with XCUITest.
- Performance after idle days (9.14.0). Causes found by reading the code (not yet measured on a phone):
  (1) `AndroidSqlDb`/`AppleSqlDb` take one lock for every read and write; `putVecs` wrote the whole
  model in one transaction and the Trainer started 30 s after launch (iOS: on every `.active`), so
  Quick picks, recommendations and tags waited, and on Android the parked IO threads also delayed
  song lookups. Now: Android WAL + reads without the app lock; writes log (tag `AalapDb`, kept in
  release) when held/waited > 1 s; `putVecs` in 400-row transactions; Trainer/`TrainerRunner` start on
  leaving the app or 3 min after opening and pause during the first 3 min after reopening.
  (2) iOS `AalapCore.work` (limitedParallelism(1)) ran both `streamAvoiding` and `smartNextEach`
  (~4 s/song × 20): stream lookups now have their own lane (`streams`); the only shared state,
  `YouTubeStream.knownVideos`, is under an NSLock. Per-source caps (Saavn 9 s, YouTube 20 s, Gaana
  10 s) and HttpTimeout on the YouTube/Gaana clients (they had none: iOS's 60 s default).
  (3) Quick picks (Android) waited for YouTube suggestions + `freshPicks` + 2 chart reads with no
  limit and showed nothing meanwhile: last list shown at once (`quickPicksKept`), sources in a detached
  scope with one 12 s deadline; a list made without new songs isn't stored as today's. Aaj ka Aalap
  (both) and iOS Home rows / mixes show the kept copy at once.
  (4) Stream link caches had no age: Android `TimedLinks` / iOS `LinkCache`, 2 h.
  (5) iOS had no mid-song recovery: `AVPlayerItemPlaybackStalled` (8 s still silent) and
  `FailedToPlayToEndTime` get a fresh link resuming at the same second (3 tries, must progress 5 s);
  the start-up retry also resumes where it broke.
  (7) Wrong song (vivo, "Kesariya Arijit Singh" via aalap://play): `SongMatcher.sameSong` said
  "Kesariya - Dance Mix" == "Kesariya (From Brahmastra)" (title key drops the suffix, same first
  artist, same 268 s), so `RecoDb.resolve` merged them and returned the Dance Mix row (unplayable:
  "isn't available", next song). Now `EngineGenres.versionWords` must match in `sameSong` and for id
  hits in `findExisting`; `canonicalKey` appends `|v:<word>` for versions (originals' keys unchanged);
  a row under an original's key holding another version is overwritten. Tests: `VersionMatchTest`.
  After: 4/4 requests played the song asked for, 1.9–2.9 s to sound.
  (6) Measured on the iPhone 11 with the silent `-checkPlayback` run: every YouTube link failed in
  AVPlayer (-12935). A Mac probe showed googlevideo serving the first 64 KB and then HTTP 403 for any
  later range on ~40% of VISIONOS links (8 tries, 3 refused; fresh visitor each time; IOS client the
  same, ANDROID_VR login-required, TVHTML5 unplayable). `YouTubeStream.audioUrl` now reads 2 bytes from
  the middle (3 s cap) and fetches a fresh link on a refusal, up to 3 tries, like Android's
  `YTPlayerUtils` check. After: 4/4 YouTube links ready in 1.7–4.0 s and sounding; taps 0.1–7.8 s,
  always the song tapped.
- iOS Snapchat as a snap without Creative Kit (9.13.0): the iPhone share sheet's Snapchat extension only
  sends to chats, unlike Android's ACTION_SEND which opens the snap editor. While `snapKitLive` is false,
  a Snapchat button (shown when `snapchat://` opens) saves the file to Photos and opens `snapchat://`
  (the camera) after 1.5 s; the user picks it from the photos strip. Creative Kit stays the route once
  Snap approves Aalap.
- Android Liquid Glass look (after 9.12.0), closer to iOS 26: `glass()` now draws (drawWithCache, built once
  per size) a specular edge (linear top-left → bottom-right: bright, faint, faint, medium) 1.2 dp inside the
  shape plus a 5 dp "lens" band; blur clearer (Haze 26 → 20 dp, tint ~8%, noise 0.04), fill over the blur
  0.9 → 0.7; mini player cover wash 0.55 → 0.4; the selected tab is a saffron-tinted glass bubble with a
  light edge and saffron icon/label (was a solid saffron pill). Not done: Liquid Glass's refraction (bending
  what's behind at the edges) needs RuntimeShader backdrops, beyond Haze 0.7 / Compose 1.6.
- Android soft top edge (after 9.12.0): `Modifier.fadeTopWhen(scrolled)` (Glass.kt) on Home's list, Library's
  grid and the player's list: once scrolled, the top 24 dp fades out (DstIn gradient, fades in over 0.2 s);
  the list gets its own offscreen layer only while scrolled. Content was cut in a hard line under the clock
  bar (the iPhone blurs that edge). A blur strip there would blur the page's own title at rest.
- Android glass cards thinner, as the iPhone's frosted cards (after 9.12.0): `Glass.fill` 62% → 38% on indigo,
  65% → 50% on cream, sheen and top rim a touch brighter. Cards only sit on the still backdrop. Bars and
  mini player keep their look: `frosted` strength 0.55 → 0.9 over the blur (same ~34%), old-phone solid
  2.4 / 2.45 (same ~90%).
- Android frosted glass: `dev.chrisbanes.haze:haze:0.7.3` (the Compose 1.6 line; ~small APK cost). App wraps
  MyNavHost in `Modifier.haze(Frost state)`; tab bar and mini player use `Modifier.frosted(shape)` =
  `hazeChild` + glass fill at strength 0.55 on SDK ≥ 31, else the old ~90% solid glass. Cards inside pages
  can't be Haze children (they're inside the source), so they stay plain see-through fills. Under-bar fade
  lowered to 55% on 31+ so it doesn't paint over the blur.
- Tab bar vs. player: recorded on the vivo, the tab bar stayed over the growing player for the whole
  420 ms, then the page cover hid it in one jump (and it popped back at once on close). `SheetCover.rising`
  (each sheet's 1 − down, written by a snapshotFlow only while it moves) → the bar is placed lower by
  (height + nav inset + 24 dp) × rise with alpha 1 − 0.7·rise: a placement change, no recomposition, and
  Haze follows it since it tracks the global position.
  The strip under the sinking bar is filled by MainActivity's top layer (ImmersiveBackground, alpha
  2.2·rise): the player's dialog window can't reach it (it's kept off the gesture strip). The tab pill
  now keeps the tab you came from lit (player/queue/over-player routes are skipped), and pages under
  the player pad with `statusBarsSteady()` (statusBarsIgnoringVisibility): the player hides the clock
  bar, and every page shifted up by its height and dropped back in view on close.
- Story share poster: `ShareCards.songCard(…, PosterStyle)` / iPhone `PhotoCard(style:)`: 820 px card centred
  (cover 820², 300 px panel in the cover colour ×0.62, icon 80 px), background COVER (cover colour
  gradient, lifted to ≥ 0.32 brightness) / BLUR (cover shrunk to 12×21 and stretched on Android; SwiftUI
  blur 70 drawn at 1500×2400 so the soft edge falls outside) / NIGHT; `splash_signature` / `SplashSignature`
  560 px wide at the foot (240 px on the video overlay). Android sheet fix: the player and its pages are
  navigation dialog windows (`SheetLayer`), and a sheet from the root window opened under them; now
  `StoryShareHost(layer = true)` in every `SheetLayer`, and only the top host (a snapshot list) shows it.
  Snap Kit (both) stays off for release until Snap approves (see below).
- Story share (both): song Share opens a sheet (Android `StoryShareHost` at the app root, opened by
  `StoryShare.open`, which `shareSongCard` now calls; iPhone `StoryShareSheet` from `TrackMenu` and the
  player menu). Picture = the existing 1080×1920 song card; video = Spotify Canvas only (YouTube music
  videos are long and label-owned), downloaded on demand to `cache/share`, filled to 720×1280 with a
  see-through overlay (cover, title, artist, Aalap) and repeated to ≥ 9 s (≤ 4 rounds), no audio. No text
  or link is attached. Android: Media3 Transformer + effect 1.5.1 (`Presentation` crop + static
  `BitmapOverlay`, H.264, GPU), ACTION_SEND with `setPackage` for Instagram / Snapchat / WhatsApp
  (`<queries>` added), MediaStore save on Android 10+. iPhone: AVMutableComposition +
  `AVVideoCompositionCoreAnimationTool`, export HighestQuality .mp4; `UIActivityViewController`;
  Photos add-only (`NSPhotoLibraryAddUsageDescription`). Snapchat: Creative Kit Lite "share to preview"
  with no Snap library (Snap's sample): Android ACTION_SEND to `com.snapchat.android`, data
  `snapchat://creativekit/preview`, extras CLIENT_ID / CLIENT_APP_NAME / EXTRA_STREAM / RESULT_INTENT,
  `grantUriPermission`; iPhone pasteboard item (clientID + backgroundImage/backgroundVideo, 5 min expiry)
  then `snapchat://creativekit/preview/1?checkcount&clientId&appDisplayName`, `LSApplicationQueriesSchemes`
  snapchat. Snap Kit app "Aalap" (created 30 Dec 2026): Staging client id in both apps, ids
  com.music.aalap / com.music.aalap.ios on Staging, tester = the owner's account; Production id waits
  for Snap's review (needs app info, privacy policy URL, demo video). Creative Kit is switched off in both
  apps (`SNAP_KIT_LIVE` / `snapKitLive` = false) until approval: Staging failed with Snapchat's
  "Something went wrong" for a non-tester account, so the Snapchat button uses the ordinary share. Both were
  on for the owner's tester test on 30 Dec (worked as a snap on the vivo) and are off again for 9.12.0. Checked: the iPhone export run on the Mac with a
  4 s test clip gave 12 s 720×1280 with the overlay upright; the simulator hangs in this export (known
  CoreAnimation-tool limitation), so it's checked on the device. No Android device was connected.
- iPhone launch: `LaunchHandoff` draws `splash_animated.xml` (arc trimPathStart 1→0 at 120–680 ms
  decelerate-cubic, arrow alpha 560–760 ms, play alpha 0–360 ms + scale 0.82→1 over 520 ms) at 240 pt with
  `SplashSignature` (Android's branding PNG); exit after 900 ms: mark → 0.92 + fade, screen fades 300 ms.
  `UILaunchScreen` is colour-only so the animation starts from the same empty screen.
- iPhone widget: app and widget had no App Group entitlement, so `SharedNowPlaying` (UserDefaults suite)
  was never shared and the widget only showed its empty state. Added `Aalap.entitlements` /
  `AalapWidget.entitlements` (group.com.music.aalap.ios; free signing accepts it). Covers are thumbnailed
  (360 / 120 px) under WidgetKit's image limit. `WidgetIntents.swift` (both targets): `AudioPlaybackIntent`s
  run in the app via `WidgetActions.handler` on `Player.shared` (the player is now a singleton so a
  background launch for a button has one).

## 2026-12-23 — Android: glass look (9.10.0)
- `ui/theme/Glass.kt`: `Modifier.glass(shape, tint, tintAmount, strength)` = see-through card fill (dark 62%,
  cream 65%) + top sheen + top-bright rim; `Modifier.aalapBackdrop()` = page colour + two still radial glows.
  No live blur: blurring the page under the bars redraws it per scrolled frame.
- Applied to the tab bar (strength 1.45 ≈ 90%), mini player (1.5 ≈ 93%, keeps the cover tint), and 77
  `.clip(shape).background(Surface/SurfaceHigh)[.border(Hairline)]` chains across `ui/` (scripted; GlideImage
  placeholders, sheets and the player skipped; selected chips keep solid saffron). Backdrop on Home, Search,
  Library, Connect your music. Search's pinned bar is clear at the top and frosted (94%) once scrolled.
- Checked on the vivo V2648 (release 9.10.0): first pass at 62–77% let song titles show through the floating
  bars, hence the higher strength. `:app:compileReleaseKotlin` ok; release script tests passed.

## 2026-12-23 — 9.10.0: YouTube audio via VISIONOS (both), iPhone first-run pages, glass look, Android-like queue rules on iPhone
- **YouTube audio:** `iosApp/core/.../YouTubeStream.kt` now asks the VISIONOS player (see `docs/IOS_PORT.md`);
  `enabled = true`. Exact video ids from engine picks via `SongBridge.onVideoId` → `YouTubeStream.rememberVideo`
  (bounded 500). `AalapCore.stream` order = Android's: JioSaavn exact → YouTube → Gaana → JioSaavn relaxed, with
  `saavnOn` / `gaanaOn` switches. `AalapStream.source` feeds the player's "JioSaavn · 320 kbps" line.
  Android: `YouTubeClient.VISIONOS` replaced the stale 0.1 entry, `Context.Client.userAgent` (sent only when
  `userAgentInContext`), first in `YTPlayerUtils.STREAM_FALLBACK_CLIENTS`, mapped in `forStreamUrl`.
- **YouTube Music sign-in (iPhone):** `YouTubeLoginSheet` (WKWebView, Safari UA, SAPISID check like Android),
  cookie in the Keychain. `YouTubeStream.upNext` sends it signed (`SAPISIDHASH`, CommonCrypto SHA-1) and falls
  back to the anonymous radio on any failure. Not tested with a real account.
- **First-run pages (iPhone):** `WelcomeView.swift`: Welcome (name/email in UserDefaults, `Session.setAccount`) →
  `ConnectServicesView` (also from Settings). Spotify logging out no longer sends you back to Welcome (as Android).
  Brand logos converted from Android's vector drawables into SVG assets (`Brand*.imageset`).
  The two pages are a plain state switch, not a `NavigationStack` push: on the iPhone 11 (iOS 26.2) the
  `navigationDestination(isPresented:)` push after Continue never happened (details were saved; simulator on
  a newer iOS pushed fine). Reopening with a saved name starts at Connect, which has a Back button.
- **Glass look (iPhone):** `View.glass(_:interactive:)` = `.glassEffect` on iOS 26, `.ultraThinMaterial` + hairline
  before; `Backdrop` (static saffron/gold radial glow) behind screens; `GlassRow` for list rows.
- **Queue rules (iPhone, same as `SmartPlay`):** `Player.playFromList` (`PlayContext.choseFromList`) for Liked,
  Downloads/Recently played and artist Popular; `Player.feedback` removes and re-picks; skip steering through
  `QueueEngine.onPlay(upcoming, onSkippedAuto)` → `Player.dropSimilar` (ignored within 5 s of Back); top-up at
  ≤3 left with 45 s grace.
- Tests: shared jvm 89/0, shared apple 88/0, ios-core 51/0 (new `signInProofMatchesGooglesFormula`), innertube 7/0
  (new `visionProSendsItsUserAgentInTheRequestOthersDoNot`), app 223/0, spotify 4/0; `:app:compileReleaseKotlin` ok.
  Live check (temporary test, removed): two of three YouTube songs resolved, all ranges 206. Simulator: Welcome →
  Connect → Home; artist tap → its own radio.
- Performance: no new background work; one extra stream request only when JioSaavn lacks a song; the backdrop is
  drawn once (no animation).

## 2026-12-23 — iPhone: buttons and text fit, last rows reachable (unreleased)
- Checked every main screen in the simulator at normal and extra-extra-large text size.
- Player: the steer buttons fit across the screen at their own widths (Android's 12 pt; "Something new" was cut
  off at the edge, then shown as "Something n…" with equal widths); they scroll only if they can't fit. The cover
  now takes the room left by the controls (`GeometryReader`), so large text no longer pushes it into the top
  buttons and the lyrics/queue buttons off the bottom. Steer row capped at `.large`, action pills at `.xLarge`.
  Action pills shrink their words a little instead of "…".
- Home: Liked / Downloads / History / Wrapped are four equal tiles (icon over word); "Wrapped" was off-screen.
- One `AalapButtonStyle` replaces the stock `.borderedProminent/.bordered` buttons (artist, playlist, album, mix,
  song list pages): stock Play showed no icon and a thinner font than Shuffle. Play/Shuffle checked to act
  separately inside list rows.
- Log in: a saffron pill with bold text; in Settings it no longer draws a box inside the row's box.
- Every scrolling screen leaves room for the mini player (`contentMargins(.bottom)`, iOS 17+): the mood tiles
  on Search and Home's last shelf were stuck behind it and couldn't be scrolled into view.
- Go to artist / Artist button work for songs with no artist id (looked up by name, `AalapCore.artistIdByName`);
  they did nothing before. Share sends "title – artist" for songs with no Spotify copy (the link was broken);
  Spotify playlists aren't offered for them.
- Wrapped: cards in Aalap's purple (were iOS grey), "1 day" / "1 play" (was "1 days"). Queue rows hide "0:00".
  Stray separators around list headers removed.
- Tests: ios-core macosArm64 pass. Installed on the iPhone 11 (Release); it runs.

## 2026-12-23 — iPhone: same next-song engine inputs as Android, HD cover, song videos off (unreleased)
- iPhone next songs differed from Android's: the iPhone asked 2 of Android's sources (Spotify, JioSaavn) and
  dropped every pick with no Spotify id. Added YouTube Music's "Up next" (`YouTubeMusicNextSource`,
  `YouTubeStream.upNext/videoIdFor`, read like Android's `YouTube.upNext`, official recordings only) as the
  first source, as on Android. Last.fm stays off on both (no key).
- Picks with no Spotify copy now get the id `aalap:<app id>` (`AalapCore.isSpotifyId/appIdOf/trackIdOf`); they play
  by title and artist; Spotify-only calls (likes, playlists, lyrics, Canvas, radio) skip them. Likes store them with
  an empty `sid`, as Android does. Download file names swap the colon.
- `AalapEngineHost` now answers `isLiked` (cached liked ids, cleared on change), `contextTokens` (shared
  `ContextNow`) and `audioOutput` (set from Swift on `AVAudioSession.routeChangeNotification`; no polling).
- "Up next" was empty for ~40 s after starting a song: the iPhone waited for all 20 picks (each up to the
  engine's 4 s source timeout). `smartNextEach` hands each pick to the queue as it comes, as Android's flow does:
  ~2 s in the simulator.
- Song videos (Canvas) now start off on the iPhone, as on Android (one-time switch for existing installs,
  `songVideosDefaultOff`).
- Player cover: shared `Covers.full` (Spotify `…82c1`, 1500 px, ~430 KB) on both players, with the 640 px copy
  shown first and kept if the big one is missing (Android: Glide `thumbnail` + `error`; iOS: `FullArtwork`).
  The iPhone's lists stay at 300 px; its lock screen uses 640 px (was 300).
- Tests: shared 88 (macosArm64) + 89 (jvm), ios-core 50 (macosArm64), all pass (new: `CoversTest.fullSize`,
  `YouTubeUpNextTest`, `AalapLibraryTest.songWithoutSpotifyCopyKeepsItsId/ids`). Android `compileReleaseKotlin`
  passes. Simulator: Kesariya → Sirf Tum, Sajni, Tumhare Hi Rahenge Hum, Akhiyaan Gulaab; Jo Tum Mere Ho → Khat,
  Sahiba, Arz Kiya Hai, Udi Udi; skipped through 4, each played. Installed on the iPhone 11 (Release), runs.
- Performance: the full cover is downloaded only for the song on the open player; YouTube adds 2 requests per
  radio fetch, inside the engine's existing timeouts.
- Not done: `pickResult` (pick score), Android's 1500 px cover not yet checked on the vivo phone (not connected).

## 2026-12-23 — iPhone: player fixed, likes and Aalap playlists without an account (unreleased)
- Checked every main screen in the iPhone simulator with a scripted UI driver (XCUITest reading commands from a file).
- Fixed: the full player was wider than the screen (the blurred cover was stretched to fill and pushed the title,
  shuffle, repeat, lyrics and queue off the edges); it's now in a clipped overlay.
- Fixed: Search's Artists/Albums filters showed old song rows (rows were identified by position); rows now use ids.
- Fixed: tapping a search result played the rest of the results in order (Kesariya → its Kannada version); it now
  starts that song's radio, as on Android. The keyboard closes when you play something.
- Added: Android's player rows: steer buttons (shared `PlayContext.steer`) and Playlist / Artist / Download.
- Added: likes and Aalap playlists on the phone with no account (`iosApp/core` `AalapLibrary`, Android's JSON
  format), `LibraryStore`, Liked and playlist pages, Library rows, Home's Liked button; likes feed the taste engine.
- Settings, Recommendations and Sound use Aalap's card colour.
- Tests: `AalapLibraryTest` (3). ios-core apple 46, shared apple 87: 0 failed.
- Found: the iPhone app stopped opening because builds signed with a free Apple ID expire after 7 days; Xcode
  was also signed out, so a new signed build needs the Apple ID added back in Xcode → Settings → Accounts.

## 2026-12-15 — iPhone screens look like Android's (unreleased)
- `Theme` uses Android's colours (surface, muted text, hairline). Mini player: dark card, round saffron play button.
- Search: own header and rounded box instead of the system search bar; Recently played (4, See all in place),
  Quick searches chips, mood tiles; results with a top result card, Song rows and All/Songs/Artists/Albums/Playlists chips.
- Home: greeting with your name and version, profile button (Settings), Liked/Downloads/History/Wrapped buttons,
  Continue listening card. Built and installed on an iPhone 11; screens not yet looked at (Xcode can't run UI tests until
  `xcodebuild -runFirstLaunch` updates the device support).

## 2026-12-15 — Search shows Recently played (Android + iPhone, unreleased)
- Empty Search shows your last 6 songs (`HomeMixes.recentlyPlayed`, read once per visit; iPhone `History.shared`)
  above Trending; tap plays with a radio; See all shows up to 30 in place (Show less folds it). iPhone: See all opens a list of its history.
- Checked on the phone (release build): list shown, a tap replays the song, kept after a restart. iPhone builds,
  not tried on a device.

## 2026-12-15 — larger training, playlist votes, sound over labels (shared: Android + iPhone, unreleased)
- `TrainerRules`: each feed searched 3 ways (`wordings`), 12 playlists per feed on Wi-Fi (was 6), 100 songs
  each (was 80, still one page), a rotating `window` per round so each round reads new playlists. Rounds are
  counted on both platforms (`reco_trainer.round`). Growth rounds (`growing`): every 6 h on Wi-Fi, your
  languages only, until 60,000 songs are known (11,700 on the test phone).
- `RecoDb.voteTags`: each playlist with a label adds 0.15 (first 0.7, cap 1.3) instead of keeping the highest.
- `VibeStore`: neighbours count up to 1.2 (was 0.7); `Vibe.agreeWithSound` turns down energetic/party for a
  measured calm song and sad/chill/focus for a loud one ("Nazar Na Lag Jaaye" read as energetic).
- `QueuePicker` language mix pulls harder (simulation 60/40 → 44/46 before, 45/48 after; the switched-off
  language 10% → 7%, and the app's hard filter removes the rest). Needs candidates of the missing language.
- Debug `/knowledge`: songs known, labelled shares, and a blind mood test (labels hidden, guessed again).
  Leak: an artist's usual feel still includes the tested song.
- Tests: `TrainingScaleTest` (5). app 223, shared jvm 88, shared apple 87, ios-core apple 43: 0 failed.
- Cost: a growth round reads up to 24 feeds × 12 playlists per language (~45 min on Wi-Fi per language,
  ~70 MB). The database grows to roughly 50 MB at the target. Not yet run on a phone.

## 2026-12-13 — likes and playlists saved to a Google sign-in (Android, unreleased, hidden until set up)
- New `data/cloud/` (`GoogleSignIn`, `CloudLibrary`, `LibraryMerge`), `GoogleButton`, Settings → Backup row.
  `FirestoreRest` takes an auth file and can be non-anonymous, so Blend's id stays as it was.
- Only song details are stored (title, artists, album, cover link, ids), never audio. Likes brought back
  by a sign-in start `AutoDownloader` at once (`applyCloudLikes`), when that setting is on and on Wi-Fi.
- Changes are noted in `addLikedSongId`/`removeLikedSongId` and `AalapPlaylists.save`; `LibraryMerge`
  never reads "missing" as "removed". Log-out signs out of it before the phone is cleared.
- New libraries: `androidx.credentials` 1.3.0 (+ play-services-auth) and `googleid` 1.1.1, because Google
  blocks sign-in inside web views. Release APK 14.5 → 15.3 MB.
- Tests: 6 in `LibraryMergeTest`; app suite 223, 0 failed. Firebase set up 2026-12-15; on the vivo phone
  sign-in and the first save worked. Not yet tried: a second phone or a reinstall getting the library back. iPhone: not built, it has no own likes/playlists.

## 2026-12-13 — battery and radio (unreleased)
- Battery (Android): `WatchPace`, widget `tick()`, `screenOn()`, 3-hourly `LibrarySyncWorker`,
  background loops gated. Details and numbers in `docs/PERFORMANCE_BASELINE.md`.
- Radio (shared): `Feedback.keep/keepBy`; `QueueEngine.rerank` and `freshPicks` leave out blocked songs
  and artists (only the endless queue did), saved mixes are filtered when opened, and more/less
  like this moves songs within a station.
- Radio (Android): one queue builder (`SmartPlay.extend`); `PlayerViewModel` had a second one that could
  run alongside and kept adding to a queue you'd replaced. Stations start through `SmartPlay.playAll`,
  so one whose first song was already loaded and paused now plays.
- Radio (iPhone, `iosApp/` only): `Player.extendWithRadio` runs once per queue end ("Start radio" searched
  twice), drops results for a replaced queue, and carries on if the song ends while it's searching
  (it went silent). `AalapQueue.start` sets `PlayContext`, so radio keeps the chosen song's feel.
- Tests: app 217, innertube 6, spotify 4 + 4, shared 83 (JVM) / 82 (macOS native), ios-core 43: 0 failures.
  Android debug and iPhone Debug builds succeed. Not run on a phone or simulator; battery not measured.

## 2026-12-13 — iPhone code separated; language and artist taste (unreleased)
- New module `:ios-core` in `iosApp/core` (Apple targets only). Moved there from `shared`: `core/*`
  (AalapCore, SaavnResolver, GaanaSource, YouTubeStream, PoToken, AalapMixes…), `AalapEq`, `SelfCheck`,
  `AppleSqlDb`, `AppleKv`, `AppleSetup`, DES/AES helpers, the sqlite3 cinterop, and their tests.
  `shared` lost its Ktor and `:spotify` dependencies. The framework is still `AalapShared`
  (exports `:shared`), so no Swift changed; Xcode's build phase and search path point at `:ios-core`.
- Those moved tests now run on Apple runtimes only (they tested code Android never ran).
- Engine: new `Affinity.kt` (`ArtistLinks`, `Affinity`), `TasteProfile` (favourites per language,
  language by time of day, near artists, era/genre), `QueuePicker` (`artistClose`, `artistToday`),
  `LanguageGuess.resolve/canon`. Details in `docs/recommendation/README.md`.
- Fixed: `VibeStore.vibes()` cached a rough language before `language()` could work it out, so a
  "(Telugu)" title became its singer's usual Hindi; Urdu-labelled songs counted as a foreign
  language in a Hindi session; songs without a service label taught the profile no language.
- Tests: app 213, innertube 6, spotify 4 + 4, shared 83 (JVM) / 82 (macOS native), ios-core 40: 0 failures. `:app:assembleDebug` and
  the iPhone Debug build succeed. Simulator and on-phone runs not done. Performance: no new queries per song except one tag lookup every
  6 h; not measured on a phone yet.

## iOS port, phase 3a — shared storage and recommendation core
- `shared`: `SqlDb` (exec/query/transaction, one lock) with `AppleSqlDb` (system sqlite3 via cinterop, `-lsqlite3` added to the Xcode target) and, in `app`, `AndroidSqlDb` over the same `aalap_reco.db` file/schema (no data migration).
- `RecoDb` moved to `shared`; `RecoDb.install(open, user)` is called from `MyApplication.onCreate`, so existing `RecoDb.get(context)` callers are unchanged. Backup uses `exportJson()/importJson()`.
- `QueuePicker`, `Diversifier`, `EngineGenres` moved to `shared` (`kotlin.random.Random`; seeded sequences differ from `java.util.Random`, tests re-verified).
- Tests: `RecoDbAppleTest` (appleTest, real sqlite3) + existing suites: app 212, shared 70 on macOS native and the iOS simulator.
- Also moved to `shared`: `RecoPrefs`, `VibeStore` (background chart/mood learning stays in app as `VibeLearner`), `SongBridge` (+ `PlayQuery`), `Personalizer`, `Feedback`, `LanguageFilter`, `Pace`. New shared basics: `Lock`, `Log`, `LruMap`, `KeyValueStore`/`Kv` (SharedPreferences / UserDefaults), `localUtcOffsetMs`.
- Platform inputs go through installable hooks set in `MyApplication.onCreate` (Android) / `installAppleDefaults()` (iOS): `RecoDb.install`, `Kv.install`, `Personalizer.sources` (`TasteSources`), `SongBridge.onVideoId`, `Log.sink`. Shared code takes `context: Any?` so existing Android call sites compile unchanged.
- iOS: `AalapCore.recordPlay` logs each started song into the learning DB (`Player.load`).
- Phase 3b: `QueueEngine`, `Labeler`, `SongVec`, `MusicModel`, `PlayContext`, `RecoTrace` moved to `shared`. App-specific inputs go through `EngineHost` (`Engine.host`): Android = `AndroidEngineHost` (YouTube Music / Spotify / JioSaavn / Last.fm sources, downloads, likes, audio output, Trainer, VibeLearner); iOS = `AalapEngineHost` (Spotify source). `PlayContext.steerState` Compose state became `PlayContextUi` (Android mirror via `onSteerChanged`). `String.fmt` replaces Java `format` in shared debug text. `SongVec` uses `kotlin.random` (retrained vectors differ from old ones; stored vectors still load).
- iOS: `AalapCore.smartNext` / `recordPlay` call the engine; `Player.extendWithRadio` uses it (falls back to the plain radio). Verified live on macOS native: Spotify seed → 8 ranked songs, then 5 more after simulated listening.
- Phase 3c: `SaavnResolver.findSong/radio` + `JioSaavnNextSource` (iOS second source); `AalapTaste` facade (languages, discovery, pace, feedback) with SwiftUI `RecommendationSettingsView`, first-run language picker, track-menu feedback.
- Phase 4: shared `PlayerQueue` (+`ShuffleRules`, `RepeatMode`, `SmartShuffle.order`) with 13 tests; iOS `Player` uses it through `AalapQueue` (5 repeat modes, shuffle restore, History/Back, play-next dedupe). Android `CurrentSongState` uses `ShuffleRules` and shared `RepeatMode`; its state holder stays (ExoPlayer coupling).
- Phase 5: shared `PoTokenMinter` + `YouTubeStream` (search, IOS-client links, length check) and iOS `PoTokenWebView`; mints tokens in the simulator but YouTube still returns 403 after 1 MiB, so `YouTubeStream.enabled = false`. Findings in `docs/IOS_PORT.md`.
- Phase 6: shared `GaanaSource` (+`aesCbcDecrypt` expect/actual), `AalapBackup`; iOS resume-after-close, once-repeat menu, output picker, offline mode, backup UI. Android untouched.
- Phase 7: shared `AalapMixes`, `TrainerRules` (+`PlaylistSource`; Android `Trainer` now delegates), `AalapTrainer`, `AalapWrapped` (+`WrappedStats` moved; Android keeps a `LocalDate` extension), playlist edit calls. iOS: Made for you row, Start radio, weekly learning on app open, Wrapped screen, theme, playlist rename/remove/reorder, Siri App Intents.
- Not yet run on an Android phone: `AndroidSqlDb`, `AndroidKeyValueStore` (compiles; logic mirrors the old direct SQLite calls). Check Backup restore and a play/skip on a device before releasing.

## 2026-12-11 — iOS port, phase 2c: Android features on iOS + free update channel (unreleased)
- `AalapCore`: likes (`isLiked`/`setLiked`, liked ids cached from Liked Songs), `editablePlaylists`,
  `addToPlaylist`, `createPlaylist`, `lyrics` (Spotify then LRCLIB, `AalapExtras.Lrclib`),
  `artist` (artistOverview), `songVideo` (Canvas), `checkForUpdate` (GitHub latest release,
  `Aalap-<v>.ipa`, HTTPS links into this repo only), `maxKbps`, Library adds saved albums and
  followed artists; `AalapTrack.artistId`.
- iOS: Stores.swift (Settings, History ≤ 200, Downloads in Application Support excluded from
  backup, Toaster, Updater → `sidestore://install`), Player (repeat off/all/one, shuffle,
  speed via `defaultRate`, sleep timer incl. end of song, queue reorder/remove, likes,
  offline playback from downloads), PlayerView (lyrics pane, queue pane, Canvas loop only
  while the player is open, menu), ArtistView, AddToPlaylistSheet, SettingsView, long-press
  song menu, Library filters + Downloads + Recently played, Home "Recently played".
- `scripts/ios-release.sh`: tests, unsigned Release build, `dist/Aalap-<v>.ipa` + `sidestore.json`.
  iOS version = Android versionName/versionCode (9.9.0 / 115).
- Tests: `ExtrasTest` (LRC parse, title clean, version compare). Live (macosArm64): LRCLIB synced
  lyrics 46 lines, artist overview, update check. `:app:assembleDebug :app:testDebugUnitTest` OK.
- Built for device (`BUILD SUCCEEDED`), IPA 3 MB. Not installed: the iPhone disconnected.
- YouTube fallback not done (see docs/IOS_PORT.md: needs PO token on iOS).

## 2026-12-11 — iOS port, phase 2b: first usable iOS app (unreleased)
- `shared/core/AalapCore`: Swift-facing facade (plain `AalapTrack`/`AalapCollection`/`AalapSection`
  types, never throws): sp_dc → token (anonymous fallback), home, library, open collection
  (liked ≤ 500, playlist ≤ 1000), search, upNext (Spotify track radio), stream.
- `shared/core/SaavnResolver`: Android `JioSaavnSource.resolve` rules on Ktor + kotlinx JSON;
  `desEcbDecrypt` actual = javax.crypto / CommonCrypto `CCCrypt`; HTML entity unescape.
  Android keeps its own `JioSaavnSource` for now.
- `iosApp`: SwiftUI tabs (Home/Search/Library), collection pages (play/shuffle, swipe to
  play next/queue), mini + full player with queue, `Player` (AVPlayer, next-song link
  prefetch, radio when the queue ends, skip after unavailable songs, Back restarts > 3 s,
  1 Hz ticker only while on screen), MPRemoteCommandCenter + now-playing artwork,
  interruption resume, `UIBackgroundModes=audio`, AppIcon from the Android launcher vector.
- Tests: `SaavnResolverTest` (DES vector from javax.crypto, entities, similarity). Live probe
  (not kept): search 20 tracks, "Tum Hi Ho" → 320 kbps JioSaavn link, 217-song playlist,
  radio — on JVM and macosArm64. app 212, shared jvm 61 / native 60, spotify 4: 0 failures.
- iPhone 11: installs, launches, stays running. Not verified by me: the screens themselves
  (no screenshot access), login, playback audio, lock screen.

## 2026-12-11 — iOS port, phase 2a: first iOS app, verified on an iPhone (unreleased)
- `iosApp/Aalap.xcodeproj` (SwiftUI, iOS 16+, bundle `com.music.aalap.ios`, free team
  WSY95XQU2D): `SelfCheckView` shows `SelfCheck.offline()` + `online()` (shared/commonMain).
- iPhone 11, iOS 26.2.1, debug build over USB: first run 3/6 failed — `SongMatcher`/`SongVersion`
  failed to initialise: Kotlin/Native regex rejects `\p{N}` and `\p{IsLatin}`. Fixed:
  `\p{N}` → `\p{Nd}\p{Nl}\p{No}` (same set) in 7 patterns; `PodcastMatch.queries` uses
  `isLatinLetter` (ranges from JDK 17's \p{IsLatin}; `LatinLetterTest` compares all BMP letters).
  Second run: 6/6 pass, including a live signed-out Spotify token over NSURLSession + CommonCrypto.
- `shared`/`spotify`: `iosMain` → `appleMain`, added `macosArm64()` so the native tests run on the
  Mac: shared 57/57, spotify 4/4. JVM: shared 58/58, spotify 4/4, app 212/212, innertube 6/6;
  `:app:assembleDebug` OK.
- Not verified: iOS simulator (runtime still downloading), Android device run, release builds.

## 2026-12-11 — iOS port, phase 1b: new `shared` KMP module (unreleased)
- New module `shared` (jvm + iosArm64 + iosSimulatorArm64, static framework `AalapShared`
  exporting `spotify`); `app` depends on it. 37 plain-Kotlin files moved from `app` with their
  packages unchanged (entity models, `SongMatcher`, `SongVersion`, `Vibe`, `Fusion`, `Harmony`,
  `TasteProfile`, `MixClean`, `SkipMemory`, `LanguageGuess`, engine `Models`, `GymFit`,
  `BlendScore`, `KeyDetector`, `AudioFeatures`, `BiquadFilter`, `QueueNav`, `PlaybackSync`,
  `PodcastMatch`, `SearchRank`, `Covers`, `LyricMatch`, `Response`, `VoiceAsk`, `VoiceUi`,
  `SoulseekModels`, `NextSongSource`).
- `shared/Platform.kt`: `normalizeNfd` (java.text.Normalizer / NSString), `StringCache`
  (ConcurrentHashMap / NSLock map) for `SongMatcher`. `Format.kt` `fixed()` replaces
  `"%.Nf".format` in `Vibe.toString` (debug text only). `Math.round` → `floor(x + 0.5)`
  (identical), `Math.pow` → `pow`, `@Volatile` → `kotlin.concurrent.Volatile`.
- `Pace.closeness`: locals for `bpm` (no smart cast on another module's properties).
- Ktor iOS pin moved to the root build and applied to `spotify` and `shared`.
- Tests: 12 test classes moved to `shared/src/commonTest` and converted JUnit → kotlin.test
  (message/tolerance argument order fixed). `:app:assembleDebug :app:testDebugUnitTest
  :innertube:testDebugUnitTest :spotify:jvmTest :shared:jvmTest` → BUILD SUCCESSFUL: app 212 +
  shared 56 (= the previous 268), innertube 6, spotify 4, 0 failures.
  `:shared:compileTestKotlinIosSimulatorArm64` OK. Not run on iOS yet (Xcode not installed).
- Performance: no change expected on Android (same JVM implementations); not measured on device.

## 2026-12-11 — iOS port, phase 1: `spotify` becomes Kotlin Multiplatform (unreleased)
- `spotify` module: `kotlin("jvm")` → `kotlin("multiplatform")` with `jvm()`, `iosArm64()`,
  `iosSimulatorArm64()` and a static `AalapSpotify` framework for the future iOS app.
- `src/main` → `src/commonMain` (Spotify, SpotifyAuth, SpotifyCanvas, SpotifyHashProvider, models);
  `SpotiFlac` → `src/jvmMain` (files, OkHttp, MessageDigest; lossless is a later phase).
- New `Platform.kt` expect/actual: clock, time zone, HMAC-SHA1, HTTP client, plain GET.
  Android actuals are the same code as before (OkHttp with the same timeouts, HttpURLConnection
  for the token call, javax.crypto). iOS: Ktor Darwin (NSURLSession), CommonCrypto `CCHmac`.
- `SpotifyHashProvider`: `ConcurrentHashMap` → copy-on-write `AtomicReference<Map>` (lock-free
  reads; writes only on a hash refresh). `SpotifyCanvas`: own byte buffer instead of
  `ByteArrayOutputStream`.
- Ktor 3.4's iOS klibs need a newer Kotlin than 2.2.0, so non-jvm configurations of `spotify`
  resolve Ktor 3.3.3; Android keeps 3.4.2. Remove when Kotlin is upgraded.
- Tests: `SpotifyAuthTotpTest` moved to commonTest (kotlin.test); new `PlatformCryptoTest`
  (RFC 2202 HMAC vectors, hash-provider update). `:app:assembleDebug :app:testDebugUnitTest
  :innertube:testDebugUnitTest :spotify:jvmTest` → BUILD SUCCESSFUL (app 268, innertube 6,
  spotify 4, 0 failures). `:spotify:compileKotlinIosArm64/IosSimulatorArm64` → OK.
- Not verified: iOS tests and framework linking (Xcode not installed), any device run (none attached).
- Performance: none expected on Android (same engines and timeouts); not measured on device.

## 2026-12-04 — 9.9.0 (115) "What's new" in the update offer
- `AppUpdate.Release.notes` / `highlights()`: the GitHub release body (CHANGELOG section) as up to
  6 short lines; shown in `UpdateDialog` and (first 3) on `UpdateBanner` (Home, Library).
- No new requests or work: read from the already remembered `releases/latest` answer.
- Test: `AppUpdateTest.highlightsAreShortLinesFromTheNotes`. Not published to GitHub.
- Limitation: older installs (≤ 9.8.0) don't show the list; it appears for updates offered to 9.9.0+.

## 2026-12-04 — 9.8.0 (114) On-device music model (song vectors, context, key, session steer)
- `engine/SongVec`: skip-gram with negative sampling (word2vec), 24 dims, window 4, 5 negatives,
  4 epochs, min count 2, vocab ≤ 25k, freq^0.75 sampling, linear LR decay; mean vector removed
  before normalising (without it every song read 0.95+ alike); `cos`, `mean`, `nearest`,
  `steer` (finished − 1.2 × skipped), byte codec. Pure, deterministic for a seed.
- `engine/MusicModel`: trains on `RecoDb.seqs()` (Trainer playlists, saved in order by `learn`,
  table `song_seq`) + your sessions ×3 (plays ≤ 30 min apart, skips left out, prefixed with their
  context words from `play_ctx`); stores `song_vec`; cached in memory, dropped on retrain.
  Trains after each Trainer round (force), daily with ≥ 30 new plays, and at first launch.
  `ContextNow.tokens`: daypart (early/morning/afternoon/evening/night/late), weekday/weekend,
  output (bt/wired/speaker); recorded per play in `QueueEngine.onPlay`.
- `audio/KeyDetector`: chroma from 4096-point FFTs on ~11 kHz audio (C2–B6), Krumhansl–Kessler
  major/minor correlation, refuses unclear keys; fed by `AudioFeatures` in the same 40 s pass;
  `song_key` (−1 = listened, no clear key); songs measured before get one more listen for a key.
  `engine/Harmony`: Camelot wheel flow (1 same, 0.85 neighbour/relative, 0.5 two steps, 0 else).
- `QueueEngine`: model neighbours of the start song (40) and of the current song (15) join the
  candidates; the "not suggested" gate lets through songs with cos ≥ 0.45 to the start song;
  every candidate gets `modelRoot/modelCur/modelCtx/modelSteer` and `harmony`.
  `QueuePicker.score`: +0.16 root, +0.08 current, +0.05 context, +0.10 steer, ±0.03 key flow.
  All language/genre/era/devotion rules still decide what may play.
- `RecoDb` v4: tables `song_vec`, `song_seq`, `song_key`, `play_ctx` (created on upgrade).
  `Trainer` key `#v4` and a first round on any network while `song_seq` is empty.
- Settings "Music model" row (count, last trained, Train now) shown in debug builds only.
- Tests: `KeyDetectorTest` (C major, A minor from generated chords; too short = unknown),
  `MusicModelTest` (Camelot, clustering, context learned, skip steer, storage, context words,
  sessions), `EngineRulesTest` model scoring. App 267 / innertube 6 / spotify 2 pass. Phone:
  trained 398 songs at first launch (sessions), 1,798 after the first playlists; Brown Rang →
  10/10 Punjabi party/rap.
- Performance: training is background, a few seconds, at most daily or per Trainer round; key
  detection adds ~100 small FFTs once per new song; vectors ~2 MB in memory while queues build.

## 2026-12-04 — 9.7.0 (113) Genre-aware queues, larger training, lyric search
- Diagnosed on the phone (temporary release-build logs): Brown Rang (Punjabi) with only Hindi chosen
  → queue switched to Hindi and dropped 34 Punjabi follow-ups; the confirmed pool ignored the queue
  language; "(LoFi Remix)" versions merged with the original (matcher strips brackets) and tagged it
  CHILL; Punjabi/English were never trained; rap anchors had era unknown, so the confirmed pool
  returned party songs of any era; untagged songs passed strong-genre rules; English feeds tagged
  bhajans LANG_english, so a bhajan queue became "English" and empty.
- `RecoPrefs.queueLanguage(…, youChose)`: a song you start keeps its language (allowed for that queue
  only). `QueueEngine`: confirmed pool checks `queueLang` and, for strong genres, `G_<genre>`; unknown
  root language from `QueuePicker.stationLanguage` over the top 15 fused suggestions;
  `Trainer.requestLanguage` for queue languages not yet learned.
- `QueuePicker`: `clashes` (loud rap/dance/rock/metal/edm vs soft acoustic/lofi/sufi/ghazal/devotional,
  all steps), `provesStrongGenre` (untagged picks after a strong genre need ytRank ≤ 10),
  `keepsDevotion` (devotional-feel anchor → pick devotional feel ≥ 0.3, or tag when feel unknown),
  `sameTune` treats identical ≥ 3-word titles as one song across singers.
- `Trainer` v3: `isVersion` skips remix/lofi/slowed/unplugged/cover… tracks; English feeds of its own;
  per-language extra feeds (bhajan/aarti/desi hip hop, garba/dandiya, bhangra/gurbani, lavani,
  kuthu, rabindra/baul); `trainLanguages` = chosen + asked + played ≥ 3% (≤ 5), then all
  `RecoPrefs.LANGUAGES` on Wi-Fi only; 6 playlists per feed on Wi-Fi; first round / new language /
  > 2 weeks stale runs on mobile data (the loop's Wi-Fi break had stopped new languages);
  stale learned tags purged after a full round (`RecoDb.clearLearnedTagsBefore`), never before.
  English feeds don't tag LANG_english on titles that read Indian.
- Language: `LanguageGuess` knows devotional words; `VibeStore.language` lets an Indian-reading
  title override a stored/tagged "english".
- Search: `YouTube.searchTop` (unfiltered "Top result" card); `Api.lyricCheck` verifies up to 8
  candidates (YT top result, our top, Spotify top 3, YT songs, YT videos via `LyricsApi.byTitle`)
  against real lyrics; `LyricMatch` (Devanagari → Latin, sound skeletons, best 1–2 lines);
  `SearchResults.lyricLine/related`; `relatedTo` = YT Up next, official ATV/OMV only, 5.
  `TopSongCard` shows the line with your words highlighted; "Related to …" section.
- Tests: app 256 / innertube 6 / spotify 2 pass (new: LyricMatch ×5, engine rules ×11). Phone
  (release build, engine log): Mere Gully Mein → 10/10 rap; Achyutam Keshavam → 10/10 devotional
  Hindi; Char Bangdi Vadi Gadi → 10/10 Gujarati; Brown Rang → 10/10 Punjabi party; lyric searches
  for Tum Hi Ho (two lines) and Kesariya matched with the line shown.
- Performance: lyric checks only for 3+ word queries and are cancelled as you type; training is
  background, paced, Wi-Fi for non-core languages; no per-song work added.

## 2026-12-01 — 9.6.0 (112) Apple Music-style queue, Back rule, per-song speed, YouTube-led picks
- `di/QueueNav` (pure): Back = restart after 3 s (`RESTART_AFTER_MS`, Media3's default), else
  the queue's previous index, else the previous song from History (put in front of the queue),
  else repeat-all wraps, else restart. It used to always step back and wrap to the last song.
  History: `played` (no repeats in a row, cap 100), `leaving` pops the song you go back from.
- `CurrentSongState`: `played` (seeded from the 24 h history at first read), `previous(context,
  restartFirst)`, `playFromHistory`; every song start adds to History. `PlayerViewModel
  .playPreviousSong` and `PlaybackService.advance(false)` (notification, headset, widget, car,
  app functions) go through it; the mini-player swipe passes `restartFirst = false`. A Back
  within 5 s no longer triggers the skipped-song queue drop (`backAt`).
- `QueueScreen`: History section (dimmed, tap = play now after the current song) above Now Playing;
  `LazyListState` opens on Now Playing.
- Speed: `updateSongState` resets speed to 1× when the song id changes; the player's speed chip
  re-reads per song; sheet says "For this song only".
- Engine: `Source.YOUTUBE` 1.0 → 1.4; `Weights.ESTABLISHED.global` 0.28 → 0.34 (0.38 failed the
  romantic scenario's feel check); `Features.ytRank` from `Fused.ranks`; `QueuePicker.confirmed`
  trusts YouTube's top 10 (`TRUSTED_YT_RANK`) when feel/era are unknown (known era/pace/genre and
  the language rule still apply).
- Tests: `QueueNavTest` (6), `EngineRulesTest` +1. App 242 / innertube 6 / spotify 2 pass. Phone
  (release build): queue History above Now Playing; Back at 2:06 → 0:00, again → previous song
  (also via media-session dispatch); 1.5× then Next → 1.0×; Back then Next returns to the song left.
- Performance: no new background work; History is an in-memory list of ≤ 100 songs.

## 2026-11-30 — 9.5.0 (111) Playlist order on every start
- `PlaylistScreen`: Play all now passes `displaySongs`, not the unsorted source list;
  each row passes its displayed index to `PlaylistViewModel.playAll`, replacing the
  recommendation path only for playlist row taps.
- `SmartPlay.playAll` aligns the selected index to the queue, which stores one entry
  per track id, so Next reads the same position as the playback service.
- No new background work or dependencies. Verification: app 235, innertube 6 and Spotify 2
  unit tests passed; release build and signer check passed; `scripts/release.sh --install`
  updated the S24 FE from build 110 to 111. On the phone, A–Z Play all started Aa Zara
  and Next played Aadat; a tap on Banjaara started that mid-list track. The owner
  confirmed the playlist continuation works.

## 2026-11-30 — 9.4.2 (110) Playlist Play all
- `PlaylistScreen`: added a labelled Play all button that starts the original playlist
  order from index 0. Song row taps still use `SmartPlay.fromList` for recommendations.
- `SmartPlay.playAll`: clears a previously active shuffle before replacing the queue,
  so ordered playback also works after a shuffled session.
- No background work or new dependencies. Verification: app, innertube and Spotify unit
  tests and release build passed; `scripts/release.sh --install` verified build 110 and the
  signing key, then updated the S24 FE from 109. On the phone, Play all started the first
  track of Trending Now India and Next moved to its second track.

## 2026-11-29 — 9.4.0 (109) Story Wrapped, year Wrapped, video share
- `WrappedScreen` rewritten as a 9-slide story (progress bars, `Animatable` 7 s per slide on the
  frame clock, so it stops when not drawn; `detectTapGestures` left third back / rest forward /
  press pauses; `pointerInput(period, history)` — keyed on the slide state's keys, a stale handler
  made taps no-ops). Slides: minutes, top song, top artist (cover of their most-played song), top 5,
  new to you (first-ever play inside the period), listening clock (24 h bars, peak), languages and
  rasa (`insightsOf`: `VibeStore.vibes/language` over the top 40 songs, IO, once per period), summary.
- Plays come from `RecoDb.play_history` via `data/preferences/WrappedSource` (History keeps 24 h
  since 9.0.0, so Wrapped and Home's `LastWeekCard` only saw a day); loaded once on IO.
- `WrappedStats` (pure): `Rasa` (navarasa mapping of `Feel`), `rasas`, `hourLabel`, `peakHour`,
  `listener`, `yearEndDue` (24 Dec–7 Jan, once per year via `WrappedSource.shownYear`).
  `ListeningPeriod.year`, `isYear`, `unit`. Home `LastWeekCard` → year card in that window and
  opens Wrapped once (`WrappedSource.openYear`).
- Background song: `PlayerViewModel.playWithRadio(..., showPlayer = false)`; the Wrapped route keeps
  the bottom bar and mini player hidden while open; speaker toggle = `SongPlayer.pause/play`.
- `ui/share/WrappedVideo`: cards drawn at 1080×1920 → 720×1280, RGB→YUV420 (BT.601), H.264 via
  `MediaCodec` (YUV420Flexible input images, explicit timestamps: 2 fps holds, 10 fps fades) +
  `MediaMuxer`; no audio (label rights; share apps add music). Built on demand, off the main thread.
  New drawables `ic_volume_on/off` (no extended icon set).
- Tests: `WrappedStatsTest` (rasas, hours, peak, listener), `YearEndWrappedTest` (window, once,
  year period). App 235 / innertube 6 / spotify 2 pass. Phone (release build): taps forward/back,
  speaker playing → paused → playing, all 9 slides, video made and opened in WhatsApp's viewer.
- Performance: nothing runs in the background; work happens only while Wrapped is open (one DB read,
  one mood lookup per period) or when a video is asked for.

## 2026-11-28 — 9.3.0 (108) Mix languages toggle
- `RecoPrefs.mixLanguages` (pref `mix_languages`, default false), `mixing(mixOn, mix)` (on and > 1
  language), `mainLanguage(mix)` (highest level; ties alphabetical), `queueLanguage(...)` (blank =
  blend; else song's → session's → main, each only if allowed). `QueueEngine.chain`: `Targets.languageMix`
  and `languageRadio` only when mixing; otherwise `queueLang` from `queueLanguage` (hard rule
  `languageAllowed(mix)` unchanged). `Discover.radioLanguages`: main language only unless mixing.
  `LanguagesScreen`: step 2 switch (≥ 2 languages), step 3 main language (off) or levels (on);
  Settings summary shows the mode.
- Found on the phone (release build, temporary log): with Mix on no English joined. (1) the
  language radio finished ~2 s after the first 4 picks → chain now awaits it (≤ 6 s) when mixing;
  (2) every English candidate had era = null (Trainer had only Hindi rounds) and `confirmed`
  rejected all 20 → `Anchor.language` (set only when mixing); a pick in another mix language may
  have unknown era after a 2000s-or-newer anchor (feel still required; old anchors unchanged).
  `Trainer.maybeRun` now runs on any network when a language was added.
- `QueuePicker.sameTune` (artist overlap + one title key's words ⊂ the other's) drops second
  releases of a queued song in the chain, confirmed pool and mood-station top-up.
- Tests: `EngineRulesTest` +4 (mix off/on queue language, main language, cross-language era,
  sameTune). App 230 / innertube 6 / spotify 2 pass. Phone (release build, Hindi High + English
  Medium): Mix off — English seed → 10/10 English, Hindi seed → 10/10 Hindi; Mix on — Hindi seed →
  7 Hindi + 3 English, no repeats.
- Performance: one extra wait (≤ 6 s, off the main thread) only when mixing; no per-song work added.

## 2026-11-28 — 9.2.0 (107) languages as a hard rule, playlist training, confirmed-only queues, lyrics search
- Added after on-phone testing: `QueuePicker.confirmed` (a pick must have known feel/energy and era
  when the start song does; no unverified fallbacks; `pick` returns null rather than a wrong song;
  chain skips `fallback()` when the anchor is known); confirmed pool from the trained library
  (`RecoDb.songsWithTags`); `engine/Labeler` labels held-back candidates from their neighbours
  (≥ 4 labelled, 60% agreement); era ±1 on every step; several era labels → newest; ERA_5060;
  strong genres (`keepsGenre`: devotional/ghazal/sufi only after their own kind, rap not after
  known non-rap); steer keeps the feel family; anchor era/genres from suggestions; first training
  round on any network, 4 playlists per feed; new queue (any path) → `PlayContext.chose(first)`;
  `SmartPlay.topUpIfLow` (≤ 3 left → 10 more; not within 45 s of a new queue); DEFAULT_LENGTH 10;
  clips < 90 s excluded.
- Search: `SearchTop` merges Spotify + YouTube Music songs (YT matches lyrics) with one score
  (title/film match, both-sources agreement, YT #1, language off → bottom, versions/cover
  channels lower, originals by credit subset among YT top 5); `TopSongCard` (top result / matches
  the lyrics), first 10 rows + View more; Podcasts filter always shown; slimmer search pill.
- Language picker: pick languages, then Low/Medium/High; `languages_first` route (no back/tabs).
- Languages: `RecoPrefs` levels 0..3 (Off/Low/Medium/High) under `languages_v2` (old 0..2 maps to
  Off/Medium/High); `languagesChosen` gates entry (`LanguagesScreen`, route `languages?first=`,
  also from Settings → Recommendations). `RecoPrefs.languageAllowed(mix, lang)`: Off or unknown
  language never plays. Applied in `QueueEngine.chain` (+ mood-station top-up), `rerank` (all
  stations/moods), `freshPicks`, Quick picks, Aaj ka Aalap, Your Mix, Release Radar
  (`engine/LanguageFilter`), and `Discover.keepLanguages` (no unknowns, no fall-back to all).
  `queryFor` always names the language (Gym searched "gym workout" → English playlists).
  `LanguageChange.applied` drops today's caches and starts training.
- Training: `engine/Trainer` — per chosen language, 20 feeds (7 moods, 5 eras, 8 genres), top 2
  playlists each, songs tagged (`song_tags`: feel names / ERA_* / G_* / LANG_*). Weekly, Wi-Fi
  only, sequential with pauses, resumable; 30 s after app start and after a language change.
  `VibeStore.labels` (era, genres, language hint; artist's usual era as fallback);
  `VibeStore.language` falls back to the LANG_ hint. ERA_NEW beats older era labels.
- Engine: `Anchor` (start song's vibe, era, genres) held for the whole queue across refills;
  `QueuePicker.fitsAnchor` (energy ±0.25/±0.35, same feel family on the strict step, ≤ 1 era
  step strict / 2 loose; free while steering calmer/livelier); same genre +15%, same era +10%.
  Steer ranges: Calmer −0.05..−0.20 energy or 5–20% slower; More energy the reverse; Same vibe
  ±0.08 energy, ±8% tempo, similarity ≥ 0.7. `NO_REPEAT_MS` 4 days excluded from engine picks.
- Debug endpoints: `/langaudit?mood=GYM|q=…`, `/train`.
- S24 (test copy, Hindi High, Punjabi Medium, English Off, after one training round): Gym station
  40/40 Hindi/Punjabi; Kesariya → 10 romantic (E 0.32–0.48); Brown Munde → 10 party/energetic
  (E 0.79–0.93); Mango Shake → 20 energetic (E 0.81–0.95), all Hindi/Punjabi, no repeats.
- Tests: `EngineRulesTest` (+ existing); 210 unit tests pass.

## 2026-11-27 — 9.1.0 (106) podcasts: Home row, Podcasts page, follow shows, playback from feeds, resume, podcast-only autoplay; double-tap seek; Edit Home drag
- Podcast playback was broken (episodes went to the song YouTube matcher, which rejected them, and
  the queue moved on to a song). Now `SongPlayer.resolveStreamUrl` resolves `episode:` via
  `playback/PodcastFeed`: Apple's public podcast directory (itunes.apple.com/search) → the show's
  RSS feed → episode matched by title (exact, else ≥ 0.8 word overlap) → enclosure audio played
  by ExoPlayer. Feed episode lists cached a day (cacheDir/podcast_feeds), memory cap 20 feeds.
  Fallback for feed-less (Spotify-only) shows: YouTube Music `FILTER_EPISODE` (new in innertube)
  then video search, matched by `PodcastMatch`. Verified: TRS हिंदी episode played (90 min).
- Spotify podcast REST (search, show, episodes) answers 429 "Rate limited": `searchPodcasts` now
  parses podcasts/episodes from `searchDesktop` GQL first; `getShow`/`getShowEpisodes` fall back
  to the search by show name. Episode `SongsModel` now carries `durationMs`.
- `data/local/Podcasts`: popular today (search per language, interleaved, daily cache), followed
  shows, per-episode progress (≤ 100, 30 days; saved from `SongPlayer.savePosition`, resumed in
  `startStream`), `continueListening`, `topShows`, `nextAfter` (same show's next episodes, skipping
  finished; else new from followed). `Recommender.next` returns podcast-only next for episodes.
- UI: `PodcastsScreen` (route `podcasts`: search, Your podcasts, New from your podcasts, Continue
  listening, Popular today), `PodcastPickerScreen` (`podcastpicker`, follow like artists),
  `PodcastsHomeSection` (Home key `podcasts`), Follow + progress on `ShowScreen`,
  `PodcastHistoryBlock` in History. Search: shows mixed into results (named show first), Podcasts
  chip always shown (last), episodes labelled "Episode", slimmer search pill (46 dp), hint
  "Songs, artists or podcasts". Steer row hidden while an episode plays.
- Player: double-tap left/right third = −/+10 s (`SongPlayer.skipBy`), YouTube-style
  `ui/components/SeekRipple` (adds up on repeated taps); middle still likes.
- Edit Home: drag-and-drop by handle (`key(section)` so one drag moves several places), list
  height capped so Done stays visible.
- Tests: `PodcastsTest`, `PodcastMatchTest`, `PodcastFeedTest`, `PodcastNextTest`; 212 unit tests
  pass; 4/4 on-phone checks pass.

## 2026-11-27 — 9.0.0 (105) offline lists and search, Downloads page, 24 h history, Home order, problem reports, radio-style picks, share posters
- Offline: `data/local/OfflineLists` keeps each playlist/album song list + header (files in
  `filesDir/offline_lists`, ≤ 300 lists) when it loads; with no internet (offline mode or no
  network) `AppRepository.providePlaylistSongs/providePlaylist/provideAlbumSongs` answer from it,
  showing only downloaded songs; `OfflineNote` strip on Playlist/Album/Search. `SearchViewModel`
  searches downloads offline (`OfflineLists.search`: every word in title/artist/album).
- Downloads page: Play (in order shown), Shuffle (`smartShuffled`), search, All/Liked, sort
  (recent by file time / title / artist; `ui/screens/DownloadsView`), total size, "Remove all"
  behind a ⋯ menu with confirmation. Tapping a row plays the shown list from there.
- History: `HISTORY_KEEP_MS` 24 h; `getListeningHistory` hides older entries, `pruneListeningHistory`
  deletes them at app start (and every add rewrites without them). Taste/recommendations live in
  `RecoDb` and are unaffected; Wrapped/Replay stats now cover the last day only.
- Home: `HomeSections.order` (saved, `normalise` appends new sections), Aaj ka Aalap pinned first and
  always shown; Edit Home has ▲/▼ per section and Reset order. `HomeScreen` renders in that order.
- Problem reports: `CrashReport` keeps the last 10 reports (`files/crash/<time>_<kind>.txt`) with
  Aalap's own last 400 log lines (logcat --pid, ≤ 2 s, secrets/emails masked by `scrub`), and at
  start reads `ApplicationExitInfo` (API 30+) for freezes (ANR traces) and native crashes. Shared
  as one file via FileProvider; Settings row "Problem reports (N)"; Self-check "App stability".
  Verified on the S24 with `am crash`: report saved with phone, error and 400 log lines.
- Recommendations: see docs/recommendation/README (Radio rules). `flowOk` strict rejects unknown
  energy+tempo; `PickState.after` keeps the last known pace; picker stages; liked cap in the
  fallback stages; `QueueEngine.chain` adds mood-station candidates.
- Share: `ShareCards.listCard/artistCard/tasteCard`, `ui/share/SharePosters` — playlists, albums
  (new share button), artists and the Blend invite are image cards with the old message (link or
  Aalap code) as the caption.
- Tests: `OfflineAndHomeTest`, `CrashScrubTest`, `FlowRuleTest` radio rules; 205 unit tests pass;
  4/4 on-phone `ScreenChecksTest` pass (S24, Android 17).
- Performance: no background work added; offline lists are a file write per list load; mood
  stations only when the suggestions run short (cached daily); history prune once per start.

## 2026-11-23 — 8.16.0 (104) self-check, Release Radar, cover colours, haptics, lyrics, caches
- Steer follows the queue: `PlayContext.choseFromList/playingList` also clear it, and
  `CurrentSongState.updateQueue` clears it when the new queue shares no song with the last one
  (any path that starts new music: search, album, mood, Home). Skips, engine appends,
  `repickAhead` and reorders keep songs, so they keep the steer.
- Lossless hidden: `SettingsPref.LOSSLESS_OFFERED = false`; `readQ` maps a saved LOSSLESS to
  HIGH without rewriting the pref, `offeredQualities` drives Settings and the download chooser,
  `Downloads.lossless()` returns at once. Flip the flag to bring it back untouched.
- Caches: `cappedSet()`; `SongPlayer` waitedFor/chosenMatch/matchedVideoIds/
  spotifyMetadataRepaired, `PlaybackService.recommendedIds`, `SongVideo.cache`, `Palette.cache`,
  `VibeStore.artists` are now capped (all registries in SongPlayer already were).
- Self-check: `ui/screens/SelfCheckScreen.kt` (`SelfCheck`, route `selfcheck`, Profile row):
  internet, catalog search, JioSaavn, YouTube search (no WebView), Gaana, storage, background
  restriction, notifications; runs only when opened / "Check again"; neutral source names.
- Cover colours: `Palette.readableTint` (luminance ≤ 0.30, hue kept); swatch fallbacks so a
  cover with no muted/dark-vibrant tone no longer keeps the last song's colour; player
  background (3-stop) and mini player tint animate (700/600 ms).
- Haptics: `ui/components/Tap.kt` `springyClick` (press scale spring + View haptic, follows the
  system touch-vibration setting) on player prev/next, like (player + mini) and steer chips.
- Lyrics: manual scroll pauses following, "Back to now" chip or 6 s idle resumes; screen kept
  on while lyrics are open and playing; ticker 1 s while paused (was 250 ms always).
- Release Radar: `data/recommendation/ReleaseRadar.kt` — weekly (Friday) from the "New from
  your artists" releases (`Api.releaseWithSongs`), last 8 weeks (a year if under 8 songs),
  singles ≤ 2 songs, albums their title song, ≤ 3 per artist, 30 max; cached in prefs
  `release_radar`; card at the top of the "New from your artists" Home section.
- Tests: `PolishLogicTest` (radar week/pick, tint, self-check summary, cappedSet); 198 unit
  tests pass. New instrumented UI checks `androidTest/.../ui/ScreenChecksTest.kt` (download
  chooser, springy click, Home sections dialog) — run with `:app:connectedDebugAndroidTest`;
  4/4 pass on the S24 (Android 16 needs Espresso 3.7 / runner 1.7, test-only deps).
- Performance: no new background work; Release Radar costs ≤ 16 album requests once a week,
  self-check only when opened; lyrics paused ticker 4× lighter.

## 2026-11-22 — 8.15.0 (103) steer buttons, tempo ahead, pick score, stations for you, offline picks
- Steer: `engine/Steer` (CALMER, ENERGY, SAME, NEW) in `PlayContext.steerState` (1 h, cleared
  by `chose`); `QueuePicker.pick(steer)` narrows to `steerFits` (energy ±0.05 or tempo ±3% in
  that direction; same feel ≥ 0.7 + strict pace; never finished and not liked) when ≥ 2 fit;
  Calmer/Energy anchor the pace gate on the song before instead of the session.
  `SmartPlay.steer/repickAhead` drop the engine's queued picks and refill. Player: `SteerRow`.
- Tempo ahead: `di/TempoAhead` — 20 s into a song, the song queued after it, if never measured,
  is decoded from its saved start (`SongPlayer.introSource`: first 1 MB via the media cache;
  MediaExtractor + MediaCodec, 4–29 s) and measured with `AudioFeatures`; if it fails the
  looser pace step after the current song and is an engine pick, `repickAhead`. HLS skipped.
- Pick score: `PickScore` (per day, 28 days) records each engine pick's outcome when the next
  song starts (`QueueEngine.onPlay`: finished / skipped in 30 s / liked); Profile shows this
  week vs last (`PickScoreSection`, from 5 picks).
- Stations for you (Home, under Mood stations): your two favourite artists ("X & friends" =
  `playWithRadio` from your most-played song of theirs), "New <lang>" and "90s <lang>" for your
  top two languages (`Discover.stationMix`: playlist search, language filter, rerank, daily
  cache; `AalapRadio.freshFirst` by station id).
- Offline: `QueueEngine.chain` skips online sources (no waits) and picks only from downloads,
  with session/pace/taste scoring (the "nobody suggested it" filter is off offline; the
  language rule is off when there are under 30 downloads).
- Tests: `FlowRuleTest` (steer), all app/innertube/spotify tests pass.
- S24 (debug copy, screen off): tempo ahead measured the next song (140 bpm) in 3.8 s wall time;
  steady playback 4.4% of a core (release 8.12 baseline 6.9%); a minute with a song change
  and a tempo check 16.4%.
- Steer: `steerLeans` added as a middle step (when < 2 songs clearly go that way, drop the ones
  whose best-guess energy goes the other way). On the S24 "Calmer" re-planned 6 picks; two of
  them ("Cheques", "Amplifier") were guessed low-energy from weak tags: steering is only as good
  as the energy data, which tempo-ahead measuring improves song by song.
- S24: Stations for you showed "<artist> & friends" ×2, "New <lang>", "90s <lang>"; "New Tamil"
  played (87 of 90 kept in Tamil). Download chooser "Data saver" → 12/12 at JioSaavn 96 kbps
  (3 YouTube). Offline mode on → `/queue` gave 6 downloaded Hindi songs in 0.9 s, energies
  0.20–0.52 after "Tum Hi Ho". Settings search "offline mode" jumped to Offline, keyboard closed.
  The score card wasn't seen (needs 5 engine picks).

## 2026-11-19 — 8.14.0 (102) radio in your languages, pace rule, mid-song recovery
- Mood stations: `Discover.moodMix` searches the mood's playlists per language
  (`radioLanguages`: the Settings language mix, else the languages you finish, up to 3,
  shares ≥ 12%; Focus has none; `queryFor` swaps "hindi/bollywood/indian" or prefixes the
  language), then drops songs known to be in another language (kept if < 12 remain). Cache key
  includes the languages. `AalapRadio.freshFirst`: songs the station served (first 10 per
  start, 7 days, ≤ 300) or that you played in 3 days go last; used by Home, voice and MoodScreen.
- Pace: `QueuePicker.flowOk` is a gate, not a nudge: energy within 0.22 of the song before
  and 0.30 of the session, tempo within 12% (half/double time allowed); loosens to
  0.32/0.40/20%, then off, when fewer than 6 candidates pass (liked songs over their 35%
  share don't count towards that). Tempo-jump penalty ×0.85 → ×0.6. Tests `FlowRuleTest`;
  scenario report: big energy jumps 4% → 0%, average change 0.11 → 0.08, all scenarios pass.
- Tempo measuring: no longer switched off in the background; each song is measured once
  (`AudioAnalysis.isMeasured` → `wanted()`), so replays cost nothing. When audio is offloaded
  the tap doesn't run at all.
- Mid-song recovery: a broken stream (IO error) waits 0.6 s (was 3 s) and gets a fresh link
  from the same source first (`resolveFromSource`, same recording → same position), then any
  source. A stream that broke within its first 30 s restarted at 0:00 (opening heard twice);
  it now resumes where it stopped.
- CPU (S24, debug copy, screen off): 9.3% of a core on a new song with offload on (release
  baseline before: 6.9%); the first minute after a fresh install (mood stations, Home) 45%.
- App switching (S24, debug copy, song playing): 12 switches to Chrome, Instagram, WhatsApp,
  Camera, recent apps and the notification shade. AudioFlinger track counters stayed at 0
  underruns and 0 flushes; no app took audio focus (only abandons); no offload switch mid-song.
  The earlier drop-outs match the mid-song offload switch (fixed in 8.13.0) and stream recovery
  (fixed here).

## 2026-11-15 — 8.13.0 (101) smooth playback on app/screen changes, artwork snap, live search, settings search
- `SongPlayer.applyOffload`: switching audio offload rebuilds the audio sink (a short drop-out).
  It ran on every foreground/background change (screen on/off, notification, leaving Aalap),
  mid-song. Now it's skipped when unchanged and, while a song plays, deferred
  (`offloadPending`) to the next gapless transition, a pause/stop (`onIsPlayingChanged(false)`)
  or a new player. Offload still reaches background playback from the next song.
- PlayerScreen artwork pager: fast skips cancelled the slide and left it between two pages
  (two covers). The sync now also treats a non-zero `currentPageOffsetFraction` as "off",
  slides for jumps of ≤1, and snaps exactly in `finally` when a slide is cut short.
- Search: `Api.searchEverything` emits songs/albums/artists first, podcasts after (they used
  to hold everything back); `SearchViewModel` keeps the last results instead of a Loading
  state on every letter.
- Settings: search field pinned at the top (`SETTINGS_INDEX`, every word must match title,
  section or keywords); a result jumps to its section (`LocalSettingAnchors`), opening
  Advanced when needed.
- Checked on the S24 (debug copy): home/back, screen off/on while playing → no offload switch
  and no audio restart logged; the deferred switch applied on the next song. 5 and 8 rapid
  Next taps → one cover, settled. Search "tumsehi" letter by letter → results with the
  keyboard open, no search key. Settings search "dark" → Theme → jumps to Appearance
  (keyboard now closes on pick).

## 2026-11-14 — 8.12.0 (100) downloads try every source, three rounds; quality chooser
- `Downloads.downloadToFile`: lossless FLAC (always, when a Spotify id exists) → JioSaavn
  (25 s) → YouTube with video uploads allowed (`resolveYtPlayback(allowVideos = true)`, new
  default-false param) → Gaana (new: HLS joined into .ts / .mp4 with init piece; encrypted
  skipped) → JioSaavn `relaxed` → Soulseek (only if enabled). Source toggles no longer gate
  downloads. Files under 200 KB are rejected.
- `downloadSong`: up to 3 rounds (pauses 8 s, 30 s) before failing; YouTube lookups one at a
  time (`youTubeSlot`), 3 songs at once overall as before. No per-attempt toast; a single
  song shows one message after the last round, a playlist one summary at the end (`quiet`).
- Note: lossless first means FLAC (~25–40 MB per song) whenever a mirror has it, whatever the
  download-quality setting (your choice, 14 Nov: best quality over file size).
- Download chooser (`ui/components/DownloadChooser.kt`): before a song or list downloads, a
  sheet with Best (FLAC) / High 320 / Normal 160 / Data saver 96, each with an estimated size
  (avg kbps × length; 3½ min when unknown), a size bar, free space (`StatFs`) and a "not enough
  space" state; "Only on Wi-Fi" and "Remember my choice" (prefs `downloads/ask_quality`,
  undo in Settings → "Ask before downloading"). The pick is saved as the download quality and
  passed through `downloadSong/downloadAll(quality)`. Replaces `ConfirmDownloadAllDialog`'s
  body; also on the player menu, player Download button and song menu. Auto-download of liked
  songs uses the saved quality without asking.
- Chain per quality: lossless first only for Best; JioSaavn capped at the picked bitrate
  (`JioSaavnSource.resolve(maxKbps)`); YouTube at the picked quality; if a smaller quality
  finds nothing anywhere, lossless is tried last (a FLAC beats no song).
- Checked on the S24 (debug copy): single song (JioSaavn 320, 11.8 MB) and the 12-song album
  "Aashiqui 2" as Best: 12/12 saved in ~40 s, 9 JioSaavn 320 + 3 YouTube (JioSaavn had no
  match), no messages. Lossless found no Tidal match for any of the 13 (mirrors to check).
  A song from Quick picks had no length, so its estimate used the 3½-minute default.
- Lossless: `pickTidalHit` now compares titles without "(From …)", "- From …", "(feat. …)"
  (`baseTitle`), keeps the version guard (`SongVersion.same`), accepts an artist name that
  contains the other; one retry after 2.5 s on "Too many requests"; search failures are logged.
  Test `filmSongTitlesWithFromMatch`. On the S24 (14 Nov) every lossless search still failed on
  the servers' side: tidal.anandserver.cfd HTTP 500 "Too many requests" (also from the Mac),
  tidal.kanjijewels.com HTTP 401 for the shared key. Only the SpotiFLAC verified backend is
  left untested.
- SpotiFLAC check: `verify.spotbye.qzz.io/bootstrap` now 301-redirects to the owner's Patreon
  page (14 Nov), so the free check is gone; a "Get lossless" card was tried and removed. The
  check screen's status text now sits on a dark card (it was invisible on the white page), the
  page loads only once its web view exists, and page loads/errors are logged.
- Unit tests pass.

## 2026-11-12 (3) — 8.11.0 (99) pages opened from the player stack over it
- 8.10.0 popped the player dialog when a composable page opened and re-opened it when that page
  was destroyed, so back showed Home + mini player for the length of the pop transition.
- Now `PlayerReturn.open` navigates to a dialog route `overplayer/{inner}` (inner = the normal
  route, encoded). Dialog entries stack, so the player dialog stays open underneath (as the
  queue already did). `PageLayer` (SheetLayer.kt) slides it in from the right and, on back,
  off to the right before popping. The 8.10.0 lifecycle re-open and `takeInstant` are removed.
- Deeper pages opened from that layer (e.g. artist → album) are normal pages and leave the player,
  as before 8.10.0.
- Checked on the S24 (debug copy): back from the artist page shows the player directly.

## 2026-11-12 (2) — 8.10.0 (98) player spacing, back returns to the player
- PlayerScreen: the info/progress/controls block lost its fixed `height(300.dp)` +
  50 dp bottom padding (now wraps, `spacedBy(4.dp)`); slider top padding 20 → 8 dp, PlayerInfo
  vertical 10 → 2 dp, PlayerFull vertical 20 → 8 dp, cover inset 20 → 16/8 dp. The weighted
  cover takes the freed height (S24: ~210 dp → ~318 dp wide).
- `ui/navigation/PlayerReturn`: pages opened from the player (artist ×3 paths, album, Sound)
  go through `PlayerReturn.open`; when that entry is destroyed (back / pull-down) the player
  is reopened in place (`PlayerReturn.takeInstant()` starts `SheetLayer` open, no slide-up).
  Skipped on activity finish/rotation; a bottom-tab tap cancels it.
- Checked on the S24 (debug copy): cover size and gaps; back from artist and from album both
  land on the player. Unit tests pass.

## 2026-11-12 — 8.9.0 (97) UI ease-of-use pass
- Profile split: `SettingsScreen` (route `settings`) keeps header, tiles, update, connected
  services, taste, battery tip, plus a "Settings" row; every setting moved unchanged to new
  `AppSettingsScreen` (route `appsettings`). No preference keys changed.
- `components/BottomClearance` (200 dp) used by every scrolling page that had 100–190 dp, so
  the last row clears the mini player + tab bar.
- Home: "Recently played" moved under Continue/Last week; each section can be hidden
  (`data/preferences/HomeSections`, file `home_sections`, all visible by default; "Edit Home"
  at the bottom of Home and a "Home" group in Settings).
- Quick picks: "See all N" expands to a plain list; long-press opens `WhyThisSongDialog`
  (reasons in plain words + "Less like this" = `Feedback.Kind.LESS`, the existing song-menu path).
- Player: `PlayerQuickActions` row (Add to playlist → `SavedInSheet`, Artist → `goToArtist`,
  Download → `Downloads.downloadSong`); removing a download stays in the ⋮ menu.
- Welcome: name + email stay required (Blend and the per-user library need an identity; a
  "Skip for now" was tried and dropped). Profile shows "Add your name and email" only for
  older installs with no email, reopening Welcome and returning to Profile.
- Library: "Recently played" (6, `HomeMixes.recentlyPlayed`) on All when fewer than 4
  playlists/albums; cover placeholders; "Nothing here yet" no longer shown on All.
- Player quick-action labels shortened (Playlist / Artist / Download → Saved).
- Tests: app/innertube/spotify unit tests pass. Checked on the S24 with the debug copy
  (Home order, See all, Why this song + Less, player buttons, Profile/Settings,
  Library); "Edit Home" not tried on the phone.
- Performance: no background or per-song work added; Home reads one small prefs file once.

## 2026-11-11 (5) — 8.8.2 (96) automatic language: queue stays in the seed's language
- Found on the S24 (history): after "Daayre" (Hindi) the queue played 8 Telugu/Tamil songs
  (several sung by Arijit Singh / Armaan Malik / Javed Ali). Cause (older than 8.6.0): with no
  language mix, candidates with a world score (`global > 0`) were never language-checked, and
  many South songs had no language (0.5 = neutral).
- `QueueEngine`: `queueLang` = language of the chosen song (anchor ?: seed), else the
  session's when ≥ 60%; candidates whose known language differs are dropped
  (`LanguageGuess.same`, Hindi = Urdu). When < 8 same-language candidates, a same-language
  `languageRadio` starts and joins later picks. Mix chosen → unchanged behaviour.
- `LanguageGuess`: `labelled()` ("(Telugu)", "- Tamil Version"), `script()` (+Kannada,
  Malayalam, Bengali), South-only artists by language with a "also sings Hindi" exclusion list
  (any listed artist), Telugu/Tamil title words. `VibeStore.language`: Saavn → label → script
  → artist DB → ofArtist → words.
- Tests: LanguageArtistTest (the 9 songs from the S24 history are South; 25 Hindi songs incl.
  "Chaleya", "Jai Ho", "Srivalli (Hindi)" stay Hindi); all 175 pass. Device (debug copy,
  QueueEndpoint): after "Daayre" 8/8 Hindi, energy 0.30–0.50 (seed 0.48); after "Neeve" 6/6
  Telugu. Not checked with the user's own history.

## 2026-11-11 (4) — 8.8.1 (95) battery tip card
- `SettingsScreen.BatteryTip`: Surface card (as Your taste), icon, "Turn off Dolby Atmos" opens
  `AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL` (on Samsung: soundalive
  SoundAliveMainActivity, Dolby Atmos first; verified on the S24), falling back to
  ACTION_SOUND_SETTINGS. "Not now" hides 14 days (prefs `battery_tip`). `LowPowerAudio.blocked`
  rechecked on ON_RESUME so the card goes once Dolby is off. Checked on device with the debug
  copy (removed after).

## 2026-11-11 (3) — 8.8.0 (94) player page: progress no longer recomposes the whole screen
- Measured on the S24 (release 8.7.0), screen off, playing: Aalap ~6.9% of one core over 90 s
  (ExoPlayer 2.9%, HwBinder 2.1%, main 0.9%), battery 36.3 → 35.7 °C. Was ~20% on 8.5.1.
- Player page open (8.6.0): ~33% of one core (RenderThread 18%, main 14.7%). Cause: `progress`
  was read at the top of PlayerScreen, so the 500 ms ticker recomposed the whole screen.
  Now `progressState` is read only in the new `ProgressBar` composable (slider + times), and
  the ticker runs at 1 Hz (CLAUDE.md: UI tickers ≤ 1 Hz). `SongPlayer.currentSource` /
  `currentQuality` are Compose state (they were refreshed only by those full recompositions).
- Tests: app 172 passed. Not yet re-measured on the device with the player open (phone locked).

## 2026-11-11 (2) — 8.7.0 (93) official-only YouTube home songs, quick picks per build
- Found on the S24 after updating to 8.6.0: quick picks had "The Romantic Station by Bruno
  Mars" (two-row card, watchEndpoint playlistId RD…) and a UGC re-upload. `YouTube.homeSongs`
  now drops items whose musicVideoType is not ATV/OMV (`isUserUpload`; items without a type are
  kept) and cards whose watchEndpoint playlistId starts with "RD" (radio). Other parsers
  (history, liked, charts) unchanged.
- `HomeMixes.quickPicks` stamp includes BuildConfig.VERSION_CODE so an update rebuilds the day's
  list once. "pav dharia" added to LanguageGuess.PUNJABI_ARTISTS.
- Verified on device with 8.6.0: in-app update offer (dialog, banner, chip), install over
  8.5.1, sharp official cover, no recording mismatch. Not measured: screen-off CPU (screen
  stayed on); player page visible ~33% of one core (RenderThread 18%, main 14.7%,
  ExoPlayer 2.5%). Tests: 178 passed.

## 2026-11-11 — 8.6.0 (92) heat, same-recording guard, language balance, quick picks 60/40
- Heat, measured on the S24 (release 8.5.1, playing): screen on ~17% of one core, screen off
  ~20% (MediaCodec 5.8%, ExoPlayer 3%, RenderThread 3.8%). Audio offload never engaged:
  APM "do not support offload in Dolby" (Dolby Atmos on). Nov 9 CPUTOP (bugreport): Aalap
  ~2%, audioserver ~3.2% of all cores over ~6 h. Changes: DefaultAudioTrackBufferSizeProvider
  1–2 s PCM; AudioAnalysis disabled while not visible; `LowPowerAudio.blocked()`
  (AudioManager.isOffloadedPlaybackSupported AAC 44.1k) → Profile tip. Not re-measured on a
  release build after the change (phone hot/locked).
- Same recording: `checkVersion()` on STATE_READY / preloaded transition compares
  player.duration with durationRegistry (`SongVersion.differentRecording`: >12 s and >10%,
  tested); mismatch → `wrongSource[song]` += source, re-resolve skipping it
  (`resolveStreamUrl` skip set for JioSaavn/YouTube/Gaana). Non-IO mid-play errors now try
  the next source at the same position before `onStreamFailed`. Not exercised on a device.
- Language: `LanguageGuess.ofArtist` (Punjabi-only singers; mixed ones left to titles) in
  VibeStore.language; QueuePicker "other-language" ×0.6 (×0.3 once 10% of picks) for a
  language under 10% of the session (not liked/habit). Tests added.
- Quick picks rewritten: 14 new (unheard, not liked; trending/YT home/fresh finds, reranked,
  shuffled per refresh, last 3 sets deprioritised) + 10 known (likes + most played), 3:2
  interleave; other-language new songs go last.
- Covers: `data/api/Covers.hd()` upgrades thumbnail URLs (Google `=w1080-h1080`, Spotify
  `ab67616d0000b273`, JioSaavn 500x500, ytimg hqdefault); used in Api track mapping
  (largest Spotify image), SongBridge.coverUri and PlayerScreen. CoversTest added.
- Profile audit (code trace): auto-download liked (OfflineState → AutoDownloader.maybeRun on
  network/manual/toggle, Wi-Fi only), Wi-Fi/mobile quality (currentStreamingQuality in
  SongPlayer), fast loading, Blend sync (start/pull/onSongStarted), follow my pace
  (RecentPace → Your Mix + voice mixes) all have live readers. No change needed.

## 2026-11-08 (2) — 8.5.1 (91) update download fallback, filling update banner
- github.com/<repo>/releases/download/... answered 504 (92-byte body) for every release
  (8.5.0 and 8.4.1, ~6 tries over several minutes, GitHub status "operational"); the API
  asset URL with `Accept: application/octet-stream` downloaded the full 14 MB.
  `Release.apiUrl` (asset "url", `isTrustedApi`: https, api.github.com,
  /repos/<repo>/releases/assets/, tested) is tried when the normal link fails. Signing checks
  unchanged. Verified on the S24: a test copy downloaded 8.5.0 while the normal link 504'd
  (then refused it as a different app id, as it must). Installed 8.4.1 still uses only the
  normal link, so it fails until GitHub recovers or the APK is installed from the browser.
- `ui/components/UpdateBanner` (moved from HomeScreen, also on Library): saffron box; while
  downloading/verifying a dim box that fills left-to-right (`drawBehind`, animated percent).
  Fill motion not caught on screen (download finished in under a second).

## 2026-11-08 — 8.5.0 (90) Android Auto tabs, up-next widget, SongRow, page cache, pull exit
- PlaybackService: root = 4 grid tabs (foryou/library/moods/radio) with content-style extras;
  mix/*, mood/*, radio/* folders built from HomeMixes/Discover. Car-only custom layout
  (`onPostConnect`, `setCustomLayout(controller, …)`): LESS / LIKE / MORE via SmartPlay.feedback.
  Not tested in a car or DHU.
- AalapWidgetQueue (widget_queue, 4×2): play/next, `WidgetState.upNext` (next two in queue),
  mix chips → ACTION_MIX → session command ACTION_PLAY_MIX → `playMix` (today/drive/liked).
  Rendered on the S24 debug copy; mix buttons not exercised.
- `ui/components/SongRow` used by Album/Playlist/Liked/Downloads (album keeps its own play
  path + openPlayerRequest; numbers on album rows).
- `PageCache` (3 h, 60 each, LRU) in front of Api.getArtistOverview / getAlbumSongs. Verified:
  second open of an artist page fully drawn within 0.4 s (first showed the loader).
- MyNavHost: `PullClose` timestamp from PullDownToClose → PullExit (slide down + fade) /
  PullEnter (fade) instead of the sideways pop; back keeps the sideways pop.
- Search: `text`/`filter` rememberSaveable (were lost returning from artist/album);
  `artistTop` cleared when the query moves away from that artist.
- Lyrics-on-cover was built and removed on request (not shipped).

## 2026-11-07 (3) — 8.4.1 (89) mini title, queue pull, sheet cover count
- Mini player title: AnimatedContent slide → Crossfade(220 ms).
- swipeDownToDismiss: a pointer watcher springs the offset back when the finger lifts without
  a fling reaching the nested-scroll connection (queue stuck slightly lowered).
- SheetCover: `open` count (shown = open > 0) instead of a flag the queue cleared under the
  open player; `color` lets the queue paint its own colour in the bottom strip.
- Queue: Signature item. pressSquish on HomeChip and LibraryTile.
- Verified on the S24 (debug copy): slow partial pulls spring back, full pull closes, player
  bottom covered after the queue closes, signature shown.

## 2026-11-07 (2) — 8.4.0 (88) in-app update vs Play Protect
- Cause of "App not installed" (8.2.0 → 8.3.0 on the S24): logcat showed
  `INSTALL_FAILED_VERIFICATION_FAILURE` from Finsky VerifyApps: verdict 9 (unknown app) →
  "App scan recommended" (Scan app / Don't install app) → unanswered ~15 s → REJECT. With
  "Scan app": "This app looks safe" → Install → `Session installed` (verified on the S24).
  adb installs skip the verifier, which is why cable installs always worked.
- `AppUpdate.pendingVersion` set before `openInstaller`; `returned()` (MainActivity.onResume)
  sets `Install.Failed` with the Play Protect instructions when still on the old version.
  UpdateDialog mentions Scan app → Install; the Home banner shows Verifying/Failed text.
- Not fixable from the app: Play Protect's check is Android's. Fewer prompts would need the
  APK known to Google (Play Console / Android developer verification).

## 2026-11-07 — 8.3.0 (87) YouTube backup, search rank, playlist share, queue, downloads, motion, security
- Backup: `YouTube.playlistSongs` (VL + public chart playlists) and `YouTube.artistByName`
  (search with artist filter → browse). `Api.youTubeChart` maps the four Spotify chart ids to
  YT Top 100 India/Global; used when the catalog token or the playlist call fails.
  `Api.youTubeArtist` builds an `ArtistOverviewModel` (top songs + credited search hits, 16).
  `youTubeSongSearch` also returns the YT artist. Probed from JVM: charts 100/99 songs.
- `SearchRank` (tested): exact/starting title first, version words (cover, remix, lofi…)
  down unless in the query, stable on Spotify's order (searchDesktop has no playcount).
- `PlaylistShare` (tested): gzip+base64 code `AALAP-PLAYLIST:`; size limits; MainActivity
  ACTION_SEND imports into `AalapPlaylists`.
- Queue screen rewritten: theme colours (was hard-coded #121212), NowPlayingCard, numbered
  rows, time left, Shuffle/Clear, `animateItemPlacement`, lifted drag row.
- `Downloads.batch` + `BatchDownloadBar`; `downloads.wifi_only` (checked against
  `isActiveNetworkMetered`; refuses with a message, no background waiting).
- `CappedMap` (tested) for SongPlayer registries, PlaybackService maps, LyricsApi;
  `CurrentSongState.updateQueue` registers only new songs (was O(n²)).
- `Motion`: `pressSquish`, `kickOn`; tab kick, play/pause AnimatedContent with spin,
  mini player title roll. Interaction-only; nothing runs idle.
- Security: `AppUpdate.verify` also requires `OFFICIAL_SIGNER`; `genuine()` + Home warning;
  docs/SECURITY.md. Version chip always opens the update row.
- Hum/sing search not added: no public recognition API; paid ones need an in-app secret.

## 2026-11-06 — 8.2.0 (86) search artist line, artist share text
- `SearchSongRow` and recent song rows: `shortArtists(max = 1)` + ellipsis (two tags left
  "… & 2" with "more" wrapped out of sight on the S24).
- `ShareMessage.forArtist`: name + YouTube Music search link; the artist ⋯ Share uses it
  instead of an open.spotify.com address (backend names stay hidden).

## 2026-11-05 (2) — 8.1.0 (85) artist page and search artist card
- `Api.topUpTo16`: overview's 10 top tracks + a track search for the artist (credited only,
  title-deduped) to 16. `ArtistScreen` Popular is a `HorizontalPager` of 4-row pages, short
  last page padded to keep height; rows like Quick picks with `shortCount` plays (tested).
- About: `cleanBio` (HtmlCompat) + `splitLinks` (URLs → named buttons), 5 lines + Read more.
  Artist ⋯ = DropdownMenu (Artist radio, Share). Releases "Show all" encodes the name.
- Search: `artistTop` is the matched artist only (no overview fetch); card opens the artist
  page and records it in recents; that artist isn't repeated in the list.
- `ui/components/shortArtists` (tested) on album/playlist/search/liked/downloads/history/
  today/mood/queue/home rows, album header, player and mini player. Album row taps now
  raise `openPlayerRequest` (they called `SongPlayer.playSong` directly).
- `PlayerViewModel.goToArtist` gets a catalog token first (works without Spotify login).
- Verified on the S24 (debug copy, no login): search card → artist, recents, 16 songs over 4
  pages, Fans also like, Appears on → album, ⋯ menu, About buttons.

## 2026-11-05 — 8.0.0 (84) catalog without Spotify login, sign-in fixes, search artist top songs
- `SpotifyTokenProvider.ensureCatalogToken`: the user's token when `sp_dc` is set, else the
  signed-out web-player token (`SpotifyAuth.fetchAnonymousToken`, tracked by `anonymous`).
  Used in `Api` for public reads only (search, playlists/charts, artists, albums, shows,
  candidates, radio); library/likes/follows/account still use `ensureToken`, which never
  accepts the anonymous token. Probed from JVM first: anonymous token loaded "Top 50 -
  Global" and artist search.
- Spotify login: `fixSpotifyLoginLayout` used `WebView.height` (screen px) as CSS px, making
  the page ~2.6 screens tall; now `window.innerHeight` as min-height. Native bottom bar
  toggles `SIGNUP_URL`/`LOGIN_URL` in the same WebView (sign-up sets `sp_dc`). Google OAuth
  (`/o/oauth2`, `/signin/oauth`, `/gsi/`) from the Spotify flow is stopped
  (`setUpForSignIn(onGoogleButton)`) with a dialog explaining the emailed-code login; no UA
  spoofing. Welcome shrinks its header while the IME is visible.
- Search: `SearchViewModel.artistTop` (exact/near-exact artist name match, top 10 from
  `getArtistOverview`), `ArtistTopSongs` card plays via `playAll`.
- Song taps open the player: `PlayerViewModel.openPlayer()` from `playFromList`, `playAll`,
  `playWithRadio`, `playSongAt`, and `SearchViewModel.startRadioFromSong`; MyNavHost ignores
  it on Player and Queue (swipes, queue taps).
- Downloads: `Downloads.unseen` (prefs `downloads_unseen`, read once at start), dot on the
  Home chip and Library tile, cleared by opening Downloads. Player menu polls progress every
  300 ms only while open and downloading; `DownloadBar` in both menus.
- Player menu: dismiss while on Sleep timer / Alternative stream returns to the menu
  (`sheetState.show()`), plus a back arrow.
- Home `UpdateBanner` from `AppUpdate.knownRelease` (cached, no network), re-read when
  `launchOffer` changes.

## 2026-11-03 (6) — 7.14.0 (83) scrolling song menus, Quick picks menu, new-account Library
- `PlayerOptionsSheet` and `SongOptionsSheet` columns get `verticalScroll`; `PlayerMenuRow`
  vertical padding 14 → 11 dp. On the S24 the bottom rows were cut off before.
- `QuickPicksSection` takes `navController` and opens `SongOptionsSheet` from a ⋮ button.
  Verified on the S24 (release build): menu opens with all rows reachable.
- `ArtistPicker.albumsFromFavourites` falls back to `trending(…, 8)` artists when there are
  no plays or follows (empty results still aren't cached). Library All shows the artists
  section (Add artists) even when empty, and trending playlists while there are no own
  entries. Not verified with a real new account. Tests: unit tests pass.

## 2026-11-03 (5) — 7.13.0 (82) update offered on opening; reminder check always fresh
- `UpdatePrompt` (activity root) → `AppUpdate.checkAtLaunch`: once per process, only when
  onboarded; fresh unless asked < 1 h ago; `launchOffer` → shared `UpdateDialog`. After Later
  the same version waits 24 h (`offered`/`offered_at`, `shouldRemind(every=)` tested). Verified
  on the S24 with a 7.11.9 test build (GitHub latest 7.12.0): the dialog showed on opening, and
  after Later + reopen it didn't show; the Home chip read "v7.11.9 · Update". Then 7.13.0 was
  installed over it with `adb install -r` (same versionCode 82).
- `remindIfDue` used `check(app)`, which returns the remembered answer for 6 h. On the S24
  (7.11.0, answer from 13:18 saying 7.11.0 was latest), a forced sync job at 13:29 found
  "up to date" and then set `asked_at`, so 7.12.0, published at 13:28, would only have been
  reminded a day later. Now it uses `check(app, force = true)`; the 24 h `asked_at` gate still
  limits it to one GitHub request a day. Ships with the next release; 7.11.0 and 7.12.0 phones
  get the reminder up to ~30 h after a release instead of ~24 h.

## 2026-11-03 (4) — 7.12.0 (81) sheet bottom gap
- 7.11.0 on the S24 FE: the sheet window was at the top (`frame=[0,0][1080,2205]`) but still
  2205 px tall. Cause, from Compose UI 1.6.8 bytecode: `DialogLayout.internalOnMeasure` measures
  with `screenHeightDp` (screen minus bars), and `internalOnLayout` calls
  `window.setLayout(measuredW, measuredH)` on every layout, so the window can't be made taller
  from outside without fighting it. A Compose BOM upgrade would fix it, but it's too big for
  this. Instead, `SheetCover.shown` (true once the sheet has finished opening, false as soon
  as it starts closing) paints `ImmersiveBackground`, the player's bottom gradient colour,
  over the activity, so the 135 px under the window matches.

## 2026-11-03 (3) — 7.11.0 (80) update reminders
- `AppUpdate.remindIfDue` runs at the end of `LibrarySyncWorker` (existing hourly, network-
  constrained job: no new wake-ups). It asks GitHub at most once per 24 h (`asked_at`), and
  `shouldRemind` (tested) notifies the first time a version is seen, then every 3 days. The
  "updates" channel is IMPORTANCE_DEFAULT. A tap sends `ACTION_OPEN_UPDATE` → `openRequest` →
  MyNavHost opens Settings → `AppUpdateRow` shows the Update now dialog. Starting a download
  cancels the notification.
- Home chip: `knownNewer` reads the remembered answer only (no network) → "v7.x · Update",
  and a tap opens Profile.
- Sheet window (player/queue): Compose's dialog window was 1080x2205 of 2340 px on the S24
  FE (`dumpsys window`), kept clear of the system bars, so 7.10.0 hid the status icons but
  left a dark band above and the page below showing. API 30+: `fitInsetsTypes = 0`, gravity
  TOP; content already pads (`statusBarsIgnoringVisibility`, `navigationBarsPadding`). API <30
  unchanged (not testable here).
- Tests 167/167. Not yet seen on a phone: the notification itself needs a newer published
  release than the installed one.

## 2026-11-03 (2) — 7.10.0 (79) full-screen player, update prompt
- **Player/queue full screen:** `SheetLayer` sets `setDecorFitsSystemWindows(false)` on the sheet
  dialog window and hides `statusBars` while open (`BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`),
  showing them again as it closes; the activity window is untouched, so other pages keep the
  status bar. Player/Queue pad with `statusBarsIgnoringVisibility`, so the layout doesn't jump
  under the camera when the bar is hidden or swiped in.
- **Update row:** tap = forced check, then a toast ("up to date" / "couldn't check") or an
  `AlertDialog` "Aalap X is available · Update now / Later"; no prompt while downloading.

## 2026-11-03 — 7.9.0 (78) full screen, font fit, in-app updates
- **Grey strip at the top:** `Theme.Aalap` (post-splash theme, parent Theme.Material.Light)
  didn't set `statusBarColor`, so the platform default `#757575` was drawn by the DecorView's
  `statusBarBackground` (measured 117,117,117 over a 16,11,28 page; Samsung Settings showed
  none). Fixed in `values/themes.xml` + new `values-v29` (transparent bars, no contrast
  enforcement), plus `enableEdgeToEdge(SystemBarStyle.auto(TRANSPARENT, TRANSPARENT))`.
  Verified on the S24 FE: status bar pixel = page colour on Home, Search, Library.
- **Font fit:** `FontFit` clamps the phone's font scale to 0.85–1.3 via `LocalDensity` in
  `AalapTheme` (tested). Not verified at extreme scales on a phone (changing the system font
  size is the user's setting). Fixed-width rows → `weight(1f)` (`LikedSongsAlbum`).
- **In-app updates (`AppUpdate`):** Profile reads GitHub `releases/latest` (≤ every 6 h, only
  while Profile is open; 404 = no release = up to date). Only `https://github.com/<repo>/releases/…`
  links and an asset named `Aalap-<version>.apk` are accepted (tested). Tap → download to
  `cacheDir/update` → `verify`: same package, higher versionCode, identical signing-cert
  SHA-256 set → FileProvider → Android installer (`REQUEST_INSTALL_PACKAGES`; first time
  opens "Install unknown apps"). Publish with `scripts/publish-release.sh` (GITHUB_TOKEN).
  Download/verify/install not exercised end to end yet: it needs a newer published release.
- Version chip on Home made smaller (9 sp). Tests 158/158. Idle (paused, background, S24 FE):
  10 ticks / 60 s = 0.17% CPU.

## 2026-11-02 (2) — 7.8.0 (77) YouTube-only songs, failover speed, Search re-tap, version chip
- **Root cause (OPPO CPH2797, mobile data):** Shadow Fight soundtracks (YouTube only; JioSaavn
  and Gaana correctly had no match) never played. Trail on the phone: ANDROID_MUSIC
  LOGIN_REQUIRED "confirm you're not a bot" was treated as an age limit, which dropped the
  signature timestamp and NewPipe extraction for every fallback client; ANDROID_VR links were
  403; IOS/IOS_RECENT/ANDROID answered OK with signatureCipher links → `no-link`. Then 15 s
  lossless + 12 s loose JioSaavn ran in sequence (22–27 s of "loading").
- **Fixes:** `YouTubeAnswers.isBotCheck` (bot check ≠ age limit; tested); `ClientMemory`
  skips fallback clients refused (LOGIN_REQUIRED / HTTP 403) in the last 15 min, never the last
  client (tested); link check `callTimeout` 1.5 s (timeout = accept, as IO errors already
  did); last resorts run in parallel within 10 s.
- **Always-on trail:** `adb logcat -s AalapSource` prints per song each client with ms since
  start and the result, plus "playing from <source> after N ms" (Log.w survives R8).
- **Measured on the OPPO (release build, real data):** before: song never started. After:
  first song ~8 s (cold: player JS 2.5 s, iOS decode ~3.8 s), next songs 4.1–4.6 s; link check
  3.0 s → 0.5–0.85 s; VR skipped after the first refusal. Idle: paused in background 4 ticks /
  60 s ≈ 0.07% CPU (no new background work; everything added runs only during a song lookup).
- **UI:** Search tab re-tap / double tap → `SearchTabEvents.focus` → search field focused with
  keyboard (verified `mInputShown=true`); Home header shows `vVERSION_NAME` after the name.
- Tests 152/152. Not verified: other networks (the client that works can differ per IP),
  Wi-Fi, S24 FE with 7.8.0.

## 2026-11-02 — 7.6.1 (75) mini player width; 7.7.0 (76) one-tap sharing
- 7.6.1: `MiniPlayer` title row `width(260.dp)` → `weight(1f)`; at 360 dp wide (OPPO ColorOS,
  density 480) the play button was squeezed to ~26 dp. Verified on the OPPO: 144×144 px.
- 7.7.0: shares ran in the menu's `rememberCoroutineScope`; the profile sheet's "Share Aalap"
  called `onDismiss()` right away, so the first tap's 14 MB APK copy was cancelled when the
  sheet left (second tap found the cached copy). New `ui/share/ShareTask` (app-lifetime scope,
  one share at a time, `busy` flow, "Getting … ready" toast after 400 ms) used by
  `ShareApp.start` and `shareSongCard` (scope parameter removed); the player's share icon shows
  a spinner while busy; the profile sheet pre-copies the APK. Verified on the S24 FE after the
  update (stale copy): one tap → share sheet in 0.7 s; double tap on the player's share →
  one share sheet in 0.9 s.

## 2026-11-01 (6) — 7.6.0 (74) continue card, smart shuffle, skip memory, weekly Wrapped, per-output sound, backup
- **Continue card:** `HomeScreen.ContinueCard` shows while `SongPlayer.pendingResumeMs(query)`
  exists and `PlaybackSync.worthContinuing` (≥15 s in, not in the last 10 s). Verified: played
  to 0:18, paused, force-stopped, relaunched → "Continue listening · From 0:18"; tap resumed at
  18.4 s and the card went away. With a 0:00 resume point it correctly stays hidden.
- **Skip memory:** `engine/SkipMemory.tiredOf` replaces the 14-day `recentSkips` rule: two
  skips under 10 s within 90 days keep a song out for 90 days; finishing it later forgives
  earlier skips (behaviour change: a skip followed by a full play no longer excludes the song).
- **Smart shuffle:** `SmartShuffle.order` / `smartShuffled(context, songs)` (history: last 500
  plays) for Liked and playlist shuffle via `CurrentSongState.startShuffled(songs, order)`.
  Album shuffle unchanged. Not exercised on the phone (unit tests only).
- **Weekly Wrapped:** `ListeningPeriod` (Mon–Sun weeks, months); Wrapped chips This/Last week,
  This/Last month, comparison with the previous period; opens on last week when this week has
  <5 finished plays. `HomeScreen.LastWeekCard` on Mon/Tue only (not seen yet: tested on a Sunday).
  Verified on phone: week of 26 Oct, 439 min, 148 plays, "+330 minutes".
- **Per-output sound:** `SoundPref` keys `key@KIND:name` per output (phone = plain keys, so
  existing settings are the phone's; a new output starts from the phone's and copies them on
  first change). `AudioEffects.refreshOutput` on `AudioDeviceCallback` (no polling) and
  `SongPlayer.setOutput`. Verified only "Settings for This phone"; switching untested (no
  Bluetooth device connected).
- **Backup:** `data/local/Backup` = `UserVault.dump` of `UserVault.FILES + sound_prefs` +
  `RecoDb.exportRows` (all tables but `source_cache`; play ids dropped). Restore replaces the
  library prefs, adds DB rows (plays de-duplicated by user/song/time) and adopts the backup's
  user id into the current one. Verified: 6.4 MB file, 516 plays, 11,375 songs, no cookies;
  restore into the debug variant brought back 215 likes. The adopt-into-another-email path
  compiled but was not exercised (the test install ended up with the same email).
- Tests: `:app:testDebugUnitTest` 146/146 (16 new: SkipMemory, SmartShuffle,
  ListeningPeriod, worthContinuing, sound keys). Installed 73 → 74 with `adb install -r`; data kept.
- Performance: no background work added; Home cards read local prefs once per visit.

## 2026-11-01 (5) — 7.4.0 (72) compatibility/sign-in/output; 7.5.0 (73) timers; release process
- **Startup (ColorOS/Android 17):** not reproduced (no device/log). Same Android 17 on Samsung:
  cold start 0.92–0.99 s, no crash. Added `CrashReport` (installed first in
  `MyApplication.onCreate`) + Settings row to share it. See `docs/COMPATIBILITY.md`.
- **Lint (focused):** fixed API 28/29 calls in `FirestoreRest.signingSha1` and
  `SongPlayer.anyLatinTransliterator`; full lint crashes (Compose lint vs Kotlin 2.2 metadata).
- **Sign-in optional:** `ConnectServicesScreen` Start always enabled ("Start without signing
  in"), Spotify "Optional"; `MyNavHost` start route shows it only until passed once.
  `Api.searchEverything` → `youTubeSongSearch` (InnerTube FILTER_SONG → RecoDb → SongBridge)
  without Spotify or when Spotify search fails. Verified on a fresh debug install with no
  account: onboarding, Home (empty-state picks), search "kesariya", playback of Kesariya.
- **Output picker:** `audio/OutputDevices` (pure rules, tested) + `SongPlayer.setOutput`
  (`ExoPlayer.setPreferredAudioDevice`, applied to new players) + `OutputPicker` dialog with
  `AudioDeviceCallback` live list, Bluetooth settings, API 34 `MediaRouter2.showSystemOutputSwitcher`.
  Verified: dialog lists "This phone · Playing", system switcher opens. Not verified: Bluetooth,
  wired (none connected).
- **Debug variant:** `applicationIdSuffix ".debug"` so a fresh install can be tested beside the
  real app.
- **7.5.0 timers:** `SongPlayer.startPositionWatch` waits on `playerPlaying` while not playing;
  `PlaybackService` widget ticker waits on `playingState` and checks widgets every 10 s.
  Measured, paused in background (60 s, /proc ticks): before 1.0% (1 run), after 0.5% (2 runs).
  Regression checks after: pause/play/next/previous on the lock screen OK; automatic song
  changes kept happening with the screen off; crossfade vs cut after the change not verified.
- **Measured, not changed:** playing with the screen off, Lossless: 14–16% of a core steady,
  ~21% in a minute with a song change; ExoPlayer playback thread dominates (FLAC decoded on the
  CPU, no offload for FLAC on this phone). No same-settings baseline, so no claim either way.
  PSS while playing 176 MB (one sample).
- **Release process:** `scripts/release.sh` (tests, id, signer SHA-256 vs
  `scripts/release-signer.sha256`, versionCode > dist/, changelog entry, `--install` with
  `adb install -r`); `docs/RELEASING.md`. Verified: 7.3.0→7.4.0 and 7.4.0→7.5.0 updates kept
  first-install date, Liked 215 / Artists 84 / Plays 510, Lossless and crossfade 1 s; guards
  refused an unraised versionCode and a wrong signer.
- **Tests:** 130/130 (`OutputDevicesTest` 5 new).

## 2026-11-01 (4) — 7.3.0 (71): Gym Freaks radio; smooth cover bars measured
- **Decision:** keep current sources (owner, 2026-11-01); Phase 5 stays the assessment in
  `docs/PROVIDERS.md`. Gym Freaks uses the same sources as every other mood station.
- **Gym Freaks:** `Mood.GYM` ("gym workout" Spotify category), `Vibe.forMoodName("GYM")` =
  Energetic 0.8 + Party 0.2, `Craft.DHOKRA`, voice words (gym, gym freaks, lifting…; "workout"
  stays Energetic), morning/afternoon ordering, `AalapRadio.forMood` → `GymFit.order` on Home,
  Search (`MoodScreen`) and voice. `GymFit`: energy < 0.55 or < 95 bpm (unless ≥ 0.75 energy)
  left out unless fewer than 15 remain; unknown songs after known fits.
- **Device:** Search → Moods → Gym Freaks page listed workout songs; `aalap://play?q=gym`
  started the station in ~2 s ("Playing from Gym Freaks"), skips gave Highway to Hell, On My
  Way, Thunderstruck, Ignite. Cold start: Spotify 429s 4 → 1 (remaining: top artists, single
  request). Quick picks shown on Home.
- **Cover bars cost (settled 60 s, Home open, playing, `gfxinfo` + `/proc/<pid>/stat`):**
  still 3.7 fps / 14–19% of a core; 60 fps glide 63 fps / 67–69%; 25 fps glide 28 fps /
  49–53% (shipped). Paused: 0 frames / ~5%. RenderThread dominates (~15 ms CPU a frame, GPU
  3 ms): each frame repaints the whole window.
- **Owner chose brief motion:** glide `BeatBars.GLIDE_MS` (8 s, `glideBeats`) after each start,
  resume, song change or return to the screen, then ease to `HOLD` and stop. Device: in-app Play
  → ~30 fps for ~7 s, then ~1 fps; settled holding while playing 10 frames/10 s, 17% of a core
  (vs 49–53% continuous). A mid-song player swap (lossless upgrade) also restarts the glide.
- **Tests:** 125/125 (`GymFitTest` 8, 2 voice cases, `BeatBarsTest` +2).

## 2026-11-01 (3) — 7.1.0 / 7.2.0: notification + background, cover animation, picks, liked merge
- **Versions:** 7.1.0 (69) = playback fixes of (1)/(2) + Phase 4; 7.2.0 (70) = Phase 6.
  `CHANGELOG.md` has both entries; the build carries 7.2.0.
- **Phase 4 changes:**
  - `SongPlayer.audible` (Compose state from `onIsPlayingChanged`, incl. blend's incoming
    player, set on promotion, cleared on release): "sound is really coming out".
  - `CoverEqualizer` (`AppComponents.kt`): animates only while `audible` and STARTED; four
    `Animatable`s glide to new heights each beat, read in the Canvas draw lambda (draw-only
    invalidation). Tempo from `VibeStore.tempoOf` (stored `song_audio.bpm`, no new analysis);
    unmeasured songs use a neutral 600 ms pace. Pure rules in `ui/components/BeatBars.kt`.
  - Manifest: `androidx.media3.session.MediaButtonReceiver` (Play after the process is gone).
  - `PlaybackService`: recent root (`params.isRecent` → `NODE_RECENT` = last song) for
    Android's media-resumption controls.
  - Settings → Playback: `BackgroundPlaybackRow`, shown only when battery-optimised or
    background-restricted; opens app details settings (no special permission).
- **Phase 6 changes:**
  - `Api.HomeCache`: per-feed mutex, 60 s freshness, 20 s backoff after a failure, cleared by
    pull-to-refresh; `PlayerViewModel` no longer fetches unused Spotify top tracks.
  - `PicksStatus` (LOADING/READY/EMPTY/FAILED) + `retryQuickPicks`; `QuickPicksSection`
    shows a line and "Try again" instead of disappearing.
  - `YouTubeLibrary.mergeLiked`: also requires `SongVersion.same` (different takes kept).
- **Tests:** 115/115 (`BeatBarsTest` 6, `PicksStatusTest` 5, `LikedMergeTest` 8 new). The
  liked-merge test found the take bug before the fix.
- **Device (S24 FE, Android 17):** cover bars move while playing, overlay hidden and frames
  identical when paused from the system key; screen off (Dozing): playback continued, and
  pause / play / next / previous via the system media keys all worked; system now records
  `MediaButtonReceiver` as Aalap's receiver; cold start Spotify "Rate limited" errors 4 → 2
  before the backoff (after it: not measured, phone locked).
- **Not verified:** smooth-animation CPU cost; Home/picks on screen after the last build;
  true process death (no root; force-stop blocks media buttons); Android's resumption card;
  battery saver / Doze forcing (not changed: system settings); ColorOS (no device); Bluetooth
  and wired output (none connected).

## 2026-11-01 (2) — One source of truth for progress; crossfade, lossless and interruption fixes
- **Root causes (device: S24 FE, Android 17; settings: Lossless on Wi-Fi + cellular,
  crossfade 1 s, Fast loading on):**
  - The screen read the player's position whatever song it held, so during a skip the new
    title briefly showed the old song's time; the restore point could be saved against the
    wrong song; pauses from the notification/headset/car didn't save it.
  - Media items took title/artist/cover from mutable "now playing" fields; the crossfade set
    them early and tagged the incoming player with the outgoing song's id.
  - Lossless quick start tried YouTube only: a song YouTube rejected waited for the whole
    lossless lookup (15 s measured) and was skipped if that missed, though JioSaavn/Gaana had it.
  - Crossfade looked up the next song only in its last second; an end during that lookup was
    ignored and, if the lookup failed, playback stopped.
  - Mid-blend interruptions (focus loss, becoming noisy, transient suppression) paused only
    the primary player; the incoming one kept playing and the UI kept "playing".
  - At the end of a crossfade the old player was stopped before the session moved to the new
    one: the session showed STOPPED for ~0.5 s (lock screen, notification, AVRCP).
- **Changes:** new `playback/PlaybackSync.kt` (pure: shown-song progress, resume point,
  save guard) + `SongPlayer.progress()` used by `PlayerScreen` (one state, 500 ms tick, once
  while paused), `MiniPlayer`, `LyricsScreen`; `saveLastPosition(ctx, playingQuery, pos)` and
  `SongPlayer.savePosition()` from `onPlayWhenReadyChanged(false)` + the periodic tick;
  `buildMediaItem` metadata from the queue entry of its query; crossfade item tagged with
  the next song; `endedWhileCrossfading`; `preResolveForBlend` (URL only, ~30 s ahead);
  `cancelCrossfade` on non-user pause or suppression; session rebound before the old player
  stops; quick start via `resolveStreamUrl(allowLossless = false)`; Fast-loading LoadControl
  `(30 s, 600 s, 0.5 s, 2.5 s)` with size over time (≈13 MB cap) instead of time over size.
- **Tests:** `:app:testDebugUnitTest` 96/96 (incl. `PlaybackSyncTest`, 11). Release build
  installed over the previous one on the S24 FE; checked with `dumpsys media_session`, UI dumps
  (uiautomator) and `dumpsys audio`:
  - restore shows the resume point before playing (1:21 / 4:00, was 0:00 / 0:00); system
    Play key resumes at 81.3 s in ~1.3 s;
  - 3 skips: new song shows 0:00–0:01 at once, title = session title, 0.7–1.2 s tap → playing
    (was 1.2–1.8 s);
  - crossfade hand-overs (Uff Teri Adaa → Tum Mile, Oh Girl → Bebo): UI 0:02 at the switch;
    after the rebind fix no STOPPED between the two PLAYING states (was ~0.5 s STOPPED);
  - Google Assistant interruption: audio paused, resumed by itself after dismissal;
  - AAC and FLAC streams both played (media.metrics).
- **Measured, no improvement:** PSS during playback 272–312 MB after vs 257–283 MB before
  (Java heap 40–76 vs 44–70 MB); the buffer cap is kept as a bound, not claimed as a saving.
- **Not verified:** Bluetooth / wired output (none connected), emulators (none installed),
  an interruption landing inside a blend, Gaana HLS, local files, background offload with AAC.
- **Remaining:** manual skips still show STOPPED / no metadata while the next stream is found
  (the player is emptied); the title switches when a crossfade ends (up to the crossfade
  length); YouTube's "weak match" rejection of exact matches outside the lossless quick start;
  Spotify 429s.

## 2026-11-01 — Playback state fixes (frozen progress, silent Play, resumption, late picks)
- **Found on device** (Galaxy S24 FE, Android 17, 7.0.0 release): after an automatic song
  change the player showed 0:00/0:00 while audio played, then jumped to the real position
  on pause/play ("starts at 30–40 s"); after leaving the app while paused, Play showed
  "playing" + the equalizer animation but stayed silent (also via the notification intent).
- **Changes:**
  - `ui/screens/PlayerScreen.kt`, `ui/components/AppComponents.kt` (MiniPlayer): progress
    `LaunchedEffect` also keyed on `songId` (its `remember(songId)` targets were replaced
    per song while the old loop kept writing the old ones).
  - `di/SongPlayer.play()`: with no media item (fresh launch, or player released by
    `MainActivity.onDestroy`) it replays the current queue song, resuming from the saved
    position when it matches; no-op while a song is being found.
  - `PlaybackService.LibraryCallback.onPlaybackResumption`: restores the last session and
    starts it via SongPlayer; returns a failed future so Media3 doesn't load URI-less items.
  - `HomeViewModel.refresh`: quick picks finishing after the 6 s spinner limit are applied;
    `onResumeRefresh` retries empty daily picks.
- **Decisions:** smallest fixes; UI still sets "playing" optimistically, made safe because
  `play()` now always starts something when a current song exists.
- **Tests:** `:app:assembleRelease` + `:app:testDebugUnitTest` → 85/85 passed. Installed over
  7.0.0 on the S24 FE (same debug-key signature, data kept) and checked against
  `dumpsys media_session`: system Play key on a cold start now resumes (was a no-op; reaches
  `onPlaybackResumption`); progress moves after an automatic song change (0:22 → 0:29);
  exit-while-paused → reopen → Play gives audio in ~1.7 s; notification intent → Play
  gives audio in ~1.6 s. Late-picks change not exercised on device.
- **Performance:** no new work in steady state; the progress loop restarts once per song.
- **Known limitations:** resuming a cold song can take ~15 s: YouTube rejected "Ghafoor" as a
  "weak match" despite title/artist/duration/album all 1.00 (`isAcceptableMatch` gates,
  ~9 s lost) after JioSaavn missed its 2.5 s window; Spotify 429s at launch not handled yet; background/offload,
  crossfade and lossless-swap behaviour not yet tested on device; ColorOS launch failure
  still needs a crash log.

## 2026-10-31 — Project onboarding docs (no code change)
- **Change:** Added `CLAUDE.md`, `docs/PROJECT_MAP.md`, `docs/ARCHITECTURE.md`,
  `docs/PERFORMANCE_BASELINE.md`, this file. Application code untouched.
- **Baseline:** app at 7.0.0 (build 68), commit `80be873`.
- **Tests run:** `ANDROID_HOME=~/Library/Android/sdk ./gradlew :app:testDebugUnitTest
  :innertube:testDebugUnitTest :spotify:test` → BUILD SUCCESSFUL. `:innertube` 6/6 and
  `:spotify` 2/2 passed in this run; `:app` was UP-TO-DATE (Gradle reused the
  2026-10-27 results for unchanged inputs: 85 tests, 0 failures). Without `ANDROID_HOME`
  or `local.properties` the build fails with "SDK location not found".
- **Performance:** none (docs only). Baseline recorded in `PERFORMANCE_BASELINE.md`;
  no new measurements taken.
- **Known gaps:** README says SDK 34 while `compileSdk` is 36; no instrumented tests;
  untracked `dumpstate-2026-10-22-00-09-19.zip` (35 MB) in the repo root.

## Prior history (summary from `CHANGELOG.md`, not re-verified)
- **7.0.0 (2026-10-27):** foreground service kept between songs (`onUpdateNotification`,
  `isBetweenSongs`), ExoPlayer wake mode + transition wake lock, wait-for-network instead
  of skipping, play on after Recents swipe; YouTube decoding only when JioSaavn misses; no
  start-up YouTube warm-up.
- **6.6.0:** R8 optimise (no rename/shrink), debug logs stripped, baseline profile,
  ExoPlayer 1.5.1 dynamic scheduling, AAC from YouTube (offload-friendly), mini player 1 Hz.
- **6.5.0:** Your Mix infinite loop fixed, lifecycle-gated tickers, background audio
  offload, hidden Spotify WebView only when enabled, source order JioSaavn → YouTube → Gaana.

## iOS phase 8 — widget and equalizer
- `iosApp/AalapWidget` WidgetKit extension (embedded, bundle `com.music.aalap.ios.widget`); data via App Group UserDefaults (`SharedNowPlaying`, id from `ALTAppGroups`), reload only on song/play-pause change.
- Shared `AalapEq` (biquad peaking + low shelf), `AalapSound`, `EqPresets` moved from `app` to `shared`; Swift `EqTap` (MTAudioProcessingTap) attached only when Sound settings are non-flat.

## Origin Island / live update for the playing song: tried, removed (Android only)
- Tried a second promoted "live update" notification (Android 16, `android.requestPromotedOngoing`) so vivo's Origin Island would show Aalap: it worked (cover chip, countdown timer, three buttons) but the shade then listed the song twice, and at low importance vivo hid the real player card instead. Removed by choice; the single real player card stays.
- vivo's wave-bar music card is gated by a package list compiled into `com.vivo.musicwidgetmix` (`Lb7/i0;`), not settable by the app; see `docs/VIVO_ISLAND_REQUEST.md`.
- Kept: the Media3 notification is marked ongoing while playing (`OngoingWhilePlaying`), like Spotify's. The service also clears the test notification/channels once on start.
