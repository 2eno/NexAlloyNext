package io.github.nexalloy.updates

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UpdateDecisionsTest {
    // currentVersion comes from BuildConfig; 999.0.0 / 0.0.1 are newer / older than any real build.
    private fun app(tag: String, version: AppVersion) = AppRelease(tag, version, "", "https://x/$tag", null)

    @Test
    fun appCheckFailureNotifiesNothing() {
        assertFalse(UpdateDecisions.shouldNotifyApp(null, null))
    }

    @Test
    fun newerAppReleaseNotifiesOnce() {
        val release = app("999.0.0", AppVersion(999, 0, 0))
        assertTrue(UpdateDecisions.shouldNotifyApp(release, null))
        assertTrue(UpdateDecisions.shouldNotifyApp(release, "998.0.0"))
        assertFalse(UpdateDecisions.shouldNotifyApp(release, "999.0.0"))
    }

    @Test
    fun olderAppReleaseDoesNotNotify() {
        assertFalse(UpdateDecisions.shouldNotifyApp(app("0.0.1", AppVersion(0, 0, 1)), null))
    }

    @Test
    fun sourceErrorNotifiesNothing() {
        assertFalse(UpdateDecisions.shouldNotifySource("1.0", null, null))
    }

    @Test
    fun sourceWithNewVersionNotifiesOnce() {
        assertTrue(UpdateDecisions.shouldNotifySource("1.0", "1.1", null))
        assertTrue(UpdateDecisions.shouldNotifySource("1.0", "1.2", "1.1"))
        assertFalse(UpdateDecisions.shouldNotifySource("1.0", "1.1", "1.1"))
    }

    @Test
    fun sourceAtInstalledVersionDoesNotNotify() {
        assertFalse(UpdateDecisions.shouldNotifySource("1.1", "1.1", null))
    }
}
