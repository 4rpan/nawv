package nawv.installer

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import java.io.File
import java.io.FileInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ParsedApkMetadata(
    val packageName: String,
    val versionName: String,
    val versionCode: Long
)

class ApkInstallManager(private val context: Context) {

    fun canRequestPackageInstalls(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun unknownSourcesSettingsIntent(): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }
    }

    fun fallbackAppDetailsIntent(): Intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.parse("package:${context.packageName}")
    )

    fun readApkMetadata(apkFile: File): ParsedApkMetadata? {
        val pm = context.packageManager
        val pkgInfo: PackageInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                apkFile.absolutePath,
                PackageManager.PackageInfoFlags.of(0L)
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkFile.absolutePath, 0)
        }
        return pkgInfo?.let {
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                it.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                it.versionCode.toLong()
            }
            ParsedApkMetadata(
                packageName = it.packageName.orEmpty(),
                versionName = it.versionName.orEmpty(),
                versionCode = code
            )
        }
    }

    suspend fun installApk(
        apkFile: File,
        expectedPackageName: String,
        displayLabel: String = "",
        notificationId: Int = -1,
        showNotification: Boolean = true
    ): Int =
        withContext(Dispatchers.IO) {
            require(apkFile.exists() && apkFile.length() > 0L) {
                "Signed APK file does not exist or is empty."
            }
            val parsedMeta = readApkMetadata(apkFile)
                ?: throw IllegalStateException(
                    "Android could not parse this APK's manifest (corrupted archive, split bundle, or unsupported format)."
                )
            val resolvedPackage = parsedMeta.packageName.ifBlank { expectedPackageName }
            val resolvedLabel = displayLabel.trim().ifBlank {
                apkFile.nameWithoutExtension.ifBlank {
                    resolvedPackage.substringAfterLast('.').replaceFirstChar { it.uppercase() }
                }
            }
            val resolvedNotificationId = if (notificationId >= 0) {
                notificationId
            } else {
                InstallNotificationHelper.notificationIdFor(resolvedPackage, resolvedLabel)
            }

            val packageInstaller = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL
            ).apply {
                if (resolvedPackage.isNotBlank()) {
                    setAppPackageName(resolvedPackage)
                }
                setSize(apkFile.length())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    setRequestUpdateOwnership(true)
                }
            }

            val sessionId = packageInstaller.createSession(params)
            val session = packageInstaller.openSession(sessionId)
            try {
                FileInputStream(apkFile).use { input ->
                    session.openWrite("base.apk", 0, apkFile.length()).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                        session.fsync(output)
                    }
                }

                val callbackIntent = Intent(context, InstallResultReceiver::class.java).apply {
                    action = "nawv.installer.ACTION_INSTALL_RESULT_$sessionId"
                    putExtra(InstallResultReceiver.EXTRA_TARGET_PACKAGE, resolvedPackage)
                    putExtra(InstallResultReceiver.EXTRA_TARGET_LABEL, resolvedLabel)
                    putExtra(InstallResultReceiver.EXTRA_NOTIFICATION_ID, resolvedNotificationId)
                }

                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        PendingIntent.FLAG_MUTABLE
                    } else {
                        0
                    }

                val pendingIntent = PendingIntent.getBroadcast(
                    context,
                    sessionId,
                    callbackIntent,
                    flags
                )
                session.commit(pendingIntent.intentSender)
                if (showNotification) {
                    InstallNotificationHelper.notifyInstalling(
                        context = context,
                        displayName = resolvedLabel,
                        packageName = resolvedPackage,
                        notificationId = resolvedNotificationId
                    )
                    InstallNotificationHelper.showToastOnMain(
                        context = context,
                        message = "Installing $resolvedLabel in background…"
                    )
                }
                sessionId
            } catch (t: Throwable) {
                runCatching { session.abandon() }
                throw t
            } finally {
                session.close()
            }
        }
}
