package io.github.nexalloy.ui

import android.app.Application
import android.content.ComponentName
import android.content.pm.PackageManager
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.libxposed.service.XposedService
import io.github.nexalloy.AppPatchInfo
import io.github.nexalloy.Patch
import io.github.nexalloy.activity.SettingApplication
import io.github.nexalloy.core.BundleRegistry
import io.github.nexalloy.core.InstalledBundle
import io.github.nexalloy.core.ModuleStatus
import io.github.nexalloy.core.R
import io.github.nexalloy.manager.BundleManager
import io.github.nexalloy.manager.PatchSource
import io.github.nexalloy.manager.SourceClient
import io.github.nexalloy.manager.SourceRelease
import io.github.nexalloy.manager.SourceStore
import io.github.nexalloy.patchPreferenceKey
import io.github.nexalloy.updates.AppRelease
import io.github.nexalloy.guard.PlayUpdateGuard
import io.github.nexalloy.updates.AppSettings
import io.github.nexalloy.updates.AppUpdateChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A message reporting the outcome of a manual update check. */
sealed interface CheckMessage {
    data class AppFailed(val error: String?) : CheckMessage
    data class SourcesFailed(val names: List<String>) : CheckMessage
    data object UpToDate : CheckMessage
}

/**
 * The messages to show after a manual update check; [sources] holds each source's name and result.
 * Empty if every check succeeded and there are updates, which the UI shows by itself.
 */
fun checkMessages(
    app: Result<*>,
    sources: List<Pair<String, Result<*>>>,
    hasUpdates: Boolean,
): List<CheckMessage> {
    val failed = sources.filter { it.second.isFailure }.map { it.first }
    val failures = listOfNotNull(
        app.exceptionOrNull()?.let { CheckMessage.AppFailed(it.message) },
        failed.takeIf { it.isNotEmpty() }?.let { CheckMessage.SourcesFailed(it) },
    )
    return when {
        failures.isNotEmpty() -> failures
        hasUpdates -> emptyList()
        else -> listOf(CheckMessage.UpToDate)
    }
}

data class ManagerState(
    /** The Xposed service, null while the module is not active. */
    val service: XposedService? = null,
    /** Name and version of the framework running the module. */
    val framework: String? = null,
    val bundles: List<InstalledBundle> = emptyList(),
    val sources: List<PatchSource> = emptyList(),
    /** Latest release of each source, or the error fetching it. */
    val releases: Map<String, Result<SourceRelease>> = emptyMap(),
    /** Sources being installed. */
    val busySources: Set<String> = emptySet(),
    /** Installed apps patched by enabled bundles that are missing from the module scope. */
    val missingScope: List<String> = emptyList(),
    val appUpdate: AppRelease? = null,
    val checkingUpdates: Boolean = false,
) {
    val isActive get() = service != null

    /** Package name to display name of the apps patched by enabled bundles. */
    val apps: Map<String, String>
        get() = bundles.filter { it.enabled }.flatMap { it.apps.entries }
            .associate { it.key to it.value }

    fun hasUpdate(source: PatchSource): Boolean {
        val release = releases[source.id]?.getOrNull() ?: return false
        return source.installedVersion != null && source.installedVersion != release.version
    }

    val sourcesWithUpdates get() = sources.filter(::hasUpdate)
}

/** The patches of one bundle for one app, with whether each is enabled. */
class BundlePatches(val bundle: InstalledBundle, val patches: List<Pair<Patch, Boolean>>)

class ManagerViewModel(application: Application) : AndroidViewModel(application),
    SettingApplication.ServiceStateListener {

    private val context get() = getApplication<Application>()
    private val store = SourceStore(application)
    val settings = AppSettings(application)
    private val guard = PlayUpdateGuard(application, settings)

    private val _state = MutableStateFlow(ManagerState(sources = store.all()))
    val state: StateFlow<ManagerState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** One-off messages for a snackbar. */
    val messages = _messages.asSharedFlow()

    private var ownScopeRequested = false

    /** Toggles and removals wait for the [BundleManager] lock off the main thread, one at a time to keep their order. */
    private val bundleChanges = Dispatchers.IO.limitedParallelism(1)

    /** Patch settings are stored off the main thread too, in order, without waiting for bundle changes. */
    private val patchChanges = Dispatchers.IO.limitedParallelism(1)

    init {
        SettingApplication.addServiceStateListener(this, true)
        checkUpdates()
    }

    override fun onCleared() {
        SettingApplication.removeServiceStateListener(this)
    }

    override fun onServiceStateChanged(service: XposedService?) {
        val active = service?.takeIf {
            runCatching { it.getRemotePreferences(BundleRegistry.PREFS_GROUP) }.isSuccess
        }
        val framework = active?.let { "${it.frameworkName} ${it.frameworkVersion}" }
            ?: ModuleStatus.frameworkName()
        _state.update { it.copy(service = active, framework = framework) }
        refresh()
        if (active != null) requestOwnScope(active)
    }

    private val manager get() = _state.value.service?.let { BundleManager(context, it) }

    private fun message(resource: Int, vararg args: Any?) {
        _messages.tryEmit(context.getString(resource, *args))
    }

    /** Re-reads bundles, sources and the scope. */
    fun refresh() {
        val manager = manager
        val installed = manager?.readInstalled()
        _state.update { state ->
            state.copy(
                sources = store.all(),
                bundles = installed?.getOrNull().orEmpty(),
                missingScope = manager?.let { runCatching { it.missingScope() }.getOrNull() }.orEmpty(),
            )
        }
        if (installed != null) {
            // The background check and the Play update lock read these without the module's service.
            guard.updateRecommendedVersions(installed)
            viewModelScope.launch { runCatching { guard.reapply() } }
        }
    }

    /** Checks NexAlloy and all sources for updates. */
    fun checkUpdates(userInitiated: Boolean = false) {
        _state.update { it.copy(checkingUpdates = true) }
        viewModelScope.launch {
            val appUpdate = withContext(Dispatchers.IO) { runCatching { AppUpdateChecker.latest() } }
            val releases = withContext(Dispatchers.IO) {
                store.all().associate { it.id to runCatching { SourceClient.latestRelease(it) } }
            }
            _state.update {
                it.copy(
                    appUpdate = appUpdate.getOrNull()?.takeIf { release -> release.isNewer },
                    releases = releases,
                    checkingUpdates = false,
                )
            }
            if (userInitiated) {
                val state = _state.value
                checkMessages(
                    appUpdate,
                    state.sources.mapNotNull { source -> releases[source.id]?.let { source.name to it } },
                    hasUpdates = state.appUpdate != null || state.sourcesWithUpdates.isNotEmpty(),
                ).forEach {
                    when (it) {
                        is CheckMessage.AppFailed -> message(R.string.update_check_failed, it.error)
                        is CheckMessage.SourcesFailed ->
                            message(R.string.source_check_failed, it.names.joinToString())
                        CheckMessage.UpToDate -> message(R.string.up_to_date)
                    }
                }
            }
        }
    }

    // region Sources

    fun install(source: PatchSource) {
        val manager = manager ?: return
        viewModelScope.launch {
            val result = _state.whileBusy(source.id) {
                withContext(Dispatchers.IO) {
                    manager.installGuarded({ message(R.string.install_failed, it) }) { before ->
                        val release = SourceClient.latestRelease(source)
                        val bundles = release.bundles.map { manager.install(it, source.id, before) }
                        store.update(source.id) { it.copy(installedVersion = release.version) }
                        release to bundles
                    }
                }
            }
            result.onSuccess { (before, installed) ->
                val (release, bundles) = installed
                _state.update { it.copy(releases = it.releases + (source.id to Result.success(release))) }
                message(R.string.bundles_installed, bundles.joinToString { "${it.name} ${it.version}" })
                requestMissingScope(bundles.flatMap { newApps(it, before) })
            }
            refresh()
        }
    }

    fun updateAll() = _state.value.sourcesWithUpdates.forEach(::install)

    /** Adds and installs a source. Returns false if [url] was rejected and nothing was saved. */
    fun addSource(name: String, url: String, prerelease: Boolean): Boolean {
        if (url.isBlank()) return false
        val source = store.add(name, url, prerelease).getOrElse { return false }
        refresh()
        install(source)
        return true
    }

    fun removeSource(source: PatchSource) {
        store.remove(source.id)
        refresh()
    }

    fun importBundle(uri: Uri) {
        val manager = manager ?: return
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                manager.installGuarded({ message(R.string.install_failed, it) }) {
                    context.contentResolver.openInputStream(uri)!!.use { manager.install(it, null) }
                }
            }
            result.onSuccess { (before, bundle) ->
                message(R.string.bundles_installed, "${bundle.name} ${bundle.version}")
                requestMissingScope(newApps(bundle, before))
            }
            refresh()
        }
    }

    // endregion

    // region Bundles

    fun setEnabled(bundle: InstalledBundle, enabled: Boolean) {
        val manager = manager ?: return
        changeBundle(bundle) {
            withContext(bundleChanges + NonCancellable) { manager.setEnabled(bundle, enabled) }
            if (enabled) requestMissingScope(bundle.apps.keys)
        }
    }

    fun uninstall(bundle: InstalledBundle) {
        val manager = manager ?: return
        changeBundle(bundle) {
            withContext(bundleChanges + NonCancellable) {
                manager.uninstall(bundle)
                bundle.sourceId?.let { sourceId ->
                    if (manager.installed.none { it.sourceId == sourceId }) store.update(sourceId) { it.copy(installedVersion = null) }
                }
            }
        }
    }

    /** Runs [change] and shows its failure, e.g. if the Xposed service died, then the state that is stored. */
    private fun changeBundle(bundle: InstalledBundle, change: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                change()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message(R.string.bundle_change_failed, bundle.name, e.message ?: e.toString())
            }
            refresh()
        }
    }

    /** Apps of [bundle] it did not patch before this install, so updates do not ask again for declined apps. */
    private fun newApps(bundle: InstalledBundle, before: List<InstalledBundle>): Set<String> =
        bundle.apps.keys - before.find { it.id == bundle.id }?.apps?.keys.orEmpty()

    // endregion

    // region Scope

    /** Hooked apps only load bundles if the app is in the module scope. */
    fun requestMissingScope(packages: Collection<String> = _state.value.missingScope) {
        val manager = manager ?: return
        manager.requestScopeGuarded(
            packages,
            onResult = { result ->
                _messages.tryEmit(result)
                viewModelScope.launch { refresh() }
            },
            onFailure = { message(R.string.scope_request_failed, it) },
        )
    }

    /** Frameworks only put a legacy module's own app in its scope by themselves, so NexAlloy asks for it. */
    private fun requestOwnScope(service: XposedService) {
        if (ownScopeRequested) return
        ownScopeRequested = true
        val packageName = context.packageName
        if (runCatching { packageName in service.scope }.getOrDefault(true)) return
        runCatching { service.requestScope(listOf(packageName), object : XposedService.OnScopeEventListener {}) }
    }

    // endregion

    // region Patches of an app

    /** Loads the patches enabled bundles provide for [packageName]. */
    suspend fun patches(packageName: String): Result<List<BundlePatches>> = withContext(Dispatchers.IO) {
        runCatching {
            val state = _state.value
            val service = state.service ?: error(context.getString(R.string.module_inactive_title))
            val manager = BundleManager(context, service)
            val prefs = service.getRemotePreferences(packageName)
            state.bundles.filter { it.enabled && packageName in it.apps }.map { bundle ->
                val apps: List<AppPatchInfo> = manager.patches(bundle).filter { it.packageName == packageName }
                val patches = apps.flatMap { it.patches.asList() }
                    .filter { it.name.isNotEmpty() && !it.name.startsWith("<") }
                    .sortedBy { it.name }
                    .map { it to prefs.getBoolean(patchPreferenceKey(bundle.id, it.name), it.use) }
                BundlePatches(bundle, patches)
            }
        }
    }

    /** Stores whether [patch] is enabled, and calls [onFailure] if that failed. */
    fun setPatchEnabled(
        packageName: String,
        bundle: InstalledBundle,
        patch: Patch,
        enabled: Boolean,
        onFailure: () -> Unit,
    ) {
        val values = mapOf(patchPreferenceKey(bundle.id, patch.name) to enabled)
        viewModelScope.launch {
            storePatchSettings(packageName, values).onFailure { onFailure() }
        }
    }

    /** Sets every patch of the app to its default (or to off, if [defaults] is false), then calls [onDone]. */
    fun resetPatches(packageName: String, patches: List<BundlePatches>, defaults: Boolean, onDone: () -> Unit) {
        val values = patches.flatMap { group ->
            group.patches.map { (patch, _) -> patchPreferenceKey(group.bundle.id, patch.name) to (defaults && patch.use) }
        }.toMap()
        viewModelScope.launch {
            storePatchSettings(packageName, values)
            onDone()
        }
    }

    private suspend fun storePatchSettings(packageName: String, values: Map<String, Boolean>): Result<Unit> {
        val service = _state.value.service ?: return Result.success(Unit)
        return withContext(patchChanges + NonCancellable) {
            serviceCall({ message(R.string.patch_change_failed, it) }) {
                writePatchSettings(service.getRemotePreferences(packageName), values)
            }
        }
    }

    // endregion

    // region Play update lock

    /** Where [packageName] stands with the Play update lock. */
    fun guardStatus(packageName: String) = guard.status(packageName)

    /** Whether the user wants [packageName] locked. */
    fun guardWanted(packageName: String) = guard.wanted(packageName)

    /** The newer version the patches support for [packageName], which the Play Store may install first. */
    fun guardPendingVersion(packageName: String) = guard.supportedNewerVersion(packageName)

    /** Locks or releases [packageName], and tells the user how it went. */
    suspend fun setGuard(packageName: String, locked: Boolean) {
        val appName = _state.value.apps[packageName] ?: packageName
        guard.choose(packageName, locked).onSuccess {
            val pending = guard.supportedNewerVersion(packageName)
            when {
                !locked -> message(R.string.guard_released_message, appName)
                pending != null -> message(R.string.guard_update_allowed_message, appName, pending)
                else -> message(R.string.guard_locked_message, appName)
            }
        }.onFailure {
            message(R.string.guard_failed_message, appName, it.message.orEmpty())
        }
    }

    // endregion

    // region Launcher icon

    private val launcherAlias get() = ComponentName(context, "io.github.nexalloy.ui.MainActivityAlias")

    var launcherIconHidden: Boolean
        get() = context.packageManager.getComponentEnabledSetting(launcherAlias) ==
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        set(hidden) = context.packageManager.setComponentEnabledSetting(
            launcherAlias,
            if (hidden) PackageManager.COMPONENT_ENABLED_STATE_DISABLED else PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            PackageManager.DONT_KILL_APP,
        )

    // endregion
}
