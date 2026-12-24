package io.github.nexalloy.guard

import android.content.Context
import android.os.Build
import io.github.nexalloy.core.InstalledBundle
import io.github.nexalloy.ui.screens.compareVersions
import io.github.nexalloy.updates.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Keeps the Play Store from updating patched apps by itself.
 *
 * The Play Store only updates apps it installed. A locked app is reinstalled from its own APKs with the adb shell
 * as its installer (`pm install -r -i`, as the shell user through root), so it looks sideloaded; its data and uid
 * stay. Releasing a lock reinstalls it with the Play Store as installer again.
 *
 * Once a bundle recommends a newer version than the installed one, the lock is released so the Play Store updates
 * the app, and it is locked again after that update.
 *
 * Only apps installed by the Play Store or the adb shell are touched, see [GuardPolicy.change]. An app installed with
 * plain `adb install` can name the shell too and is then treated like a locked one.
 *
 * `pm set-installer` cannot do this: it requires the caller to share a signature with the old installer, which
 * for apps from the Play Store only Google's own apps do.
 */
class PlayUpdateGuard internal constructor(private val device: Device, private val settings: AppSettings) {

    constructor(context: Context, settings: AppSettings) : this(AndroidDevice(context), settings)

    /** The package manager and root shell the guard works with, replaceable in tests. */
    internal interface Device {
        fun isInstalled(packageName: String): Boolean
        fun installerOf(packageName: String): String?
        fun versionName(packageName: String): String?

        /** The APK paths of an installed app, base first, then splits. */
        fun apks(packageName: String): List<String>

        /** See [RootShell.runAsUid]. */
        fun runAsUid(uid: Int, command: String, timeoutSeconds: Long): RootShell.Result
    }

    private class AndroidDevice(private val context: Context) : Device {
        override fun isInstalled(packageName: String) =
            runCatching { context.packageManager.getPackageInfo(packageName, 0) }.isSuccess

        override fun installerOf(packageName: String): String? = runCatching {
            val pm = context.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pm.getInstallSourceInfo(packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION") pm.getInstallerPackageName(packageName)
            }
        }.getOrNull()

        override fun versionName(packageName: String): String? =
            runCatching { context.packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()

        override fun apks(packageName: String): List<String> {
            val info = context.packageManager.getApplicationInfo(packageName, 0)
            return listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()
        }

        override fun runAsUid(uid: Int, command: String, timeoutSeconds: Long) =
            RootShell.runAsUid(uid, command, timeoutSeconds)
    }

    /**
     * Where an app stands.
     *
     * @param managed Whether it is installed and its lock can be changed, see [GuardPolicy.manages].
     */
    class Status(val installed: Boolean, val installer: String?, val locked: Boolean, val managed: Boolean)

    /** What [apply] did. */
    enum class Action { NONE, LOCKED, RELEASED, UPDATE_ALLOWED }

    /** The package that installed [packageName], or null. */
    fun installerOf(packageName: String): String? = device.installerOf(packageName)

    fun isInstalled(packageName: String) = device.isInstalled(packageName)

    fun status(packageName: String): Status {
        val installed = isInstalled(packageName)
        val installer = if (installed) installerOf(packageName) else null
        return Status(
            installed,
            installer,
            locked = installer == SHELL_PACKAGE,
            managed = installed && GuardPolicy.manages(installer),
        )
    }

    /** Whether the user wants [packageName] locked, by their choice or by default. */
    fun wanted(packageName: String) = GuardPolicy.wanted(
        settings.guardChoices[packageName],
        settings.recommendedVersions.containsKey(packageName),
        settings.guardByDefault,
    )

    /** The recommended version of [packageName] if it is newer than the installed one, which the Play Store may install. */
    fun supportedNewerVersion(packageName: String): String? {
        val recommended = settings.recommendedVersions[packageName] ?: return null
        val installed = device.versionName(packageName) ?: return null
        return recommended.takeIf { GuardPolicy.updateSupported(installed, it) }
    }

    /**
     * Brings [packageName] into the state the user wants: locked, or released so the Play Store installs a newer
     * version the patches support, or released because the user does not want it locked. Apps installed from
     * elsewhere are left alone.
     */
    suspend fun apply(packageName: String): Result<Action> = mutex.withLock {
        val status = status(packageName)
        if (!status.installed) return@withLock Result.success(Action.NONE)
        val wanted = wanted(packageName)
        // The mutex is not reentrant: call setInstaller here, not lock or release.
        when (GuardPolicy.change(status.installer, wanted, supportedNewerVersion(packageName) != null)) {
            GuardPolicy.Change.NONE -> Result.success(Action.NONE)
            GuardPolicy.Change.LOCK -> setInstaller(packageName, SHELL_PACKAGE).map { Action.LOCKED }
            GuardPolicy.Change.RELEASE -> setInstaller(packageName, PLAY_STORE)
                .map { if (wanted) Action.UPDATE_ALLOWED else Action.RELEASED }
        }
    }

    /**
     * Saves whether the user wants [packageName] locked and applies it. Runs to the end even if the caller is
     * cancelled, e.g. as the user left the screen while this waits for another reinstall: the choice is saved, and
     * [reapply] may not run again for hours.
     */
    suspend fun choose(packageName: String, locked: Boolean): Result<Action> = withContext(NonCancellable) {
        settings.setGuardChoice(packageName, locked)
        apply(packageName)
    }

    /** Locks [packageName]: the Play Store does not update it by itself. Restarts the app. */
    suspend fun lock(packageName: String): Result<Unit> = mutex.withLock { setInstaller(packageName, SHELL_PACKAGE) }

    /** Gives [packageName] back to the Play Store. Restarts the app. */
    suspend fun release(packageName: String): Result<Unit> = mutex.withLock { setInstaller(packageName, PLAY_STORE) }

    private suspend fun setInstaller(packageName: String, installer: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(isValidPackageName(packageName)) { "Invalid package name $packageName" }
            val apks = runCatching { device.apks(packageName) }
                .getOrElse { throw IOException("$packageName is not installed") }
            val command = reinstallCommand(apks, installer)
            var firstError: String? = null
            for (uid in PRIVILEGED_UIDS) {
                val result = runCatching { device.runAsUid(uid, command, REINSTALL_TIMEOUT_SECONDS) }
                    .getOrElse { if (firstError == null) firstError = it.message; null } ?: continue
                settings.rootVerified = true
                if (result.isSuccess && installerOf(packageName) == installer) {
                    settings.setLocked(packageName, installer == SHELL_PACKAGE)
                    return@runCatching
                }
                val error = shorten(result.output).ifEmpty { "pm install failed (${result.exitCode})" }
                if (firstError == null) firstError = error
            }
            throw IOException(firstError ?: "Could not reinstall $packageName as root")
        }
    }

    /**
     * Saves the versions the enabled ones of [bundles] recommend. If reading the bundles failed, the known versions
     * stay, as [reapply] would release every app locked by default otherwise.
     */
    fun updateRecommendedVersions(bundles: Result<List<InstalledBundle>>) {
        settings.recommendedVersions = bundles.getOrElse { return }.filter { it.enabled }
            .flatMap { bundle -> bundle.apps.keys.mapNotNull { pkg -> bundle.recommendedVersion(pkg)?.let { pkg to it } } }
            .toMap()
    }

    /** What [reapply] did. */
    class Reapplied(val locked: List<String>, val updatesAllowed: Map<String, String>)

    /**
     * Applies the lock to every app that should be locked: locks it, e.g. after the Play Store reinstalled it, or
     * releases it when the patches support a newer version. Also releases the apps NexAlloyNext locked that should not
     * be locked anymore, e.g. as their last bundle was disabled or removed. Does nothing until root worked once, so no
     * root prompt appears out of the blue.
     */
    suspend fun reapply(): Reapplied {
        if (!settings.rootVerified) return Reapplied(emptyList(), emptyMap())
        val locked = mutableListOf<String>()
        val updatesAllowed = mutableMapOf<String, String>()
        val candidates = (settings.recommendedVersions.keys + settings.guardChoices.keys).distinct()
        val toLock = candidates.filter(::wanted)
        updateLockedPackages(toLock)
        for (packageName in toLock + (settings.lockedPackages - toLock.toSet())) {
            when (apply(packageName).getOrNull()) {
                Action.LOCKED -> locked += packageName
                Action.UPDATE_ALLOWED -> supportedNewerVersion(packageName)?.let { updatesAllowed[packageName] = it }
                else -> Unit
            }
        }
        return Reapplied(locked, updatesAllowed)
    }

    /**
     * Records those of the [wanted] apps that are already locked, e.g. by a version that did not record its locks, and
     * forgets apps that are not locked anymore, e.g. as they were uninstalled.
     */
    private suspend fun updateLockedPackages(wanted: List<String>) = mutex.withLock {
        val recorded = settings.lockedPackages
        for (packageName in recorded + wanted) {
            val locked = status(packageName).locked
            if (locked != packageName in recorded) settings.setLocked(packageName, locked)
        }
    }

    companion object {
        const val PLAY_STORE = "com.android.vending"

        /**
         * Held from the status check until the reinstall finished, so a queued call sees the state the previous one
         * left and no run removes the APK copies of another. Shared by all instances, as they share [STAGING_DIR].
         */
        private val mutex = Mutex()

        /** The users tried for the reinstall: installs by the shell user (like adb) may name any installer. */
        val PRIVILEGED_UIDS = listOf(RootShell.SHELL_UID, RootShell.ROOT_UID)

        /** Copying and installing a large app like Instagram takes a while. */
        private const val REINSTALL_TIMEOUT_SECONDS = 300L

        private const val STAGING_DIR = "/data/local/tmp/nexalloy-lock"

        /**
         * The shell command reinstalling an app from its [apks] (base first, then splits) with [installer] as its
         * installer. The APKs are copied first, as the originals are replaced during the install.
         */
        fun reinstallCommand(apks: List<String>, installer: String): String {
            require(isValidPackageName(installer)) { "Invalid installer $installer" }
            val copies = apks.indices.map { "$STAGING_DIR/$it.apk" }
            return listOf(
                "rm -rf $STAGING_DIR",
                "mkdir -p $STAGING_DIR || exit 1",
                "trap 'rm -rf $STAGING_DIR' EXIT",
                apks.zip(copies).joinToString(" && ") { (apk, copy) -> "cp ${RootShell.quote(apk)} $copy" } + " || exit 1",
                "pm install -r -i $installer ${copies.joinToString(" ")}",
            ).joinToString("; ")
        }

        /** The adb shell package, used as the installer of a locked app. Platform-signed, so the shell user can set it. */
        const val SHELL_PACKAGE = "com.android.shell"

        private val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")

        /** The first lines of a command's output, without the stack trace Android prints for exceptions. */
        fun shorten(output: String): String =
            output.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("at ") }
                .take(2).joinToString(" ").take(240)

        /** Package names go into a root shell command. */
        fun isValidPackageName(packageName: String) = PACKAGE_NAME.matches(packageName)
    }
}

/** Which apps are locked. */
object GuardPolicy {
    /**
     * @param choice What the user chose for the app, or null.
     * @param hasRecommendedVersion Whether a bundle names a version the patches were tested with.
     * @param defaultOn The setting that locks apps with a recommended version unless the user chose otherwise.
     */
    fun wanted(choice: Boolean?, hasRecommendedVersion: Boolean, defaultOn: Boolean): Boolean =
        choice ?: (defaultOn && hasRecommendedVersion)

    /** How to change the installer of an app. */
    enum class Change { NONE, LOCK, RELEASE }

    /**
     * Whether an app with this [installer] may be locked or released. An app without an installer or from another
     * store was not locked by NexAlloyNext, and the Play Store does not update it by itself.
     */
    fun manages(installer: String?): Boolean =
        installer == PlayUpdateGuard.PLAY_STORE || installer == PlayUpdateGuard.SHELL_PACKAGE

    /**
     * @param installer The package that installed the app, or null.
     * @param wanted Whether the app should be locked, see [wanted].
     * @param newerSupported Whether the patches support a newer version than the installed one.
     */
    fun change(installer: String?, wanted: Boolean, newerSupported: Boolean): Change {
        if (!manages(installer)) return Change.NONE
        val lock = wanted && !newerSupported
        val locked = installer == PlayUpdateGuard.SHELL_PACKAGE
        return when {
            lock == locked -> Change.NONE
            lock -> Change.LOCK
            else -> Change.RELEASE
        }
    }

    /** Whether the patches support a newer version than [installed], so the Play Store may update to it. */
    fun updateSupported(installed: String, recommended: String): Boolean = compareVersions(installed, recommended) < 0
}
