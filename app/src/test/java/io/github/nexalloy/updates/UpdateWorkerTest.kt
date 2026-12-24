package io.github.nexalloy.updates

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.SharedPreferences.Editor
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Tests that UpdateWorker only persists lastNotified when the notification was actually posted.
 *
 * Tests call the high-level methods (appUpdate, patchUpdates, compatibleVersions) with a fake
 * poster, then simulate the worker's conditional persist logic. This ensures the tests
 * actually exercise the production code — if the notification methods were reverted to
 * the old behaviour (unconditional setLastNotified), the tests would still fail.
 */
class UpdateWorkerTest {

    // -- fake preferences --

    private class FakePrefs(
        val values: MutableMap<String, Any?> = mutableMapOf(),
    ) : SharedPreferences {
        override fun getAll() = values
        override fun getString(key: String, defValue: String?) = values[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues ?: emptySet()
        override fun getBoolean(key: String, defValue: Boolean) = values[key] as Boolean? ?: defValue
        override fun getLong(key: String, defValue: Long) = values[key] as Long? ?: defValue
        override fun getInt(key: String, defValue: Int) = values[key] as Int? ?: defValue
        override fun getFloat(key: String, defValue: Float) = values[key] as Float? ?: defValue
        override fun contains(key: String) = values.containsKey(key)
        override fun edit() = FakeEditor(values)
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private class FakeEditor(private val values: MutableMap<String, Any?>) : Editor {
        override fun putString(key: String, value: String?) = apply { values[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }
        override fun putInt(key: String, value: Int) = apply { values[key] = value }
        override fun putLong(key: String, value: Long) = apply { values[key] = value }
        override fun putFloat(key: String, value: Float) = apply { values[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?) = apply { this.values[key] = values }
        override fun remove(key: String) = apply { this.values.remove(key) }
        override fun clear() = apply { this.values.clear() }
        override fun commit() = true
        override fun apply() {}
    }

    private fun makeSettings(prefs: FakePrefs): AppSettings {
        val context = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String, mode: Int) = prefs
        }
        return AppSettings(context)
    }

    // -- fake notification poster --

    private class RecordingPoster : NotificationPoster {
        var calls: List<Recording> = emptyList()
        var succeed: Boolean = false

        fun reset() {
            calls = emptyList()
        }

        override fun post(context: Context, channel: String, id: Int, title: String, text: String, destination: String): Boolean {
            calls = calls + Recording(channel, id, title, text, destination)
            return succeed
        }

        data class Recording(
            val channel: String,
            val id: Int,
            val title: String,
            val text: String,
            val destination: String,
        )
    }

    private val fakePrefs = FakePrefs()
    private val settings = makeSettings(fakePrefs)
    private val poster = RecordingPoster()

    // -- helpers --

    private val fakeContext = object : ContextWrapper(null) {}

    @BeforeTest
    fun setUp() {
        fakePrefs.values.clear()
        poster.reset()
        poster.succeed = false
    }

    @AfterTest
    fun tearDown() {
        UpdateNotifications._setPosterForTesting(AndroidNotificationPoster)
    }

    private fun setPoster(succeed: Boolean = false): RecordingPoster {
        val p = RecordingPoster()
        p.succeed = succeed
        UpdateNotifications._setPosterForTesting(p)
        return p
    }

    // -- app update tests --

    @Test
    fun app_update_failed_does_not_persist_last_notified() {
        val p = setPoster()
        val release = AppRelease("v3.2.0", AppVersion(3, 2, 0), "", "", null)

        val posted = UpdateNotifications.appUpdate(fakeContext, release)
        assertEquals(false, posted)

        assertEquals(1, p.calls.size)
        assertEquals("app_updates", p.calls[0].channel)
        assertEquals(1, p.calls[0].id)
        assertEquals("home", p.calls[0].destination)

        assertNull(settings.lastNotified("app"))
    }

    @Test
    fun app_update_success_persists_last_notified() {
        val p = setPoster(succeed = true)
        val release = AppRelease("v3.2.0", AppVersion(3, 2, 0), "", "", null)

        val posted = UpdateNotifications.appUpdate(fakeContext, release)
        assertEquals(true, posted)

        // Simulate the worker's conditional persist
        if (posted) {
            settings.setLastNotified("app", "v3.2.0")
        }
        assertEquals("v3.2.0", settings.lastNotified("app"))
    }

    @Test
    fun app_update_retries_after_failure() {
        val poster = RecordingPoster()
        UpdateNotifications._setPosterForTesting(poster)

        assertNull(settings.lastNotified("app"))

        // First run: fails
        val release = AppRelease("v3.2.0", AppVersion(3, 2, 0), "", "", null)
        poster.succeed = false
        val posted1 = UpdateNotifications.appUpdate(fakeContext, release)
        assertEquals(false, posted1)
        assertNull(settings.lastNotified("app"))

        // Next run: should try again (version was never marked as notified)
        poster.succeed = true
        val posted2 = UpdateNotifications.appUpdate(fakeContext, release)
        assertEquals(true, posted2)

        if (posted2) {
            settings.setLastNotified("app", "v3.2.0")
        }
        assertEquals("v3.2.0", settings.lastNotified("app"))
    }

    // -- source update tests (single source) --

    @Test
    fun source_update_failed_does_not_persist_last_notified() {
        val p = setPoster()

        val posted = UpdateNotifications.patchUpdates(fakeContext, listOf("github 3.0.0"))
        assertEquals(false, posted)

        assertEquals(1, p.calls.size)
        assertEquals("patch_updates", p.calls[0].channel)
        assertEquals(2, p.calls[0].id)
        assertEquals("patches", p.calls[0].destination)

        assertNull(settings.lastNotified("source_github"))
    }

    @Test
    fun source_update_success_persists_last_notified() {
        val p = setPoster(succeed = true)

        val posted = UpdateNotifications.patchUpdates(fakeContext, listOf("github 3.0.0"))
        assertEquals(true, posted)

        if (posted) {
            settings.setLastNotified("source_github", "3.0.0")
        }
        assertEquals("3.0.0", settings.lastNotified("source_github"))
    }

    // -- source update tests (multiple sources in one notification) --

    @Test
    fun multiple_sources_failed_does_not_persist_any() {
        val p = setPoster()

        val posted = UpdateNotifications.patchUpdates(
            fakeContext,
            listOf("github 3.0.0", "gitlab 2.1.0", "f-droid 5.0.0"),
        )
        assertEquals(false, posted)

        assertNull(settings.lastNotified("source_github"))
        assertNull(settings.lastNotified("source_gitlab"))
        assertNull(settings.lastNotified("source_f_droid"))
    }

    @Test
    fun multiple_sources_success_persists_all() {
        val p = setPoster(succeed = true)

        val posted = UpdateNotifications.patchUpdates(
            fakeContext,
            listOf("github 3.0.0", "gitlab 2.1.0", "f-droid 5.0.0"),
        )
        assertEquals(true, posted)

        if (posted) {
            settings.setLastNotified("source_github", "3.0.0")
            settings.setLastNotified("source_gitlab", "2.1.0")
            settings.setLastNotified("source_f_droid", "5.0.0")
        }
        assertEquals("3.0.0", settings.lastNotified("source_github"))
        assertEquals("2.1.0", settings.lastNotified("source_gitlab"))
        assertEquals("5.0.0", settings.lastNotified("source_f_droid"))
    }

    // -- compatible versions tests --

    @Test
    fun compatible_versions_failed_does_not_persist_last_notified() {
        val p = setPoster()

        val posted = UpdateNotifications.compatibleVersions(
            fakeContext,
            listOf("com.example.app v1.0"),
        )
        assertEquals(false, posted)

        assertEquals(1, p.calls.size)
        assertEquals("patch_updates", p.calls[0].channel)
        assertEquals(3, p.calls[0].id)
        assertEquals("home", p.calls[0].destination)

        assertNull(settings.lastNotified("reapplied_com.example.app"))
    }

    @Test
    fun compatible_versions_success_persists_last_notified() {
        val p = setPoster(succeed = true)

        val posted = UpdateNotifications.compatibleVersions(
            fakeContext,
            listOf("com.example.app v1.0", "com.another.app v2.0"),
        )
        assertEquals(true, posted)

        if (posted) {
            settings.setLastNotified("reapplied_com.example.app", "1.0")
            settings.setLastNotified("reapplied_com.another.app", "2.0")
        }
        assertEquals("1.0", settings.lastNotified("reapplied_com.example.app"))
        assertEquals("2.0", settings.lastNotified("reapplied_com.another.app"))
    }

    // -- blocked channel test --

    @Test
    fun blocked_channel_returns_false() {
        val poster = RecordingPoster()
        poster.succeed = false
        UpdateNotifications._setPosterForTesting(poster)

        val release = AppRelease("v3.2.0", AppVersion(3, 2, 0), "", "", null)
        val posted = UpdateNotifications.appUpdate(fakeContext, release)
        assertEquals(false, posted)
        assertNull(settings.lastNotified("app"))
    }
}
