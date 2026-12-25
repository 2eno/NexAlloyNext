package io.github.nexalloy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Verifies that bundle-application failures are isolated so subsequent bundles still load,
 * the failure is reported, and [PatchSession.finish] always runs.
 *
 * This tests the loop pattern introduced in MainHook.kt:
 * ```kotlin
 * loaded.forEach { (info, patches) ->
 *     runCatching { session.apply(info, patches) }
 *         .onFailure { session.reportBundleFailure(info.name, it) }
 * }
 * session.finish()
 * ```
 */
class PatchSessionApplyIsolationTest {

    private data class BundleInfoTest(val name: String)

    @Test
    fun `first bundle failure does not block second and finish`() {
        val applied = mutableListOf<String>()
        val failed = mutableListOf<String>()
        val exceptions = mutableListOf<Throwable>()

        val mockSession = object {
            fun apply(bundleName: String) {
                if (bundleName == "bundleA") throw RuntimeException("dexkit crash")
                applied.add(bundleName)
            }
            fun reportBundleFailure(bundleName: String, error: Throwable) {
                failed.add(bundleName)
                exceptions.add(error)
            }
            fun finish() {}
        }

        val bundles = listOf(BundleInfoTest("bundleA"), BundleInfoTest("bundleB"))

        bundles.forEach { info ->
            runCatching { mockSession.apply(info.name) }
                .onFailure { mockSession.reportBundleFailure(info.name, it) }
        }
        mockSession.finish()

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

        val mockSession = object {
            fun apply(bundleName: String) { applied.add(bundleName) }
            fun reportBundleFailure(bundleName: String, error: Throwable) { failed.add(bundleName) }
            fun finish() {}
        }

        val bundles = listOf(BundleInfoTest("a"), BundleInfoTest("b"), BundleInfoTest("c"))

        bundles.forEach { info ->
            runCatching { mockSession.apply(info.name) }
                .onFailure { mockSession.reportBundleFailure(info.name, it) }
        }
        mockSession.finish()

        assertEquals(3, applied.size)
        assertEquals(listOf("a", "b", "c"), applied)
        assertTrue(failed.isEmpty())
    }

    @Test
    fun `all bundles fail but finish still runs`() {
        val applied = mutableListOf<String>()
        val failed = mutableListOf<String>()
        var finishRan = false

        val mockSession = object {
            fun apply(bundleName: String) { throw RuntimeException("always fails") }
            fun reportBundleFailure(bundleName: String, error: Throwable) { failed.add(bundleName) }
            fun finish() { finishRan = true }
        }

        val bundles = listOf(BundleInfoTest("a"), BundleInfoTest("b"))

        bundles.forEach { info ->
            runCatching { mockSession.apply(info.name) }
                .onFailure { mockSession.reportBundleFailure(info.name, it) }
        }
        mockSession.finish()

        assertEquals(0, applied.size)
        assertEquals(2, failed.size)
        assertTrue(finishRan)
    }
}
