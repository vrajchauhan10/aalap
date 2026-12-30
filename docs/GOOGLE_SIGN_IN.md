# Google sign-in (likes and playlists saved to your account)

Android code: `data/cloud/` (`GoogleSignIn` = account sheet, `CloudLibrary` = saving,
`LibraryMerge` = the rule for joining two phones), `ui/components/GoogleButton`. The button is on
the first screen and under Settings → Backup. **It stays hidden until the setup below is done.**

## Setup in the Firebase console (project `aalap-989b2`, once)
Done 2026-12-15. Verified on the vivo V2648 (release build): the account sheet signed in, the
first save finished ("Likes and Aalap playlists are saved"), so the rule allows it.
1. **Authentication → Sign-in method → Add provider → Google → Enable**, choose a support email, Save.
2. **Project settings → Your apps → Aalap (Android) → Add fingerprint**, SHA-1 of the signing key:
   `C7:00:98:AA:B7:3B:8F:09:2D:79:3A:2A:3B:17:CE:FE:53:90:F3:42`
   (`keytool -list -v -keystore ~/.android/debug.keystore -storepass android`)
3. On the same page download **google-services.json** and replace `app/google-services.json`.
4. **Firestore Database → Rules**: add this next to the existing `blends` rule (don't replace it), Publish:
   ```
   match /users/{uid}/library/{part} {
     allow read, write: if request.auth != null && request.auth.uid == uid;
   }
   ```
5. Build again: the button appears.

## How it behaves
- Saved: only information, never audio: per song its title, artists, album, cover link, length,
  explicit flag, Spotify id and play link (about 300 bytes zipped to under 100). 238 likes ≈ 20 KB.
- Downloads come back by themselves: likes brought back by a sign-in start "Auto-download Liked
  Songs" straight away (when that setting is on, on Wi-Fi). The setting itself isn't saved.
- Saved: Liked Songs (with their details) and Aalap playlists. Not saved: sign-ins, downloads,
  history, taste (the backup file has the last two).
- Added stays added. A song missing on one phone is never treated as removed; only an unlike or a
  deleted playlist removes it, and the newest change wins.
- Syncs when Aalap opens (at most every 15 minutes) and once, 8 s after a change. No timer.
- Logging out of Aalap signs out of this first, so clearing the phone can't reach the saved copy.
- Stored as 8 zipped parts in `users/{uid}/library`; a sync reads 8 documents and writes only
  the parts that changed (Firestore's free plan: 50,000 reads and 20,000 writes a day).
- The sign-in has its own file (`google_auth`), kept out of phone backups. Blend keeps its
  anonymous id, so existing Blends aren't affected.

## iPhone
Not built: the iPhone app has no likes or playlists of its own yet (it shows Spotify's), so there
is nothing to save. Build those first, then sign in with `ASWebAuthenticationSession` and the same
Firestore documents.
