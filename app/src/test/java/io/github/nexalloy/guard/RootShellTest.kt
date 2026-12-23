package io.github.nexalloy.guard

import java.io.File
import java.io.IOException
import java.io.StringReader
import java.nio.file.Files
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
    fun setprivFallbackRunsTheWholeScriptAsTheUid() {
        val bin = Files.createTempDirectory("stub-setpriv").toFile()
        try {
            fun stub(name: String, body: String) = File(bin, name).apply {
                writeText("#!/bin/sh\n$body\n")
                setExecutable(true)
            }
            // Drops the options and marks everything it starts, instead of changing the user.
            stub("setpriv", "while [ \"\${1#--}\" != \"\$1\" ]; do shift; done\nIN_SETPRIV=1 exec \"\$@\"")
            stub("report", "echo \"\$1 \${IN_SETPRIV:-outside}\"")
            val script = "report first; report 'it'\\''s quoted' && report \"a'b\" || exit 1; " +
                "trap 'report trap' EXIT; false || report '\$HOME'"
            val command = RootShell.candidates(2000)[4].args(script).last()

            val process = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).apply {
                environment().remove("IN_SETPRIV")
                environment()["PATH"] = "${bin.path}:${environment()["PATH"]}"
            }.start()
            val output = process.inputStream.bufferedReader().readText()

            assertEquals(0, process.waitFor())
            assertEquals("first 1\nit's quoted 1\na'b 1\n\$HOME 1\ntrap 1\n", output)
        } finally {
            bin.deleteRecursively()
        }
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
