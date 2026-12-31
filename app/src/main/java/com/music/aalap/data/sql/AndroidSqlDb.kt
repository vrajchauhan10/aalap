package com.music.aalap.data.sql

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * [SqlDb] on Android's built-in SQLite. Same file and schema as before the iPhone port, so
 * existing phones keep their learned data. A write or transaction holds [lock] first and the SQLite
 * transaction second (same order everywhere, so two threads can't deadlock).
 *
 * Reads don't take [lock]. They did, so a long write (the music model's thousands of rows, a
 * learning round's labels) made every read wait: Home's Quick picks, the next songs, the tags on
 * lists. With the IO threads all parked on that one lock, even finding a song's audio queued
 * behind it; after a few days away (a learning round due at once) that was minutes. In
 * write-ahead mode SQLite lets reads run beside a write, each seeing the last finished data.
 */
class AndroidSqlDb(context: Context, name: String, version: Int, private val schema: List<String>) :
    SQLiteOpenHelper(context.applicationContext, name, null, version), SqlDb {

    private val lock = ReentrantLock()

    init { setWriteAheadLoggingEnabled(true) }

    /** Kept in release builds: anything that held or waited for the database over a second, to find
     *  the next slowdown from a phone's log instead of guessing. */
    private inline fun <T> timed(what: String, sql: String, body: () -> T): T {
        val asked = android.os.SystemClock.elapsedRealtime()
        return lock.withLock {
            val got = android.os.SystemClock.elapsedRealtime()
            try { body() } finally {
                val held = android.os.SystemClock.elapsedRealtime() - got
                val waited = got - asked
                if (held > 1_000 || waited > 1_000) android.util.Log.w("AalapDb", "$what waited ${waited} ms, held ${held} ms: ${sql.take(60)} [${Thread.currentThread().name}]")
            }
        }
    }

    override fun onCreate(db: SQLiteDatabase) = schema.forEach(db::execSQL)
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = schema.forEach(db::execSQL)

    override fun exec(sql: String, vararg args: Any?): Int = timed("write", sql) {
        val db = writableDatabase
        val st = db.compileStatement(sql)
        try {
            args.forEachIndexed { k, a ->
                val i = k + 1
                when (a) {
                    null -> st.bindNull(i)
                    is Int -> st.bindLong(i, a.toLong())
                    is Long -> st.bindLong(i, a)
                    is Double -> st.bindDouble(i, a)
                    is String -> st.bindString(i, a)
                    is ByteArray -> st.bindBlob(i, a)
                    else -> error("unsupported sql argument ${a::class}")
                }
            }
            if (sql.trimStart().startsWith("PRAGMA", ignoreCase = true)) { st.execute(); 0 } else st.executeUpdateDelete()
        } finally { st.close() }
    }

    override fun query(sql: String, vararg args: Any?): List<SqlRow> = run {
        val t0 = android.os.SystemClock.elapsedRealtime()
        readableDatabase.rawQuery(sql, Array(args.size) { args[it]?.toString() ?: "" }).use { c ->
            val names = List(c.columnCount) { c.getColumnName(it) }
            buildList {
                while (c.moveToNext()) add(SqlRow(names, Array(names.size) { i ->
                    when (c.getType(i)) {
                        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
                        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
                        Cursor.FIELD_TYPE_STRING -> c.getString(i)
                        Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
                        else -> null
                    }
                }))
            }
        }.also {
            val took = android.os.SystemClock.elapsedRealtime() - t0
            if (took > 1_000) android.util.Log.w("AalapDb", "read took $took ms: ${sql.take(60)} [${Thread.currentThread().name}]")
        }
    }

    override fun <T> transaction(body: () -> T): T = timed("transaction", "") {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val r = body()
            db.setTransactionSuccessful()
            r
        } finally { db.endTransaction() }
    }
}
