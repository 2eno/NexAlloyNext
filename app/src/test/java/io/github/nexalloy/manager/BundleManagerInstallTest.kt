package io.github.nexalloy.manager

import io.github.libxposed.service.XposedService
import io.github.nexalloy.AppPatchInfo
import io.github.nexalloy.core.BundleManifest
import io.github.nexalloy.core.InstalledBundle
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BundleManagerInstallTest {
    private lateinit var content: String
    private val root = Files.createTempDirectory("bm").toFile()

    private inner class FakeEnv : BundleManager.Env {
        override val cacheDir = File(root, "cache").apply { mkdirs() }
        override val localDir = File(root, "local").apply { mkdirs() }
        val registry = mutableListOf<InstalledBundle>()
        val remote = mutableMapOf<String, ByteArray>()
        val manifests = mutableMapOf<String, BundleManifest>() // keyed by apk content
        var failLoad = false
        var failPublish = false
        var failWrite = false
        /** Whether the local file existed as a complete file when the loader saw it. */
        var localSeenByLoader: List<String> = emptyList()

        override fun readRegistry() = registry.toList()
        override fun writeRegistry(bundles: List<InstalledBundle>) {
            if (failWrite) throw java.io.IOException("prefs")
            registry.clear(); registry.addAll(bundles) }
        override fun readManifest(apk: File) = manifests.getValue(apk.readText())
        override fun loadBundle(apk: File, entryClass: String): List<AppPatchInfo> {
            localSeenByLoader = apk.parentFile!!.list()!!.toList()
            if (failLoad) throw IllegalStateException("bad entry class")
            return emptyList()
        }
        override fun publish(fileName: String, source: File) {
            if (failPublish) throw java.io.IOException("disk full")
            remote[fileName] = source.readBytes()
        }
        override fun readRemote(fileName: String, out: OutputStream) = out.write(remote.getValue(fileName))
        override fun deleteRemote(fileName: String) { remote.remove(fileName) }
        override val scope = emptyList<String>()
        override fun isInstalled(packageName: String) = false
        override fun requestScope(packages: List<String>, listener: XposedService.OnScopeEventListener) {}
    }

    private fun manifest(id: String) = BundleManifest(id, id, "1", 1, "e.Entry", 1, "a", "d", 0x7e)

    private fun bundle(id: String, file: String) = InstalledBundle(
        id = id, name = id, version = "1", versionCode = 1, author = "a", description = "d",
        fileName = file, enabled = true, sourceId = "src", apps = emptyMap(), resourcePackageId = 0x7e,
    )

    /** Installs a "renamed" bundle new.id over old.id of the same source. */
    private fun setup(env: FakeEnv): InstalledBundle {
        content = "new-" + System.nanoTime() // loaded bundles are cached by file name process-wide
        val old = bundle("old.id", "old.id-aaaa.apk")
        env.registry.add(old)
        File(env.localDir, old.fileName).writeText("old")
        env.remote[old.fileName] = "old".toByteArray()
        env.manifests[content] = manifest("new.id")
        return old
    }

    private fun BundleManager.installNew() = install(content.byteInputStream(), "src")

    private fun assertOldIntact(env: FakeEnv, old: InstalledBundle) {
        assertEquals(listOf(old), env.registry)
        assertTrue(File(env.localDir, old.fileName).exists())
        assertTrue(env.remote.containsKey(old.fileName))
        assertEquals(listOf(old.fileName), env.localDir.list()!!.toList())
        assertTrue(env.remote.keys.all { it == old.fileName })
    }

    @Test
    fun failingLoadKeepsPreviousBundleOfRenamedSource() {
        val env = FakeEnv(); val old = setup(env); env.failLoad = true
        assertFailsWith<IllegalStateException> { BundleManager(env).installNew() }
        assertOldIntact(env, old)
    }

    @Test
    fun failingPublishKeepsPreviousBundleOfRenamedSource() {
        val env = FakeEnv(); val old = setup(env); env.failPublish = true
        assertFailsWith<java.io.IOException> { BundleManager(env).installNew() }
        assertEquals(listOf(old), env.registry)
        assertTrue(File(env.localDir, old.fileName).exists())
        assertTrue(env.remote.containsKey(old.fileName))
    }

    @Test
    fun failingRegistryWriteKeepsPreviousBundleAndCleansUpNewFiles() {
        val env = FakeEnv(); val old = setup(env); env.failWrite = true
        assertFailsWith<java.io.IOException> { BundleManager(env).installNew() }
        assertOldIntact(env, old)
    }

    @Test
    fun successfulRenameReplacesOldBundle() {
        val env = FakeEnv(); val old = setup(env)
        val installed = BundleManager(env).installNew()
        assertEquals(listOf(installed), env.registry)
        assertEquals("new.id", installed.id)
        assertFalse(File(env.localDir, old.fileName).exists())
        assertFalse(env.remote.containsKey(old.fileName))
        assertTrue(File(env.localDir, installed.fileName).exists())
        assertTrue(env.remote.containsKey(installed.fileName))
    }

    @Test
    fun localCopyIsWrittenAtomically() {
        val env = FakeEnv(); setup(env)
        BundleManager(env).installNew()
        // No half-written temp sibling remains, and the final file is complete.
        assertTrue(env.localDir.list()!!.none { it.endsWith(".tmp") })
        val installed = env.registry.single()
        assertEquals(content, File(env.localDir, installed.fileName).readText())
    }

    @Test
    fun localCopyNeverExistsHalfWritten() {
        // writeAtomically must not expose dest when the writer fails midway.
        val dest = File(root, "x.apk")
        assertFailsWith<java.io.IOException> {
            writeAtomically(dest) { it.write("par".toByteArray()); throw java.io.IOException("disk full") }
        }
        assertFalse(dest.exists())
        assertFalse(File(root, "x.apk.tmp").exists())
    }
}
