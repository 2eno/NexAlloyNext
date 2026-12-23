package io.github.nexalloy.manager

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals

class SourceStoreTest {
    /** In-memory SharedPreferences holding only strings; [readDelayMillis] widens read-modify-write races. */
    private fun prefs(initial: String? = null, readDelayMillis: Long = 0): SharedPreferences {
        var value = initial
        val editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { p, m, a ->
            if (m.name == "putString") value = a[1] as String?
            if (m.name == "apply") Unit else p
        }
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, m, _ ->
            when (m.name) {
                "getString" -> value.also { Thread.sleep(readDelayMillis) }
                "edit" -> editor
                else -> null
            }
        } as SharedPreferences
    }

    private fun source(id: String) = PatchSource(id, "N $id", "owner/$id")

    private fun stored(vararg entries: String) = entries.joinToString(",", "[", "]")

    private fun json(id: String) = source(id).toJson().toString()

    @Test
    fun updateDoesNotAddARemovedSourceAgain() {
        val store = SourceStore(prefs(stored(json("a"), json("b"))))
        store.remove("a")
        store.update("a") { it.copy(installedVersion = "2") }
        assertEquals(listOf(source("b")), store.all())
    }

    @Test
    fun updateChangesTheSourceInPlace() {
        val store = SourceStore(prefs(stored(json("a"), json("b"))))
        store.update("a") { it.copy(installedVersion = "2") }
        assertEquals(listOf(source("a").copy(installedVersion = "2"), source("b")), store.all())
    }

    @Test
    fun concurrentUpdatesThroughSeparateStoresKeepBothVersions() {
        val prefs = prefs(stored(json("a"), json("b")), readDelayMillis = 50)
        listOf("a", "b").map { id ->
            thread { SourceStore(prefs).update(id) { it.copy(installedVersion = "v$id") } }
        }.forEach { it.join() }
        assertEquals(mapOf("a" to "va", "b" to "vb"), SourceStore(prefs).all().associate { it.id to it.installedVersion })
    }

    @Test
    fun malformedEntryOnlyDropsItself() {
        val store = SourceStore(prefs(stored(json("a"), """{"id":"broken"}""", json("b"))))
        assertEquals(listOf(source("a"), source("b")), store.all())
        store.save(source("c"))
        assertEquals(listOf(source("a"), source("b"), source("c")), store.all())
    }

    @Test
    fun unreadableListFallsBackToTheDefaultSource() {
        for (raw in listOf(null, "not json", stored("""{"id":"broken"}""", "1"))) {
            assertEquals(listOf(PatchSource.default), SourceStore(prefs(raw)).all(), "stored: $raw")
        }
    }

    @Test
    fun emptiedListStaysEmpty() {
        assertEquals(emptyList(), SourceStore(prefs("[]")).all())
    }
}
