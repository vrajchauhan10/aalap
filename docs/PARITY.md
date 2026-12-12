# Android ↔ iOS parity

The rule: **every change ships on both platforms** (see "Working rule" in `CLAUDE.md`). Logic
lives once, in `shared/` (Kotlin Multiplatform, tested on JVM + Apple native + iOS simulator);
each platform only draws screens and talks to its own player/OS. This file is the checklist: a
feature isn't "done" until its row says ✅ on iOS, or 🔁/❌ with the reason.

Legend — iOS status: ✅ done · 🟡 partial · ⬜ portable, not built yet · 🔁 different on iOS
(alternative given) · ❌ iOS doesn't allow it.
"Logic" = where the brain lives today: **S** shared Kotlin, **A** still Android-only Kotlin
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
| Smart tap-in-list (song + fitting recommendations interleaved) `SmartPlay` | A | ⬜ |
| Source order JioSaavn → YouTube → Gaana | A (`SongPlayer.resolveStreamUrl`) | 🟡 JioSaavn → Gaana (S); YouTube off (see below) |
| YouTube stream (cipher, PoToken, SABR) | A (vendored WebView code) | ⬜ hard: needs PoToken in WKWebView (see IOS_PORT.md) |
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
| Music video / Canvas behind the player | A + S `canvasUrl` | ✅ Canvas · ⬜ music video |
| Crash report + share | A | 🔁 iOS has MetricKit/Xcode logs ⬜ |

## Library, data, accounts
| Feature | Logic | iOS |
|---|---|---|
| Spotify login (sp_dc) | S | ✅ WKWebView + Keychain |
| Token refresh, signed-out catalog fallback | S `AalapCore` (A: `SpotifyTokenProvider`) | ✅ (two copies: Android should move onto `AalapCore`) |
| Home feed | S | ✅ |
| Library: Liked, playlists, albums, artists | S | ✅ |
| Open playlist / album / artist | S | ✅ |
| Like / unlike | S | ✅ |
| Add to playlist, create playlist | S | ✅ |
| Playlist rename, remove song, reorder (own playlists) | **S** (`AalapCore`) | 🟡 built on the Spotify client's edit calls; **unverified** (needs a logged-in account to test) · delete playlist ⬜ (no call in the client) |
| Search (songs, artists, albums, playlists) | S | ✅ · ⬜ podcasts, explore tiles, languages/moods |
| Lyrics (Spotify → LRCLIB), synced | S `Lrclib` (A: `LyricsApi` duplicate) | ✅ · ⬜ translate lyrics |
| Artist page | S | ✅ · ⬜ follow/unfollow |
| Podcasts / shows / episodes | S Spotify API | ❌ for now: episodes play through the YouTube source on Android, which is off on iPhone |
| Downloads (offline) | A `Downloads` | ✅ own copy · ⬜ Wi-Fi only, quality ask, auto-download likes |
| Offline mode (only play downloads) | A | ✅ Settings → Playback → Offline mode |
| History / recently played | A | ✅ simple · ⬜ stats |
| Wrapped (week/month in music) | **S** (`WrappedStats`, `AalapWrapped`) | 🟡 numbers + simple screen (top songs/artists, minutes, listener type, mood); Android's animated story ⬜ |
| YouTube Music library sync / login | A | ⬜ |
| Apple Music import | A | ⬜ (could read from MusicKit instead 🔁) |
| Local files import | A (SAF) | 🔁 Files app picker ⬜ |
| Backup / restore library | **S** `AalapBackup` (same file format as Android) | ✅ share sheet + file picker; iPhone settings not included (Android settings in an Android file are ignored) |
| Hourly library sync in background | A WorkManager | 🔁 `BGAppRefreshTask` (iOS decides when) ⬜ |
| Multi-profile / per-user vault | A | ⬜ |

## Recommendations (the brain) — biggest piece still Android-only
| Feature | Logic | iOS |
|---|---|---|
| Song matching, versions, language guess, vibe, fusion, harmony, taste, skip memory, mix clean | **S** | ✅ moved, tested on all 3 runtimes |
| Queue picker, diversifier, genre rules | **S** (`QueuePicker`, `Diversifier`, `EngineGenres`) | ✅ moved, tested on all runtimes |
| Personalizer (taste profile), Feedback, LanguageFilter, Pace, VibeStore, RecoPrefs, SongBridge | **S** (platform inputs via `TasteSources`, `Kv`, `SongBridge.onVideoId`) | ✅ moved; iOS logs every play into the same learning DB |
| QueueEngine (fetch → fuse → score → pick), Labeler, SongVec + MusicModel (the learned song map), PlayContext | **S** (platform inputs via `EngineHost`) | ✅ iOS uses it for "next songs" (`AalapCore.smartNext`), verified live on the Apple runtime |
| Next-song sources: Spotify radio | **S** (`SpotifyNextSource`) | ✅ |
| Next-song source: JioSaavn radio | **S** (`SaavnResolver.radio`, `JioSaavnNextSource`) | ✅ iOS · Android still uses its own copy (switch it over) |
| Next-song sources: YouTube Music up-next, Last.fm | A (`innertube`) | ⬜ YouTube needs the InnerTube client in shared; Last.fm needs a build key |
| Trainer (weekly playlist learning) | **S** (`TrainerRules`, `AalapTrainer`; Android delegates) | ✅ runs when the app opens (iOS can't wake it), resumable, Wi-Fi rules kept · verified on real sqlite with a fake source |
| VibeLearner (charts/mood learning), PickScore | A | ⬜ |
| Home mixes (Your mix, Because you played, More like <artist>) | **S** (`AalapMixes`) | ✅ different recipe from Android's `HomeMixes` (built on `smartNext`); Android's Today playlist / quick picks / trending ⬜ |
| Aalap radio | A | 🔁 "Start radio" in the song menu (`smartNext`) |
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
| Theme (match phone / cream / indigo) | ✅ same palettes as Android |
| Languages, language mix, discovery dial, follow pace, first-run language pick | ✅ (`AalapTaste`) |
| More / less like this, never play song/artist | ✅ track menu (`AalapTaste.feedback`) |
| Notification buttons (like/shuffle) | 🔁 lock-screen commands: like ⬜ |
| Hey Aalap (always-listening) | ❌ iOS blocks background listening. 🔁 ✅ "Hey Siri, pause Aalap" App Intents |
| Ask Aalap by voice (in app) | 🔁 Speech framework ⬜ |
| Android Auto | ❌ → 🔁 CarPlay needs Apple's entitlement (not available to sideloaded apps) |
| Home-screen widgets | ✅ WidgetKit "Now playing" (small + medium) fed through an App Group; extension builds, embeds, and the app writes the data (verified in simulator). ⬜ App Group under SideStore's free Apple ID unverified on a device |
| Quick tile / shortcuts / AppFunctions (Gemini) | 🔁 ✅ App Intents: play/pause, next, previous, play recent (Siri, Shortcuts, Action button) |
| Share Aalap (send the APK) | 🔁 share the SideStore source link ⬜ |
| In-app update | ✅ check + SideStore install |
| Log out | ✅ |
| Welcome / first-run | ✅ simple |

## Next, in order (each step ends with Android + iOS both green)
2. ~~SQL storage, key-value store, taste/vibe/feedback~~ done. Left: `SongVec`, `MusicModel`, `Trainer`, `Labeler`, then `QueueEngine` behind a `CandidateSources` interface (Android: `Api`; iOS: `AalapCore`).
3. `shared.PlayerCore`: queue, repeat/shuffle, radio, history, likes — one implementation; Android `CurrentSongState` and iOS `Player` become thin shells over a `PlatformPlayer` (ExoPlayer / AVPlayer).
4. Make Android use `AalapCore` / `SaavnResolver` / `Lrclib` (remove the duplicates).
5. YouTube on iOS (PoToken in WKWebView), Gaana, lossless.
6. Then the ⬜ UI features above, easiest first.

| YouTube audio source | A | 🔁 built (search, links, PO token in WKWebView) but off: YouTube still cuts it off after 1 MiB; see `docs/IOS_PORT.md`. iPhone uses JioSaavn |
