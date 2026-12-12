package com.music.aalap.data.sql

/**
 * The one door to the on-device SQLite database, the same on Android (its built-in SQLite) and
 * iPhone (the system sqlite3). Everything that stores learned data (taste, plays, song
 * vectors…) is written once in shared Kotlin against this.
 *
 * Arguments may be null, Int, Long, Double, String or ByteArray. A [transaction] is also a lock:
 * only one thread is inside at a time, and nested transactions join the outer one.
 */
interface SqlDb {
    /** Runs INSERT/UPDATE/DELETE/DDL and returns how many rows it changed. */
    fun exec(sql: String, vararg args: Any?): Int

    /** Runs a SELECT and returns every row. */
    fun query(sql: String, vararg args: Any?): List<SqlRow>

    /** All-or-nothing: if [body] throws, nothing it wrote is kept. */
    fun <T> transaction(body: () -> T): T
}

/** One result row; read by position or by column name. Missing/NULL values read as ""/0. */
class SqlRow(private val names: List<String>, private val values: Array<Any?>) {
    val size: Int get() = values.size
    fun name(i: Int): String = names[i]
    fun raw(i: Int): Any? = values[i]
    private fun at(col: String): Int = names.indexOf(col).also { require(it >= 0) { "no column $col" } }

    fun str(i: Int): String = when (val v = values[i]) { null -> ""; is String -> v; else -> v.toString() }
    fun long(i: Int): Long = when (val v = values[i]) { is Long -> v; is Int -> v.toLong(); is Double -> v.toLong(); is String -> v.toLongOrNull() ?: 0L; else -> 0L }
    fun int(i: Int): Int = long(i).toInt()
    fun double(i: Int): Double = when (val v = values[i]) { is Double -> v; is Long -> v.toDouble(); is Int -> v.toDouble(); is String -> v.toDoubleOrNull() ?: 0.0; else -> 0.0 }
    fun blob(i: Int): ByteArray = values[i] as? ByteArray ?: ByteArray(0)

    fun str(col: String) = str(at(col))
    fun long(col: String) = long(at(col))
    fun int(col: String) = int(at(col))
    fun double(col: String) = double(at(col))
}
