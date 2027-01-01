package nawv.installer

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

object InstallNotificationHelper {
    const val CHANNEL_ID = "nawv_install_status"
    private const val NOTIFICATION_ID_OFFSET = 20_000
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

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
            "App installs",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Shows progress and results when installing APKs."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun notificationIdFor(packageName: String, displayName: String = ""): Int {
        val key = packageName.trim().ifBlank { displayName.trim() }.ifBlank { "apk_install" }
        return NOTIFICATION_ID_OFFSET + (key.hashCode() and 0x0FFFFFFF)
    }

    fun showToastOnMain(context: Context, message: String) {
        if (message.isBlank()) return
        val appContext = context.applicationContext
        if (Looper.myLooper() == Looper.getMainLooper()) {
            runCatching { Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show() }
        } else {
            mainHandler.post {
                runCatching { Toast.makeText(appContext, message, Toast.LENGTH_SHORT).show() }
            }
        }
    }

    fun buildInstallingNotification(
        context: Context,
        displayName: String,
        packageName: String
    ): android.app.Notification {
        val appContext = context.applicationContext
        ensureChannel(appContext)
        val label = resolveLabel(displayName, packageName)
        return NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Installing $label…")
            .setContentText("Installing in background")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(0, 0, true)
            .build()
    }

    fun notifyInstalling(
        context: Context,
        displayName: String,
        packageName: String,
        notificationId: Int = notificationIdFor(packageName, displayName)
    ): Boolean {
        val appContext = context.applicationContext
        if (!hasNotificationPermission(appContext)) return false
        val notification = buildInstallingNotification(appContext, displayName, packageName)
        return runCatching {
            NotificationManagerCompat.from(appContext).notify(notificationId, notification)
            true
        }.getOrDefault(false)
    }

    fun notifyAwaitingConfirmation(
        context: Context,
        displayName: String,
        packageName: String,
        confirmIntent: Intent,
        notificationId: Int = notificationIdFor(packageName, displayName)
    ): Boolean {
        val appContext = context.applicationContext
        if (!hasNotificationPermission(appContext)) return false
        ensureChannel(appContext)
        val label = resolveLabel(displayName, packageName)
        val safeIntent = Intent(confirmIntent).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val confirmPendingIntent = PendingIntent.getActivity(
            appContext,
            (notificationId + 31) and 0x7FFFFFFF,
            safeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Ready to install $label")
            .setContentText("Tap to confirm installation")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setOngoing(false)
            .setContentIntent(confirmPendingIntent)
            .addAction(
                android.R.drawable.stat_sys_download_done,
                "Confirm",
                confirmPendingIntent
            )
            .build()
        return runCatching {
            NotificationManagerCompat.from(appContext).notify(notificationId, notification)
            true
        }.getOrDefault(false)
    }

    fun notifySuccess(
        context: Context,
        displayName: String,
        packageName: String,
        notificationId: Int = notificationIdFor(packageName, displayName)
    ): Boolean {
        val appContext = context.applicationContext
        if (!hasNotificationPermission(appContext)) return false
        ensureChannel(appContext)
        val label = resolveLabel(displayName, packageName)
        val builder = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Installed $label")
            .setContentText(if (packageName.isNotBlank()) packageName else "Installation complete")
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setOngoing(false)

        if (packageName.isNotBlank()) {
            val launchIntent = appContext.packageManager.getLaunchIntentForPackage(packageName)
                ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            if (launchIntent != null) {
                val openPendingIntent = PendingIntent.getActivity(
                    appContext,
                    (notificationId + 17) and 0x7FFFFFFF,
                    launchIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                builder.setContentIntent(openPendingIntent)
                builder.addAction(0, "Open", openPendingIntent)
            }
        }

        return runCatching {
            NotificationManagerCompat.from(appContext).notify(notificationId, builder.build())
            true
        }.getOrDefault(false)
    }

    fun notifyCancelled(
        context: Context,
        displayName: String,
        packageName: String,
        notificationId: Int = notificationIdFor(packageName, displayName)
    ): Boolean {
        val appContext = context.applicationContext
        if (!hasNotificationPermission(appContext)) return false
        ensureChannel(appContext)
        val label = resolveLabel(displayName, packageName)
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Installation cancelled")
            .setContentText(label)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setOngoing(false)
            .build()
        return runCatching {
            NotificationManagerCompat.from(appContext).notify(notificationId, notification)
            true
        }.getOrDefault(false)
    }

    fun notifyFailure(
        context: Context,
        displayName: String,
        packageName: String,
        message: String,
        notificationId: Int = notificationIdFor(packageName, displayName)
    ): Boolean {
        val appContext = context.applicationContext
        if (!hasNotificationPermission(appContext)) return false
        ensureChannel(appContext)
        val label = resolveLabel(displayName, packageName)
        val text = message.ifBlank { "Installation failed" }
        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle("Install failed: $label")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setOngoing(false)
            .build()
        return runCatching {
            NotificationManagerCompat.from(appContext).notify(notificationId, notification)
            true
        }.getOrDefault(false)
    }

    private fun resolveLabel(displayName: String, packageName: String): String {
        return displayName.trim().ifBlank {
            packageName.trim().substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }.ifBlank { "app" }
    }
}
