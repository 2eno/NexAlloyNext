package io.github.nexalloy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PatchTrackerTest {
    private val runs = mutableListOf<String>()
    private val logged = mutableListOf<Throwable>()
    private val disabled = mutableSetOf<String>()
    private val bodies = mutableMapOf<String, () -> Unit>()

    private fun p(name: String) = patch(name) { }

    private fun tracker() = PatchTracker(
        isEnabled = { it.name !in disabled },
        runPatch = { runs.add(it.name); bodies[it.name]?.invoke() },
        onFailure = { logged.add(it) },
    )

    @Test
    fun `successful patch runs once and is not failed`() {
        val a = p("a")
        val t = tracker()
        t.execute(arrayOf(a, a))
        assertEquals(listOf("a"), runs)
        assertTrue(t.failedPatches.isEmpty())
    }

    @Test
    fun `failing patch is recorded`() {
        val a = p("a")
        bodies["a"] = { error("boom") }
        val t = tracker()
        t.execute(arrayOf(a))
        assertEquals(listOf(a), t.failedPatches)
        assertEquals(1, logged.size)
    }

    @Test
    fun `patch disabled via preference is not run`() {
        val a = p("a")
        disabled.add("a")
        val t = tracker()
        t.execute(arrayOf(a))
        assertTrue(runs.isEmpty())
        assertTrue(t.failedPatches.isEmpty())
    }

    @Test
    fun `dependency runs once and is not re-run by execute`() {
        val dep = p("dep")
        val t = tracker()
        bodies["x"] = { t.dependsOn(dep) }
        bodies["y"] = { t.dependsOn(dep) }
        t.execute(arrayOf(p("x"), p("y"), dep))
        assertEquals(listOf("x", "dep", "y"), runs)
        assertTrue(t.failedPatches.isEmpty())
    }

    @Test
    fun `failing dependency runs once and both dependents are failed`() {
        val dep = p("dep")
        val x = p("x")
        val y = p("y")
        bodies["dep"] = { error("boom") }
        val t = tracker()
        bodies["x"] = { t.dependsOn(dep) }
        bodies["y"] = { t.dependsOn(dep) }
        t.execute(arrayOf(x, y, dep))
        assertEquals(listOf("x", "dep", "y"), runs)
        assertEquals(listOf("dep", "x", "y"), t.failedPatches.map { it.name })
        assertTrue(logged.drop(1).all { it is DependedHookFailedException })
    }

    @Test
    fun `dependsOn on an already failed patch throws without running it`() {
        val dep = p("dep")
        bodies["dep"] = { error("boom") }
        val t = tracker()
        t.execute(arrayOf(dep))
        assertFailsWith<DependedHookFailedException> { t.dependsOn(dep) }
        assertEquals(listOf("dep"), runs)
    }
}
