package com.music.aalap.core

import com.music.aalap.data.recommendation.engine.RecoDb
import com.music.aalap.nowMs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * The learned data (what you played, liked and skipped, and the song map) as a backup file, in the
 * same format Android's backup uses: a file made on either phone restores on the other. iPhone
 * settings aren't in it (`prefs` stays empty so Android accepts the file).
 */
object AalapBackup {
    private const val FORMAT = 1

    fun export(appVersion: String): String = Json.encodeToString(JsonObject.serializer(), buildJsonObject {
        put("aalap_backup", FORMAT)
        put("made_at", nowMs())
        put("app_version", appVersion)
        put("prefs", JsonObject(emptyMap()))
        put("db", Json.parseToJsonElement(RecoDb.get().exportJson()))
    })

    /** Restores a backup's learned data; false when [text] isn't a backup (nothing is changed then). */
    fun restore(text: String): Boolean = try {
        val root = Json.parseToJsonElement(text).jsonObject
        if (root["aalap_backup"]?.jsonPrimitive?.int != FORMAT) false else {
            val rows = root["db"]?.jsonObject
            if (rows != null) {
                val db = RecoDb.get()
                db.importJson(Json.encodeToString(JsonObject.serializer(), rows))
                // Restored under another sign-in: the backup's listening becomes this profile's.
                val from = rows["user_taste"]?.jsonArray?.firstOrNull()?.jsonObject?.get("user_id")?.jsonPrimitive?.content.orEmpty()
                if (from.isNotBlank()) db.adoptUser(from, RecoDb.userId())
            }
            true
        }
    } catch (e: Exception) { false }
}
