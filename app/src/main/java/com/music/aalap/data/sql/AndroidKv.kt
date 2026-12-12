package com.music.aalap.data.sql

import android.content.Context
import com.music.aalap.KeyValueStore

/** [KeyValueStore] on SharedPreferences: the same files as before the iPhone port. */
class AndroidKeyValueStore(context: Context, name: String) : KeyValueStore {
    private val p = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
    override fun getString(key: String, default: String?) = p.getString(key, default)
    override fun putString(key: String, value: String) = p.edit().putString(key, value).apply()
    override fun getLong(key: String, default: Long) = p.getLong(key, default)
    override fun putLong(key: String, value: Long) = p.edit().putLong(key, value).apply()
    override fun getBoolean(key: String, default: Boolean) = p.getBoolean(key, default)
    override fun putBoolean(key: String, value: Boolean) = p.edit().putBoolean(key, value).apply()
    override fun remove(key: String) = p.edit().remove(key).apply()
}
