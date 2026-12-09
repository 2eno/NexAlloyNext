package io.github.nexalloy.manager

import io.github.nexalloy.core.InvalidBundleException
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class SizeLimitsTest {
    @TempDir lateinit var folder: File

    @Test fun jsonWithinLimitIsRead() {
        assertEquals("{}", ByteArrayInputStream("{}".toByteArray()).readTextLimited(10, "x"))
    }

    @Test fun oversizedJsonIsRejected() {
        val e = assertFailsWith<SourceException> {
            ByteArray(100) { 'a'.code.toByte() }.inputStream().readTextLimited(50, "http://x/y")
        }
        assertTrue(e.message!!.contains("limit"))
    }

    @Test fun oversizedBundleIsRejectedAndTempFileCanBeRemoved() {
        val tmp = File(folder, "bundle.apk")
        try {
            assertFailsWith<InvalidBundleException> {
                ByteArray(100).inputStream().use { input -> tmp.outputStream().use { input.copyLimited(it, 50) } }
            }
        } finally {
            tmp.delete()
        }
        assertTrue(folder.list()!!.isEmpty())
    }

    @Test fun bundleAtLimitIsCopied() {
        val out = java.io.ByteArrayOutputStream()
        ByteArray(50).inputStream().copyLimited(out, 50)
        assertEquals(50, out.size())
    }
}
