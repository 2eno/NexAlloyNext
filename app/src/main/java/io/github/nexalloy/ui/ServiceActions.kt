package io.github.nexalloy.ui

import android.content.SharedPreferences
import io.github.nexalloy.core.InstalledBundle
import io.github.nexalloy.manager.BundleManager
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

// The manager's actions that call the Xposed service, which can die at any time.

/** Runs [call] and passes the reason of its failure to [onFailure] instead of throwing. */
internal inline fun <T> serviceCall(onFailure: (String) -> Unit, call: () -> T): Result<T> =
    runCatching(call).onFailure {
        if (it is CancellationException) throw it
        onFailure(it.message ?: it.toString())
    }

/** Runs [install] with the bundles installed before it started, and returns those with its result. */
internal inline fun <T> BundleManager.installGuarded(
    onFailure: (String) -> Unit,
    install: (List<InstalledBundle>) -> T,
): Result<Pair<List<InstalledBundle>, T>> = serviceCall(onFailure) {
    val before = installed
    before to install(before)
}

/** Marks the source [sourceId] busy while [action] runs, however it ends. */
internal inline fun <T> MutableStateFlow<ManagerState>.whileBusy(sourceId: String, action: () -> T): T {
    update { it.copy(busySources = it.busySources + sourceId) }
    try {
        return action()
    } finally {
        update { it.copy(busySources = it.busySources - sourceId) }
    }
}

/** Asks to add those of [packages] to the module scope which are missing from it. */
internal fun BundleManager.requestScopeGuarded(
    packages: Collection<String>,
    onResult: (String) -> Unit,
    onFailure: (String) -> Unit,
) {
    serviceCall(onFailure) {
        val missing = missingScope().filter { it in packages }
        if (missing.isNotEmpty()) requestScope(missing, onResult)
    }
}

/** Stores [values]. Throws and keeps the previous values if they cannot be stored. Blocking. */
internal fun writePatchSettings(prefs: SharedPreferences, values: Map<String, Boolean>) {
    val previous = values.keys.associateWith { if (prefs.contains(it)) prefs.getBoolean(it, false) else null }
    var stored = false
    try {
        val editor = prefs.edit()
        values.forEach { (key, value) -> editor.putBoolean(key, value) }
        // apply() would not report that the framework cannot be reached.
        stored = editor.commit()
    } finally {
        // The remote preferences keep new values in memory even if storing them failed. Put the previous ones back.
        if (!stored) runCatching {
            val editor = prefs.edit()
            previous.forEach { (key, value) -> if (value == null) editor.remove(key) else editor.putBoolean(key, value) }
            editor.commit()
        }
    }
    if (!stored) throw IOException("The framework could not be reached.")
}
