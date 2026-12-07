package io.github.nexalloy.manager

import io.github.nexalloy.updates.AppUpdateChecker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PatchSourceTest {
    private fun repo(url: String) = PatchSource.create("test", url).githubRepository

    @Test
    fun githubRepository() {
        assertEquals("2eno/NexAlloyNext", repo("2eno/NexAlloyNext"))
        assertEquals("2eno/NexAlloyNext", repo("https://github.com/2eno/NexAlloyNext"))
        assertEquals("2eno/NexAlloyNext", repo("https://github.com/2eno/NexAlloyNext/"))
        assertEquals("2eno/NexAlloyNext", repo(" https://github.com/2eno/NexAlloyNext.git "))
        assertEquals("some.org/patches_x", repo("some.org/patches_x"))
    }

    @Test
    fun jsonSourceIsNotARepository() {
        assertNull(repo("https://example.com/patches-bundle.json"))
        assertNull(repo("https://github.com/2eno/NexAlloyNext/releases/latest"))
    }

    @Test
    fun versionCodeOfTag() {
        assertEquals(12, AppUpdateChecker.versionCodeOf("3.0.12"))
        assertEquals(6, AppUpdateChecker.versionCodeOf("3.0.6-alpha"))
        assertEquals(7, AppUpdateChecker.versionCodeOf("v3.0.7"))
        assertEquals(0, AppUpdateChecker.versionCodeOf("autobuild"))
    }

    @Test
    fun httpSourcesAreRejected() {
        assertFailsWith<SourceException> { PatchSource.create("t", "http://example.com/b.json") }
        assertFailsWith<SourceException> { PatchSource.create("t", "ftp://example.com/b.json") }
        assertFailsWith<SourceException> { PatchSource.create("t", "http://github.com/2eno/x") }
        PatchSource.create("t", "https://example.com/b.json")
    }

    @Test
    fun openRejectsNonHttps() {
        assertFailsWith<SourceException> { SourceClient.openStream("http://example.com/b.nxb", 10) }
        assertFailsWith<SourceException> { SourceClient.get("file:///etc/passwd") }
    }

    @Test
    fun limitedStreamAbortsOverLimit() {
        val ok = LimitedInputStream(ByteArray(10).inputStream(), 10)
        assertEquals(10, ok.readBytes().size)
        assertFailsWith<SourceException> { LimitedInputStream(ByteArray(11).inputStream(), 10).readBytes() }
        assertFailsWith<SourceException> {
            val s = LimitedInputStream(ByteArray(11).inputStream(), 10)
            repeat(11) { s.read() }
        }
    }
}
