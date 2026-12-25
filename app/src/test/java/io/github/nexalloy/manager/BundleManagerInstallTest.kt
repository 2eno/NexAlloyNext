package io.github.nexalloy.manager

import io.github.libxposed.service.XposedService
import io.github.nexalloy.AppPatchInfo
import io.github.nexalloy.core.BundleManifest
import io.github.nexalloy.core.BundleRegistry
import io.github.nexalloy.core.FakeRemotePreferences
import io.github.nexalloy.core.InstalledBundle
import io.github.nexalloy.core.InvalidBundleException
import java.io.File
import java.io.FilterInputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BundleManagerInstallTest {
    private lateinit var content: String
    private val root = Files.createTempDirectory("bm").toFile()

    private open inner class FakeEnv : BundleManager.Env {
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
            if (failPublish) {
                remote[fileName] = ByteArray(0) // like the real one, fails after truncating
                throw java.io.IOException("disk full")
            }
            remote[fileName] = source.readBytes()
        }
        override fun readRemote(fileName: String, out: OutputStream) = out.write(remote.getValue(fileName))
        override fun deleteRemote(fileName: String) { remote.remove(fileName) }
        override val scope = emptyList<String>()
        override fun isInstalled(packageName: String) = false
        override fun requestScope(packages: List<String>, listener: XposedService.OnScopeEventListener) {}
    }

    /** Keeps the registry in preferences like the real one, so a write can fail by `commit()` returning false. */
    private inner class PrefsEnv : FakeEnv() {
        val preferences = FakeRemotePreferences()
        override fun readRegistry() = BundleRegistry.read(preferences.prefs)
        override fun writeRegistry(bundles: List<InstalledBundle>) = BundleRegistry.write(preferences.prefs, bundles)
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

    /** An environment with one installed bundle whose registry can no longer be written. */
    private fun setupFailingCommit(): Pair<PrefsEnv, InstalledBundle> {
        val env = PrefsEnv(); val old = setup(env)
        env.writeRegistry(listOf(old))
        env.preferences.failCommit = true
        return env to old
    }

    private fun assertStillInstalled(env: PrefsEnv, old: InstalledBundle) {
        assertEquals(listOf(old), env.readRegistry())
        assertEquals(listOf(old.fileName), env.localDir.list()!!.toList())
        assertEquals(setOf(old.fileName), env.remote.keys)
    }

    @Test
    fun failedCommitDuringUpdateKeepsPreviousBundleAndRemovesNewFiles() {
        val (env, old) = setupFailingCommit()
        env.manifests[content] = manifest(old.id)
        assertFailsWith<java.io.IOException> { BundleManager(env).installNew() }
        assertStillInstalled(env, old)
    }

    @Test
    fun failedCommitDuringRenameKeepsPreviousBundleAndRemovesNewFiles() {
        val (env, old) = setupFailingCommit()
        assertFailsWith<java.io.IOException> { BundleManager(env).installNew() }
        assertStillInstalled(env, old)
    }

    @Test
    fun failedCommitDuringUninstallDeletesNoFiles() {
        val (env, old) = setupFailingCommit()
        assertFailsWith<java.io.IOException> { BundleManager(env).uninstall(old) }
        assertStillInstalled(env, old)
    }

    @Test
    fun failedCommitWhileTogglingIsReported() {
        val (env, old) = setupFailingCommit()
        assertFailsWith<java.io.IOException> { BundleManager(env).setEnabled(old, false) }
        assertStillInstalled(env, old)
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

    private fun gitHubBundle(fetchSidecar: (String) -> String) = SourceClient.parseGitHubReleases(
        """[{"tag_name":"v1","assets":[
            {"name":"b.nxb","browser_download_url":"https://x/b.nxb"},
            {"name":"b.nxb.sha256","browser_download_url":"https://x/b.sha"}]}]""",
        "o/r", false, fetchSidecar,
    ).bundles.single()

    private fun jsonBundle(extra: String = "") =
        SourceClient.parseJsonRelease("""{"download_url":"https://x/b.nxb"$extra}""", "u").bundles.single()

    private fun assertRefused(bundle: SourceBundle) {
        val env = FakeEnv(); val old = setup(env)
        val e = assertFailsWith<InvalidBundleException> {
            BundleManager(env).install(bundle, "src") { error("must not be downloaded") }
        }
        assertTrue("b.nxb" in e.message!! && "checksum" in e.message!!, e.message)
        assertOldIntact(env, old)
    }

    @Test
    fun refusesBundleWhoseSidecarCannotBeFetched() = assertRefused(gitHubBundle { throw java.io.IOException("timeout") })

    @Test
    fun refusesBundleWhoseSidecarIsInvalid() = assertRefused(gitHubBundle { "<html>" })

    @Test
    fun refusesBundleWhoseJsonChecksumIsMalformed() = assertRefused(jsonBundle(""","sha256":"zz""""))

    @Test
    fun installsSourceBundleWithoutChecksum() {
        val env = FakeEnv(); setup(env)
        val installed = BundleManager(env).install(jsonBundle(), "src") { content.byteInputStream() }
        assertEquals(listOf(installed), env.registry)
    }

    @Test
    fun verifiesTheChecksumOfASourceBundle() {
        val env = FakeEnv(); val old = setup(env)
        assertFailsWith<InvalidBundleException> {
            BundleManager(env).install(gitHubBundle { "b".repeat(64) }, "src") { content.byteInputStream() }
        }
        assertOldIntact(env, old)
    }

    /** An install on another thread whose input stops mid-read until [finish]. */
    private inner class BlockedInstall(manager: BundleManager) {
        private val reading = CountDownLatch(1)
        private val release = CountDownLatch(1)
        private var result: Result<InstalledBundle>? = null
        private val input = object : FilterInputStream(content.byteInputStream()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                reading.countDown()
                release.await()
                return super.read(b, off, len)
            }
        }
        private val thread = thread { result = runCatching { manager.install(input, "src") } }

        init {
            assertTrue(reading.await(5, TimeUnit.SECONDS))
        }

        fun finish(): Result<InstalledBundle> {
            release.countDown()
            thread.join(5000)
            return result!!
        }

        /** Runs [action] on a third thread and fails unless it returns within 1 s. */
        fun assertNotBlocking(action: () -> Unit) {
            val other = thread(block = action)
            other.join(1000)
            val blocked = other.isAlive
            if (blocked) finish()
            assertFalse(blocked, "blocked by the running download")
        }
    }

    @Test
    fun downloadDoesNotBlockTogglingAnotherBundle() {
        val env = FakeEnv(); setup(env)
        val other = bundle("other.id", "other.id-bbbb.apk").copy(sourceId = "other", resourcePackageId = 0x7f)
        env.registry.add(other)
        val manager = BundleManager(env)
        val install = BlockedInstall(manager)

        install.assertNotBlocking { manager.setEnabled(other, false) }

        val installed = install.finish().getOrThrow()
        assertEquals(listOf(other.copy(enabled = false), installed), env.registry)
    }

    @Test
    fun bundleRemovedWhileItsUpdateDownloadsStaysRemoved() {
        val env = FakeEnv(); val old = setup(env)
        env.manifests[content] = manifest(old.id)
        val manager = BundleManager(env)
        val install = BlockedInstall(manager)

        install.assertNotBlocking { manager.uninstall(old) }

        assertFailsWith<InvalidBundleException> { install.finish().getOrThrow() }
        assertTrue(env.registry.isEmpty())
        assertTrue(env.remote.isEmpty())
        assertTrue(env.localDir.list()!!.isEmpty())
    }

    @Test
    fun bundleRemovedBeforeItsDownloadStartsStaysRemoved() {
        val env = FakeEnv(); val old = setup(env)
        env.manifests[content] = manifest(old.id)
        val manager = BundleManager(env)
        val before = manager.installed

        manager.uninstall(old) // e.g. while another bundle of the source is downloading

        assertFailsWith<InvalidBundleException> {
            manager.install(content.byteInputStream(), "src", installedBefore = before)
        }
        assertTrue(env.registry.isEmpty())
        assertTrue(env.remote.isEmpty())
        assertTrue(env.localDir.list()!!.isEmpty())
    }

    @Test
    fun renamedBundleRemovedWhileItDownloadsStaysRemoved() {
        val env = FakeEnv(); val old = setup(env)
        val manager = BundleManager(env)
        val install = BlockedInstall(manager)

        install.assertNotBlocking { manager.uninstall(old) }

        assertFailsWith<InvalidBundleException> { install.finish().getOrThrow() }
        assertTrue(env.registry.isEmpty())
        assertTrue(env.remote.isEmpty())
        assertTrue(env.localDir.list()!!.isEmpty())
    }

    @Test
    fun renameByAnEarlierStepOfTheSameUpdateIsNotARemoval() {
        val env = FakeEnv(); val old = setup(env)
        val manager = BundleManager(env)
        val before = manager.installed
        // The new release: new.id takes over the resource package id of old.id, which moves to another one.
        val moved = "moved-" + System.nanoTime()
        env.manifests[moved] = BundleManifest(old.id, old.id, "2", 2, "e.Entry", 1, "a", "d", 0x7d)

        manager.install(content.byteInputStream(), "src", installedBefore = before)
        manager.install(moved.byteInputStream(), "src", installedBefore = before)

        assertEquals(listOf("new.id", old.id), env.registry.map { it.id })
    }

    @Test
    fun uninstallOfAnOutdatedSnapshotDeletesTheCurrentFiles() {
        val env = FakeEnv(); val old = setup(env)
        env.manifests[content] = manifest(old.id)
        val manager = BundleManager(env)
        manager.installNew() // the update commits after the UI read `old`

        manager.uninstall(old)

        assertTrue(env.registry.isEmpty())
        assertTrue(env.remote.isEmpty())
        assertTrue(env.localDir.list()!!.isEmpty())
    }

    @Test
    fun reinstallingIdenticalContentLeavesTheRemoteFileUntouched() {
        val env = FakeEnv(); setup(env)
        val manager = BundleManager(env)
        val fileName = manager.installNew().fileName
        val before = env.remote.getValue(fileName).copyOf()
        env.failPublish = true

        val result = runCatching { manager.installNew() }

        assertContentEquals(before, env.remote.getValue(fileName))
        assertEquals(fileName, result.getOrThrow().fileName)
    }

    @Test
    fun reinstallingRewritesAMissingRemoteCopy() {
        val env = FakeEnv(); setup(env)
        val manager = BundleManager(env)
        val fileName = manager.installNew().fileName
        env.remote.remove(fileName)

        manager.installNew()

        assertContentEquals(content.toByteArray(), env.remote[fileName])
    }

    @Test
    fun reinstallingRewritesACorruptRemoteCopy() {
        val env = FakeEnv(); setup(env)
        val manager = BundleManager(env)
        val fileName = manager.installNew().fileName
        env.remote[fileName] = content.take(2).toByteArray()

        manager.installNew()

        assertContentEquals(content.toByteArray(), env.remote[fileName])
    }

    @Test
    fun failingReinstallWithoutALocalCopyKeepsTheRemoteFile() {
        val env = FakeEnv(); setup(env)
        val manager = BundleManager(env)
        val installed = manager.installNew()
        File(env.localDir, installed.fileName).delete() // e.g. the manager's data was cleared
        env.failWrite = true

        assertFailsWith<java.io.IOException> { manager.installNew() }

        assertContentEquals(content.toByteArray(), env.remote[installed.fileName])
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
