package com.music.aalap.data.sql

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * [SqlDb] on Android's built-in SQLite. Same file and schema as before the iPhone port, so
 * existing phones keep their learned data. A transaction holds [lock] first and the SQLite
 * transaction second (same order everywhere, so two threads can't deadlock).
 */
class AndroidSqlDb(context: Context, name: String, version: Int, private val schema: List<String>) :
    SQLiteOpenHelper(context.applicationContext, name, null, version), SqlDb {

    private val lock = ReentrantLock()

    override fun onCreate(db: SQLiteDatabase) = schema.forEach(db::execSQL)
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = schema.forEach(db::execSQL)

    override fun exec(sql: String, vararg args: Any?): Int = lock.withLock {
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

    override fun query(sql: String, vararg args: Any?): List<SqlRow> = lock.withLock {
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
        }
    }

    override fun <T> transaction(body: () -> T): T = lock.withLock {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val r = body()
            db.setTransactionSuccessful()
            r
        } finally { db.endTransaction() }
    }
}
