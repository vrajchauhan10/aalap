package com.music.aalap.data.cloud

import android.content.Context
import android.util.Base64
import android.util.Log
import com.music.aalap.BuildConfig
import com.music.aalap.data.cloud.LibraryMerge.Entry
import com.music.aalap.data.entity.SongsModel
import com.music.aalap.data.local.AalapPlaylists
import com.music.aalap.data.preferences.LikedLibrary
import com.music.aalap.data.recommendation.FirestoreRest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Your likes and Aalap playlists, saved with your Google sign-in, so a new phone (or a
 * reinstall) gets them back by signing in. Optional: without it everything stays on the phone.
 *
 * Firestore: users/{uid}/library/{0..7} = { data }, a zipped share of the library each. Only
 * that Google account can read it (docs/GOOGLE_SIGN_IN.md has the security rule). It has its
 * own sign-in file, so Blend's anonymous id, and the Blends tied to it, are untouched.
 *
 * Battery: nothing runs on a timer. It syncs when Aalap opens (at most every 15 minutes) and
 * once, a few seconds after you change something.
 */
object CloudLibrary {
    private const val TAG = "CloudLibrary"
    private const val AUTH = "google_auth"
    private const val SHARDS = 8
    private const val OPEN_EVERY_MS = 15 * 60_000L
    private const val AFTER_CHANGE_MS = 8_000L

    enum class State { OFF, SYNCING, SAVED, OFFLINE, SIGN_IN_AGAIN }

    val state = MutableStateFlow(State.OFF)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    @Volatile private var pending: Job? = null
    @Volatile private var lastSync = 0L
    @Volatile private var rest: FirestoreRest? = null

    /** The Firebase project has Google sign-in set up; without it the button isn't shown. */
    val available: Boolean get() = BuildConfig.FIREBASE_PROJECT.isNotBlank() && BuildConfig.GOOGLE_WEB_CLIENT_ID.isNotBlank()

    private fun auth(c: Context) = c.getSharedPreferences(AUTH, Context.MODE_PRIVATE)
    fun email(c: Context): String = auth(c).getString("email", null).orEmpty()
    fun signedIn(c: Context): Boolean = available && auth(c).contains("refresh")

    private fun rest(c: Context) = rest ?: FirestoreRest(c.applicationContext, AUTH, anonymous = false).also { rest = it }

    /** What you added and removed, by time, per Google account (it survives a log-out). */
    private fun log(c: Context) = auth(c).getString("uid", null)?.let { c.getSharedPreferences("cloud_log_$it", Context.MODE_PRIVATE) }

    /** Signs in with Google's [idToken] and brings both libraries together. Not on the main thread. */
    fun signIn(c: Context, idToken: String, email: String) {
        rest(c).signInWithGoogle(idToken)
        auth(c).edit().putString("email", email).commit()
        request(c, 0)
    }

    /** Stops saving on this phone. What's here and what's saved online both stay. */
    fun signOut(c: Context) {
        pending?.cancel()
        auth(c).edit().clear().commit()
        rest = null
        lastSync = 0
        state.value = State.OFF
    }

    fun onAppOpen(c: Context) {
        if (signedIn(c) && System.currentTimeMillis() - lastSync > OPEN_EVERY_MS) request(c, 0)
    }

    // ── what you change ─────────────────────────────────────────────────────

    fun likeKey(id: String) = "like:$id"

    fun added(c: Context, keys: Collection<String>) = note(c, keys, +1)
    fun removed(c: Context, keys: Collection<String>) = note(c, keys, -1)

    private fun note(c: Context, keys: Collection<String>, sign: Int) {
        if (keys.isEmpty() || !signedIn(c)) return
        val now = System.currentTimeMillis()
        log(c)?.edit()?.apply { keys.forEach { putLong(it, sign * now) } }?.apply()
        request(c, AFTER_CHANGE_MS)
    }

    /** A playlist's changes: itself when it's new or renamed, and each song added or taken out. */
    fun playlistsChanged(c: Context, before: List<AalapPlaylists.Playlist>, after: List<AalapPlaylists.Playlist>) {
        if (!signedIn(c)) return
        val old = keys(before); val new = keys(after)
        val renamed = after.filter { a -> before.any { it.id == a.id && it.name != a.name } }.map { "pl:${it.id}" }
        added(c, (new - old) + renamed)
        removed(c, old - new)
    }

    private fun keys(list: List<AalapPlaylists.Playlist>): Set<String> =
        list.flatMapTo(HashSet()) { p -> listOf("pl:${p.id}") + p.songs.map { "ps:${p.id}|${it.id}" } }

    // ── sync ────────────────────────────────────────────────────────────────

    private fun request(c: Context, after: Long) {
        val app = c.applicationContext
        // A burst of likes is one sync: each change restarts the wait.
        pending?.cancel()
        pending = scope.launch {
            delay(after)
            // Once it has started it runs to the end, so a new change can't cut a save in half.
            scope.launch { sync(app) }
        }
    }

    private suspend fun sync(c: Context) = lock.withLock {
        if (!signedIn(c)) return@withLock
        state.value = State.SYNCING
        runCatching {
            // Another phone saving at the same moment makes ours start again from its version.
            repeat(4) { if (syncOnce(c)) { lastSync = System.currentTimeMillis(); state.value = State.SAVED; return@withLock } }
            state.value = State.OFFLINE
        }.onFailure { e ->
            Log.w(TAG, "sync: $e")
            val code = (e as? FirestoreRest.HttpError)?.code
            state.value = if (code == 400 || code == 401 || e is FirestoreRest.SignedOut) State.SIGN_IN_AGAIN else State.OFFLINE
        }
    }

    /** False when another phone changed the saved library meanwhile. */
    private fun syncOnce(c: Context): Boolean {
        val r = rest(c)
        val path = "users/${r.signIn()}/library"
        val docs = (0 until SHARDS).associateWith { r.get(path, "$it") }
        val cloud = HashMap<String, Entry>()
        docs.values.forEach { d -> (d?.fields?.get("data") as? String)?.let { cloud += unpack(it) } }

        val log = log(c)?.all.orEmpty().mapNotNull { (k, v) -> (v as? Long)?.let { k to it } }.toMap()
        val here = here(c)
        val merged = LibraryMerge.merge(cloud, LibraryMerge.local(here, log))

        val was = cloud.entries.groupBy { shard(it.key) }
        merged.entries.groupBy { shard(it.key) }.forEach { (n, part) ->
            val now = part.associate { it.key to it.value }
            if (now == was[n].orEmpty().associate { it.key to it.value }) return@forEach
            val fields = mapOf("data" to pack(now))
            val doc = docs[n]
            val ok = if (doc == null) r.create(path, "$n", fields) else r.update(path, "$n", fields, ifUpdateTime = doc.updateTime)
            if (!ok) return false
        }
        // Signed out while it was saving: leave this phone's library alone.
        if (signedIn(c)) apply(c, merged, here.keys)
        return true
    }

    private fun shard(key: String) = Math.floorMod(key.hashCode(), SHARDS)

    /** Everything this phone holds now, as key → details. */
    private fun here(c: Context): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        LikedLibrary.all(c).forEachIndexed { i, s -> out[likeKey(s.id.toString())] = AalapPlaylists.toJson(s).put("n", i).toString() }
        AalapPlaylists.all(c).forEach { p ->
            out["pl:${p.id}"] = JSONObject().put("name", p.name).put("created", p.createdAt).toString()
            p.songs.forEachIndexed { i, s -> out["ps:${p.id}|${s.id}"] = AalapPlaylists.toJson(s).put("n", i).toString() }
        }
        return out
    }

    /** Puts what the merge added or removed onto this phone. Untouched when there's nothing new. */
    private fun apply(c: Context, merged: Map<String, Entry>, had: Set<String>) {
        // Changed while the sync ran (you liked a song): that is newer, the next sync handles it.
        val now = here(c).keys
        val add = merged.filter { (k, e) -> !e.removed && k !in had && k !in now }
        // Still liked on Spotify or YouTube Music: their sync would only bring it straight back.
        val service = listOf("LikedSongsFromSpotify", "LikedSongsFromYouTube")
            .flatMapTo(HashSet()) { c.getSharedPreferences(it, Context.MODE_PRIVATE).getStringSet("ids", null).orEmpty() }
        val drop = merged.filter { (k, e) -> e.removed && k in had && k in now && k.removePrefix("like:") !in service }.keys
        if (add.isEmpty() && drop.isEmpty()) return

        fun songs(prefix: String) = add.filterKeys { it.startsWith(prefix) }.values
            .map { JSONObject(it.data) }.sortedBy { it.optInt("n") }.map(AalapPlaylists::toSong)

        com.music.aalap.data.preferences.applyCloudLikes(
            c, songs("like:"), drop.filter { it.startsWith("like:") }.mapNotNull { it.removePrefix("like:").toIntOrNull() }.toSet(),
        )

        if (add.keys.none { !it.startsWith("like:") } && drop.none { !it.startsWith("like:") }) return
        val kept = AalapPlaylists.all(c).filter { "pl:${it.id}" !in drop }
        val fresh = add.filterKeys { it.startsWith("pl:") }.map { (k, e) ->
            val o = JSONObject(e.data)
            AalapPlaylists.Playlist(k.removePrefix("pl:"), o.optString("name"), o.optLong("created"), emptyList())
        }
        AalapPlaylists.replaceFromCloud(c, (kept + fresh).map { p ->
            val stay = p.songs.filter { "ps:${p.id}|${it.id}" !in drop }
            p.copy(songs = (stay + songs("ps:${p.id}|")).distinctBy(SongsModel::id))
        }.sortedByDescending { it.createdAt })
    }

    // ── packing ─────────────────────────────────────────────────────────────

    internal fun pack(entries: Map<String, Entry>): String {
        val o = JSONObject()
        entries.toSortedMap().forEach { (k, e) ->
            o.put(k, JSONObject().put("t", e.at).apply { if (e.removed) put("x", true) else put("d", e.data) })
        }
        val bytes = ByteArrayOutputStream()
        GZIPOutputStream(bytes).use { it.write(o.toString().toByteArray()) }
        return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }

    internal fun unpack(data: String): Map<String, Entry> {
        val o = JSONObject(GZIPInputStream(Base64.decode(data, Base64.NO_WRAP).inputStream()).bufferedReader().use { it.readText() })
        return o.keys().asSequence().associateWith { k -> o.getJSONObject(k).let { Entry(it.getLong("t"), it.optBoolean("x"), it.optString("d")) } }
    }
}
