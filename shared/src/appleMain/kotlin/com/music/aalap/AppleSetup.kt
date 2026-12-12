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
}
