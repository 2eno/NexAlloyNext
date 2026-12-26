package io.github.nexalloy.updates

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.nexalloy.core.R
import io.github.nexalloy.guard.PlayUpdateGuard
import io.github.nexalloy.manager.SourceClient
import io.github.nexalloy.manager.SourceStore
import java.util.concurrent.TimeUnit

/** Checks for updates of NexAlloy and of the installed patch sources in the background, and notifies about them. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        val settings = AppSettings(context)

        if (settings.notifyAppUpdates) {
            runCatching { AppUpdateChecker.latest() }.getOrNull()
                ?.takeIf { UpdateDecisions.shouldNotifyApp(it, settings.lastNotified(KEY_APP)) }
                ?.let { release ->
                    UpdateNotifications.notifyUpdate(
                        context, UpdateNotifications.NotificationTarget.AppUpdate,
                        context.getString(R.string.notification_app_update_title, release.tag),
                        context.getString(R.string.notification_app_update_text),
                        settings,
                        sources = listOf(KEY_APP to release.tag),
                    )
                }
        }

        if (settings.notifyPatchUpdates) {
            val candidates = SourceStore(context).all()
                .filter { it.installedVersion != null }
                .mapNotNull { source ->
                    val key = "source_${source.id}"
                    val release = runCatching { SourceClient.latestRelease(source) }.getOrNull() ?: return@mapNotNull null
                    if (!UpdateDecisions.shouldNotifySource(source.installedVersion, release.version, settings.lastNotified(key))) {
                        return@mapNotNull null
                    }
                    Triple(source.name, release.version, key)
                }
            val updated = candidates.map { "${it.first} ${it.second}" }
            if (updated.isNotEmpty()) {
                UpdateNotifications.notifyUpdate(
                    context, UpdateNotifications.NotificationTarget.PatchUpdate,
                    context.getString(R.string.notification_patch_update_title),
                    updated.joinToString(),
                    settings,
                    sources = candidates.map { it.third to it.second },
                )
            }
        }

        val reapplied = runCatching { PlayUpdateGuard(context, settings).reapply() }.getOrNull()
        if (settings.notifyPatchUpdates && reapplied != null && reapplied.updatesAllowed.isNotEmpty()) {
            val apps = reapplied.updatesAllowed.map { (packageName, version) -> "${label(context, packageName)} v$version" }
            // Not retried if posting fails: the lock is already released, so the next run does not report these apps again.
            UpdateNotifications.notifyUpdate(
                context, UpdateNotifications.NotificationTarget.CompatibleVersions,
                context.getString(R.string.notification_compatible_title),
                apps.joinToString(),
                settings,
            )
        }
        return Result.success()
    }

    private fun label(context: Context, packageName: String) = runCatching {
        context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)

    companion object {
        private const val WORK_NAME = "update_check"
        private const val KEY_APP = "app"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<UpdateWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
