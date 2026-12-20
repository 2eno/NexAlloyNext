package io.github.nexalloy.manager

import io.github.nexalloy.core.InvalidBundleException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
        val without = SourceClient.parseJsonRelease("""{"download_url":"https://x/b.nxb","sha256":"zz"}""", "u")
        assertNull(without.bundles.single().sha256)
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
        assertNull(bundles[2].sha256)
    }
}
