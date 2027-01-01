package nawv

import android.Manifest
import android.app.Notification
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.SystemClock
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import nawv.data.local.SettingsDataStore
import nawv.data.model.GitHubRepoRef
import nawv.installer.ApkInstallManager
import nawv.installer.InstallNotificationHelper
import nawv.signing.AndroidSecretStore
import nawv.signing.ApkSignManager
import nawv.signing.ByoApkPatchConfig
import nawv.signing.ByoApkPatcher
import nawv.ui.GitHubReleaseClient
import nawv.ui.RemoteDownloadKind
import nawv.ui.RemoteDownloadOutcome
import nawv.ui.RemoteUrlDownloader
import nawv.ui.TrackedRepoUpdateNotifier
import nawv.ui.ZipCentralDirectoryScanner

class RepoUpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TrackedRepoUpdateNotifier.ACTION_BACKGROUND_INSTALL_REPO_UPDATE) return
        val owner = intent.getStringExtra(TrackedRepoUpdateNotifier.EXTRA_OWNER).orEmpty().trim()
        val repo = intent.getStringExtra(TrackedRepoUpdateNotifier.EXTRA_REPO).orEmpty().trim()
        val tag = intent.getStringExtra(TrackedRepoUpdateNotifier.EXTRA_TAG).orEmpty().trim()
        if (owner.isEmpty() || repo.isEmpty()) return

        val notificationId = intent.getIntExtra(
            TrackedRepoUpdateNotifier.EXTRA_NOTIFICATION_ID,
            TrackedRepoUpdateNotifier.notificationIdFor(owner, repo)
        )
        val serviceIntent = Intent(context, RepoUpdateInstallService::class.java).apply {
            action = TrackedRepoUpdateNotifier.ACTION_BACKGROUND_INSTALL_REPO_UPDATE
            putExtra(TrackedRepoUpdateNotifier.EXTRA_OWNER, owner)
            putExtra(TrackedRepoUpdateNotifier.EXTRA_REPO, repo)
            putExtra(TrackedRepoUpdateNotifier.EXTRA_TAG, tag)
            putExtra(TrackedRepoUpdateNotifier.EXTRA_NOTIFICATION_ID, notificationId)
        }

        runCatching {
            ContextCompat.startForegroundService(context, serviceIntent)
        }.onFailure {
            val fallbackPending = TrackedRepoUpdateNotifier.buildOpenAppFallbackPendingIntent(
                context = context,
                owner = owner,
                repo = repo,
                tag = tag,
                notificationId = notificationId
            )
            if (fallbackPending != null && InstallNotificationHelper.hasNotificationPermission(context)) {
                InstallNotificationHelper.ensureChannel(context)
                val notif = NotificationCompat.Builder(context, InstallNotificationHelper.CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_sys_download_done)
                    .setContentTitle("Tap to update $repo")
                    .setContentText("Open nawv to download and install ${tag.ifBlank { "latest" }}")
                    .setAutoCancel(true)
                    .setContentIntent(fallbackPending)
                    .build()
                runCatching { NotificationManagerCompat.from(context).notify(notificationId, notif) }
            }
        }
    }
}

class RepoUpdateInstallService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeTaskCount = AtomicInteger(0)
    private val activeRepoKeys = ConcurrentHashMap.newKeySet<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val owner = intent?.getStringExtra(TrackedRepoUpdateNotifier.EXTRA_OWNER).orEmpty().trim()
        val repo = intent?.getStringExtra(TrackedRepoUpdateNotifier.EXTRA_REPO).orEmpty().trim()
        val tag = intent?.getStringExtra(TrackedRepoUpdateNotifier.EXTRA_TAG).orEmpty().trim()
        val notificationId = intent?.getIntExtra(
            TrackedRepoUpdateNotifier.EXTRA_NOTIFICATION_ID,
            TrackedRepoUpdateNotifier.notificationIdFor(owner, repo)
        ) ?: TrackedRepoUpdateNotifier.notificationIdFor(owner, repo)

        if (owner.isEmpty() || repo.isEmpty()) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }

        InstallNotificationHelper.ensureChannel(this)
        val initialNotification = buildProgressNotification(
            title = "Updating $repo…",
            text = "Fetching ${tag.ifBlank { "latest release" }}…",
            progress = 0,
            max = 0,
            indeterminate = true
        )
        startForegroundSafely(notificationId, initialNotification)

        val repoKey = "${owner.lowercase()}/${repo.lowercase()}"
        if (!activeRepoKeys.add(repoKey)) {
            return START_NOT_STICKY
        }

        activeTaskCount.incrementAndGet()
        serviceScope.launch {
            try {
                executeUpdateInstall(
                    owner = owner,
                    repo = repo,
                    tag = tag,
                    notificationId = notificationId
                )
            } catch (_: CancellationException) {
                // Service destroyed; ignore.
            } catch (err: Throwable) {
                val msg = err.message?.takeIf { it.isNotBlank() } ?: "Update failed."
                InstallNotificationHelper.notifyFailure(
                    context = applicationContext,
                    displayName = repo,
                    packageName = "",
                    message = msg,
                    notificationId = notificationId
                )
                InstallNotificationHelper.showToastOnMain(applicationContext, "$repo update failed: $msg")
            } finally {
                activeRepoKeys.remove(repoKey)
                if (activeTaskCount.decrementAndGet() <= 0) {
                    ServiceCompat.stopForeground(
                        this@RepoUpdateInstallService,
                        ServiceCompat.STOP_FOREGROUND_DETACH
                    )
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private suspend fun executeUpdateInstall(
        owner: String,
        repo: String,
        tag: String,
        notificationId: Int
    ): Boolean {
        val appContext = applicationContext
        val installManager = ApkInstallManager(appContext)
        if (!installManager.canRequestPackageInstalls()) {
            notifyFallbackToApp(
                owner = owner,
                repo = repo,
                tag = tag,
                title = "Permission needed for $repo",
                text = "Tap to allow \"Install unknown apps\" in nawv.",
                notificationId = notificationId
            )
            InstallNotificationHelper.showToastOnMain(
                appContext,
                "Allow \"Install unknown apps\" to install $repo"
            )
            return false
        }

        val ref = GitHubRepoRef.create(owner, repo)
            ?: throw IllegalArgumentException("Invalid repository reference.")
        val patToken = AndroidSecretStore(appContext).loadGitHubPat()?.takeIf { it.isNotBlank() }
        val settingsStore = SettingsDataStore(appContext)
        val settings = settingsStore.settingsFlow.first()

        val release = GitHubReleaseClient.fetchLatestRelease(ref = ref, authToken = patToken)
        val resolution = GitHubReleaseClient.resolvePreferredAsset(
            release = release,
            supportedAbis = Build.SUPPORTED_ABIS?.toList().orEmpty()
        )
        val asset = resolution.preferredAsset
        if (asset == null) {
            notifyFallbackToApp(
                owner = owner,
                repo = repo,
                tag = release.tagName.ifBlank { tag },
                title = "Choose file for $repo",
                text = resolution.hintMessage.ifBlank { "Tap to pick a release file to install." },
                notificationId = notificationId
            )
            return false
        }

        val targetDownloadUrl = if (release.isPrivate && asset.apiUrl.isNotBlank()) {
            asset.apiUrl
        } else {
            asset.downloadUrl
        }
        val hasStorage = hasStorageAccess(appContext)
        val downloadDir = if (hasStorage) {
            File(Environment.getExternalStorageDirectory(), "Nawv/Download").apply { mkdirs() }
        } else {
            File(appContext.cacheDir, "downloads").apply { mkdirs() }
        }
        val localCacheDir = if (hasStorage) {
            File(Environment.getExternalStorageDirectory(), "Nawv/Cache").apply { mkdirs() }
        } else {
            File(appContext.cacheDir, "local").apply { mkdirs() }
        }

        var lastProgressUpdateMs = 0L
        val downloadOutcome = RemoteUrlDownloader.download(
            rawUrl = targetDownloadUrl,
            targetDir = downloadDir,
            overwriteExisting = false,
            authToken = patToken,
            onProgress = { _, bytesRead, totalBytes ->
                val now = SystemClock.elapsedRealtime()
                if (now - lastProgressUpdateMs < 450L && (totalBytes <= 0L || bytesRead < totalBytes)) {
                    return@download
                }
                lastProgressUpdateMs = now
                val readText = Formatter.formatShortFileSize(appContext, bytesRead)
                val (progress, max, indeterminate, text) = if (totalBytes > 0L) {
                    val totalText = Formatter.formatShortFileSize(appContext, totalBytes)
                    val pct = ((bytesRead.toDouble() / totalBytes.toDouble()) * 100.0)
                        .toInt()
                        .coerceIn(0, 100)
                    ProgressSnapshot(pct, 100, false, "$readText / $totalText · $pct%")
                } else {
                    ProgressSnapshot(0, 0, true, readText)
                }
                updateNotification(
                    notificationId = notificationId,
                    notification = buildProgressNotification(
                        title = "Downloading $repo ${release.tagName}".trim(),
                        text = text,
                        progress = progress,
                        max = max,
                        indeterminate = indeterminate
                    )
                )
            }
        )

        val (downloadedFile, displayName, kind) = when (downloadOutcome) {
            is RemoteDownloadOutcome.Downloaded -> {
                val r = downloadOutcome.result
                settingsStore.recordDownloadedFile(
                    rawUrl = targetDownloadUrl,
                    filePath = r.file.absolutePath,
                    fileName = r.displayName,
                    sizeBytes = r.totalBytes
                )
                Triple(r.file, r.displayName, r.kind)
            }
            is RemoteDownloadOutcome.AlreadyExists -> {
                Triple(downloadOutcome.existingFile, downloadOutcome.displayName, downloadOutcome.kind)
            }
        }

        settingsStore.markGitHubRepoDownloaded(
            owner = release.owner,
            repo = release.repo,
            tagName = release.tagName
        )

        val apkFile = if (kind == RemoteDownloadKind.ZIP) {
            updateNotification(
                notificationId = notificationId,
                notification = buildProgressNotification(
                    title = "Preparing $repo…",
                    text = "Inspecting $displayName…",
                    progress = 0,
                    max = 0,
                    indeterminate = true
                )
            )
            val entries = ZipCentralDirectoryScanner.listApkEntries(downloadedFile)
            if (entries.isEmpty()) {
                throw IllegalStateException("No .apk files found inside $displayName.")
            }
            val zipResolution = GitHubReleaseClient.resolvePreferredZipEntry(
                entries = entries,
                supportedAbis = Build.SUPPORTED_ABIS?.toList().orEmpty()
            )
            val chosen = zipResolution.preferredEntry
            if (chosen == null || zipResolution.isAmbiguous) {
                notifyFallbackToApp(
                    owner = owner,
                    repo = repo,
                    tag = release.tagName,
                    title = "Choose APK for $repo",
                    text = zipResolution.reason.ifBlank { "Multiple APKs found — tap to select." },
                    notificationId = notificationId
                )
                return false
            }
            extractZipEntry(
                zipFile = downloadedFile,
                entryName = chosen.entryName,
                leafName = chosen.leafName,
                targetDir = downloadDir
            )
        } else {
            downloadedFile
        }

        val signManager = ApkSignManager(appContext)
        val sigInfo = signManager.inspectApkSignature(apkFile)
        val readyFile = if (!sigInfo.isSigned && settings.autoSignUnsigned) {
            updateNotification(
                notificationId = notificationId,
                notification = buildProgressNotification(
                    title = "Signing $repo…",
                    text = "Applying V3 signature…",
                    progress = 0,
                    max = 0,
                    indeterminate = true
                )
            )
            val safeName = apkFile.nameWithoutExtension
                .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
                .trim('_', '.')
                .ifBlank { "signed_app" }
                .take(64) + ".apk"
            val outputFile = File(localCacheDir, safeName)
            val meta = installManager.readApkMetadata(apkFile)
            ByoApkPatcher.patchAndSign(
                signManager = signManager,
                inputApk = apkFile,
                outputSignedApk = outputFile,
                config = ByoApkPatchConfig(
                    appName = "",
                    applicationId = meta?.packageName.orEmpty(),
                    versionName = meta?.versionName.orEmpty(),
                    versionCode = meta?.versionCode ?: 1L,
                    originalPackageName = meta?.packageName.orEmpty(),
                    originalAppName = "",
                    originalVersionName = meta?.versionName.orEmpty(),
                    originalVersionCode = meta?.versionCode ?: 1L,
                    customIconPngBytes = null,
                    resignLocally = true
                )
            ).outputApk
        } else {
            apkFile
        }

        val parsedMeta = installManager.readApkMetadata(readyFile)
        val pkg = parsedMeta?.packageName.orEmpty()
        installManager.installApk(
            apkFile = readyFile,
            expectedPackageName = pkg,
            displayLabel = repo,
            notificationId = notificationId,
            showNotification = true
        )
        return true
    }

    private fun extractZipEntry(
        zipFile: File,
        entryName: String,
        leafName: String,
        targetDir: File
    ): File {
        val safeLeaf = leafName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
            .trim('_', '.')
            .ifBlank { "extracted.apk" }
        val outFile = File(targetDir, safeLeaf)
        ZipFile(zipFile).use { zip ->
            val entry = zip.getEntry(entryName)
                ?: throw IllegalStateException("Archive entry $leafName could not be read.")
            zip.getInputStream(entry).use { input ->
                FileOutputStream(outFile).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
        }
        return outFile
    }

    private fun hasStorageAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            val readOk = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
            val writeOk = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
            readOk && writeOk
        }
    }

    private fun startForegroundSafely(notificationId: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                this,
                notificationId,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(notificationId, notification)
        }
    }

    private fun buildProgressNotification(
        title: String,
        text: String,
        progress: Int,
        max: Int,
        indeterminate: Boolean
    ): Notification {
        return NotificationCompat.Builder(this, InstallNotificationHelper.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(max, progress, indeterminate)
            .build()
    }

    private fun updateNotification(notificationId: Int, notification: Notification) {
        if (!InstallNotificationHelper.hasNotificationPermission(this)) return
        runCatching { NotificationManagerCompat.from(this).notify(notificationId, notification) }
    }

    private fun notifyFallbackToApp(
        owner: String,
        repo: String,
        tag: String,
        title: String,
        text: String,
        notificationId: Int
    ) {
        if (!InstallNotificationHelper.hasNotificationPermission(this)) return
        val pending = TrackedRepoUpdateNotifier.buildOpenAppFallbackPendingIntent(
            context = this,
            owner = owner,
            repo = repo,
            tag = tag,
            notificationId = notificationId
        ) ?: return
        val notification = NotificationCompat.Builder(this, InstallNotificationHelper.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setOngoing(false)
            .setContentIntent(pending)
            .build()
        runCatching { NotificationManagerCompat.from(this).notify(notificationId, notification) }
    }

    private data class ProgressSnapshot(
        val progress: Int,
        val max: Int,
        val indeterminate: Boolean,
        val text: String
    )
}
