# Aalap — project guide for Claude

Android music player (Kotlin, Jetpack Compose, Media3/ExoPlayer). App id `com.music.aalap`,
current version in `app/build.gradle.kts` (`versionName`/`versionCode`). Android today; an
**iOS port is in progress** via Kotlin Multiplatform, in phases (see `docs/IOS_PORT.md`). Metadata comes from Spotify (web API via the user's `sp_dc` cookie); audio is
resolved per song from JioSaavn → YouTube (InnerTube) → Gaana, plus optional lossless
(SpotiFLAC/Tidal, Soulseek). Single-user per install; no backend of its own (optional
Firebase Firestore over REST for Blend sync).

Detailed docs (read only what the task needs):
- `docs/PROJECT_MAP.md` — where things live, per feature, with symbols
- `docs/ARCHITECTURE.md` — flows, state, storage, background, lifecycle
- `docs/PERFORMANCE_BASELINE.md` — known hot spots, risks, ranked optimisations
- `docs/CHANGELOG_TECHNICAL.md` — technical change log (update for significant changes)
- `docs/RELEASING.md` — signing key, updates without uninstalling, data compatibility, rollback
- `docs/COMPATIBILITY.md` — what's verified on which device, known limitations
- `docs/GOOGLE_SIGN_IN.md` — likes/playlists saved to a Google account: setup, rules, behaviour
- `docs/PROVIDERS.md` — each music source: how it's used, official status, what official APIs allow
- `docs/recommendation/README.md` — recommendation engine pipeline and weights
- `CHANGELOG.md` — user-facing release notes (one entry per version)

## Modules
| Module | What |
|---|---|
| `app` | Everything user-facing: UI, player, sources, recommendations, storage |
| `innertube` | Trimmed Metrolist YouTube Music client (Ktor, NewPipeExtractor, Rhino) |
| `shared` | Kotlin Multiplatform (jvm + iOS) plain-Kotlin app logic moved out of `app`, same packages: entity models, `SongMatcher`/`SongVersion`, `Vibe`/`Fusion`/`Harmony`/`TasteProfile`/`MixClean`, `KeyDetector`/`AudioFeatures`/`BiquadFilter`, `QueueNav`, `PlaybackSync`, `SearchRank`, `LyricMatch`. Tests in `shared/src/commonTest` (kotlin.test) |
| `ios-core` (folder `iosApp/core`) | **iPhone only**, Kotlin for Apple targets: the Swift-facing facade (`core/Aalap*`), JioSaavn/Gaana/YouTube links, sqlite3 + UserDefaults storage, EQ maths. Uses `shared`; `app` must never depend on it. Tests in `iosApp/core/src/appleTest` |
| `spotify` | Kotlin Multiplatform (jvm + iOS) Spotify web/GraphQL client, TOTP auth, Canvas; SpotiFLAC is jvm-only. Platform bits in `Platform.kt` (expect/actual) |

Package `com.metrolist.music.utils` inside `app` is ported YouTube stream decoding
(cipher WebView, PoToken WebView, SABR n-transform) — treat as vendored.

## Commands (verified 2026-10-31)
`local.properties` is not committed: set `ANDROID_HOME=$HOME/Library/Android/sdk` (or
create `local.properties` with `sdk.dir=`) or Gradle fails with "SDK location not found".
```
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest :innertube:testDebugUnitTest :spotify:jvmTest :shared:jvmTest
./gradlew :spotify:compileKotlinIosArm64 :ios-core:compileTestKotlinIosSimulatorArm64   # iOS compile check
./gradlew :shared:macosArm64Test :ios-core:macosArm64Test :spotify:macosArm64Test   # same Kotlin/Native runtime as iPhone, no simulator
# iOS app: iosApp/Aalap.xcodeproj (SwiftUI; its build phase runs :ios-core:embedAndSignAppleFrameworkForXcode)
scripts/release.sh [--install]   # release: tests, signer/version/changelog checks, dist/, adb install -r
./gradlew :app:assembleDebug     # com.music.aalap.debug: installs beside the real app (fresh-install tests)
```
Unit tests (JUnit4, `app/src/test`, ~85 + 6 + 2) cover the pure logic: recommendation
picking/fusion/vibe, song version matching, voice parsing, audio features, Soulseek/Tidal
matching. A few on-phone UI checks live in `app/src/androidTest` (`ScreenChecksTest`), run with
`./gradlew :app:connectedDebugAndroidTest` (installs the debug copy; remove it afterwards). Debug builds expose a
recommendation test endpoint on `127.0.0.1:8765` (`QueueEndpoint`).

## Architecture in one paragraph
`MyApplication` (Hilt) sets up YouTube session state, schedules `LibrarySyncWorker`
(every 3 h), and warms Home caches. `MainActivity` hosts Compose `App()` → `MyNavHost`
(string routes in `ui/navigation/Routes.kt`). Screens use Hilt ViewModels → `AppRepository`
→ `data/api/Api` (Flow<`Response<T>`>). Playback state lives in the singleton
`di/CurrentSongState` (Compose `MutableState`s); the singleton object `di/SongPlayer` owns
ExoPlayer, stream resolution, caching, preload, crossfade and offload.
`ui/notification/PlaybackService` (Media3 `MediaLibraryService`) owns the session,
notification, Android Auto browse tree, widgets, and **queue advancement** (track end →
next / recommendations), so playback continues with no UI. Persistence is
SharedPreferences (many small files, JSON strings) + one SQLite DB (`RecoDb`,
`aalap_reco.db`) for the recommendation engine + Media3 `SimpleCache` (256 MB) for audio.

## Conventions
- Code in `shared`/`spotify` `commonMain` must stay plain Kotlin (no `java.*`, `Math.`,
  `String.format`, `@Synchronized`); put phone-specific bits behind `Platform.kt` expect/actual.
  A JVM-only compile won't catch these — run `macosArm64Test` too. iOS regex lacks `\p{N}`
  (use `\p{Nd}\p{Nl}\p{No}`) and script classes like `\p{IsLatin}`; it throws when the pattern is built.
- Each shipped change bumps the minor version and `versionCode` +1, with a plain-English
  entry at the top of `CHANGELOG.md` (newest first). Don't bump unless asked to release.
- Comments explain *why*, in plain non-technical English, often with the measured effect.
  Fully-qualified names inline instead of imports is common; match the file you're in.
- Singletons are Kotlin `object`s with their own `CoroutineScope(SupervisorJob() + IO)`;
  ExoPlayer is touched only on Main (`withContext(Dispatchers.Main)`).
- UI loops must be lifecycle-gated (`repeatOnLifecycle(STARTED)`), never run in background.
- Users never see backend names (Spotify-owned playlists show as "Aalap").
- R8 optimises but never renames/shrinks (`proguard-rules.pro`): code is found by name
  (NewPipe, Rhino, JSON models, JS bridges). Do not enable obfuscation/shrinking.
- No Firebase SDK (protobuf clash) — Firestore is REST (`FirestoreRest`).

## Performance requirements (core, not an afterthought)
Minimise CPU, RAM, battery. Before adding any work, ask: does it run in the background,
on every song, on every frame, or forever? Specifically:
- Nothing polls in the background; UI tickers ≤ 1 Hz and only while STARTED.
- Don't add work per song change (each was measured at 1–5 s CPU after 7.0.0).
- Keep audio offload possible in the background (speed 1×, no crossfade there).
- Bound every cache (several existing registries are not — see PERFORMANCE_BASELINE).
- Don't start WebViews (cipher/PoToken/Spotify) unless the path truly needs them.
- Measure on a device with a **release** build (`adb shell top`, `dumpsys batterystats`,
  `dumpsys meminfo com.music.aalap`) before claiming an improvement.

## Working rule: every change ships on Android AND iOS
The app exists on both phones and must stay the same. For any feature, fix or setting:
1. **Keep iPhone work out of the main code.** Android (`app/`, `innertube/`) is the main app and
   isn't restructured for iOS. Anything only the iPhone needs goes under `iosApp/` (Swift in
   `AalapIOS/`, Kotlin in `core/` = `:ios-core`), never in `app/` or `shared/`. `shared/` holds
   only what Android itself runs on (the recommendation engine, matching, models); the iPhone
   reuses it as is. Move `app/` logic to `shared/` only when that's asked for.
2. **Do both UIs in the same change**: Compose in `app/`, SwiftUI in `iosApp/AalapIOS/`.
   If iOS can't do it, build the closest iOS alternative and record it in `docs/PARITY.md`
   (🔁 alternative / ❌ not allowed, with the reason). Don't leave iOS silently behind.
3. Update the feature's row in `docs/PARITY.md`, and give the `CHANGELOG.md` entry an
   `- iOS:` line (or `- Android only: <why>`). `scripts/parity-check.sh` enforces this.
4. Tests for shared logic go in `shared/src/commonTest` (kotlin.test) so they run on JVM,
   Apple native and the iOS simulator.
5. Ship with `scripts/release-all.sh` (Android APK + iPhone IPA + SideStore source, tests on
   all runtimes). Don't ship one platform alone.

## Working on changes
1. Read this file, then `docs/PROJECT_MAP.md` for the area; open only relevant sources.
2. `SongPlayer.kt` (2.2k lines) and `PlaybackService.kt` are high-risk: playback with the
   screen off, gapless preload, crossfade, error-retry and foreground-service rules
   interact. Trace callers before editing; keep `isBetweenSongs()` semantics intact.
3. Prefer the smallest change; no new dependencies without justification (APK size).
4. Add/extend JUnit tests for pure logic; run the test command above and report results.
5. Update `docs/CHANGELOG_TECHNICAL.md` (and the relevant doc) for meaningful changes.
