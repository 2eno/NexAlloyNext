package io.github.nexalloy.manager

import io.github.nexalloy.core.InvalidBundleException
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class BundleIntegrityTest {
    private val hash = "a".repeat(64)

    @Test
    fun matchingOrMissingHashPasses() {
        BundleManager.verifySha256(hash, hash)
        BundleManager.verifySha256(hash, hash.uppercase())
        BundleManager.verifySha256(hash, null)
    }

    @Test
    fun wrongHashIsRejected() {
        assertFailsWith<InvalidBundleException> { BundleManager.verifySha256(hash, "b".repeat(64)) }
    }

    @Test
    fun parsesJsonSource() {
        val release = SourceClient.parseJsonRelease(
            """{"version":"1","download_url":"https://x/y/b.nxb","sha256":"${hash.uppercase()}"}""", "u"
        )
        assertEquals(SourceBundle("b.nxb", "https://x/y/b.nxb", hash), release.bundles.single())
    }

    @Test
    fun jsonSourceWithoutChecksumIsNotAnError() {
        for (field in listOf("", ""","sha256":""""", ""","sha256":null""")) {
            val bundle = SourceClient.parseJsonRelease("""{"download_url":"https://x/b.nxb"$field}""", "u").bundles.single()
            assertEquals(SourceBundle("b.nxb", "https://x/b.nxb"), bundle)
        }
    }

    @Test
    fun malformedJsonChecksumIsReported() {
        val bundle = SourceClient.parseJsonRelease("""{"download_url":"https://x/b.nxb","sha256":"zz"}""", "u").bundles.single()
        assertNull(bundle.sha256)
        assertNotNull(bundle.checksumError)
    }

    private fun gitHubBundles(digest: String, fetch: (String) -> String) = SourceClient.parseGitHubReleases(
        """[{"tag_name":"v1","assets":[
            {"name":"a.nxb","browser_download_url":"https://x/a.nxb","digest":"$digest"},
            {"name":"a.nxb.sha256","browser_download_url":"https://x/a.sha"},
            {"name":"b.nxb","browser_download_url":"https://x/b.nxb","digest":"sha256:$hash"}]}]""",
        "o/r", false, fetch,
    ).bundles

    @Test
    fun unusableSidecarIsReportedWithoutFailingTheRelease() {
        val fetches = listOf<(String) -> String>({ throw IOException("timeout") }, { "" }, { hash.take(20) })
        for (fetch in fetches) {
            val (a, b) = gitHubBundles("", fetch)
            assertNull(a.sha256)
            assertNotNull(a.checksumError)
            assertEquals(SourceBundle("b.nxb", "https://x/b.nxb", hash), b)
        }
    }

    @Test
    fun malformedDigestIsReportedUnlessTheSidecarIsUsable() {
        assertNotNull(gitHubBundles("sha256:zz") { "zz" }[0].checksumError)
        assertEquals(SourceBundle("a.nxb", "https://x/a.nxb", hash), gitHubBundles("sha256:zz") { hash }[0])
        val noSidecar = SourceClient.parseGitHubReleases(
            """[{"tag_name":"v1","assets":[{"name":"a.nxb","browser_download_url":"https://x/a.nxb","digest":"sha256:zz"}]}]""",
            "o/r", false,
        ) { error("nothing to fetch") }
        assertNotNull(noSidecar.bundles.single().checksumError)
    }

    @Test
    fun parsesGitHubDigestAndSidecar() {
        val body = """[{"tag_name":"v1","assets":[
            {"name":"a.nxb","browser_download_url":"https://x/a.nxb","digest":"sha256:$hash"},
            {"name":"b.nxb","browser_download_url":"https://x/b.nxb"},
            {"name":"b.nxb.sha256","browser_download_url":"https://x/b.sha"},
            {"name":"c.nxb","browser_download_url":"https://x/c.nxb"}]}]"""
        val bundles = SourceClient.parseGitHubReleases(body, "o/r", false) { "${"c".repeat(64)}  b.nxb\n" }.bundles
        assertEquals(hash, bundles[0].sha256)
        assertEquals("c".repeat(64), bundles[1].sha256)
        assertEquals(SourceBundle("c.nxb", "https://x/c.nxb"), bundles[2])
    }
}
