package io.github.nexalloy.updates

import android.content.ContextWrapper
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests [UpdateNotifications.notifyUpdate], the "post, then persist" helper [UpdateWorker] uses for all its
 * notifications, with a fake [NotificationPoster]: versions are recorded as notified only if posting succeeded.
 *
 * [UpdateWorker] itself and the checks in [AndroidNotificationPoster] are not run here.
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
        poster.succeed = false

        val posted = UpdateNotifications.notifyUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.AppUpdate,
            "NexAlloyNext v3.2.0 is available", "Tap to update the app.",
            settings,
            sources = listOf("app" to "v3.2.0"),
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
        poster.succeed = true

        val posted = UpdateNotifications.notifyUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.AppUpdate,
            "NexAlloyNext v3.2.0 is available", "Tap to update the app.",
            settings,
            sources = listOf("app" to "v3.2.0"),
        )
        assertEquals(true, posted)
        assertEquals("v3.2.0", settings.lastNotified("app"))
    }

    @Test
    fun app_update_is_due_until_posted() {
        val release = AppRelease("v999.0.0", AppVersion(999, 0, 0), "", "https://x", null)
        fun due() = UpdateDecisions.shouldNotifyApp(release, settings.lastNotified("app"))
        fun run() = UpdateNotifications.notifyUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.AppUpdate,
            "Title", "Text",
            settings,
            sources = listOf("app" to release.tag),
        )

        poster.succeed = false
        run()
        assertTrue(due())

        poster.succeed = true
        run()
        assertFalse(due())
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
            sources = listOf("source_github" to "3.0.0"),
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
            sources = listOf("source_github" to "3.0.0"),
        )
        assertEquals(true, posted)
        assertEquals("3.0.0", settings.lastNotified("source_github"))
    }

    @Test
    fun source_update_is_due_until_posted() {
        fun due() = UpdateDecisions.shouldNotifySource("2.0.0", "3.0.0", settings.lastNotified("source_github"))
        fun run() = UpdateNotifications.notifyUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.PatchUpdate,
            "Title", "Text",
            settings,
            sources = listOf("source_github" to "3.0.0"),
        )

        poster.succeed = false
        run()
        assertTrue(due())

        poster.succeed = true
        run()
        assertFalse(due())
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

    // -- compatible versions test --

    @Test
    fun compatible_versions_persists_nothing() {
        poster.succeed = true

        val posted = UpdateNotifications.notifyUpdate(
            fakeContext,
            UpdateNotifications.NotificationTarget.CompatibleVersions,
            "Compatible versions", "com.example.app v1.0",
            settings,
        )
        assertEquals(true, posted)
        assertTrue(fakePrefs.values.isEmpty())

        assertEquals(1, poster.calls.size)
        assertEquals("patch_updates", poster.calls[0].channel)
        assertEquals(3, poster.calls[0].id)
        assertEquals("home", poster.calls[0].destination)
    }
}
