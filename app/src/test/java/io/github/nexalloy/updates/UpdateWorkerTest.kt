package io.github.nexalloy.updates

import android.content.ContextWrapper
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Tests that UpdateWorker only persists lastNotified when the notification was actually posted.
 *
 * Tests call [UpdateNotifications.notifyUpdate] with a fake poster, then verify that
 * lastNotified is only set when the poster returns true. This exercises the real
 * "post, then persist" logic — reverting UpdateWorker.kt to the old unconditional
 * behaviour would make these tests fail.
 */
class UpdateWorkerTest {

    // -- fake preferences --

    private class FakePrefs(
        val values: MutableMap<String, Any?> = mutableMapOf(),
    ) : android.content.SharedPreferences {
        override fun getAll() = values
        override fun getString(key: String, defValue: String?) = values[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues ?: emptySet()
        override fun getBoolean(key: String, defValue: Boolean) = values[key] as Boolean? ?: defValue
        override fun getLong(key: String, defValue: Long) = values[key] as Long? ?: defValue
        override fun getInt(key: String, defValue: Int) = values[key] as Int? ?: defValue
        override fun getFloat(key: String, defValue: Float) = values[key] as Float? ?: defValue
        override fun contains(key: String) = values.containsKey(key)
        override fun edit() = FakeEditor(values)
        override fun registerOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private class FakeEditor(private val values: MutableMap<String, Any?>) : android.content.SharedPreferences.Editor {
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
        val calls: MutableList<Recording> = mutableListOf()
        var succeed: Boolean = false

        override fun post(context: android.content.Context, channel: String, id: Int, title: String, text: String, destination: String): Boolean {
            calls.add(Recording(channel, id, title, text, destination))
            return succeed
        }

        fun reset() {
            calls.clear()
        }

        data class Recording(
            val channel: String,
            val id: Int,
            val title: String,
            val text: String,
            val destination: String,
        )
    }

    // -- test data & setup --

    private val fakePrefs = FakePrefs()
    private val settings = makeSettings(fakePrefs)
    private val poster = RecordingPoster()

    private val fakeContext = object : ContextWrapper(null) {}

    @BeforeTest
    fun setUp() {
        fakePrefs.values.clear()
        poster.reset()
        poster.succeed = false
        UpdateNotifications._setPosterForTesting(poster)
    }

    @AfterTest
    fun tearDown() {
        UpdateNotifications._setPosterForTesting(AndroidNotificationPoster)
    }

    // -- app update tests --

    @Test
    fun app_update_failed_does_not_persist_last_notified() {
        val release = AppRelease("v3.2.0", AppVersion(3, 2, 0), "", "", null)

        val posted = UpdateNotifications.notifySingleUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.AppUpdate,
            "Update available", "New version",
            settings,
            "app", release.tag,
            { _, _ -> poster.succeed && UpdateNotifications.appUpdate(fakeContext, release) },
        )
        assertEquals(false, posted)
        assertNull(settings.lastNotified("app"))

        assertEquals(1, poster.calls.size)
        assertEquals("app_updates", poster.calls[0].channel)
        assertEquals(1, poster.calls[0].id)
        assertEquals("home", poster.calls[0].destination)
    }

    @Test
    fun app_update_success_persists_last_notified() {
        val release = AppRelease("v3.2.0", AppVersion(3, 2, 0), "", "", null)
        poster.succeed = true

        val posted = UpdateNotifications.notifySingleUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.AppUpdate,
            "Update available", "New version",
            settings,
            "app", release.tag,
            { _, _ -> poster.succeed && UpdateNotifications.appUpdate(fakeContext, release) },
        )
        assertEquals(true, posted)
        assertEquals("v3.2.0", settings.lastNotified("app"))
    }

    @Test
    fun app_update_retries_after_failure() {
        val release = AppRelease("v3.2.0", AppVersion(3, 2, 0), "", "", null)

        assertNull(settings.lastNotified("app"))

        // First run: fails
        poster.succeed = false
        val posted1 = UpdateNotifications.notifySingleUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.AppUpdate,
            "Update available", "New version",
            settings,
            "app", release.tag,
            { _, _ -> poster.succeed && UpdateNotifications.appUpdate(fakeContext, release) },
        )
        assertEquals(false, posted1)
        assertNull(settings.lastNotified("app"))

        // Next run: should try again (version was never marked as notified)
        poster.succeed = true
        val posted2 = UpdateNotifications.notifySingleUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.AppUpdate,
            "Update available", "New version",
            settings,
            "app", release.tag,
            { _, _ -> poster.succeed && UpdateNotifications.appUpdate(fakeContext, release) },
        )
        assertEquals(true, posted2)
        assertEquals("v3.2.0", settings.lastNotified("app"))
    }

    // -- source update tests (single source) --

    @Test
    fun source_update_failed_does_not_persist_last_notified() {
        poster.succeed = false

        val posted = UpdateNotifications.notifyUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.PatchUpdate,
            "Updates available", "github 3.0.0",
            settings,
            "source_github", "3.0.0",
        )
        assertEquals(false, posted)
        assertNull(settings.lastNotified("source_github"))

        assertEquals(1, poster.calls.size)
        assertEquals("patch_updates", poster.calls[0].channel)
        assertEquals(2, poster.calls[0].id)
        assertEquals("patches", poster.calls[0].destination)
    }

    @Test
    fun source_update_success_persists_last_notified() {
        poster.succeed = true

        val posted = UpdateNotifications.notifyUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.PatchUpdate,
            "Updates available", "github 3.0.0",
            settings,
            "source_github", "3.0.0",
        )
        assertEquals(true, posted)
        assertEquals("3.0.0", settings.lastNotified("source_github"))
    }

    // -- source update tests (multiple sources in one notification) --

    @Test
    fun multiple_sources_failed_does_not_persist_any() {
        poster.succeed = false

        val posted = UpdateNotifications.notifyUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.PatchUpdate,
            "Updates available", "github 3.0.0 · gitlab 2.1.0 · f-droid 5.0.0",
            settings,
            sources = listOf(
                "source_github" to "3.0.0",
                "source_gitlab" to "2.1.0",
                "source_f_droid" to "5.0.0",
            ),
        )
        assertEquals(false, posted)
        assertNull(settings.lastNotified("source_github"))
        assertNull(settings.lastNotified("source_gitlab"))
        assertNull(settings.lastNotified("source_f_droid"))
    }

    @Test
    fun multiple_sources_success_persists_all() {
        poster.succeed = true

        val posted = UpdateNotifications.notifyUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.PatchUpdate,
            "Updates available", "github 3.0.0 · gitlab 2.1.0 · f-droid 5.0.0",
            settings,
            sources = listOf(
                "source_github" to "3.0.0",
                "source_gitlab" to "2.1.0",
                "source_f_droid" to "5.0.0",
            ),
        )
        assertEquals(true, posted)
        assertEquals("3.0.0", settings.lastNotified("source_github"))
        assertEquals("2.1.0", settings.lastNotified("source_gitlab"))
        assertEquals("5.0.0", settings.lastNotified("source_f_droid"))
    }

    // -- compatible versions tests --

    @Test
    fun compatible_versions_failed_does_not_persist_last_notified() {
        poster.succeed = false

        val posted = UpdateNotifications.notifyUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.CompatibleVersions,
            "Compatible versions", "com.example.app v1.0",
            settings,
            "reapplied_com.example.app", "1.0",
        )
        assertEquals(false, posted)
        assertNull(settings.lastNotified("reapplied_com.example.app"))

        assertEquals(1, poster.calls.size)
        assertEquals("patch_updates", poster.calls[0].channel)
        assertEquals(3, poster.calls[0].id)
        assertEquals("home", poster.calls[0].destination)
    }

    @Test
    fun compatible_versions_success_persists_last_notified() {
        poster.succeed = true

        val posted = UpdateNotifications.notifyUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.CompatibleVersions,
            "Compatible versions", "com.example.app v1.0 · com.another.app v2.0",
            settings,
            sources = listOf(
                "reapplied_com.example.app" to "1.0",
                "reapplied_com.another.app" to "2.0",
            ),
        )
        assertEquals(true, posted)
        assertEquals("1.0", settings.lastNotified("reapplied_com.example.app"))
        assertEquals("2.0", settings.lastNotified("reapplied_com.another.app"))
    }

    // -- destination per notification type --

    @Test
    fun destination_home_for_app_update() {
        poster.succeed = true
        val release = AppRelease("v3.2.0", AppVersion(3, 2, 0), "", "", null)

        UpdateNotifications.notifySingleUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.AppUpdate,
            "Title", "Text",
            settings,
            "app", "v3.2.0",
            { _, _ -> poster.succeed && UpdateNotifications.appUpdate(fakeContext, release) },
        )

        assertEquals("home", poster.calls[0].destination)
    }

    @Test
    fun destination_patches_for_source_update() {
        poster.succeed = true

        UpdateNotifications.notifyUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.PatchUpdate,
            "Title", "Text",
            settings,
            "source_github", "3.0.0",
        )

        assertEquals("patches", poster.calls[0].destination)
    }

    @Test
    fun destination_home_for_compatible_versions() {
        poster.succeed = true

        UpdateNotifications.notifyUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.CompatibleVersions,
            "Title", "Text",
            settings,
            "reapplied_com.example", "1.0",
        )

        assertEquals("home", poster.calls[0].destination)
    }
}
