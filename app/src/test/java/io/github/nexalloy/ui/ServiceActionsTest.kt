package io.github.nexalloy.ui

import io.github.libxposed.service.XposedService
import io.github.nexalloy.AppPatchInfo
import io.github.nexalloy.core.BundleManifest
import io.github.nexalloy.core.FakeRemotePreferences
import io.github.nexalloy.core.InstalledBundle
import io.github.nexalloy.manager.BundleManager
import java.io.File
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ServiceActionsTest {
    /** Stands in for `XposedService.ServiceException`, which cannot be constructed outside its library. */
    private class DeadService : RuntimeException("service died")

    private class FakeEnv : BundleManager.Env {
        var registry = listOf<InstalledBundle>()
        var readDies = false
        var requestDies = false
        val requested = mutableListOf<List<String>>()

        override val cacheDir: File get() = error("unused")
        override val localDir: File get() = error("unused")
        override fun readRegistry() = if (readDies) throw DeadService() else registry
        override fun writeRegistry(bundles: List<InstalledBundle>) = error("unused")
        override fun readManifest(apk: File): BundleManifest = error("unused")
        override fun loadBundle(apk: File, entryClass: String): List<AppPatchInfo> = error("unused")
        override fun publish(fileName: String, source: File) = error("unused")
        override fun readRemote(fileName: String, out: OutputStream) = error("unused")
        override fun deleteRemote(fileName: String) = error("unused")
        override val scope: List<String> get() = throw DeadService()
        override fun isInstalled(packageName: String) = true
        override fun requestScope(packages: List<String>, listener: XposedService.OnScopeEventListener) {
            if (requestDies) throw DeadService()
            requested += packages
        }
    }

    private val env = FakeEnv()
    private val manager = BundleManager(env)
    private val failures = mutableListOf<String>()

    private fun bundle(vararg apps: String) = InstalledBundle(
        "id", "Bundle", "1", 1, "", "", "id.apk", true, null, apps.associateWith { it },
    )

    @Test
    fun `serviceCall reports the failure instead of throwing`() {
        val result = serviceCall(failures::add) { throw DeadService() }

        assertTrue(result.isFailure)
        assertEquals(listOf("service died"), failures)
    }

    @Test
    fun `serviceCall names the exception if it has no message`() {
        serviceCall(failures::add) { throw IllegalStateException() }

        assertEquals(listOf("java.lang.IllegalStateException"), failures)
    }

    @Test
    fun `install reports a service that dies while the installed bundles are read`() {
        env.readDies = true
        var started = false

        val result = manager.installGuarded(failures::add) { started = true }

        assertTrue(result.isFailure)
        assertFalse(started)
        assertEquals(listOf("service died"), failures)
    }

    @Test
    fun `install passes on the bundles installed before it started`() {
        val old = bundle("a")
        env.registry = listOf(old)

        val result = manager.installGuarded(failures::add) { before ->
            env.registry = emptyList()
            before
        }

        assertEquals(listOf(old) to listOf(old), result.getOrThrow())
        assertEquals(emptyList(), failures)
    }

    @Test
    fun `no source stays busy after a failed install`() {
        val state = MutableStateFlow(ManagerState())
        env.readDies = true

        state.whileBusy("source") {
            assertEquals(setOf("source"), state.value.busySources)
            manager.installGuarded(failures::add) {}
        }

        assertEquals(emptySet(), state.value.busySources)
    }

    @Test
    fun `no source stays busy if the action throws`() {
        val state = MutableStateFlow(ManagerState())

        assertFailsWith<DeadService> { state.whileBusy("source") { throw DeadService() } }

        assertEquals(emptySet(), state.value.busySources)
    }

    @Test
    fun `scope is requested for the given apps only`() {
        env.registry = listOf(bundle("a", "b"))

        manager.requestScopeGuarded(listOf("b", "c"), onResult = {}, onFailure = failures::add)

        assertEquals(listOf(listOf("b")), env.requested)
        assertEquals(emptyList(), failures)
    }

    @Test
    fun `a service dying during the scope request is reported`() {
        env.registry = listOf(bundle("a"))
        env.requestDies = true

        manager.requestScopeGuarded(listOf("a"), onResult = {}, onFailure = failures::add)

        assertEquals(listOf("service died"), failures)
    }

    @Test
    fun `a service dying before the scope request is reported`() {
        env.readDies = true

        manager.requestScopeGuarded(listOf("a"), onResult = {}, onFailure = failures::add)

        assertEquals(listOf("service died"), failures)
    }

    @Test
    fun `patch settings are stored`() {
        val remote = FakeRemotePreferences()

        writePatchSettings(remote.prefs, mapOf("a" to true, "b" to false))

        assertEquals(mapOf<String, Any>("a" to true, "b" to false), remote.stored)
    }

    @Test
    fun `patch settings that cannot be stored keep their previous values`() {
        val remote = FakeRemotePreferences()
        writePatchSettings(remote.prefs, mapOf("a" to true))
        remote.failCommit = true

        assertFailsWith<IOException> { writePatchSettings(remote.prefs, mapOf("a" to false, "b" to true)) }

        assertTrue(remote.prefs.getBoolean("a", false))
        // Never stored, so the patch's default applies again.
        assertFalse(remote.prefs.contains("b"))
    }
}
