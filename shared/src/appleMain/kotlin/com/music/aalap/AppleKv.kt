package com.music.aalap

import platform.Foundation.NSUserDefaults

/** [KeyValueStore] on UserDefaults, one suite per name. */
class AppleKeyValueStore(name: String) : KeyValueStore {
    private val d = NSUserDefaults(suiteName = name)
    override fun getString(key: String, default: String?) = d.stringForKey(key) ?: default
    override fun putString(key: String, value: String) = d.setObject(value, key)
    override fun getLong(key: String, default: Long) = if (d.objectForKey(key) == null) default else d.integerForKey(key)
    override fun putLong(key: String, value: Long) = d.setInteger(value, key)
    override fun getBoolean(key: String, default: Boolean) = if (d.objectForKey(key) == null) default else d.boolForKey(key)
    override fun putBoolean(key: String, value: Boolean) = d.setBool(value, key)
    override fun remove(key: String) = d.removeObjectForKey(key)
}
