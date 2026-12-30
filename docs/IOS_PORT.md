# iOS port (Kotlin Multiplatform, phased)

Goal: an iOS app that shares as much Kotlin as possible with Android, without breaking the
Android app at any step. Each phase ends with Android building and its tests passing.

| Phase | What | Status |
|---|---|---|
| 1 | Shared code: `spotify` module → KMP (jvm + iOS) | **done** (compiles for iOS; not linked/run — needs Xcode) |
| 1b | `shared` module: pure logic out of `app` (models, song matching, vibe/fusion/harmony, key/audio features, queue nav, search rank, lyric match) + 56 tests in commonTest | **done** (iOS compile only) |
| 1c | JioSaavn/Gaana clients, `QueuePicker`, `SongVec` (needs `java.util.Random`-identical RNG), preferences as an interface | next |
| 2a | `iosApp/` SwiftUI app running `SelfCheck` (shared logic + live Spotify token) | **done, verified on iPhone 11 (iOS 26.2.1)**: 6/6 checks pass |
| 2b | Real app: Aalap icon, Spotify login (WKWebView → sp_dc in Keychain), Home, Search, Library/Liked/playlists/albums/artists, AVPlayer queue with JioSaavn streams, endless play (song radio), background audio, lock screen + Control Center | **installed and running on iPhone 11**; flows need checking by hand |
| 2c | Lyrics (Spotify → LRCLIB, synced, tap to seek), like/unlike, add to / create playlist, artist pages, saved albums + followed artists, downloads (offline), recently played, repeat/shuffle/speed/sleep timer, editable queue, Canvas videos, Settings (quality, videos, autoplay), update check → SideStore | **built; not yet installed on the phone** |
| 2 | `iosApp/` Xcode project (SwiftUI shell or Compose Multiplatform): Spotify sign-in (WKWebView → `sp_dc`), search, play from JioSaavn via AVPlayer | |
| 3 | Background audio (AVAudioSession), queue, lock screen / Control Center (MPNowPlayingInfoCenter, MPRemoteCommandCenter) | |
| 4 | YouTube stream resolution on iOS (no NewPipe/Rhino: JavaScriptCore for cipher/n-transform) | |
| 5 | Recommendations DB (SQLite), lyrics, Canvas, settings, the rest | |

## Where iPhone code lives (Dec 2026)
Everything iPhone-only is under `iosApp/`: Swift in `AalapIOS/` + `AalapWidget/`, Kotlin in
`core/` (Gradle module `:ios-core`, which builds `AalapShared.framework`). It depends on `:shared`
and `:spotify`; nothing depends on it. `:app` depends on `:shared` only, so an iPhone change can't
alter the Android app. `:shared` has no network or Spotify dependency any more. Older notes below
that say `shared/core/…` mean `iosApp/core/…`.

## Requirements
- Xcode (full app, not Command Line Tools): `sudo xcode-select -s /Applications/Xcode.app`.
- Install on a phone: sideload with Xcode (free Apple ID: re-sign every 7 days; paid
  developer account: yearly). App Store review would not accept the stream sources.

## Not portable / differs on iOS
- Android Auto, home-screen widgets, WorkManager hourly sync (iOS: BGAppRefreshTask, best effort).
- Audio offload, ExoPlayer SimpleCache (iOS: AVPlayer + own cache), gapless/crossfade need AVQueuePlayer work.
- SpotiFLAC (`spotify/src/jvmMain`) and Soulseek until a later phase.

## Running on an iPhone (free Apple ID)
1. Xcode → Settings → Accounts: add the Apple ID (team is set in the project: `DEVELOPMENT_TEAM`).
2. iPhone: Developer Mode on; after the first install, Settings → General → VPN & Device
   Management → trust the developer.
3. `xcodebuild -project iosApp/Aalap.xcodeproj -scheme Aalap -destination 'id=<UDID>' -allowProvisioningUpdates build`,
   then `xcrun devicectl device install app --device <UDID> <path>/Aalap.app` and
   `xcrun devicectl device process launch --device <UDID> --console com.music.aalap.ios`
   (prints `SELFCHECK PASS/FAIL` lines). Free-account installs expire after 7 days.

## Free updates (no paid Apple account): SideStore
- `scripts/ios-release.sh` builds `dist/Aalap-<version>.ipa` (unsigned; SideStore signs it with
  the user's free Apple ID) and `dist/sidestore.json` (a SideStore/AltStore source).
- Attach both to the GitHub release with tag `v<version>` (same release as the Android APK).
- In SideStore: Sources → add `https://github.com/vrajchauhan10/aalap/releases/latest/download/sidestore.json`.
- The app checks `releases/latest` for `Aalap-<version>.ipa` every 6 h (Settings → Check now) and
  opens `sidestore://install?url=…` (AltStore, then the release page as fallbacks).
- SideStore refreshes the 7-day free signature by itself on Wi-Fi; free accounts allow 3 sideloaded apps.

## YouTube audio on iPhone — on (2026-12-23): the Vision Pro player
`YouTubeStream.audioUrl` asks YouTube's `VISIONOS` player (client 101, version 1.02, Safari-on-Mac
User-Agent, visitorData from a WEB_REMIX browse). It answers with direct itag 140 m4a links (~130 kbps)
that download in full: probed on three songs, ranges at the start, middle and end all 206, also with
AVPlayer's own `AppleCoreMedia` User-Agent. The `userAgent` field **inside** the request's client
context is required: without it two of three songs 403'd after the first chunk. No PO token, no
cipher, no JavaScript, so `PoTokenWebView` is not started. yt-dlp 2026.12.12's `visionos` client
downloaded the same full file (8,206,252 bytes). Android got the same client (`YouTubeClient.VISIONOS`,
first in `STREAM_FALLBACK_CLIENTS`; `userAgentInContext`). It's an unreleased YouTube client and
may stop working: the older notes below describe the alternatives.

## YouTube on iOS (history)
Probe 2026-12-11: IOS client gives a direct itag 140 URL but only the first 1 MiB downloads
without a PO token (403 after); ANDROID_VR clients answer LOGIN_REQUIRED from this network.
Needs the PoToken generator (`com.metrolist.music.utils.potoken`, BotGuard in a WebView)
ported to WKWebView, plus visitor data; cipher/SABR as on Android if those clients are used.

## Notes
- Kotlin/Native regex: no `\p{N}` (use `\p{Nd}\p{Nl}\p{No}`, identical) and no script classes
  (`\p{IsLatin}` → `PodcastMatch.isLatinLetter`, ranges generated from JDK 17, checked by
  `LatinLetterTest`). Patterns fail when built, which breaks the whole object's initialisation.
- Ktor iOS is pinned to 3.3.3 in `spotify/build.gradle.kts` while the project is on Kotlin 2.2.0.

## YouTube audio on iPhone — status (2026-12-12): built, switched off
What works: the shared `PoTokenMinter` (`core/PoToken.kt`, same Create / GenerateIT / mint steps as Android) runs BotGuard in a hidden WKWebView (`PoTokenWebView.swift` + `po_token.html`, a copy of the Android asset) and mints tokens in the iOS simulator (~13 s the first time). `YouTubeStream` (`core/YouTubeStream.kt`) searches YouTube Music, asks the IOS client (version 20.10.4) for the player answer, picks the best m4a link, checks its length against the Spotify length and adds `&pot=`. All of it is unit-tested (`PoTokenTest.kt`).
What doesn't: with or without the token (bound to the video id or to the visitor session) bytes after the first 1 MiB return 403, so a song would play ~30 s and stall. `YouTubeStream.enabled` is false and the app doesn't start the web view, so nothing runs.
Probe results (plain HTTP, no cookies): `ANDROID_MUSIC` / `ANDROID_VR`: LOGIN_REQUIRED. IOS 21.26+ / 21.29: only `serverAbrStreamingUrl` (YouTube's own streaming format), no links; an HLS audio-only playlist exists for a few videos only (checked 1 of 6) and plays fully with no token. IOS 20.10.4: direct links, 1 MiB limit.
Ideas not tried: mint with a logged-in session (cookies / dataSyncId), run the page inside a real WKWebView on screen, test on a real iPhone (the simulator may be treated differently), or the SABR streaming protocol. To switch on: set `YouTubeStream.minter = PoTokenMinter(js: PoTokenWebView())` in `AalapApp.init` and `YouTubeStream.enabled = true`.
Until then iPhone audio is JioSaavn only.

## Gaana on iPhone (2026-12-12)
Shared `GaanaSource` (same rules as Android: title/artist/length ±8 s, AES-CBC link decrypt via `aesCbcDecrypt`), used after JioSaavn. Verified live on the Mac native runtime (found "Tum Hi Ho" and decrypted an HLS link). The iOS 27.2 *simulator* refuses gaana.com's certificate (new Let's Encrypt root "YR", Oct 2026, not in the simulator's trust store yet), so no live test runs there; a phone on an older iOS may lack that root too, in which case Gaana quietly returns nothing and the next source is tried. We don't bypass certificate checks.
