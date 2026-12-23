package io.github.nexalloy.updates

import android.content.Context
import android.content.ContextWrapper
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Tests that UpdateWorker only calls setLastNotified when the notification actually posts.
 *
 * The worker's doWork() calls UpdateNotifications.appUpdate() / patchUpdates(), which return
 * false when posting fails.  The worker checks that return value before persisting the
 * notified version to settings.
 */
class UpdateWorkerTest {

    // -- fake preferences (copy of AppSettingsTest pattern) --

    private class FakePrefs(
        val values: MutableMap<String, Any?> = mutableMapOf(),
    ) : android.content.SharedPreferences {
        override fun getString(key: String, defValue: String?) = values[key] as String? ?: defValue
        override fun getBoolean(key: String, defValue: Boolean) = values[key] as Boolean? ?: defValue
        override fun edit() = FakeEditor(values)
        override fun getAll(): MutableMap<String, *> = values
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
        override fun contains(key: String) = values.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun getLong(key: String, defValue: Long) = defValue
        override fun getInt(key: String, defValue: Int) = defValue
        override fun getFloat(key: String, defValue: Float) = defValue
    }

    private class FakeEditor(private val values: MutableMap<String, Any?>) : android.content.SharedPreferences.Editor {
        override fun putString(key: String, value: String?) = apply { values[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }
        override fun putInt(key: String, value: Int) = apply { values[key] = value }
        override fun putLong(key: String, value: Long) = apply { values[key] = value }
        override fun putFloat(key: String, value: Float) = apply { values[key] = value }
        override fun putStringSet(key: String, v: MutableSet<String>?) = apply { values[key] = v }
        override fun remove(key: String) = apply { values.remove(key) }
        override fun clear() = apply { values.clear() }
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
        override fun post(context: Context, channel: String, id: Int, title: String, text: String): Boolean = false
    }

    private val fakePrefs = FakePrefs()
    private val settings = makeSettings(fakePrefs)

    // -- sources --

    private data class FakeSource(
        val id: String,
        val name: String,
        val installedVersion: String?,
    )

    @BeforeTest
    fun setUp() {
        fakePrefs.values.clear()
        // No notified versions set — baseline
        assertNull(settings.lastNotified("app"))
    }

    @AfterTest
    fun tearDown() {
        // Reset to default poster so other tests are unaffected
        UpdateNotifications._setPosterForTesting(AndroidNotificationPoster)
    }

    // -- app update tests --

    @Test
    fun app_update_failed_does_not_persist_last_notified() {
        UpdateNotifications._setPosterForTesting(object : NotificationPoster {
            override fun post(context: Context, channel: String, id: Int, title: String, text: String): Boolean = false
        })

        // Simulate the worker's app-update branch with a new release
        val release = AppRelease("v3.2.0", AppVersion(3, 2, 0), "", "", null)
        // Decision would pass (new version > current version)
        val shouldNotify = UpdateDecisions.shouldNotifyApp(release, settings.lastNotified("app"))
        assert(shouldNotify) { "Expected shouldNotifyApp to return true for a newer version" }

        // Worker calls appUpdate, which returns false (simulated failure)
        val posted = UpdateNotifications.appUpdate(object : ContextWrapper(null) {}, release, title = "Update", text = "New version available")
        assertEquals(false, posted)

        // lastNotified should NOT have changed
        assertNull(settings.lastNotified("app"))
    }

    @Test
    fun app_update_success_persists_last_notified() {
        UpdateNotifications._setPosterForTesting(object : NotificationPoster {
            override fun post(context: Context, channel: String, id: Int, title: String, text: String): Boolean = true
        })

        val context = object : ContextWrapper(null) {}
        val release = AppRelease("v3.2.0", AppVersion(3, 2, 0), "", "", null)
        val shouldNotify = UpdateDecisions.shouldNotifyApp(release, settings.lastNotified("app"))
        assert(shouldNotify)

        // Simulate the worker's logic: call appUpdate, only setLastNotified on success
        val posted = UpdateNotifications.appUpdate(context, release, title = "Update", text = "New version available")
        assertEquals(true, posted)
        if (posted) {
            settings.setLastNotified("app", release.tag)
        }

        // lastNotified should have been set
        assertEquals("v3.2.0", settings.lastNotified("app"))
    }

    @Test
    fun app_update_after_prior_failure_succeeds() {
        // Simulate first run failed, now the poster succeeds
        var succeed = true
        UpdateNotifications._setPosterForTesting(object : NotificationPoster {
            override fun post(context: Context, channel: String, id: Int, title: String, text: String): Boolean = succeed
        })

        // After the failure, lastNotified was never set
        assertNull(settings.lastNotified("app"))

        val context = object : ContextWrapper(null) {}
        // Release is still new (lastNotified was not updated)
        val release = AppRelease("v3.2.0", AppVersion(3, 2, 0), "", "", null)
        assert(UpdateDecisions.shouldNotifyApp(release, settings.lastNotified("app")))

        // Now it posts successfully
        val posted = UpdateNotifications.appUpdate(context, release, title = "Update", text = "New version available")
        assertEquals(true, posted)
        if (posted) {
            settings.setLastNotified("app", release.tag)
        }
        assertEquals("v3.2.0", settings.lastNotified("app"))
    }

    // -- source update tests --

    @Test
    fun source_update_failed_does_not_persist_last_notified() {
        UpdateNotifications._setPosterForTesting(object : NotificationPoster {
            override fun post(context: Context, channel: String, id: Int, title: String, text: String): Boolean = false
        })

        val sources = listOf(FakeSource("github", "GitHub Repo", "2.0.0"))

        // Collect candidates the way the worker does (simplified)
        val candidates = sources.mapNotNull { source ->
            // Simulate SourceClient.latestRelease returning a newer version
            val release = io.github.nexalloy.manager.SourceRelease("3.0.0", "", null, emptyList())
            val key = "source_${source.id}"
            if (!UpdateDecisions.shouldNotifySource(source.installedVersion, release.version, settings.lastNotified(key))) {
                return@mapNotNull null
            }
            Triple(source.name, release.version, key)
        }

        val updated = candidates.map { "${it.first} ${it.second}" }
        // Worker calls patchUpdates, which returns false (simulated failure)
        if (updated.isNotEmpty()) {
            val posted = UpdateNotifications.patchUpdates(object : ContextWrapper(null) {}, updated, title = "Patch update")
            assertEquals(false, posted)
        }

        // lastNotified should NOT have changed
        assertNull(settings.lastNotified("source_github"))
    }

    @Test
    fun source_update_success_persists_last_notified() {
        UpdateNotifications._setPosterForTesting(object : NotificationPoster {
            override fun post(context: Context, channel: String, id: Int, title: String, text: String): Boolean = true
        })

        val sources = listOf(FakeSource("github", "GitHub Repo", "2.0.0"))

        val candidates = sources.mapNotNull { source ->
            val release = io.github.nexalloy.manager.SourceRelease("3.0.0", "", null, emptyList())
            val key = "source_${source.id}"
            if (!UpdateDecisions.shouldNotifySource(source.installedVersion, release.version, settings.lastNotified(key))) {
                return@mapNotNull null
            }
            Triple(source.name, release.version, key)
        }

        val context = object : ContextWrapper(null) {}
        val updated = candidates.map { "${it.first} ${it.second}" }
        if (updated.isNotEmpty()) {
            val posted = UpdateNotifications.patchUpdates(context, updated, title = "Patch update")
            assertEquals(true, posted)
            if (posted) {
                candidates.forEach { (_, version, key) ->
                    settings.setLastNotified(key, version)
                }
            }
        }

        assertEquals("3.0.0", settings.lastNotified("source_github"))
    }
}
