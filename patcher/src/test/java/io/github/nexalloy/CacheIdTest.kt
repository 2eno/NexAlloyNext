package io.github.nexalloy

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class CacheIdTest {
    private fun bundle(apkPath: String) =
        BundleInfo("com.example.bundle", "Example", "1.0.0", apkPath, javaClass.classLoader!!)

    private fun id(apkPath: String) = cacheId(1000L, "core", bundle(apkPath))

    @Test
    fun `same version name with a different file hash gives a different id`() {
        assertNotEquals(
            id("/data/bundles/com.example.bundle-0123456789abcdef.apk"),
            id("/data/bundles/com.example.bundle-fedcba9876543210.apk"),
        )
    }

    @Test
    fun `identical inputs give the same id`() {
        val path = "/data/bundles/com.example.bundle-0123456789abcdef.apk"
        assertEquals(id(path), id(path))
    }
}
