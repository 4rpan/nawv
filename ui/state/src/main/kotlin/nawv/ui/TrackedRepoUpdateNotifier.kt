package nawv.ui

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import nawv.data.model.SavedGitHubRepo

object TrackedRepoUpdateNotifier {
    const val CHANNEL_ID = "nawv_repo_updates"
    const val ACTION_INSTALL_REPO_UPDATE = "eas.nawv.installer.ACTION_INSTALL_REPO_UPDATE"
    const val ACTION_BACKGROUND_INSTALL_REPO_UPDATE =
        "eas.nawv.installer.ACTION_BACKGROUND_INSTALL_REPO_UPDATE"
    const val INSTALL_RECEIVER_CLASS_NAME = "nawv.RepoUpdateInstallReceiver"
    const val EXTRA_OWNER = "extra_owner"
    const val EXTRA_REPO = "extra_repo"
    const val EXTRA_TAG = "extra_tag"
    const val EXTRA_NOTIFICATION_ID = "extra_notification_id"

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "App updates",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Notifies when tracked GitHub repositories publish a new release."
        }
        manager.createNotificationChannel(channel)
    }

    fun notificationIdFor(owner: String, repo: String): Int {
        val key = "${owner.trim().lowercase()}/${repo.trim().lowercase()}"
        return key.hashCode() and 0x7FFFFFFF
    }

    fun buildOpenAppFallbackPendingIntent(
        context: Context,
        owner: String,
        repo: String,
        tag: String,
        notificationId: Int
    ): PendingIntent? {
        val appContext = context.applicationContext
        val launchIntent = appContext.packageManager.getLaunchIntentForPackage(appContext.packageName)
            ?.apply {
                action = ACTION_INSTALL_REPO_UPDATE
                data = Uri.parse("nawv://github/$owner/$repo")
                putExtra(EXTRA_OWNER, owner)
                putExtra(EXTRA_REPO, repo)
                putExtra(EXTRA_TAG, tag)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
            } ?: return null

        return PendingIntent.getActivity(
            appContext,
            notificationId,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun notifyUpdateAvailable(context: Context, repo: SavedGitHubRepo): Boolean {
        val appContext = context.applicationContext
        if (!hasNotificationPermission(appContext)) return false
        ensureChannel(appContext)

        val notificationId = notificationIdFor(repo.owner, repo.repo)
        val contentPendingIntent = buildOpenAppFallbackPendingIntent(
            context = appContext,
            owner = repo.owner,
            repo = repo.repo,
            tag = repo.lastTagName,
            notificationId = notificationId
        ) ?: return false

        val installBroadcastIntent = Intent(ACTION_BACKGROUND_INSTALL_REPO_UPDATE).apply {
            setClassName(appContext.packageName, INSTALL_RECEIVER_CLASS_NAME)
            putExtra(EXTRA_OWNER, repo.owner)
            putExtra(EXTRA_REPO, repo.repo)
            putExtra(EXTRA_TAG, repo.lastTagName)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        val installPendingIntent = PendingIntent.getBroadcast(
            appContext,
            (notificationId + 1) and 0x7FFFFFFF,
            installBroadcastIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title = "Update available: ${repo.repo}"
        val versionLine = if (repo.downloadedTagName.isNotBlank()) {
            "${repo.downloadedTagName} → ${repo.lastTagName}"
        } else {
            "Latest release: ${repo.lastTagName}"
        }
        val sizePart = if (repo.lastAssetSizeBytes > 0L) {
            " · ${Formatter.formatShortFileSize(appContext, repo.lastAssetSizeBytes)}"
        } else {
            ""
        }
        val privacyPart = if (repo.isPrivate) " (Private)" else ""
        val text = "$versionLine$sizePart$privacyPart"

        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText("${repo.fullName}$privacyPart\n$versionLine$sizePart"))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .addAction(
                android.R.drawable.stat_sys_download,
                "Install",
                installPendingIntent
            )
            .build()

        return runCatching {
            NotificationManagerCompat.from(appContext).notify(notificationId, notification)
            true
        }.getOrDefault(false)
    }
}
