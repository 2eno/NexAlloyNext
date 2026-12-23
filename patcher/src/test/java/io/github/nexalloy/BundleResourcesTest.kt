package io.github.nexalloy

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

class BundleResourcesTest {
    @Test
    fun `a path that fails to load is logged and the others are still added`() {
        val added = mutableListOf<String>()
        val failure = IOException("broken apk")
        val logged = mutableListOf<Pair<String, Exception>>()

        loadEach(
            listOf("first.nxb", "broken.nxb", "last.nxb"),
            load = { path ->
                if (path == "broken.nxb") throw failure
                added.add(path)
            },
            onFailure = { path, e -> logged.add(path to e) },
        )

        assertEquals(listOf("first.nxb", "last.nxb"), added)
        assertEquals(listOf<Pair<String, Exception>>("broken.nxb" to failure), logged)
    }
}
