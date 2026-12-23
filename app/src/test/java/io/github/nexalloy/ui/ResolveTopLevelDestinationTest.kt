package io.github.nexalloy.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class ResolveTopLevelDestinationTest {

    @Test
    fun `null returns null`() {
        assertEquals(null, resolveTopLevelDestination(null))
    }

    @Test
    fun `top-level routes pass through unchanged`() {
        assertEquals("home", resolveTopLevelDestination("home"))
        assertEquals("patches", resolveTopLevelDestination("patches"))
        assertEquals("settings", resolveTopLevelDestination("settings"))
    }

    @Test
    fun `unknown route app returns null`() {
        assertEquals(null, resolveTopLevelDestination("app"))
    }

    @Test
    fun `empty string returns null`() {
        assertEquals(null, resolveTopLevelDestination(""))
    }

    @Test
    fun `arbitrary strings return null`() {
        assertEquals(null, resolveTopLevelDestination("random"))
        assertEquals(null, resolveTopLevelDestination("app/com.example.app"))
        assertEquals(null, resolveTopLevelDestination("unknown/route"))
    }
}
