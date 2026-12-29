package io.github.nexalloy

import android.content.SharedPreferences
import kotlin.test.Test
import kotlin.test.assertEquals

class SharedPrefCacheTest {
    private class FakePreferences(vararg entries: Pair<String, String>) : SharedPreferences {
        val stored = mutableMapOf(*entries)
        var commits = 0
        var failCommits = false

        override fun getAll(): Map<String, *> = stored.toMap()

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private var cleared = false
            private val puts = mutableMapOf<String, String>()

            override fun putString(key: String, value: String?) = apply { puts[key] = value!! }
            override fun clear() = apply { cleared = true }

            override fun commit(): Boolean {
                commits++
                if (failCommits) return false
                if (cleared) stored.clear()
                stored.putAll(puts)
                return true
            }

            override fun apply() = error("unused")
            override fun remove(key: String) = error("unused")
            override fun putStringSet(key: String, values: Set<String>?) = error("unused")
            override fun putInt(key: String, value: Int) = error("unused")
            override fun putLong(key: String, value: Long) = error("unused")
            override fun putFloat(key: String, value: Float) = error("unused")
            override fun putBoolean(key: String, value: Boolean) = error("unused")
        }

        override fun getString(key: String, defValue: String?) = error("unused")
        override fun getStringSet(key: String, defValues: Set<String>?) = error("unused")
        override fun getInt(key: String, defValue: Int) = error("unused")
        override fun getLong(key: String, defValue: Long) = error("unused")
        override fun getFloat(key: String, defValue: Float) = error("unused")
        override fun getBoolean(key: String, defValue: Boolean) = error("unused")
        override fun contains(key: String) = error("unused")
        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = error("unused")

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?
        ) = error("unused")
    }

    private val prefs = FakePreferences("key" to "value", "list" to "a|b")
    private val cache = SharedPrefCache(prefs)

    private fun commitsAfter(change: SharedPrefCache.() -> Unit): Int {
        cache.change()
        cache.saveCache()
        return prefs.commits
    }

    @Test
    fun `an unchanged cache is not committed`() {
        assertEquals(0, commitsAfter {})
    }

    @Test
    fun `putting the same values or removing a missing key is not committed`() {
        assertEquals(0, commitsAfter {
            putString("key", "value")
            putStringList("list", listOf("a", "b"))
            remove("missing")
        })
    }

    @Test
    fun `clearing an empty cache is not committed`() {
        val empty = FakePreferences()
        SharedPrefCache(empty).apply {
            clearAll()
            saveCache()
        }
        assertEquals(0, empty.commits)
    }

    @Test
    fun `a changed value is committed once`() {
        assertEquals(1, commitsAfter { putString("key", "other") })
        assertEquals(1, commitsAfter {})
        assertEquals(mapOf("key" to "other", "list" to "a|b"), prefs.stored)
    }

    @Test
    fun `a changed list is committed and read back unchanged`() {
        assertEquals(1, commitsAfter { putStringList("list", listOf("c", "d")) })
        assertEquals(listOf("c", "d"), SharedPrefCache(prefs).getStringList("list", null))
        assertEquals("value", SharedPrefCache(prefs).getString("key", null))
    }

    @Test
    fun `a removed key is committed`() {
        assertEquals(1, commitsAfter { remove("key") })
        assertEquals(mapOf("list" to "a|b"), prefs.stored)
    }

    @Test
    fun `clearing all entries is committed`() {
        assertEquals(1, commitsAfter { clearAll() })
        assertEquals(emptyMap<String, String>(), prefs.stored)
    }

    @Test
    fun `a failed commit is attempted again`() {
        prefs.failCommits = true
        assertEquals(1, commitsAfter { putString("key", "other") })
        prefs.failCommits = false
        assertEquals(2, commitsAfter {})
        assertEquals("other", prefs.stored["key"])
        assertEquals(2, commitsAfter {})
    }
}
