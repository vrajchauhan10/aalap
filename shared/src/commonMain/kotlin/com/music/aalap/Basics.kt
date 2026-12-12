package com.music.aalap

/** Logging for shared code. Android points [sink] at Logcat; elsewhere it prints. */
object Log {
    var sink: (Char, String, String) -> Unit = ::platformLog
    fun d(tag: String, msg: String) = sink('d', tag, msg)
    fun w(tag: String, msg: String) = sink('w', tag, msg)
}

/**
 * A thread-safe map that keeps the [max] most recently used entries: the per-song lookups of the
 * recommendation engine must not grow for as long as the app runs.
 */
class LruMap<K : Any, V : Any>(private val max: Int) {
    private val lock = Lock()
    private val map = LinkedHashMap<K, V>()

    fun get(key: K): V? = lock.withLock { map.remove(key)?.also { map[key] = it } }
    operator fun set(key: K, value: V) = put(key, value)
    fun put(key: K, value: V) {
        lock.withLock {
            map.remove(key); map[key] = value
            while (map.size > max) map.remove(map.keys.first())
        }
    }
    fun remove(key: K) { lock.withLock { map.remove(key) } }
    fun clear() { lock.withLock { map.clear() } }
    fun evictAll() = clear()
    val size: Int get() = lock.withLock { map.size }
}

/** Small settings and counters that survive restarts (Android SharedPreferences, iPhone UserDefaults). */
interface KeyValueStore {
    fun getString(key: String, default: String? = null): String?
    fun putString(key: String, value: String)
    fun getLong(key: String, default: Long = 0L): Long
    fun putLong(key: String, value: Long)
    fun getBoolean(key: String, default: Boolean = false): Boolean
    fun putBoolean(key: String, value: Boolean)
    fun remove(key: String)
}

/** Named key-value files. Each platform calls [install] once at start-up. */
object Kv {
    private var factory: ((String) -> KeyValueStore)? = null
    private val open = HashMap<String, KeyValueStore>()
    private val lock = Lock()

    fun install(open: (String) -> KeyValueStore) { factory = open; lock.withLock { this.open.clear() } }

    fun named(name: String): KeyValueStore = lock.withLock {
        open.getOrPut(name) { (factory ?: error("Kv.install() was not called"))(name) }
    }
}

/** An in-memory [KeyValueStore] (tests, and a safe default). */
class MemoryKeyValueStore : KeyValueStore {
    private val m = HashMap<String, Any>()
    override fun getString(key: String, default: String?) = m[key] as? String ?: default
    override fun putString(key: String, value: String) { m[key] = value }
    override fun getLong(key: String, default: Long) = m[key] as? Long ?: default
    override fun putLong(key: String, value: Long) { m[key] = value }
    override fun getBoolean(key: String, default: Boolean) = m[key] as? Boolean ?: default
    override fun putBoolean(key: String, value: Boolean) { m[key] = value }
    override fun remove(key: String) { m.remove(key) }
}

/**
 * What the app sends to start a song from Spotify metadata ("spotify:track:ID|title artist"),
 * written once so Android and iPhone name songs identically.
 */
object PlayQuery {
    const val SPOTIFY_TRACK_PREFIX = "spotify:track:"
    private val feat = Regex("""\s*[\(\[]\s*(feat|ft)\..*?[\)\]]""", RegexOption.IGNORE_CASE)

    fun build(spotifyTrackId: String, title: String, artist: String): String {
        val searchText = listOf(title.replace(feat, "").trim(), artist).filter { it.isNotBlank() }.joinToString(" ")
        return if (spotifyTrackId.isBlank()) searchText else "$SPOTIFY_TRACK_PREFIX$spotifyTrackId|$searchText"
    }
}
