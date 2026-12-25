package io.github.nexalloy.manager

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SourceStoreAddTest {
    private val values = mutableMapOf<String, String?>()

    private inline fun <reified T> proxy(crossinline call: (Any, String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { self, method, args ->
            call(self, method.name, args ?: emptyArray())
        } as T

    private val editor = proxy<SharedPreferences.Editor> { self, method, args ->
        if (method == "putString") values[args[0] as String] = args[1] as String?
        self
    }

    private val prefs = proxy<SharedPreferences> { _, method, args ->
        when (method) {
            "getString" -> values[args[0]] ?: args[1]
            "edit" -> editor
            else -> error(method)
        }
    }

    private val store = SourceStore(prefs)

    @Test
    fun nonHttpsUrlIsReportedAndNotStored() {
        for (url in listOf("http://example.com/bundle.json", "ftp://example.com/bundle.json", "//example.com/b.json")) {
            val result = store.add("t", url, false)
            assertIs<SourceException>(result.exceptionOrNull())
        }
        assertTrue(values.isEmpty())
    }

    @Test
    fun httpsUrlAndShorthandAreStored() {
        val json = store.add(" ", " https://example.com/bundle.json ", true).getOrThrow()
        val repo = store.add("Mine", "owner/repo", false).getOrThrow()

        assertEquals("bundle.json", json.name)
        assertEquals("https://example.com/bundle.json", json.url)
        assertTrue(json.prerelease)
        assertEquals("Mine", repo.name)
        assertEquals(listOf(PatchSource.default, json, repo), store.all())
    }
}
