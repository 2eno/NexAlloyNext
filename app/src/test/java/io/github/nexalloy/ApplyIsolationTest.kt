package io.github.nexalloy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Verifies that [applyIsolated] isolates failures so subsequent items still run,
 * failures are reported, and callers can continue (e.g. [PatchSession.finish]).
 *
 * This tests the extraction introduced in MainHook.kt for issue #72: a throwing bundle
 * no longer skips the remaining ones or prevents [PatchSession.finish] from running.
 */
class ApplyIsolationTest {

    private data class BundleItem(val name: String)

    @Test
    fun `first bundle failure does not block second and finish`() {
        val applied = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val exceptions = mutableListOf<Throwable>()

        val session = object {
            fun apply(item: BundleItem) {
                if (item.name == "bundleA") throw RuntimeException("dexkit crash")
                applied.add(item.name)
            }
            fun reportBundleFailure(item: BundleItem, error: Throwable) {
                failed.add(item.name)
                exceptions.add(error)
            }
            fun finish() {}
        }

        val items = listOf(BundleItem("bundleA"), BundleItem("bundleB"))

        applyIsolated(items, session::apply, session::reportBundleFailure)
        session.finish()

        assertEquals(1, failed.size) // bundleA failed
        assertEquals(1, applied.size) // bundleB still applied
        assertEquals("bundleB", applied[0])
        assertEquals(1, exceptions.size)
        assertTrue(exceptions[0] is RuntimeException)
    }

    @Test
    fun `all bundles succeed when none throw`() {
        val applied = mutableListOf<String>()
        val failed = mutableListOf<String>()

        val session = object {
            fun apply(item: BundleItem) { applied.add(item.name) }
            fun reportBundleFailure(item: BundleItem, error: Throwable) { failed.add(item.name) }
            fun finish() {}
        }

        val items = listOf(BundleItem("a"), BundleItem("b"), BundleItem("c"))

        applyIsolated(items, session::apply, session::reportBundleFailure)
        session.finish()

        assertEquals(3, applied.size)
        assertEquals(listOf("a", "b", "c"), applied)
        assertTrue(failed.isEmpty())
    }

    @Test
    fun `all bundles fail but finish still runs`() {
        val applied = mutableListOf<String>()
        val failed = mutableListOf<String>()
        var finishRan = false

        val session = object {
            fun apply(item: BundleItem) { throw RuntimeException("always fails") }
            fun reportBundleFailure(item: BundleItem, error: Throwable) { failed.add(item.name) }
            fun finish() { finishRan = true }
        }

        val items = listOf(BundleItem("a"), BundleItem("b"))

        applyIsolated(items, session::apply, session::reportBundleFailure)
        session.finish()

        assertEquals(0, applied.size)
        assertEquals(2, failed.size)
        assertTrue(finishRan)
    }
}
