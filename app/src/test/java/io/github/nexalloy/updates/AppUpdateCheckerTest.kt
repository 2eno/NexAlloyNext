package io.github.nexalloy.updates

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test

class AppUpdateCheckerTest {
    private fun v(tag: String) = AppVersion.parse(tag)!!

    private fun release(tag: String, extra: String = """"html_url":"https://x/$tag","assets":[]""") =
        """{"tag_name":"$tag",$extra}"""

    @Test
    fun parsesTags() {
        assertEquals(AppVersion(3, 0, 12), v("3.0.12"))
        assertEquals(AppVersion(3, 0, 6), v("3.0.6-alpha"))
        assertEquals(AppVersion(3, 0, 7), v("v3.0.7"))
        assertNull(AppVersion.parse("autobuild"))
        assertNull(AppVersion.parse("nightly"))
        assertNull(AppVersion.parse("3.1"))
        assertNull(AppVersion.parse(""))
    }

    @Test
    fun hugeNumbersDoNotCrash() {
        assertNull(AppVersion.parse("3.1.99999999999999999999"))
        assertNull(AppVersion.parse("99999999999.0.1"))
    }

    @Test
    fun comparesAllComponents() {
        assertTrue(v("3.2.0") > v("3.1.11"))
        assertTrue(v("4.0.0") > v("3.9.9"))
        assertTrue(v("3.1.12") > v("3.1.11"))
        assertFalse(v("3.1.11") > v("3.1.11"))
    }

    @Test
    fun isNewerThanCurrent() {
        val r = AppUpdateChecker.selectLatest("[${release("3.2.0")}]")!!
        assertTrue(r.isNewerThan(v("3.1.11")))
        assertFalse(r.isNewerThan(v("3.2.0")))
        assertFalse(r.isNewerThan(v("4.0.5")))
    }

    @Test
    fun selectsHighestStable() {
        val json = "[${release("3.1.11")},${release("3.2.0")},${release("4.0.0-beta", "\"prerelease\":true,\"html_url\":\"u\",\"assets\":[]")}]"
        assertEquals("3.2.0", AppUpdateChecker.selectLatest(json)!!.tag)
    }

    @Test
    fun prereleaseCountsWithoutStable() {
        val json = "[${release("3.2.0-beta", "\"prerelease\":true,\"html_url\":\"u\",\"assets\":[]")}]"
        assertEquals("3.2.0-beta", AppUpdateChecker.selectLatest(json)!!.tag)
    }

    @Test
    fun ignoresNightlyDraftAndInvalidTags() {
        val json = "[${release("nightly")},${release("9.9.9", "\"draft\":true,\"html_url\":\"u\",\"assets\":[]")}," +
            "${release("1.0.99999999999999")},${release("3.1.11")}]"
        assertEquals("3.1.11", AppUpdateChecker.selectLatest(json)!!.tag)
        assertNull(AppUpdateChecker.selectLatest("[${release("nightly")}]"))
        assertNull(AppUpdateChecker.selectLatest("[]"))
    }

    @Test
    fun malformedEntryDoesNotHideOthers() {
        val json = "[{\"tag_name\":\"9.0.0\",\"assets\":[]},{\"assets\":[]},42,null,${release("3.1.11")}]"
        assertEquals("3.1.11", AppUpdateChecker.selectLatest(json)!!.tag)
    }

    @Test
    fun missingAssetsIsAllowedAndApkIsFound() {
        val noAssets = AppUpdateChecker.selectLatest("""[{"tag_name":"3.2.0","html_url":"u"}]""")
        assertNotNull(noAssets)
        assertNull(noAssets!!.apkUrl)
        val withApk = AppUpdateChecker.selectLatest(
            """[{"tag_name":"3.2.0","html_url":"u","assets":[{"name":"a.zip"},{"name":"a.apk","browser_download_url":"https://d/a.apk"}]}]""",
        )!!
        assertEquals("https://d/a.apk", withApk.apkUrl)
    }
}
