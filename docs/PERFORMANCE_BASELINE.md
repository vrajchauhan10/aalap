# Performance baseline

## Update 2026-12-31: slow after idle days (9.14.0, from code reading; measure on a phone)
- Reported: after 2–3 idle days, Quick picks took 5–7 min and a searched song 2–3 min to start;
  iPhone songs stuck mid-way. Causes and fixes in CHANGELOG_TECHNICAL (9.14.0): one database lock
  for reads and writes + a learning round due at launch; iOS stream lookups in the same single lane
  as picking the next songs; no time limits on Quick picks' sources; link caches with no age; no
  mid-song stall recovery on iOS.
- To check on a phone: `adb logcat -s AalapDb AalapSource` after a cold start (any database wait or
  hold over 1 s is logged in release builds), and time Quick picks / first song.

## Update 2026-12-15: larger training (unreleased, not yet measured)
- Growth rounds: on Wi-Fi only, every 6 h until 60,000 songs, your languages only: up to ~290 playlist
  reads per language per round, one at a time with pauses. Database ~10 MB → ~50 MB at the target.
  Measure network, CPU and battery of one round on a phone before release.

## Update 2026-12-13 (unreleased; from code reading and tests)
Where this disagrees with the older text below, this is right.
- **Playback watcher** (`SongPlayer.startPositionWatch`, `WatchPace`): with the app off screen it
  rests up to 10 s until 45 s before a song's end (was every 1 s, plus a position write every 4 s).
  4-minute song: 297 → 122 wake-ups (counted in `WatchPaceTest`). Seeks, speed and song changes wake it.
- **Widgets**: the large widget gets a small progress-only update once a second while playing with
  the screen on (was the whole widget with its cover, twice a second, for every widget). Screen
  on/off comes from a broadcast, not polling. It already stopped while paused.
- **Library sync**: every 3 h and not on a low battery (was hourly); one retry, and none at all
  with no account connected.
- `SyncedVideo` and the Home window check no longer work in the background; `DownloadsScreen`
  looks once a second while downloading, every 2 s otherwise (was 400 ms).
- Already fixed earlier: `updateQueue` registers only new songs; registries are capped.
- After, release build on the vivo V2648, screen off, one steady minute (/proc ticks): 834 ticks = about
  14% of one core, of which Aalap's main thread 10. Nearly all the rest is audio decoding in software
  (`MediaCodec_loop` 337, ExoPlayer threads 320): offload wasn't in use (USB, volume 0). Why not is the
  next thing to check. No "before" reading of this kind, so no saving is claimed.
- Open: in that run playback paused once by itself at 3:35 (23:46:42), with no audio-focus loss or crash
  logged. Cause not found; not seen again in the minutes after.
- One reading before these changes (vivo V2648, 9.9.0, batterystats since last charge, ~20.6 h on
  battery): Aalap 88.8 mAh, of which 62.6 in the playback service over 1 h 55 min. Use it to compare.

Status as of 7.0.0 (build 68), from code reading on 2026-10-31. **No new measurements were
taken during onboarding.** Figures below marked "changelog" are the author's own on-device
release-build measurements recorded in `CHANGELOG.md`; they have not been re-verified.

## Existing measurements (changelog)
| Version | Scenario | Result |
|---|---|---|
| 6.5.0 | music playing, background | 0–8% of one core (was ~30%, spikes 100–150%) |
| 6.5.0 | audio offload playback itself | ~0.4% |
| 6.6.0 | 1 min music, app open / background | 19–24% / 2–3% of one core; cold open 1 s |
| 7.0.0 | per song change | 1–5 s CPU (was 25 s+) |
| 7.0.0 | 1 min music, app open / background | 14% / 2–6% of one core |

How they were taken is not recorded in the repo. To reproduce: release build, `adb shell
top -d 60 -p $(pidof com.music.aalap)`, `adb shell dumpsys meminfo com.music.aalap`,
`adb shell dumpsys batterystats --charged com.music.aalap`, Android Studio profiler for
allocations/recomposition.

## Already addressed (don't regress)
Lifecycle-gated UI tickers; mini player 1 Hz; ExoPlayer dynamic scheduling; offload in
background; hidden Spotify WebView only when enabled; YouTube decoding only on JioSaavn
miss; no start-up YouTube warm-up; debug logs stripped in release; baseline profile.

## CPU-intensive operations
- **YouTube stream resolution** (`YTPlayerUtils`, `CipherWebView`, `PoTokenWebView`,
  NewPipe/Rhino): WebView + JS execution per resolution. Now a fallback path.
- **YouTube candidate scoring** (`SongPlayer.resolveVideoCandidates`, `ytmusicTransferScore`,
  regex/bigram/transliteration per candidate): moderate, per YouTube resolution.
- **Recommendation chaining** (`QueueEngine`): network fan-out + scoring per pick, runs at
  queue end and on taps via `SmartPlay`.
- **AudioFeatureTap**: autocorrelation over ~40 s of PCM per song on the audio thread
  (needs profiling; presumably idle under audio offload, where ExoPlayer bypasses
  audio processors — not verified).
- **Crossfade**: two decoders + filter processor during the fade (foreground only).

## Memory retention risks
1. *(Nov 2026: all SongPlayer registries and sets, `recommendedIds`, `SongVideo`, `Palette`
   and `VibeStore.artists` caches are now capped via `CappedMap` / `cappedSet`.)*
   **Unbounded registries in `SongPlayer`**: `streamCache`, `sourceCache`,
   `qualityCache`, `trackIdRegistry`, `alternativeKeyRegistry`, `explicitRegistry`,
   `durationRegistry`, `metadataRegistry` (+ `LyricsApi.registerTracks`) grow for the
   process lifetime. `CurrentSongState.updateQueue` re-registers the *whole* queue on every
   call — and `continueIntoRecommendations` calls it once per appended song — so a long
   session does O(n²) map writes and retains every song ever queued. Low per-entry size;
   matters on multi-hour sessions. *Needs heap measurement.*
2. `PlaybackService.trackById` / `queueByTrackId` (Android Auto browse) never pruned.
3. Long-lived WebViews (cipher, PoToken) once created — size unknown, *needs profiling*.
4. `VibeStore` LruCaches (8000 + 8000 + 4000 entries) — bounded but potentially several MB.
5. `Api.HomeCache` holds full feeds for the process lifetime (bounded by feed size).

## Rendering / recomposition
- `PlayerScreen` progress loop: **300 ms** while on screen (mini player is 1 s). Each
  tick writes state → recomposition of the progress area. Candidate to 500–1000 ms or
  derive from a single ticker.
- `LyricsScreen` 250 ms ticker while playing (1 s while paused, since Nov 2026).
- `DownloadsScreen` 400 ms poll of `Downloads.downloadingSnapshot()` while on screen;
  `Downloads.onDownloadsChanged` exists and could drive it instead.
- `SyncedVideo` (PlayerScreen) 700 ms sync loop while a video shows.
- `PetalShower` is always composed at the root; idle cost is a suspended collector
  (fine) — animation only on like.
- Infinite transitions in `Loading`, `WelcomeScreen`, `BlendScreen`, `VoiceOverlay`,
  `HeyAalap` overlay: check they leave composition when not visible.
- Large composables (`HomeScreen` 1.2k, `PlayerScreen` 1.6k lines): recomposition scope
  not audited — *needs Layout Inspector recomposition counts*.

## Network / database overhead
- Hourly `LibrarySyncWorker` re-reads full Spotify liked songs (all pages) and followed
  artists, plus YouTube library, even when unchanged.
- App start: three Home cache warm-ups + YouTube library sync (after 4 s) + visitorData.
- `BlendSync.pull` every 60 s while a Blend screen is on screen.
- Many SharedPreferences files with JSON blobs: full rewrite per edit; first read of each
  file on the main thread is possible (not audited).
- `RecoDb`: indexes exist for lookups; write batching not audited.

## Background tasks, timers, listeners
| Item | Frequency | Assessment |
|---|---|---|
| `PlaybackService` widget ticker | wakes every **500 ms for the service lifetime**, even paused/screen off | Cheap per wake but a perpetual timer; should run only while playing + interactive + widget placed (event-driven start/stop). **Top candidate.** |
| `SongPlayer.startPositionWatch` | 1 Hz (4 Hz last 20 s) while player exists; hops to Main several times per tick | Needed for preload/crossfade/position save; could stop when paused. |
| `HomeViewModel` new-window check | every 5 min while VM alive (incl. background, VM survives in back stack) | Small; could be lifecycle-gated or replaced by on-resume check. |
| `OfflineState` network callback | process lifetime | Appropriate. |
| `LibrarySyncWorker` | 1 h, network-constrained | Could be 6–12 h or conditional; trade-off with freshness. |
| Wake locks (`holdAwake`, ExoPlayer wake mode) | while playing / between songs | Required for reliability (7.0.0 fix); verify always released. |

## Ranked optimisation candidates
| # | Change | Expected impact | Risk |
|---|---|---|---|
| 1 | Widget ticker: start only while playing & interactive & widget placed; stop otherwise | Removes a perpetual 2 Hz wake-up; battery while paused | Low |
| 2 | `startPositionWatch`: suspend while paused / idle | Fewer wake-ups while paused with service alive | Low–Med (preload/crossfade timing) |
| 3 | `updateQueue` append path: register only new songs; cap/clear registries (e.g. keep current queue + LRU) | Removes O(n²) work and unbounded growth in long sessions | Med (lossless/YouTube matching relies on registries) |
| 4 | PlayerScreen progress 300 ms → 500–1000 ms | Fewer recompositions with player open | Low |
| 5 | DownloadsScreen poll → `onDownloadsChanged` event | Removes 2.5 Hz polling on that screen | Low |
| 6 | Library sync interval / conditional sync | Less background network & CPU hourly | Low–Med (freshness) |
| 7 | Audit infinite transitions & large-screen recomposition | Unknown — needs profiling first | Low |
| 8 | Measure AudioFeatureTap cost; skip when features already stored | Unknown | Low |

Each item needs a before/after measurement on a release build before it is claimed.
