package com.music.aalap

import com.music.aalap.data.recommendation.engine.RecoDb
import com.music.aalap.data.sql.AppleSqlDb

/**
 * Called once when the iPhone app starts: points the shared engine at the iPhone's storage
 * (UserDefaults for small settings, an sqlite3 file in Application Support for learning data).
 * The signed-in user is whatever [userId] says (the app has one user per install).
 */
fun installAppleDefaults(userId: String = "local") {
    com.music.aalap.data.recommendation.engine.Engine.host = com.music.aalap.core.AalapEngineHost
    Kv.install { name -> AppleKeyValueStore(name) }
    RecoDb.install(
        open = { AppleSqlDb.openInAppSupport(RecoDb.NAME, RecoDb.VERSION, RecoDb.SCHEMA) },
        user = { userId },
    )
    // Liked songs count in your taste, as on Android (they come from the phone's own likes here).
    com.music.aalap.data.recommendation.engine.Personalizer.sources = object : com.music.aalap.data.recommendation.engine.TasteSources {
        override fun likedAppIds(c: Any?): Set<Int> = com.music.aalap.core.AalapLibrary.likedAppIds()
    }
    // A song YouTube Music suggested plays that exact video, as on Android.
    com.music.aalap.data.recommendation.engine.SongBridge.onVideoId = { q, id -> com.music.aalap.core.YouTubeStream.rememberVideo(q, id) }
}
