package io.github.nexalloy.manager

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
    fun httpSourcesAreRejected() {
        assertFailsWith<SourceException> { PatchSource.create("t", "http://example.com/b.json") }
        assertFailsWith<SourceException> { PatchSource.create("t", "ftp://example.com/b.json") }
        assertFailsWith<SourceException> { PatchSource.create("t", "http://github.com/2eno/x") }
        PatchSource.create("t", "https://example.com/b.json")
    }

    @Test
    fun openRejectsNonHttps() {
        assertFailsWith<SourceException> { SourceClient.open("http://example.com/b.nxb") }
        assertFailsWith<SourceException> { SourceClient.get("file:///etc/passwd") }
    }
}
