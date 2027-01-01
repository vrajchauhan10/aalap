# Android ↔ iOS parity

The rule: **every change ships on both platforms** (see "Working rule" in `CLAUDE.md`). Logic
that Android runs on lives once, in `shared/` (Kotlin Multiplatform, tested on JVM + Apple native +
iOS simulator); Kotlin only the iPhone needs is in `iosApp/core` (`:ios-core`), which Android never uses;
each platform only draws screens and talks to its own player/OS. This file is the checklist: a
feature isn't "done" until its row says ✅ on iOS, or 🔁/❌ with the reason.

Legend — iOS status: ✅ done · 🟡 partial · ⬜ portable, not built yet · 🔁 different on iOS
(alternative given) · ❌ iOS doesn't allow it.
"Logic" = where the brain lives today: **S** shared Kotlin (or `iosApp/core` for `Aalap*`, `SaavnResolver`, `GaanaSource`…), **A** still Android-only Kotlin
(needs moving to `shared` before iOS can reuse it), **—** platform UI only.

Verified so far: iOS simulator (iPhone 18 Pro, iOS 27.2) runs the app and shared tests
(63 + 4); an iPhone 11 ran the first test build. Nothing below has been checked by hand on a
phone yet except playback of the first build — treat ✅ as "built and compiles/tested", and the
phone check as the next step.

## Playback
| Feature | Logic | iOS |
|---|---|---|
| Play/pause/seek/next/previous (Back restarts > 3 s) | iOS `Player` (A: `CurrentSongState`/`PlayerViewModel`) | ✅ |
| Queue: play next, add, reorder, remove, jump, History, Back rules | **S** (`PlayerQueue`, `QueueNav`, `ShuffleRules`) | ✅ iOS runs on it (`AalapQueue`); Android shares the rules (shuffle, repeat, back) but keeps its Compose state holder |
| Repeat (off / loop queue / loop song / "once" versions), shuffle that restores the order | **S** (`RepeatMode`, `PlayerQueue`) | ✅ long-press the repeat button for the "once" modes |
| Endless play (taste-ranked next songs when the queue ends) | S `QueueEngine` via `smartNext` | ✅ |
| Smart tap-in-list (song + fitting recommendations interleaved) `SmartPlay` | A | ⬜ · a search result now starts that song's radio, as on Android (it used to play the rest of the results, e.g. a Kannada version after Kesariya) |
| Steer buttons (Calmer / More energy / Same vibe / Something new) | **S** (`PlayContext.steer`, `QueuePicker.steerFits`) | ✅ player row; drops the engine's songs after this one and picks again |
| Source order JioSaavn → YouTube → Gaana | A (`SongPlayer.resolveStreamUrl`) | ✅ same order on iPhone (`AalapCore.stream`): JioSaavn exact match, YouTube (the exact video when YouTube Music suggested the song), Gaana, then a looser JioSaavn match. JioSaavn and Gaana can be switched off on both ("Connect your music"). The player shows where a song plays from on both |
| YouTube stream (cipher, PoToken, SABR) | A (vendored WebView code) + VISIONOS client first | ✅ iPhone uses YouTube's Vision Pro player (`VISIONOS` 1.02): whole m4a files, no PO token, no JavaScript (probed 2026-12-23: all parts of each file 206). Android tries the same player first now, then its old chain |
| Gaana HLS fallback | **S** (`GaanaSource`, `aesCbcDecrypt`) | ✅ verified live on the Mac runtime; simulator lacks the new Let's Encrypt root (see IOS_PORT.md) · ISRC match ⬜ |
| Lossless (Tidal/Amazon via SpotiFLAC proxies) | S jvm only | ⬜ |
| Soulseek P2P lossless | A | ⬜ (needs sockets in shared; Ktor sockets) |
| Gapless / preload next | A | 🟡 next-link prefetch; AVQueuePlayer gapless ⬜ |
| Crossfade (DJ filters) | A | ⬜ (two AVPlayers + volume ramps; touches the core player and can't be heard/verified without a device) |
| Audio offload / battery rules | A | 🔁 iOS manages this itself |
| Resume where you left off after the app is closed | iOS `Player.saveState/restoreState` | ✅ queue, song, second, repeat (paused until Play) |
| Background play, lock screen, headphone buttons | — | ✅ |
| Playback speed | A | ✅ |
| Sleep timer | A | ✅ |
| Output device picker | A | 🔁 ✅ `AVRoutePickerView` in the player |
| Equalizer / bass boost / loudness | A (`AudioEffects`) | ✅ equalizer (same 5 bands/presets, shared `AalapEq` filters) + bass boost via an audio tap on the playing file; verified in the simulator (+6 dB band gave 1.995× amplitude, other tones untouched). 🔁 Loudness normalizer not built. ❌ Taps don't process streamed HLS (Gaana songs) |
| Normalize volume | A | ⬜ (ReplayGain-style via AVAudioEngine) |
| Animated cover bars (tempo) | A | ⬜ |
| Music video / Canvas behind the player | A + S `canvasUrl` | ✅ Canvas, off by default on both (the cover shows) · ⬜ music video |
| Full-size cover on the player (Spotify 1500 px, 640 px fallback) | **S** `Covers.full` | ✅ both; lock screen 640 px on iOS |
| Share a song to a story (picture, or its moving cover as a video; no link) | — (`StoryShare`, `StoryShareSheet` / `StoryShare.swift`) | 🔁 Both: poster (Photo) first, Video when there's a moving cover. Snapchat through its ordinary share for everyone (Android opens it as a snap; 🔁 on iPhone that share only sends to a chat, so the iPhone's Snapchat button saves to Photos and opens Snapchat's camera, where it's picked and opens as a snap); the Creative Kit "snap editor" route is built but off (`SNAP_KIT_LIVE` / `snapKitLive`) until Snap approves Aalap's Snap Kit app (Staging only works for listed testers). Android: one-tap Instagram / WhatsApp (installed only), Save to gallery, More. iPhone: Share (the system sheet: Instagram / WhatsApp…) and Save to Photos; direct Instagram story needs a Meta app id. Player's Share button: Android in the bottom row, iPhone in the bottom row by the three dots and queue |
| Crash report + share | A | 🔁 iOS has MetricKit/Xcode logs ⬜ |

## Library, data, accounts
| Feature | Logic | iOS |
|---|---|---|
| Spotify login (sp_dc) | S | ✅ WKWebView + Keychain |
| Token refresh, signed-out catalog fallback | S `AalapCore` (A: `SpotifyTokenProvider`) | ✅ (two copies: Android should move onto `AalapCore`) |
| Home feed | S | ✅ |
| Library: Liked, playlists, albums, artists | S | ✅ |
| Open playlist / album / artist | S | ✅ |
| Like / unlike | S | ✅ kept on the phone with no account (`AalapLibrary`, Android's `aalap_likes` format), also sent to Spotify when logged in; liked songs feed the taste engine (`TasteSources.likedAppIds`) |
| Add to playlist, create playlist | S | ✅ Aalap playlists on the phone with no account (create, add, reorder, remove, rename, delete; Android's `aalap_playlists` format), Spotify playlists too when logged in |
| Playlist rename, remove song, reorder (own playlists) | **S** (`AalapCore`) | 🟡 built on the Spotify client's edit calls; **unverified** (needs a logged-in account to test) · delete playlist ⬜ (no call in the client) |
| Search (songs, artists, albums, playlists) | S | ✅ · ⬜ podcasts, explore tiles, languages/moods |
| Search: Recently played (last 4 songs, one tap plays again, See all, ✕ removes) | A | ✅ from `History` (✕ = `History.remove`) |
| Fast after idle days: kept Home lists shown at once, source time limits, learning only when the app is quiet, small database writes, 2 h link expiry, mid-song recovery | — (`HomeMixes.quickPicksKept`, `Trainer.appOpened/appLeft`, `AndroidSqlDb` / `AalapCore.streams`, `TrainerRunner`, `Player.midSongTrouble`, `RecoDb.putVecs`) | ✅ both. Android also lets database reads run beside writes (WAL); 🔁 iPhone keeps one connection (reads still wait for a write) but writes are short, and song lookups have their own lane |
| Look: Android's colours, mini player, Search layout (top result, filter chips, quick searches, mood tiles), Home header (name, version, Liked/Downloads/History/Wrapped, Continue listening) | A | ✅ SwiftUI · 🔁 iPhone quick searches are a fixed list (Android: today's trending); a mood tile searches that mood (Android opens a mood station) |
| Lyrics (Spotify → LRCLIB), synced | S `Lrclib` (A: `LyricsApi` duplicate) | ✅ · ⬜ translate lyrics |
| Artist page | S | ✅ · ⬜ follow/unfollow |
| Podcasts / shows / episodes | S Spotify API | ❌ for now on iPhone: not built yet (YouTube audio now works there, so it can be) |
| Downloads (offline) | A `Downloads` | ✅ own copy · ⬜ Wi-Fi only, quality ask, auto-download likes |
| Offline mode (only play downloads) | A | ✅ Settings → Playback → Offline mode |
| History / recently played | A | ✅ simple · ⬜ stats |
| Wrapped (week/month in music) | **S** (`WrappedStats`, `AalapWrapped`) | 🟡 numbers + simple screen (top songs/artists, minutes, listener type, mood); Android's animated story ⬜ |
| YouTube Music library sync / login | A | 🔁 iPhone: the same Google sign-in page (WKWebView, SAPISID check) on "Connect your music"; it makes YouTube Music's "Up next" radio your own (signed requests, falls back to the everyone-radio). Importing your YouTube Music likes and playlists isn't built yet. Not tested with a real account |
| Apple Music import | A | ⬜ (could read from MusicKit instead 🔁) |
| Local files import | A (SAF) | 🔁 Files app picker ⬜ |
| Backup / restore library | **S** `AalapBackup` (same file format as Android) | ✅ share sheet + file picker; iPhone settings not included (Android settings in an Android file are ignored) |
| Hourly library sync in background | A WorkManager | 🔁 `BGAppRefreshTask` (iOS decides when) ⬜ |
| Likes and playlists saved to a Google sign-in | A (`data/cloud`; hidden until Firebase is set up, `docs/GOOGLE_SIGN_IN.md`) | ⬜ needs iPhone likes and playlists first |
| Multi-profile / per-user vault | A | ⬜ |

## Recommendations (the brain) — biggest piece still Android-only
| Feature | Logic | iOS |
|---|---|---|
| Song matching, versions, language guess, vibe, fusion, harmony, taste, skip memory, mix clean | **S** | ✅ moved, tested on all 3 runtimes |
| Queue picker, diversifier, genre rules | **S** (`QueuePicker`, `Diversifier`, `EngineGenres`) | ✅ moved, tested on all runtimes |
| Artist links, favourites per language, language by time of day, era/genre taste (`Affinity`) | **S** | ✅ same engine, no iOS code needed |
| Personalizer (taste profile), Feedback, LanguageFilter, Pace, VibeStore, RecoPrefs, SongBridge | **S** (platform inputs via `TasteSources`, `Kv`, `SongBridge.onVideoId`) | ✅ moved; iOS logs every play into the same learning DB |
| QueueEngine (fetch → fuse → score → pick), Labeler, SongVec + MusicModel (the learned song map), PlayContext | **S** (platform inputs via `EngineHost`) | ✅ iOS uses it for "next songs" (`AalapCore.smartNext`), verified live on the Apple runtime |
| Next-song source: YouTube Music "Up next" (Android's first source) | A (`YouTubeMusicSource`) · iOS (`YouTubeMusicNextSource`, `YouTubeStream.upNext`) | ✅ same order as Android (YouTube Music, Spotify, JioSaavn); songs only YouTube suggested play by name with an `aalap:<app id>` id |
| Tap a song in a list (Liked, Downloads, an artist) | A (`SmartPlay.fromList`) · iOS (`Player.playFromList`, `PlayContext.choseFromList`) | ✅ that song, then songs that fit with list songs mixed in; lists of ≤3 or offline play in order. Playlists and Play/Shuffle play in order on both |
| Skip steering (skip an engine pick → similar queued picks go) | **S** (`QueueEngine.onPlay` + `tooLike`) | ✅ iPhone passes the queue and drops them (not within 5 s of Back), as Android |
| Song menu feedback acts now (out of the queue, picks redone) | A (`SmartPlay.feedback`) · iOS (`Player.feedback`) | ✅ same |
| Queue top-up at ≤3 songs left, 45 s grace for a new queue | A (`SmartPlay.topUpIfLow`) · iOS (`Player.load`) | ✅ same rule |
| Next-song sources: Spotify radio | **S** (`SpotifyNextSource`) | ✅ |
| Engine inputs: likes, time of day / weekend, headphones or speaker (`EngineHost.isLiked`, `contextTokens`, `audioOutput`) | A + iOS | ✅ iOS reads the audio route when iOS reports a change (no polling) · ⬜ "How well Aalap knows you" pick score (`pickResult`) |
| Next songs join the queue as each is picked | A + iOS (`smartNextEach`) | ✅ ("Up next" fills in ~2 s instead of ~40 s on the iPhone) |
| Next-song source: JioSaavn radio | **S** (`SaavnResolver.radio`, `JioSaavnNextSource`) | ✅ iOS · Android still uses its own copy (switch it over) |
| Next-song source: Last.fm | A | ⬜ off on Android too without a build key (`lastfmApiKey`) |
| Trainer (weekly playlist learning; growth rounds, rotating playlists, votes) | **S** (`TrainerRules`, `AalapTrainer`; Android delegates) | ✅ runs when the app opens (iOS can't wake it), resumable, Wi-Fi rules kept · verified on real sqlite with a fake source |
| VibeLearner (charts/mood learning), PickScore | A | ⬜ |
| Home mixes (Your mix, Because you played, More like <artist>) | **S** (`AalapMixes`) | ✅ different recipe from Android's `HomeMixes` (built on `smartNext`); Android's quick picks / trending ⬜ |
| Aaj ka Aalap (today's 30) | **S** engine + `iosApp/core` `AalapToday` | ✅ both: same recipe (8 trending, 7 top hits, 9 for your taste, 6 likes, no artist twice, your languages), built once a day; Home card + page with why each song is there. iPhone shows Android's own 100 posters (drawn on the Mac by `scripts/export-posters.sh`, kept as pictures), new one each open, shuffle button, design name |
| Search moods + Explore tiles | ✅ both: the same hand-drawn craft motifs (rangoli, paisley, bandhani, …) in the same colours; iPhone draws them with `CraftArt.swift`, a line-for-line port of `CraftArt.kt`. 🔁 iPhone mood/explore tap searches its query (Android opens a mood station) |
| Edit Home (order, hide, Minimal Home) | ✅ both; iPhone sections are Recently played, Made for you, More to explore (Android has more sections) |
| "crafted by V" signature | ✅ both, same fonts (Great Vibes + Parisienne): Home, player, Library, Liked, Settings, Welcome |
| Like effects (petal shower, mini player rain + gold border, heart fill, double-tap bloom) | ✅ both; iPhone `LikeEffects.swift` draws only while playing |
| Double-tap cover: left −10 s, right +10 s, middle likes (YouTube-style ripple, taps add up) | ✅ both |
| Where it's playing (device line, tap to choose) | ✅ both; iPhone opens the AirPlay list (AirPlay speakers, Apple TV, car, AirPods) |
| In the car | 🔁 Android: Android Auto browse + controls. iPhone: Bluetooth/USB car audio with steering and screen controls, song, cover, "3 of 30", pauses when the car turns off; ❌ CarPlay app screen needs Apple's CarPlay audio permission, which free signing can't get |
| Offline (no internet → downloads) | ✅ both automatic; iPhone's old manual switch removed (Android never had one) |
| Mini player swipe (left next, right previous, up opens) | ✅ both |
| Opening logo (splash) | ✅ both: Android's animated mark (play fades up, arc draws, arrow tip) on #120C22 with "crafted by V" under it, then a fade into the app; iPhone draws the same animation after a plain launch screen |
| Home-screen widget | 🔁 Android: compact / wide / large / queue with controls. iPhone: small / medium / large, same look, Previous / Play / Next work on iOS 17+ (audio actions run in the app); no queue widget |
| Player opens full screen | ✅ both (iPhone: full-screen cover with the zoom from the mini player) |
| Aalap radio | A | 🔁 "Start radio" in the song menu (`smartNext`), one search per radio, keeps the chosen song's feel, never plays blocked songs |
| RecoDb (SQLite: songs, plays, tags, vectors, feedback, backup JSON) | **S** on `SqlDb` (Android SQLite / iOS sqlite3) | ✅ tested on real sqlite3 (Mac + iOS simulator); Android side compiles, not yet run on a phone |
| Mood/gym mixes, release radar | A | ⬜ |
| Blend (Firestore REST sync) | A | ⬜ (REST: portable) |
| On-device tempo/energy measurement (`AudioFeatureTap`) | A (ExoPlayer audio processor) | ⬜ (AVAudioEngine tap) |
| Listening stats / clock | A | ⬜ |

## Settings & app
| Feature | iOS |
|---|---|
| Streaming quality | ✅ |
| Download quality / Wi-Fi only / cellular rules | ⬜ |
| Song videos toggle | ✅ |
| Theme (match phone / cream / indigo) + glass look | ✅ same palettes and Liquid Glass on both. iPhone: the system's Liquid Glass (iOS 26) / frosted blur before. Android (`ui/theme/LiquidGlass.kt`, 13+): the tab bar and mini player bend the page at their rim (shader), 8 dp blur, smoky tint so labels read, thin light rim, page live behind; glass in pages (cards, chips, search boxes) gets the same clear body and shader rim, drawn in place (they sit on the plain page). 🔁 Android 12: blur + tint + drawn rim, no bending; older: see-through fill |
| Tab bar: labels under icons, drag the glass drop between tabs (follows finger, grows, stretches with speed, orange as it passes, tick per tab, spring snap, cancel returns, follows Back) | ✅ Android: `LiquidTabBar` (Android 12 and older: a drawn drop, no lens). iPhone: iOS 26's own tab bar does all of this; tab colour `Theme.tabOrange`. 🔁 iOS 16–25: the standard tab bar (no drag drop) |
| Glow in the playing song's colour | ✅ both: the page glow drifts (~1.2 s) to the cover's colour, a third saffron. Android reads the mini player's palette colour (`BackdropTint`, read only while drawing); iPhone averages a tiny copy of the cover once per song (`CoverTint`) |
| Player grows out of the mini player | ✅ Android: container transform in `SheetLayer(growFromMini)` (box, corners and position from the mini player). 🔁 iPhone: the system zoom transition from the mini player (iOS 18+; slides up on older iOS) |
| Minimal player front | ✅ both: blurred, cover-tinted background; cover, title, bar, buttons and device/queue up front. Android puts the steer buttons and quick actions one scroll down; 🔁 iPhone shows them behind the "More controls" button (its player doesn't scroll) |
| Minimal Home ("More for you") | ✅ both: first three sections, then a glass "More for you" button; switch in Edit Home (Android) / Settings (iPhone), on by default |
| Tab change motion | 🔁 Android: pages slide the way you go (Home → Search → Library). iPhone keeps the system tab bar's cross-fade (a system tab bar has no slide; faking one breaks swipe-back) |
