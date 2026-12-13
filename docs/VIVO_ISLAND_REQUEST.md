# Request: add Aalap to vivo's Origin Island music card list

Send this to vivo developer support / the vivo open platform (OriginOS "Origin Island" or "Music card" partner
contact). Fill in the contact details yourself; nothing here has been sent.

## Request
Please add the Android music player **Aalap** (`com.music.aalap`) to the supported-app list of the OriginOS
music card (`com.vivo.musicwidgetmix`) so Origin Island shows the standard music card (cover, wave bars,
previous / play-pause / next / like) the way it does for Spotify, YouTube Music, Gaana and JioSaavn.

## Why it doesn't work today
On a vivo V80 the music card never picks Aalap up, even though Aalap publishes a normal media session. The card
app (`com.vivo.musicwidgetmix` 17.0.12.0) contains the message "sendNotification whitelist not contain mPackageName"
and a built-in package list, so it looks like the package list, not the app, that decides.
Aalap works around it with a generic Android 16 live-update chip, which has no wave bars, no like button and
plain text buttons, so it looks much worse than the real music card.

## App details
| | |
|---|---|
| App name | Aalap |
| Package | `com.music.aalap` |
| Version | 9.9.0 (versionCode 115), minSdk 26 |
| Type | Music player (streams music; metadata from Spotify, audio from JioSaavn / YouTube / Gaana) |
| Signing certificate SHA-256 | `1c1e8f2cfb03494bcde526b2a3ca25d0ddbcd9334b648600b174a46581a3e6c1` |
| Distribution | GitHub releases (https://github.com/vrajchauhan10/aalap), single developer |

## How it follows the platform's media rules
- Playback runs in a Media3 `MediaLibraryService` (`androidx.media3.session.MediaLibraryService`) as a
  `mediaPlayback` foreground service.
- A real `MediaSession` with title, artist, album art, duration and position; actions: play, pause, previous,
  next, seek; custom actions: like, shuffle.
- Media-style notification (`category=transport`), ongoing while playing; notification permission requested.
- Verified on: vivo V80 (V2648), OriginOS (`ro.vivo.os.version=17.0`, build `PD2620BF_EX_A_17.0.13.7.W30.V000L1`),
  Android 17 (SDK 37), music card app `com.vivo.musicwidgetmix` 17.0.12.0.

## What I'm asking for
1. Add `com.music.aalap` to the music card allowlist (server-side or in the next OriginOS update).
2. If vivo has a developer onboarding process for music apps (forms, store listing, signature check), tell me
   what is needed; the certificate above is the one every Aalap release is signed with.

## Evidence to attach
- Screenshot: Spotify playing, island shows cover + wave bars.
- Screenshot: Aalap playing, island shows only the generic chip with a timer.
- Optional: the string `sendNotification whitelist not contain mPackageName` found inside `com.vivo.musicwidgetmix` (seen in the app's code, not captured as a live log).
