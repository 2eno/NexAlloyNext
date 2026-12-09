package io.github.nexalloy.manager

import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class WriteAtomicallyTest {
    @TempDir lateinit var folder: File

    @Test fun successWritesDestAndRemovesTmp() {
        val dest = File(folder, "a.apk")
        writeAtomically(dest) { it.write(byteArrayOf(1, 2, 3)) }
        assertEquals(listOf<Byte>(1, 2, 3), dest.readBytes().toList())
        assertFalse(File(folder, "a.apk.tmp").exists())
    }

    @Test fun abortedWriteLeavesNoFile() {
        val dest = File(folder, "a.apk")
        assertFailsWith<IOException> {
            writeAtomically(dest) { it.write(1); throw IOException("boom") }
        }
        assertFalse(dest.exists())
        assertTrue(folder.list()!!.isEmpty())
    }
}
