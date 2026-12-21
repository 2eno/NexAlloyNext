package io.github.nexalloy.updates

import android.content.ContextWrapper
import android.content.SharedPreferences
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppSettingsTest {
    private class FakePrefs(val values: MutableMap<String, Any?> = mutableMapOf()) : SharedPreferences {
        override fun getString(key: String, defValue: String?) = values[key] as String? ?: defValue
        override fun getBoolean(key: String, defValue: Boolean) = values[key] as Boolean? ?: defValue
        override fun edit() = object : SharedPreferences.Editor {
            override fun putString(key: String, value: String?) = apply { values[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }
            override fun apply() {}
            override fun commit() = true
            override fun putStringSet(key: String, v: MutableSet<String>?) = this
            override fun putInt(key: String, value: Int) = this
            override fun putLong(key: String, value: Long) = this
            override fun putFloat(key: String, value: Float) = this
            override fun remove(key: String) = this
            override fun clear() = this
        }
        override fun getAll(): MutableMap<String, *> = values
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
        override fun getInt(key: String, defValue: Int) = defValue
        override fun getLong(key: String, defValue: Long) = defValue
        override fun getFloat(key: String, defValue: Float) = defValue
        override fun contains(key: String) = values.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private fun settings(prefs: FakePrefs): AppSettings {
        val context = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String, mode: Int) = prefs
        }
        return AppSettings(context)
    }

    @Test
    fun missingValuesGiveEmptyMaps() {
        val s = settings(FakePrefs())
        assertTrue(s.recommendedVersions.isEmpty())
        assertTrue(s.guardChoices.isEmpty())
    }

    @Test
    fun corruptJsonGivesEmptyMaps() {
        val s = settings(FakePrefs(mutableMapOf("recommended_versions" to "{not json", "guard_choices" to "")))
        assertTrue(s.recommendedVersions.isEmpty())
        assertTrue(s.guardChoices.isEmpty())
    }

    @Test
    fun wrongValueTypesGiveEmptyMaps() {
        val s = settings(FakePrefs(mutableMapOf(
            "recommended_versions" to """{"a.b":1}""",
            "guard_choices" to """{"a.b":"yes"}""",
        )))
        assertTrue(s.recommendedVersions.isEmpty())
        assertTrue(s.guardChoices.isEmpty())
    }

    @Test
    fun validMapsRoundTrip() {
        val s = settings(FakePrefs())
        s.recommendedVersions = mapOf("a.b" to "1.2.3")
        s.setGuardChoice("a.b", true)
        s.setGuardChoice("c.d", false)
        assertEquals(mapOf("a.b" to "1.2.3"), s.recommendedVersions)
        assertEquals(mapOf("a.b" to true, "c.d" to false), s.guardChoices)
    }

    @Test
    fun setGuardChoiceOverCorruptValueStartsFresh() {
        val s = settings(FakePrefs(mutableMapOf("guard_choices" to "[[")))
        s.setGuardChoice("a.b", true)
        assertEquals(mapOf("a.b" to true), s.guardChoices)
    }
}
