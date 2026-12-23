package io.github.nexalloy.guard

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import io.github.nexalloy.updates.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.atomic.AtomicInteger

class PlayUpdateGuardConcurrencyTest {
    /** An installed app; a reinstall takes a while and then changes its installer. */
    private class FakeDevice : PlayUpdateGuard.Device {
        @Volatile
        var installer = PlayUpdateGuard.PLAY_STORE
        val reinstalls = AtomicInteger()
        val maxRunning = AtomicInteger()
        private val running = AtomicInteger()

        override fun isInstalled(packageName: String) = true
        override fun installerOf(packageName: String) = installer
        override fun versionName(packageName: String) = "1.0"
        override fun apks(packageName: String) = listOf("/data/app/base.apk")

        override fun runAsUid(uid: Int, command: String, timeoutSeconds: Long): RootShell.Result {
            reinstalls.incrementAndGet()
            maxRunning.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            Thread.sleep(200)
            installer = command.substringAfter("pm install -r -i ").substringBefore(' ')
            running.decrementAndGet()
            return RootShell.Result(0, "Success")
        }
    }

    /** Preferences kept in memory, holding what the guard reads and writes. */
    private class FakePreferences(private val values: MutableMap<String, Any?>) : SharedPreferences by unused() {
        override fun getString(key: String, defValue: String?) = values[key] as String? ?: defValue
        override fun getBoolean(key: String, defValue: Boolean) = values[key] as Boolean? ?: defValue
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor by unused() {
            override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }
            override fun apply() = Unit
        }
    }

    private val device = FakeDevice()

    private fun guard(): PlayUpdateGuard {
        val preferences = FakePreferences(mutableMapOf("guard_choices" to """{"$APP":true}"""))
        val context = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = preferences
        }
        return PlayUpdateGuard(device, AppSettings(context as Context))
    }

    @Test
    fun concurrentAppliesReinstallOnce() = runBlocking {
        // Separate instances, as the view model and the update worker each have their own.
        val actions = listOf(guard(), guard())
            .map { async(Dispatchers.Default) { it.apply(APP).getOrThrow() } }
            .awaitAll()

        assertEquals(1, device.maxRunning.get())
        assertEquals(1, device.reinstalls.get())
        assertEquals(setOf(PlayUpdateGuard.Action.LOCKED, PlayUpdateGuard.Action.NONE), actions.toSet())
    }

    @Test
    fun lockAndReleaseDoNotOverlap() = runBlocking {
        listOf(
            async(Dispatchers.Default) { guard().lock(APP).getOrThrow() },
            async(Dispatchers.Default) { guard().release(APP).getOrThrow() },
        ).awaitAll()

        assertEquals(1, device.maxRunning.get())
        assertEquals(2, device.reinstalls.get())
    }

    private companion object {
        const val APP = "com.example.app"

        /** Stands in for the members of an interface the guard does not use. */
        inline fun <reified T> unused(): T = java.lang.reflect.Proxy.newProxyInstance(
            T::class.java.classLoader, arrayOf(T::class.java),
        ) { _, method, _ -> throw UnsupportedOperationException(method.name) } as T
    }
}
