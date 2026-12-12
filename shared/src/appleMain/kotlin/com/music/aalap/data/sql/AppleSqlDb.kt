@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.music.aalap.data.sql

import cnames.structs.sqlite3
import cnames.structs.sqlite3_stmt
import com.music.aalap.sqlite.*
import kotlinx.cinterop.*
import platform.Foundation.NSFileManager
import platform.Foundation.NSRecursiveLock
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSUserDomainMask

/** [SqlDb] on the system sqlite3 (iPhone / Mac). One connection, one lock; see [SqlDb.transaction]. */
class AppleSqlDb(path: String, version: Int, schema: List<String>) : SqlDb {
    private val lock = NSRecursiveLock()
    private var db: CPointer<sqlite3>? = null
    private var depth = 0
    private var failed = false

    init {
        memScoped {
            val h = alloc<CPointerVar<sqlite3>>()
            val rc = sqlite3_open_v2(path, h.ptr, SQLITE_OPEN_READWRITE or SQLITE_OPEN_CREATE or SQLITE_OPEN_FULLMUTEX, null)
            db = h.value
            if (rc != SQLITE_OK) error("sqlite open failed ($rc): $path")
        }
        sqlite3_busy_timeout(db, 5_000)
        val current = query("PRAGMA user_version").firstOrNull()?.int(0) ?: 0
        if (current < version) {
            transaction { schema.forEach { exec(it) } }
            exec("PRAGMA user_version = $version")
        }
    }

    private fun err(what: String): Nothing = error("$what: ${sqlite3_errmsg(db)?.toKString()}")

    private fun <T> locked(block: () -> T): T { lock.lock(); try { return block() } finally { lock.unlock() } }

    private fun <R> withStatement(sql: String, args: Array<out Any?>, use: (CPointer<sqlite3_stmt>) -> R): R = locked {
        memScoped {
            val h = alloc<CPointerVar<sqlite3_stmt>>()
            if (sqlite3_prepare_v2(db, sql, -1, h.ptr, null) != SQLITE_OK) err("prepare '$sql'")
            val st = h.value!!
            try {
                args.forEachIndexed { k, a -> bind(st, k + 1, a) }
                use(st)
            } finally { sqlite3_finalize(st) }
        }
    }

    private fun bind(st: CPointer<sqlite3_stmt>, i: Int, a: Any?) {
        val rc = when (a) {
            null -> sqlite3_bind_null(st, i)
            is Int -> sqlite3_bind_int64(st, i, a.toLong())
            is Long -> sqlite3_bind_int64(st, i, a)
            is Double -> sqlite3_bind_double(st, i, a)
            is String -> sqlite3_bind_text(st, i, a, -1, TRANSIENT)
            is ByteArray -> if (a.isEmpty()) sqlite3_bind_zeroblob(st, i, 0)
                else a.usePinned { sqlite3_bind_blob(st, i, it.addressOf(0), a.size, TRANSIENT) }
            else -> error("unsupported sql argument ${a::class}")
        }
        if (rc != SQLITE_OK) err("bind")
    }

    override fun exec(sql: String, vararg args: Any?): Int = withStatement(sql, args) { st ->
        while (true) {
            val rc = sqlite3_step(st)
            if (rc == SQLITE_DONE) break
            if (rc != SQLITE_ROW) { if (depth > 0) failed = true; err("step '$sql'") }
        }
        sqlite3_changes(db)
    }

    override fun query(sql: String, vararg args: Any?): List<SqlRow> = withStatement(sql, args) { st ->
        val n = sqlite3_column_count(st)
        val names = List(n) { sqlite3_column_name(st, it)?.toKString().orEmpty() }
        val out = ArrayList<SqlRow>()
        while (true) {
            val rc = sqlite3_step(st)
            if (rc == SQLITE_DONE) break
            if (rc != SQLITE_ROW) err("step '$sql'")
            out += SqlRow(names, Array(n) { i ->
                when (sqlite3_column_type(st, i)) {
                    SQLITE_INTEGER -> sqlite3_column_int64(st, i)
                    SQLITE_FLOAT -> sqlite3_column_double(st, i)
                    SQLITE_TEXT -> sqlite3_column_text(st, i)?.reinterpret<ByteVar>()?.toKString().orEmpty()
                    SQLITE_BLOB -> {
                        val len = sqlite3_column_bytes(st, i)
                        if (len == 0) ByteArray(0) else sqlite3_column_blob(st, i)!!.readBytes(len)
                    }
                    else -> null
                }
            })
        }
        out
    }

    override fun <T> transaction(body: () -> T): T = locked {
        if (depth == 0) { failed = false; exec("BEGIN IMMEDIATE") }
        depth++
        val result = try {
            body()
        } catch (t: Throwable) {
            failed = true
            depth--
            if (depth == 0) runCatching { exec("ROLLBACK") }
            throw t
        }
        depth--
        if (depth == 0) exec(if (failed) "ROLLBACK" else "COMMIT")
        result
    }

    companion object {
        private val TRANSIENT = (-1L).toCPointer<CFunction<(COpaquePointer?) -> Unit>>()

        /** Opens (creating if needed) [name] in the app's private Application Support folder. */
        fun openInAppSupport(name: String, version: Int, schema: List<String>): AppleSqlDb {
            val dir = (NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).firstOrNull() as? String)
                ?: error("no Application Support folder")
            NSFileManager.defaultManager.createDirectoryAtPath(dir, true, null, null)
            return AppleSqlDb("$dir/$name", version, schema)
        }
    }
}
