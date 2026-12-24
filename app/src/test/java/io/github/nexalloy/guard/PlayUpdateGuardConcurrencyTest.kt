package io.github.nexalloy.guard

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class PlayUpdateGuardConcurrencyTest {
    /** An installed app; a reinstall takes a while and then changes its installer. */
    private class FakeDevice : PlayUpdateGuard.Device {
        @Volatile
        var installer = PlayUpdateGuard.PLAY_STORE
        val reinstalls = AtomicInteger()
        val maxRunning = AtomicInteger()
        private val running = AtomicInteger()

        /** Counted down once a reinstall runs, which then waits for [finish]. */
        val started = CountDownLatch(1)
        var finish = CountDownLatch(0)

        override fun isInstalled(packageName: String) = true
        override fun installerOf(packageName: String) = installer
        override fun versionName(packageName: String) = "1.0"
        override fun apks(packageName: String) = listOf("/data/app/base.apk")

        override fun runAsUid(uid: Int, command: String, timeoutSeconds: Long): RootShell.Result {
            reinstalls.incrementAndGet()
            maxRunning.accumulateAndGet(running.incrementAndGet(), ::maxOf)
            started.countDown()
            finish.await(5, TimeUnit.SECONDS)
            Thread.sleep(200)
            installer = command.substringAfter("pm install -r -i ").substringBefore(' ')
            running.decrementAndGet()
            return RootShell.Result(0, "Success")
        }
    }

    private val device = FakeDevice()

    private fun guard(): PlayUpdateGuard {
        val preferences = FakePreferences(mutableMapOf("guard_choices" to """{"$APP":true}"""))
        return PlayUpdateGuard(device, preferences.settings())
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

    @Test
    fun queuedChoiceSurvivesCancellationOfItsCaller() = runBlocking {
        device.finish = CountDownLatch(1)
        val running = async(Dispatchers.Default) { guard().lock(APP).getOrThrow() }
        device.started.await()
        // Returns once the release waits for the running reinstall.
        val toggle = launch(start = CoroutineStart.UNDISPATCHED) { guard().choose(APP, locked = false) }

        toggle.cancel()
        device.finish.countDown()
        running.await()
        toggle.join()

        assertEquals(PlayUpdateGuard.PLAY_STORE, device.installer)
        assertEquals(2, device.reinstalls.get())
    }

    private companion object {
        const val APP = "com.example.app"
    }
}
