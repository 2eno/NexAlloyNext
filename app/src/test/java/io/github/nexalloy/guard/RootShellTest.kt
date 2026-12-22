package io.github.nexalloy.guard

import java.io.IOException
import java.io.StringReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RootShellTest {
    private val calls = mutableListOf<List<String>>()

    /** Succeeds with `uid` output only for the invocation whose arguments equal [works]. */
    private fun executor(uid: Int, works: (List<String>) -> Boolean) = RootShell.Executor { args, _, _ ->
        calls += args
        if (works(args)) RootShell.Result(0, "$uid") else RootShell.Result(1, "")
    }

    @Test
    fun firstMatchingCandidateIsChosen() {
        val third = RootShell.candidates(2000)[2].args("id -u")
        val cache = mutableMapOf<Int, RootShell.Runner>()
        val result = RootShell.runAsUid(2000, "id -u", 5, cache, executor(2000) { it == third })
        assertTrue(result.isSuccess)
        // two failed probes, the working probe, then the real run
        assertEquals(listOf("su", "2000"), calls.last())
        assertEquals(4, calls.size)
    }

    @Test
    fun choiceIsCached() {
        val cache = mutableMapOf<Int, RootShell.Runner>()
        val exec = executor(2000) { true }
        RootShell.runAsUid(2000, "a", 5, cache, exec)
        val afterFirst = calls.size
        RootShell.runAsUid(2000, "b", 5, cache, exec)
        assertEquals(afterFirst + 1, calls.size)
        assertEquals(listOf("su", "2000", "-c", "b"), calls.last())
    }

    @Test
    fun unreachableUidThrows() {
        val cache = mutableMapOf<Int, RootShell.Runner>()
        assertFailsWith<IOException> {
            RootShell.runAsUid(2000, "x", 5, cache, executor(2000) { false })
        }
        assertTrue(cache.isEmpty())
    }

    @Test
    fun throwingExecutorCountsAsUnreachable() {
        assertFailsWith<IOException> {
            RootShell.runAsUid(0, "x", 5, mutableMapOf()) { _, _, _ -> throw IOException("no su") }
        }
    }

    @Test
    fun outputOverCapIsTruncated() {
        val out = StringBuilder()
        RootShell.readCapped(StringReader("a".repeat(RootShell.MAX_OUTPUT_CHARS * 3)), out)
        assertEquals(RootShell.MAX_OUTPUT_CHARS, out.length)
    }

    @Test
    fun outputUnderCapIsKept() {
        val out = StringBuilder()
        RootShell.readCapped(StringReader("hello\nworld\n"), out)
        assertEquals("hello\nworld\n", out.toString())
    }
}
