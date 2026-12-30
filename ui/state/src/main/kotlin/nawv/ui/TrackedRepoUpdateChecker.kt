package nawv.ui

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import nawv.data.local.SettingsDataStore
import nawv.data.model.GitHubRepoRef
import nawv.data.model.SavedGitHubRepo

object TrackedRepoUpdateChecker {
    private const val MAX_CONCURRENT_CHECKS = 3

    suspend fun checkAll(
        context: Context,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS?.toList().orEmpty()
    ): Int = withContext(Dispatchers.IO) {
        val settingsStore = SettingsDataStore(context.applicationContext)
        settingsStore.ensureDefaultReposSeeded()
        val trackedRepos = settingsStore.settingsFlow.first().savedGitHubRepos
        if (trackedRepos.isEmpty()) return@withContext 0

        val now = System.currentTimeMillis()
        val semaphore = Semaphore(MAX_CONCURRENT_CHECKS)

        val updates = coroutineScope {
            trackedRepos.map { saved ->
                async {
                    val ref = GitHubRepoRef.create(saved.owner, saved.repo) ?: return@async null
                    semaphore.withPermit {
                        try {
                            val release = GitHubReleaseClient.fetchLatestRelease(ref)
                            val resolution = GitHubReleaseClient.resolvePreferredAsset(
                                release = release,
                                supportedAbis = supportedAbis
                            )
                            val preferred = resolution.preferredAsset
                            saved.copy(
                                lastTagName = release.tagName.ifBlank { saved.lastTagName },
                                lastAssetName = preferred?.name.orEmpty(),
                                lastAssetSizeBytes = preferred?.sizeBytes ?: 0L,
                                lastPublishedAt = release.publishedAt.ifBlank { saved.lastPublishedAt },
                                lastCheckedAtMillis = now,
                                lastAssetMatchKind = resolution.matchKind,
                                lastAssetAbi = resolution.matchedAbi,
                                lastReleaseAssetCount = release.assets.size,
                                lastAssetHint = resolution.hintMessage
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }

        if (updates.isNotEmpty()) {
            settingsStore.updateTrackedGitHubRepos(updates)
        }
        updates.size
    }

    suspend fun checkSingle(
        context: Context,
        saved: SavedGitHubRepo,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS?.toList().orEmpty()
    ): Result<SavedGitHubRepo> = withContext(Dispatchers.IO) {
        runCatching {
            val ref = GitHubRepoRef.create(saved.owner, saved.repo)
                ?: throw IllegalArgumentException("Invalid repository reference.")
            val release = GitHubReleaseClient.fetchLatestRelease(ref)
            val resolution = GitHubReleaseClient.resolvePreferredAsset(
                release = release,
                supportedAbis = supportedAbis
            )
            val preferred = resolution.preferredAsset
            val updated = saved.copy(
                lastTagName = release.tagName.ifBlank { saved.lastTagName },
                lastAssetName = preferred?.name.orEmpty(),
                lastAssetSizeBytes = preferred?.sizeBytes ?: 0L,
                lastPublishedAt = release.publishedAt.ifBlank { saved.lastPublishedAt },
                lastCheckedAtMillis = System.currentTimeMillis(),
                lastAssetMatchKind = resolution.matchKind,
                lastAssetAbi = resolution.matchedAbi,
                lastReleaseAssetCount = release.assets.size,
                lastAssetHint = resolution.hintMessage
            )
            SettingsDataStore(context.applicationContext).updateTrackedGitHubRepos(listOf(updated))
            updated
        }
    }
}

object TrackedRepoUpdateScheduler {
    const val ACTION_CHECK_TRACKED_REPOS = "eas.nawv.installer.ACTION_CHECK_TRACKED_REPOS"
    const val INTERVAL_MS = 8L * 60L * 60L * 1000L
    private const val REQUEST_CODE = 8042
    private const val RECEIVER_CLASS_NAME = "nawv.TrackedRepoUpdateReceiver"

    fun ensureScheduled(context: Context) {
        val appContext = context.applicationContext
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val existing = PendingIntent.getBroadcast(
            appContext,
            REQUEST_CODE,
            buildAlarmIntent(appContext),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (existing != null) return
        scheduleRepeating(appContext, alarmManager)
    }

    private fun scheduleRepeating(context: Context, alarmManager: AlarmManager) {
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            buildAlarmIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val firstTrigger = SystemClock.elapsedRealtime() + INTERVAL_MS
        alarmManager.setInexactRepeating(
            AlarmManager.ELAPSED_REALTIME,
            firstTrigger,
            INTERVAL_MS,
            pendingIntent
        )
    }

    private fun buildAlarmIntent(context: Context): Intent = Intent(ACTION_CHECK_TRACKED_REPOS).apply {
        setPackage(context.packageName)
        setClassName(context, RECEIVER_CLASS_NAME)
    }
}
