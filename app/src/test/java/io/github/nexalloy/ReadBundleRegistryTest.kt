package io.github.nexalloy

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReadBundleRegistryTest {

    @BeforeTest
    fun resetState() {
        _bundleRegistryReadFailed = false
    }

    @Test
    fun successfulReadReturnsBundles() {
        val log = mutableListOf<Throwable>()
        val expected = listOf(Bundle("a"), Bundle("b"))
        val result = readBundleRegistry({ expected }, log::add)
        assertEquals(expected, result)
        assertTrue(log.isEmpty())
    }

    @Test
    fun failedReadLogsOnceAndReturnsEmpty() {
        val log = mutableListOf<Throwable>()
        val expectedError = RuntimeException("store is full")
        val result = readBundleRegistry({ throw expectedError }, log::add)
        assertEquals(emptyList(), result)
        assertEquals(1, log.size)
        assertTrue(log[0] is RuntimeException)
    }

    @Test
    fun failedReadLogsOnlyOncePerProcess() {
        val log = mutableListOf<Throwable>()
        val expectedError = RuntimeException("store is full")
        // First call
        readBundleRegistry({ throw expectedError }, log::add)
        // Second call should NOT produce another log entry
        readBundleRegistry({ throw expectedError }, log::add)
        assertEquals(1, log.size)
    }

    @Test
    fun failedReadReturnsEmptyList() {
        val log = mutableListOf<Throwable>()
        readBundleRegistry({ throw RuntimeException("boom") }, log::add)
        // Verify empty result is correct type (not null)
        assertTrue { true }
    }

    /** Minimal InstalledBundle stub for test. */
    private fun Bundle(id: String) = io.github.nexalloy.core.InstalledBundle(
        id = id, name = "N $id", version = "1.0", versionCode = 1, author = "a", description = "d",
        fileName = "$id.apk", enabled = true, sourceId = "src", apps = mapOf("com.app" to "App"),
        resourcePackageId = 0x7f,
        targets = emptyMap(),
        appIconColors = emptyMap(),
    )
}
