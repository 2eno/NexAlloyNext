package io.github.nexalloy.updates

/** The decisions [UpdateWorker] makes about what to notify, kept free of Android types. */
object UpdateDecisions {
    /**
     * Whether to notify about an app release: it must be newer than the running version and not the tag
     * already notified about. A failed check ([latest] is null) notifies nothing.
     */
    fun shouldNotifyApp(latest: AppRelease?, lastNotifiedTag: String?): Boolean =
        latest != null && latest.isNewer && lastNotifiedTag != latest.tag

    /**
     * Whether to notify about a source release: the version must differ from the installed one and not be
     * the one already notified about. A failed check ([latestVersion] is null) notifies nothing.
     */
    fun shouldNotifySource(installedVersion: String?, latestVersion: String?, lastNotifiedVersion: String?): Boolean =
        latestVersion != null && latestVersion != installedVersion && lastNotifiedVersion != latestVersion
}
