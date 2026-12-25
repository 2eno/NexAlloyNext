package io.github.nexalloy.updates

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import io.github.nexalloy.core.R
import io.github.nexalloy.ui.MainActivity

/** Functional interface for posting a notification. Used for testability. */
internal interface NotificationPoster {
    fun post(context: Context, channel: String, id: Int, title: String, text: String, destination: String): Boolean
}

/** Notifications about updates of NexAlloy and of patch sources. */
object UpdateNotifications {

    private const val CHANNEL_APP = "app_updates"
    private const val CHANNEL_PATCHES = "patch_updates"
    private const val ID_APP = 1
    private const val ID_PATCHES = 2
    private const val ID_COMPATIBLE = 3

    /** Target that determines channel, ID and destination for a notification. */
    internal sealed interface NotificationTarget {
        /** NexAlloy itself has a new release. */
        object AppUpdate : NotificationTarget {
            override val channel = CHANNEL_APP
            override val id = ID_APP
            override val destination = MainActivity.DESTINATION_HOME
        }

        /** One or more patch sources have updates. */
        object PatchUpdate : NotificationTarget {
            override val channel = CHANNEL_PATCHES
            override val id = ID_PATCHES
            override val destination = MainActivity.DESTINATION_PATCHES
        }

        /** Patch sources now support apps with locked Play updates. */
        object CompatibleVersions : NotificationTarget {
            override val channel = CHANNEL_PATCHES
            override val id = ID_COMPATIBLE
            override val destination = MainActivity.DESTINATION_HOME
        }

        val channel: String
        val id: Int
        val destination: String
    }

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_APP, context.getString(R.string.channel_app_updates), NotificationManager.IMPORTANCE_DEFAULT)
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_PATCHES, context.getString(R.string.channel_patch_updates), NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    // Test hook: set a different poster for unit tests.
    internal fun _setPosterForTesting(poster: NotificationPoster) {
        _poster = poster
    }

    @Volatile
    private var _poster: NotificationPoster = AndroidNotificationPoster

    /** Post a notification, returning true only if it was actually delivered. */
    internal fun postNotification(
        context: Context,
        channel: String,
        id: Int,
        title: String,
        text: String,
        destination: String,
    ): Boolean = _poster.post(context, channel, id, title, text, destination)

    /** Post a notification and conditionally persist lastNotified for a single source on success.
     *
     *  Used by [UpdateWorker] and its tests to exercise the "post, then persist"
     *  logic in one place.
     */
    internal fun notifySingleUpdate(
        context: Context,
        target: NotificationTarget,
        title: String,
        text: String,
        settings: AppSettings,
        sourceKey: String,
        sourceVersion: String,
        notifier: (Context, NotificationTarget) -> Boolean = { c, t ->
            postNotification(c, t.channel, t.id, title, text, t.destination)
        },
    ): Boolean {
        val posted = notifier(context, target)
        if (posted) {
            settings.setLastNotified(sourceKey, sourceVersion)
        }
        return posted
    }

    /** Post a notification and conditionally persist lastNotified for multiple sources on success. */
    internal fun notifyUpdate(
        context: Context,
        target: NotificationTarget,
        title: String,
        text: String,
        settings: AppSettings,
        sources: List<Pair<String, String?>> = emptyList(),
        notifier: (Context, NotificationTarget) -> Boolean = { c, t ->
            postNotification(c, t.channel, t.id, title, text, t.destination)
        },
    ): Boolean {
        val posted = notifier(context, target)
        if (posted) {
            for ((key, version) in sources) {
                settings.setLastNotified(key, version ?: "")
            }
        }
        return posted
    }

    /** Post an app-update notification using resource strings. */
    fun appUpdate(context: Context, release: AppRelease): Boolean =
        postNotification(
            context, CHANNEL_APP, ID_APP,
            context.getString(R.string.notification_app_update_title, release.tag),
            context.getString(R.string.notification_app_update_text),
            MainActivity.DESTINATION_HOME,
        )

    /** Post a patch-update notification for the given sources. */
    fun patchUpdates(context: Context, sources: List<String>): Boolean =
        postNotification(
            context, CHANNEL_PATCHES, ID_PATCHES,
            context.getString(R.string.notification_patch_update_title),
            sources.joinToString(),
            MainActivity.DESTINATION_PATCHES,
        )

    /** Apps whose Play updates are locked and whose patches now support a newer version. */
    fun compatibleVersions(context: Context, apps: List<String>): Boolean =
        postNotification(
            context, CHANNEL_PATCHES, ID_COMPATIBLE,
            context.getString(R.string.notification_compatible_title),
            apps.joinToString(),
            MainActivity.DESTINATION_HOME,
        )
}

/** Default poster that uses Android's NotificationManagerCompat. */
internal object AndroidNotificationPoster : NotificationPoster {
    override fun post(context: Context, channel: String, id: Int, title: String, text: String, destination: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        UpdateNotifications.createChannels(context)
        val channelManager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nc = channelManager.getNotificationChannel(channel)
            if (nc != null && nc.importance == NotificationManager.IMPORTANCE_NONE) return false
        }
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_DESTINATION, destination)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .setContentIntent(
                PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            )
            .build()
        return try {
            NotificationManagerCompat.from(context).notify(id, notification)
            true
        } catch (_: Exception) {
            false
        }
    }
}
