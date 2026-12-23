package io.github.nexalloy.core

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CacheFilesTest {
    private val dir = createTempDirectory().toFile()
    private val source = ByteArray(100_000) { it.toByte() }

    /** [source], running [midway] once after the first chunk has been handed out. */
    private fun interrupted(midway: () -> Unit): InputStream = object : ByteArrayInputStream(source) {
        private var reads = 0
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (++reads == 2) midway()
            return super.read(b, off, len)
        }
    }

    @Test
    fun interleavedCopiesOfTheSameBundleBothSucceed() {
        val dest = File(dir, "bundle.apk")

        copyToCache(interrupted { copyToCache(ByteArrayInputStream(source), dest) }, dest)

        assertContentEquals(source, dest.readBytes())
        assertEquals(listOf("bundle.apk"), dir.list()!!.toList())
    }

    @Test
    fun cleanupDuringACopyKeepsItsTempFile() {
        val dest = File(dir, "bundle.apk")

        // The other process may not know this bundle yet, e.g. right after an update.
        copyToCache(interrupted { cleanBundleCache(dir, listOf("older.apk")) }, dest)

        assertContentEquals(source, dest.readBytes())
    }

    @Test
    fun failedCopyLeavesNoFiles() {
        val failing = object : InputStream() {
            override fun read(): Int = throw IOException("broken")
        }

        assertFailsWith<IOException> { copyToCache(failing, File(dir, "bundle.apk")) }

        assertTrue(dir.list()!!.isEmpty())
    }

    @Test
    fun cleanupDeletesStaleTempFilesAndFilesOfOtherBundles() {
        val now = System.currentTimeMillis()
        fun file(name: String, ageMinutes: Int = 0) = File(dir, name).apply {
            createNewFile()
            assertTrue(setLastModified(now - ageMinutes * 60_000L))
        }
        val apk = file("bundle.apk", ageMinutes = 60)
        val dex = file("bundle.apk-1f.dex", ageMinutes = 60)
        val fresh = file("bundle.apk.123.tmp", ageMinutes = 1)
        val stale = file("bundle.apk.456.tmp", ageMinutes = 60)
        val removed = file("older.apk")

        cleanBundleCache(dir, listOf("bundle.apk"), now)

        assertTrue(apk.exists() && dex.exists() && fresh.exists())
        assertFalse(stale.exists() || removed.exists())
    }
}
