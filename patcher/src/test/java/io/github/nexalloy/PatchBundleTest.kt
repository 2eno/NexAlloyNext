package io.github.nexalloy

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PatchBundleTest {
    private fun info(vararg targets: AppTarget) =
        AppPatchInfo("App", "com.example", emptyArray(), targets.toList())

    @Test
    fun `recommendedVersion is null without targets`() {
        assertNull(info().recommendedVersion)
    }

    @Test
    fun `recommendedVersion picks the first non-experimental target`() {
        val info = info(AppTarget("3.0", experimental = true), AppTarget("2.0"), AppTarget("1.0"))
        assertEquals("2.0", info.recommendedVersion)
    }

    @Test
    fun `recommendedVersion falls back to the first target when all are experimental`() {
        val info = info(AppTarget("3.0", true), AppTarget("2.0", true))
        assertEquals("3.0", info.recommendedVersion)
    }

    @Test
    fun `recommendedVersion of a single stable target`() {
        assertEquals("1.0", info(AppTarget("1.0")).recommendedVersion)
    }

    @Test
    fun `AppTarget is not experimental by default`() {
        assertFalse(AppTarget("1.0").experimental)
    }

    @Test
    fun `patchPreferenceKey joins bundle id and patch name with a slash`() {
        assertEquals("com.example.bundle/Hide ads", patchPreferenceKey("com.example.bundle", "Hide ads"))
    }

    @Test
    fun `patchPreferenceKey keeps empty parts`() {
        assertEquals("/", patchPreferenceKey("", ""))
        assertEquals("b/", patchPreferenceKey("b", ""))
    }

    @Test
    fun `patch defaults to empty name and description and enabled`() {
        val p = patch { }
        assertEquals("", p.name)
        assertEquals("", p.description)
        assertTrue(p.use)
    }

    @Test
    fun `patch keeps explicit values`() {
        val p = patch(name = "n", description = "d", use = false) { }
        assertEquals("n", p.name)
        assertEquals("d", p.description)
        assertFalse(p.use)
    }

    @Test
    fun `checkNotNull throws with fingerprint key in message`() {
        // Simulates the pattern used in PatchExecutor.get*Dex*DirectOrNull checks.
        val fingerprintKey = "com.example.MyClass"
        val result: String? = null
        val ex = assertFailsWith<IllegalStateException> {
            checkNotNull(result) { "Fingerprint not found: $fingerprintKey" }
        }
        assertTrue(ex.message!!.contains(fingerprintKey), "Error message should name the fingerprint key")
    }
}
