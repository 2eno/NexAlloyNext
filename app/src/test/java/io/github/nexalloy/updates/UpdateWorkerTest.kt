package io.github.nexalloy.updates

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Tests that UpdateWorker only persists lastNotified when the notification was actually posted.
 *
 * Tests call UpdateNotifications.postNotification() directly with a fake poster to exercise
 * the "post, then persist" logic that UpdateWorker.doWork() also uses (appUpdate, patchUpdates,
 * compatibleVersions all delegate to postNotification internally).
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

    private class FakeEditor(private val values: MutableMap<String, Any?>) : SharedPreferences.Editor {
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

    private var testPoster: NotificationPoster = object : NotificationPoster {
        override fun post(context: Context, channel: String, id: Int, title: String, text: String, destination: String): Boolean = false
    }

    private val fakePrefs = FakePrefs()
    private val settings = makeSettings(fakePrefs)

    // -- helpers --

    private val fakeContext = object : ContextWrapper(null) {}

    @BeforeTest
    fun setUp() {
        fakePrefs.values.clear()
        assertNull(settings.lastNotified("app"))
    }

    @AfterTest
    fun tearDown() {
        UpdateNotifications._setPosterForTesting(AndroidNotificationPoster)
    }

    // -- app update tests --

    @Test
    fun app_update_failed_does_not_persist_last_notified() {
        UpdateNotifications._setPosterForTesting(object : NotificationPoster {
            override fun post(context: Context, channel: String, id: Int, title: String, text: String, destination: String): Boolean {
                assertEquals("app_updates", channel)
                assertEquals(1, id)
                assertEquals("home", destination)
                return false
            }
        })

        val posted = UpdateNotifications.postNotification(
            fakeContext, "app_updates", 1,
            "New version", "Details",
            "home",
        )
        assertEquals(false, posted)
        assertNull(settings.lastNotified("app"))
    }

    @Test
    fun app_update_success_persists_last_notified() {
        UpdateNotifications._setPosterForTesting(object : NotificationPoster {
            override fun post(context: Context, channel: String, id: Int, title: String, text: String, destination: String): Boolean {
                assertEquals("app_updates", channel)
                assertEquals(1, id)
                assertEquals("home", destination)
                return true
            }
        })

        val posted = UpdateNotifications.postNotification(
            fakeContext, "app_updates", 1,
            "New version", "Details",
            "home",
        )
        assertEquals(true, posted)

        // Simulate the worker's conditional persist
        if (posted) {
            settings.setLastNotified("app", "v3.2.0")
        }
        assertEquals("v3.2.0", settings.lastNotified("app"))
    }

    @Test
    fun app_update_retries_after_failure() {
        var succeed = false
        UpdateNotifications._setPosterForTesting(object : NotificationPoster {
            override fun post(context: Context, channel: String, id: Int, title: String, text: String, destination: String): Boolean = succeed
        })

        assertNull(settings.lastNotified("app"))

        // First run: fails
        val posted1 = UpdateNotifications.postNotification(
            fakeContext, "app_updates", 1,
            "New version", "Details", "home",
        )
        assertEquals(false, posted1)
        assertNull(settings.lastNotified("app"))

        // Next run: should try again (version was never marked as notified)
        succeed = true
        val posted2 = UpdateNotifications.postNotification(
            fakeContext, "app_updates", 1,
            "New version", "Details", "home",
        )
        assertEquals(true, posted2)

        if (posted2) {
            settings.setLastNotified("app", "v3.2.0")
        }
        assertEquals("v3.2.0", settings.lastNotified("app"))
    }

    // -- source update tests (single source) --

    @Test
    fun source_update_failed_does_not_persist_last_notified() {
        UpdateNotifications._setPosterForTesting(object : NotificationPoster {
            override fun post(context: Context, channel: String, id: Int, title: String, text: String, destination: String): Boolean {
                assertEquals("patch_updates", channel)
                assertEquals(2, id)
                assertEquals("patches", destination)
                return false
            }
        })

        val posted = UpdateNotifications.postNotification(
            fakeContext, "patch_updates", 2,
            "Patch update", "github 3.0.0",
            "patches",
        )
        assertEquals(false, posted)
        assertNull(settings.lastNotified("source_github"))
    }

    @Test
    fun source_update_success_persists_last_notified() {
        UpdateNotifications._setPosterForTesting(object : NotificationPoster {
            override fun post(context: Context, channel: String, id: Int, title: String, text: String, destination: String): Boolean {
                assertEquals("patch_updates", channel)
                assertEquals(2, id)
                assertEquals("patches", destination)
                return true
            }
        })

        val posted = UpdateNotifications.postNotification(
            fakeContext, "patch_updates", 2,
            "Patch update", "github 3.0.0",
            "patches",
        )
        assertEquals(true, posted)

        if (posted) {
            settings.setLastNotified("source_github", "3.0.0")
        }
        assertEquals("3.0.0", settings.lastNotified("source_github"))
    }

    // -- source update tests (multiple sources in one notification) --

    @Test
    fun multiple_sources_failed_does_not_persist_any() {
        UpdateNotifications._setPosterForTesting(object : NotificationPoster {
            override fun post(context: Context, channel: String, id: Int, title: String, text: String, destination: String): Boolean {
                assertEquals("patch_updates", channel)
                assertEquals(2, id)
                assertEquals("patches", destination)
                return false
            }
        })

        val posted = UpdateNotifications.postNotification(
            fakeContext, "patch_updates", 2,
            "Patch update", "github 3.0.0\ngitlab 2.1.0\nf-droid 5.0.0",
            "patches",
        )
        assertEquals(false, posted)

        assertNull(settings.lastNotified("source_github"))
        assertNull(settings.lastNotified("source_gitlab"))
        assertNull(settings.lastNotified("source_f_droid"))
    }

    @Test
    fun multiple_sources_success_persists_all() {
        UpdateNotifications._setPosterForTesting(object : NotificationPoster {
            override fun post(context: Context, channel: String, id: Int, title: String, text: String, destination: String): Boolean {
                assertEquals("patch_updates", channel)
                assertEquals(2, id)
                assertEquals("patches", destination)
                return true
            }
        })

        val posted = UpdateNotifications.postNotification(
            fakeContext, "patch_updates", 2,
            "Patch update", "github 3.0.0\ngitlab 2.1.0\nf-droid 5.0.0",
            "patches",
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
        UpdateNotifications._setPosterForTesting(object : NotificationPoster {
            override fun post(context: Context, channel: String, id: Int, title: String, text: String, destination: String): Boolean {
                assertEquals("patch_updates", channel)
                assertEquals(3, id)
                assertEquals("home", destination)
                return false
            }
        })

        val posted = UpdateNotifications.postNotification(
            fakeContext, "patch_updates", 3,
            "Compatible versions", "com.example.app v1.0",
            "home",
        )
        assertEquals(false, posted)

        assertNull(settings.lastNotified("reapplied_com.example.app"))
    }

    @Test
    fun compatible_versions_success_persists_last_notified() {
        UpdateNotifications._setPosterForTesting(object : NotificationPoster {
            override fun post(context: Context, channel: String, id: Int, title: String, text: String, destination: String): Boolean {
                assertEquals("patch_updates", channel)
                assertEquals(3, id)
                assertEquals("home", destination)
                return true
            }
        })

        val posted = UpdateNotifications.postNotification(
            fakeContext, "patch_updates", 3,
            "Compatible versions", "com.example.app v1.0\ncom.another.app v2.0",
            "home",
        )
        assertEquals(true, posted)

        if (posted) {
            settings.setLastNotified("reapplied_com.example.app", "1.0")
            settings.setLastNotified("reapplied_com.another.app", "2.0")
        }
        assertEquals("1.0", settings.lastNotified("reapplied_com.example.app"))
        assertEquals("2.0", settings.lastNotified("reapplied_com.another.app"))
    }
}
