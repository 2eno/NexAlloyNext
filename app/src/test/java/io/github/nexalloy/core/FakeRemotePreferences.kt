package io.github.nexalloy.core

import android.content.SharedPreferences
import java.lang.reflect.Proxy

/**
 * String and boolean preferences behaving like the ones of the Xposed service: `commit()` changes the values kept in
 * memory first and then returns false, without reverting them, if the framework cannot be reached.
 */
internal class FakeRemotePreferences {
    private val memory = mutableMapOf<String, Any>()
    /** What the framework stored, which is what hooked apps read. */
    val stored = mutableMapOf<String, Any>()
    var failCommit = false

    val prefs = proxy<SharedPreferences> { _, method, args ->
        when (method) {
            "getString", "getBoolean" -> memory[args[0]] ?: args[1]
            "contains" -> args[0] in memory
            "edit" -> editor()
            else -> throw UnsupportedOperationException(method)
        }
    }

    private fun editor(): SharedPreferences.Editor {
        val changes = mutableMapOf<String, Any?>()
        fun MutableMap<String, Any>.update() =
            changes.forEach { (key, value) -> if (value == null) remove(key) else put(key, value) }
        return proxy { editor, method, args ->
            when (method) {
                "putString", "putBoolean" -> { changes[args[0] as String] = args[1]; editor }
                "remove" -> { changes[args[0] as String] = null; editor }
                "commit" -> {
                    memory.update()
                    if (!failCommit) stored.update()
                    !failCommit
                }
                else -> throw UnsupportedOperationException(method)
            }
        }
    }

    private inline fun <reified T> proxy(crossinline call: (Any, String, Array<out Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { proxy, method, args ->
            call(proxy, method.name, args ?: emptyArray())
        } as T
}
