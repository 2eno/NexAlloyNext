package io.github.nexalloy.guard

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Runs commands through `su` as a chosen user. Blocking; call off the main thread. */
object RootShell {
    class Result(val exitCode: Int, val output: String) {
        val isSuccess get() = exitCode == 0
    }

    const val ROOT_UID = 0

    /** The user of `adb shell`. */
    const val SHELL_UID = 2000

    /** Most characters of command output kept; the rest is read and dropped so the process never blocks on a full pipe. */
    const val MAX_OUTPUT_CHARS = 64 * 1024

    /** Runs one `su` invocation: arguments, text for stdin (or null), timeout in seconds. */
    internal fun interface Executor {
        fun exec(arguments: List<String>, stdin: String?, timeoutSeconds: Long): Result
    }

    /** A way to run a command as a user, by the arguments it passes `su` and what it writes to its stdin. */
    internal class Runner(val args: (String) -> List<String>, val stdin: (String) -> String?)

    /** The working runner found for each user, so `su` is only probed once per user. */
    private val runners = ConcurrentHashMap<Int, Runner>()

    /**
     * Runs [command] as the user [uid], like `adb shell` runs as the shell user. su implementations differ, so a
     * way to reach [uid] is probed with `id -u` and cached.
     *
     * @throws IOException if there is no `su`, the user denied root, or [uid] could not be reached.
     */
    fun runAsUid(uid: Int, command: String, timeoutSeconds: Long = 20): Result =
        runAsUid(uid, command, timeoutSeconds, runners, ::exec)

    internal fun runAsUid(
        uid: Int,
        command: String,
        timeoutSeconds: Long,
        cache: MutableMap<Int, Runner>,
        executor: Executor,
    ): Result {
        val runner = cache[uid] ?: detect(uid, executor)?.also { cache[uid] = it }
            ?: throw IOException("Root works, but running as uid $uid failed. Allow it in your root manager.")
        return executor.exec(runner.args(command), runner.stdin(command), timeoutSeconds)
    }

    // su implementations (Magisk, KernelSU, APatch, ...) differ in how they drop to another user.
    internal fun candidates(uid: Int) = listOf(
        Runner({ listOf("su", uid.toString(), "-c", it) }, { null }),
        Runner({ listOf("su", "-c", it, uid.toString()) }, { null }),
        Runner({ listOf("su", uid.toString()) }, { it }),
        Runner({ listOf("su", "-u", uid.toString(), "-c", it) }, { null }),
        // setpriv only applies to the one command it starts, so the whole script needs its own shell.
        Runner({ listOf("su", "-c", "setpriv --reuid=$uid --regid=$uid --clear-groups sh -c ${quote(it)}") }, { null }),
    )

    /** [text] as a single word of a shell command. */
    internal fun quote(text: String) = "'" + text.replace("'", "'\\''") + "'"

    /** The first candidate whose `id -u` is [uid], or null if [uid] cannot be reached. */
    private fun detect(uid: Int, executor: Executor): Runner? = candidates(uid).firstOrNull { runner ->
        runCatching {
            val result = executor.exec(runner.args("id -u"), runner.stdin("id -u"), 10)
            result.isSuccess && result.output.lineSequence().any { it.trim() == uid.toString() }
        }.getOrDefault(false)
    }

    /** @throws IOException if the process cannot be started (no `su`) or it times out. */
    private fun exec(arguments: List<String>, stdin: String?, timeoutSeconds: Long): Result {
        val process = try {
            ProcessBuilder(arguments).redirectErrorStream(true).start()
        } catch (e: IOException) {
            throw IOException("Root access is not available", e)
        }
        // Closing stdin lets the `-c` forms finish; the stdin forms get the command, then exit.
        runCatching { process.outputStream.use { if (stdin != null) it.write("$stdin\nexit\n".toByteArray()) } }
        val output = StringBuilder()
        val reader = Thread {
            runCatching { readCapped(process.inputStream.bufferedReader(), output) }
        }.apply { isDaemon = true; start() }
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            runCatching { process.inputStream.close() }
            reader.interrupt()
            throw IOException("Timed out waiting for root access")
        }
        reader.join(1000)
        val text = synchronized(output) { output.toString() }
        return Result(process.exitValue(), text.trim())
    }

    /** Appends up to [MAX_OUTPUT_CHARS] characters of [reader] to [out] and discards the rest until EOF. */
    internal fun readCapped(reader: java.io.Reader, out: StringBuilder) {
        val buffer = CharArray(4096)
        while (true) {
            val n = reader.read(buffer)
            if (n < 0) return
            synchronized(out) {
                val room = MAX_OUTPUT_CHARS - out.length
                if (room > 0) out.append(buffer, 0, minOf(n, room))
            }
        }
    }
}
