package io.github.nexalloy.guard

import android.content.ContextWrapper
import android.content.SharedPreferences
import io.github.nexalloy.updates.AppSettings

/** Preferences kept in memory, holding what the guard reads and writes. */
internal class FakePreferences(private val values: MutableMap<String, Any?> = mutableMapOf()) :
    SharedPreferences by unused() {
    override fun getString(key: String, defValue: String?) = values[key] as String? ?: defValue
    override fun getBoolean(key: String, defValue: Boolean) = values[key] as Boolean? ?: defValue
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor by unused() {
        override fun putString(key: String, value: String?) = apply { values[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { values[key] = value }
        override fun apply() = Unit
    }

    fun settings() = AppSettings(object : ContextWrapper(null) {
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = this@FakePreferences
    })
}

/** Stands in for the members of an interface the guard does not use. */
private inline fun <reified T> unused(): T = java.lang.reflect.Proxy.newProxyInstance(
    T::class.java.classLoader, arrayOf(T::class.java),
) { _, method, _ -> throw UnsupportedOperationException(method.name) } as T
