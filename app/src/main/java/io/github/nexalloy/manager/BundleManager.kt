package io.github.nexalloy.manager

import android.content.Context
import io.github.libxposed.service.XposedService
import io.github.nexalloy.AppPatchInfo
import io.github.nexalloy.core.BundleClassLoader
import io.github.nexalloy.core.BundleManifest
import io.github.nexalloy.core.BundleParentClassLoader
import io.github.nexalloy.core.BundleRegistry
import io.github.nexalloy.core.InstalledBundle
import io.github.nexalloy.core.InvalidBundleException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest

/**
 * Installs, updates and removes patch bundles.
 *
 * Bundle APKs are stored twice: as a remote file of the Xposed service, which hooked apps read,
 * and in the manager's own storage, from which the manager lists their patches.
 */
class BundleManager internal constructor(private val env: Env) {
    constructor(context: Context, service: XposedService) : this(AndroidEnv(context, service))

    /** Everything [BundleManager] needs from Android and the Xposed service; a seam for tests. */
    internal interface Env {
        val cacheDir: File
        val localDir: File
        fun readRegistry(): List<InstalledBundle>
        /** Like [readRegistry], but throws if the registry is corrupt. */
        fun readRegistryOrThrow(): List<InstalledBundle> = readRegistry()
        fun writeRegistry(bundles: List<InstalledBundle>)
        fun readManifest(apk: File): BundleManifest
        fun loadBundle(apk: File, entryClass: String): List<AppPatchInfo>
        /** Replaces the remote file [fileName] with the content of [source]. */
        fun publish(fileName: String, source: File)
        fun readRemote(fileName: String, out: java.io.OutputStream)
        fun deleteRemote(fileName: String)
        val scope: List<String>
        fun isInstalled(packageName: String): Boolean
        fun requestScope(packages: List<String>, listener: XposedService.OnScopeEventListener)
    }

    private val localDir get() = env.localDir

    val installed: List<InstalledBundle> get() = env.readRegistry()

    /** The [installed] bundles, or the error reading them, which [installed] may report as no bundles. */
    fun readInstalled(): Result<List<InstalledBundle>> = runCatching { env.readRegistryOrThrow() }

    /**
     * Installs or updates a bundle. Blocking; call off the main thread.
     *
     * If [expectedSha256] is given, a bundle with a different hash is rejected with [InvalidBundleException].
     * So is a bundle that was uninstalled, possibly under its previous name, since [installedBefore] was read.
     * Pass the same snapshot for all bundles of a source update, read before the update started.
     *
     * The download runs without the [lock], so it does not block [uninstall], [setEnabled] or [patches].
     */
    fun install(
        input: InputStream,
        sourceId: String?,
        expectedSha256: String? = null,
        installedBefore: List<InstalledBundle> = installed,
    ): InstalledBundle {
        val tmp = File.createTempFile("bundle", ".apk", env.cacheDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            tmp.outputStream().use { output ->
                input.copyLimited(output) { buf, n -> digest.update(buf, 0, n) }
            }
            val fullHash = digest.hex()
            verifySha256(fullHash, expectedSha256)
            return synchronized(lock) { commit(tmp, fullHash.take(16), sourceId, installedBefore) }
        } finally {
            tmp.delete()
        }
    }

    /**
     * Downloads and installs a [bundle] of the source [sourceId], see the other overload.
     * Rejected with [InvalidBundleException] before the download if the source states an unusable checksum.
     */
    fun install(
        bundle: SourceBundle,
        sourceId: String,
        installedBefore: List<InstalledBundle> = installed,
        open: (String) -> InputStream = { SourceClient.open(it).inputStream },
    ): InstalledBundle {
        bundle.checksumError?.let { throw InvalidBundleException(it) }
        return open(bundle.url).use { install(it, sourceId, bundle.sha256, installedBefore) }
    }

    /** Validates, publishes and registers the downloaded bundle. The caller holds the [lock]. */
    private fun commit(tmp: File, hash: String, sourceId: String?, installedBefore: List<InstalledBundle>): InstalledBundle {
        val manifest = env.readManifest(tmp)
        if (wasUninstalled(manifest, sourceId, installedBefore)) {
            throw InvalidBundleException("${manifest.name} was removed while its update was downloading.")
        }
        var clash = installed.find {
            it.id != manifest.id && manifest.resourcePackageId != 0 && it.resourcePackageId == manifest.resourcePackageId
        }
        // A source that renamed its bundle: the new bundle replaces the old one, but the old one
        // is only removed once the new one has been loaded and published.
        var replaced: InstalledBundle? = null
        if (clash != null && sourceId != null && clash.sourceId == sourceId) {
            replaced = clash
            clash = null
        }
        if (clash != null) throw InvalidBundleException(
            "${manifest.name} uses the resource package id 0x%02x of ${clash.name}; both cannot be installed."
                .format(manifest.resourcePackageId)
        )
        val fileName = "${manifest.id}-$hash.apk"
        val local = File(localDir, fileName)
        val created = !local.exists()
        if (created) {
            writeAtomically(local) { out -> tmp.inputStream().use { it.copyTo(out) } }
        }
        // Fails here, before anything is published, if the bundle's code cannot be loaded.
        val apps = try {
            loadApps(local, manifest.entryClass)
        } catch (e: Throwable) {
            if (created) local.delete()
            throw e
        }

        // A registered file is live: hooked apps may be reading it, so it is never removed on failure.
        val live = installed.any { it.fileName == fileName }
        try {
            // Publishing truncates the remote file first, so an identical copy is left alone.
            if (!remoteHasHash(fileName, hash)) env.publish(fileName, local)
        } catch (e: Throwable) {
            // Do not leave a half-written bundle behind; the registry has not been updated yet.
            if (!live) runCatching { env.deleteRemote(fileName) }
            if (created) local.delete()
            throw e
        }

        val previous = installed.find { it.id == manifest.id }
        val bundle = InstalledBundle(
            id = manifest.id,
            name = manifest.name,
            version = manifest.version,
            versionCode = manifest.versionCode,
            author = manifest.author,
            description = manifest.description,
            fileName = fileName,
            enabled = previous?.enabled ?: true,
            sourceId = sourceId ?: previous?.sourceId,
            apps = apps.associate { it.packageName to it.appName },
            resourcePackageId = manifest.resourcePackageId,
            targets = apps.filter { it.targets.isNotEmpty() }.associate { it.packageName to it.targets },
            appIconColors = apps.mapNotNull { app -> app.appIconColor?.let { app.packageName to it } }.toMap(),
        )
        // One registry write swaps the renamed bundle for the new one, so readers never see neither.
        try {
            env.writeRegistry(installed.filter { it.id != bundle.id && it.id != replaced?.id } + bundle)
        } catch (e: Throwable) {
            // The old bundle stays registered and intact; drop the new copies that were never registered.
            if (!live) runCatching { env.deleteRemote(fileName) }
            if (created) {
                local.delete()
                loadedApps.remove(fileName)
            }
            throw e
        }
        // Only now, with the new bundle registered, can the renamed one's files go.
        replaced?.let { deleteFiles(it.fileName) }
        if (previous != null && previous.fileName != fileName) deleteFiles(previous.fileName)
        return bundle
    }

    /**
     * Whether the user removed the bundle [manifest] belongs to, or the one it renames, since [installedBefore].
     * A bundle whose resource package id is now used by another bundle of its source was renamed, not removed.
     */
    private fun wasUninstalled(
        manifest: BundleManifest,
        sourceId: String?,
        installedBefore: List<InstalledBundle>,
    ): Boolean {
        val current = installed
        return installedBefore.any { old ->
            val renamed = old.sourceId != null && old.resourcePackageId != 0 &&
                current.any { it.sourceId == old.sourceId && it.resourcePackageId == old.resourcePackageId }
            val sameBundle = old.id == manifest.id || sourceId != null && old.sourceId == sourceId &&
                manifest.resourcePackageId != 0 && old.resourcePackageId == manifest.resourcePackageId
            sameBundle && !renamed && current.none { it.id == old.id }
        }
    }

    fun uninstall(bundle: InstalledBundle): Unit = synchronized(lock) {
        // An update may have replaced the file since the caller read [bundle].
        val fileName = installed.find { it.id == bundle.id }?.fileName ?: bundle.fileName
        env.writeRegistry(installed.filter { it.id != bundle.id })
        deleteFiles(fileName)
    }

    fun setEnabled(bundle: InstalledBundle, enabled: Boolean): Unit = synchronized(lock) {
        env.writeRegistry(installed.map {
            if (it.id == bundle.id) it.copy(enabled = enabled) else it
        })
    }

    /**
     * Installed apps patched by enabled bundles that are not yet in the module scope.
     *
     * Apps that are not installed are left out: the framework asks the user about every requested package.
     */
    fun missingScope(): List<String> {
        val scope = runCatching { env.scope.toSet() }.getOrDefault(emptySet())
        return installed.filter { it.enabled }.flatMap { it.apps.keys }.distinct()
            .filter { it !in scope && env.isInstalled(it) }
    }

    fun requestScope(packages: List<String>, onResult: (String) -> Unit) {
        env.requestScope(packages, object : XposedService.OnScopeEventListener {
            override fun onScopeRequestApproved(approved: List<String>) =
                onResult("Added to scope: ${approved.joinToString()}")

            override fun onScopeRequestFailed(message: String) = onResult(message)
        })
    }

    /** The patches of an installed bundle, loaded from the manager's copy of the bundle. */
    fun patches(bundle: InstalledBundle): List<AppPatchInfo> = synchronized(lock) {
        val local = File(localDir, bundle.fileName)
        if (!local.exists()) {
            // E.g. after the manager's data was cleared; restore from the remote file.
            writeAtomically(local) { out ->
                env.readRemote(bundle.fileName, out)
            }
        }
        val manifest = env.readManifest(local)
        return loadApps(local, manifest.entryClass)
    }

    /** Whether the remote file [fileName] exists and its content has the shortened hash [hash]. */
    private fun remoteHasHash(fileName: String, hash: String): Boolean = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        val sink = object : OutputStream() {
            override fun write(b: Int) {}
            override fun write(b: ByteArray, off: Int, len: Int) {}
        }
        DigestOutputStream(sink, digest).use { env.readRemote(fileName, it) }
        digest.hex().take(16) == hash
    }.getOrDefault(false)

    private fun MessageDigest.hex() = digest().joinToString("") { "%02x".format(it) }

    private fun loadApps(apk: File, entryClass: String): List<AppPatchInfo> =
        loadedApps.computeIfAbsent(apk.name) {
            env.loadBundle(apk, entryClass)
        }

    private fun deleteFiles(fileName: String) {
        runCatching { env.deleteRemote(fileName) }
        File(localDir, fileName).delete()
        loadedApps.remove(fileName)
    }

    companion object {
        /** Throws [InvalidBundleException] if [expected] is given and differs from [actual]. */
        fun verifySha256(actual: String, expected: String?) {
            if (expected != null && !actual.equals(expected.trim(), ignoreCase = true)) {
                throw InvalidBundleException("Bundle checksum mismatch: expected $expected but got $actual")
            }
        }

        /** Bundles are loaded at most once per manager process; their file names change with every update. */
        val loadedApps = java.util.concurrent.ConcurrentHashMap<String, List<AppPatchInfo>>()

        /** Serializes registry and bundle file changes, which may be made from several coroutines. */
        val lock = Any()
    }
}

/** Writes [dest] via a `.tmp` sibling and renames it, so [dest] never exists half-written. */
internal fun writeAtomically(dest: File, write: (java.io.OutputStream) -> Unit) {
    val tmp = File(dest.parentFile, dest.name + ".tmp")
    try {
        tmp.outputStream().use(write)
        if (!tmp.renameTo(dest)) throw java.io.IOException("Cannot rename $tmp to $dest")
    } finally {
        tmp.delete()
    }
}

/** The production [BundleManager.Env]: the manager's storage plus the Xposed service. */
private class AndroidEnv(private val context: Context, private val service: XposedService) : BundleManager.Env {
    private val registryPrefs get() = service.getRemotePreferences(BundleRegistry.PREFS_GROUP)
    override val cacheDir: File get() = context.cacheDir
    override val localDir: File get() = File(context.filesDir, "bundles").apply { mkdirs() }
    override fun readRegistry() = BundleRegistry.read(registryPrefs)
    override fun readRegistryOrThrow() = BundleRegistry.readOrThrow(registryPrefs)
    override fun writeRegistry(bundles: List<InstalledBundle>) = BundleRegistry.write(registryPrefs, bundles)
    override fun readManifest(apk: File) = BundleManifest.read(context.packageManager, apk)
    override fun loadBundle(apk: File, entryClass: String) =
        BundleClassLoader.load(apk, entryClass, BundleParentClassLoader(BundleManager::class.java.classLoader!!)).second

    override fun publish(fileName: String, source: File) {
        service.openRemoteFile(fileName).use { pfd ->
            FileOutputStream(pfd.fileDescriptor).use { output ->
                output.channel.truncate(0)
                source.inputStream().use { it.copyTo(output) }
            }
        }
    }

    override fun readRemote(fileName: String, out: java.io.OutputStream) {
        service.openRemoteFile(fileName).use { pfd -> FileInputStream(pfd.fileDescriptor).use { it.copyTo(out) } }
    }

    override fun deleteRemote(fileName: String) {
        service.deleteRemoteFile(fileName)
    }

    override val scope: List<String> get() = service.scope
    override fun isInstalled(packageName: String) =
        runCatching { context.packageManager.getPackageInfo(packageName, 0) }.isSuccess

    override fun requestScope(packages: List<String>, listener: XposedService.OnScopeEventListener) {
        service.requestScope(packages, listener)
    }
}
