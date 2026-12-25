package io.github.nexalloy.core

import android.content.SharedPreferences
import io.github.nexalloy.AppTarget
import org.json.JSONException
import java.io.IOException
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class BundleRegistryTest {
    /** In-memory SharedPreferences holding only strings. */
    private fun prefs(initial: String? = null): SharedPreferences {
        val store = mutableMapOf<String, String?>()
        if (initial != null) store["installed"] = initial
        val editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { p, m, a ->
            when (m.name) {
                "putString" -> { store[a[0] as String] = a[1] as String?; p }
                "commit" -> true
                else -> p
            }
        }
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, m, a ->
            when (m.name) {
                "getString" -> store[a[0] as String] ?: a[1]
                "edit" -> editor
                else -> null
            }
        } as SharedPreferences
    }

    private fun bundle(id: String) = InstalledBundle(
        id = id, name = "N $id", version = "1.0", versionCode = 3, author = "a", description = "d",
        fileName = "$id.apk", enabled = false, sourceId = "src", apps = mapOf("com.app" to "App"),
        resourcePackageId = 0x7f,
        targets = mapOf("com.app" to listOf(AppTarget("1.2.3", false), AppTarget("1.3", true))),
        appIconColors = mapOf("com.app" to 0xFF00FF),
    )

    private fun json(id: String) = bundle(id).toJson().toString()

    @Test
    fun roundtrip() {
        val p = prefs()
        val list = listOf(bundle("a"), bundle("b").copy(sourceId = null))
        BundleRegistry.write(p, list)
        val read = BundleRegistry.read(p)
        fun InstalledBundle.flat() = copy(targets = emptyMap()) to targets.mapValues { (_, v) -> v.map { it.version to it.experimental } }
        assertEquals(list.map { it.flat() }, read.map { it.flat() })
    }

    @Test
    fun failedCommitThrowsAndKeepsThePreviousBundles() {
        val fake = FakeRemotePreferences()
        BundleRegistry.write(fake.prefs, listOf(bundle("a")))
        val stored = fake.stored.toMap()
        fake.failCommit = true

        assertFailsWith<IOException> { BundleRegistry.write(fake.prefs, listOf(bundle("b"))) }

        assertEquals(stored, fake.stored)
        assertEquals(listOf("a"), BundleRegistry.read(fake.prefs).map { it.id })
    }

    @Test
    fun failedFirstCommitLeavesTheRegistryEmpty() {
        val fake = FakeRemotePreferences().apply { failCommit = true }
        assertFailsWith<IOException> { BundleRegistry.write(fake.prefs, listOf(bundle("a"))) }
        assertEquals(emptyList(), BundleRegistry.read(fake.prefs))
    }

    @Test
    fun missingEmptyAndGarbageGiveEmptyList() {
        assertEquals(emptyList(), BundleRegistry.read(prefs()))
        assertEquals(emptyList(), BundleRegistry.read(prefs("")))
        assertEquals(emptyList(), BundleRegistry.read(prefs("not json")))
        assertEquals(emptyList(), BundleRegistry.read(prefs("{}")))
        assertEquals(emptyList(), BundleRegistry.read(prefs("[]")))
    }

    @Test
    fun strictReadTellsACorruptRegistryFromAnEmptyOne() {
        assertEquals(emptyList(), BundleRegistry.readOrThrow(prefs()))
        assertEquals(emptyList(), BundleRegistry.readOrThrow(prefs("[]")))
        assertFailsWith<JSONException> { BundleRegistry.readOrThrow(prefs("not json")) }
    }

    @Test
    fun brokenEntryOnlyDropsItself() {
        val raw = "[${json("a")},{\"id\":\"x\"},42,null,${json("b")}," +
            "{\"id\":\"c\",\"name\":\"n\",\"version\":\"1\",\"fileName\":\"f\",\"apps\":{\"p\":\"P\"},\"targets\":{\"p\":[{}]}}," +
            "${json("d")}]"
        assertEquals(listOf("a", "b", "d"), BundleRegistry.read(prefs(raw)).map { it.id })
    }

    @Test
    fun optionalFieldsMayBeMissing() {
        val raw = "[{\"id\":\"a\",\"name\":\"n\",\"version\":\"1\",\"fileName\":\"f\",\"apps\":{}}]"
        val b = BundleRegistry.read(prefs(raw)).single()
        assertEquals(true, b.enabled)
        assertNull(b.sourceId)
        assertEquals(0, b.resourcePackageId)
    }
}
