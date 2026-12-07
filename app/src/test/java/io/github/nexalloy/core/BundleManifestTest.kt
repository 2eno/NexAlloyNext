package io.github.nexalloy.core

import io.github.nexalloy.PATCHER_API_VERSION
import kotlin.test.Test
import kotlin.test.assertFailsWith

class BundleManifestTest {
    @Test
    fun validEntryPasses() = BundleManifest.checkEntry("com.example.Entry", 1)

    @Test
    fun missingEntryIsRejected() {
        assertFailsWith<InvalidBundleException> { BundleManifest.checkEntry(null, 1) }
    }

    @Test
    fun emptyEntryIsRejected() {
        assertFailsWith<InvalidBundleException> { BundleManifest.checkEntry("", 1) }
        assertFailsWith<InvalidBundleException> { BundleManifest.checkEntry("  ", 1) }
    }

    @Test
    fun missingOrInvalidApiVersionIsRejected() {
        assertFailsWith<InvalidBundleException> { BundleManifest.checkEntry("a.B", 0) }
        assertFailsWith<InvalidBundleException> { BundleManifest.checkEntry("a.B", -3) }
    }

    @Test
    fun tooNewApiVersionIsRejected() {
        assertFailsWith<InvalidBundleException> { BundleManifest.checkEntry("a.B", PATCHER_API_VERSION + 1) }
    }
}
