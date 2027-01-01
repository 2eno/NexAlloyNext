package io.github.nexalloy

import io.github.nexalloy.morphe.Fingerprint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import io.github.nexalloy.cachekey.first.OnCreateFingerprint as FirstFingerprint
import io.github.nexalloy.cachekey.first.onCreateFingerprint as firstProperty
import io.github.nexalloy.cachekey.second.OnCreateFingerprint as SecondFingerprint
import io.github.nexalloy.cachekey.second.onCreateFingerprint as secondProperty

class CacheKeyTest {
    @Test
    fun `same-named fingerprint objects in different packages get different keys`() {
        assertNotEquals(fingerprintCacheKey(FirstFingerprint), fingerprintCacheKey(SecondFingerprint))
    }

    @Test
    fun `same-named top-level properties in different packages get different keys`() {
        assertNotEquals(propertyCacheKey(::firstProperty), propertyCacheKey(::secondProperty))
    }

    @Test
    fun `the key of one declaration is stable across calls`() {
        assertEquals(fingerprintCacheKey(FirstFingerprint), fingerprintCacheKey(FirstFingerprint))
        assertEquals(propertyCacheKey(::firstProperty), propertyCacheKey(::firstProperty))
    }

    @Test
    fun `an anonymous fingerprint has no key`() {
        val anonymous = object : Fingerprint(name = "onCreate") {}

        val error = assertFailsWith<IllegalStateException> { fingerprintCacheKey(anonymous) }

        assertEquals("Anonymous Fingerprint has no cache key", error.message)
    }
}
