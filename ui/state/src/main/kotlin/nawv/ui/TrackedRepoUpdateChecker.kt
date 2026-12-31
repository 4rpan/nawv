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
import nawv.signing.AndroidSecretStore

object TrackedRepoUpdateChecker {
    private const val MAX_CONCURRENT_CHECKS = 3

    suspend fun checkAll(
        context: Context,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS?.toList().orEmpty(),
        notifyOnNewUpdate: Boolean = true
    ): Int = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val settingsStore = SettingsDataStore(appContext)
        settingsStore.ensureDefaultReposSeeded()
        val trackedRepos = settingsStore.settingsFlow.first().savedGitHubRepos
        if (trackedRepos.isEmpty()) return@withContext 0

        val secretStore = AndroidSecretStore(appContext)
        val patToken = secretStore.loadGitHubPat()?.takeIf { it.isNotBlank() }
        val now = System.currentTimeMillis()

        val updates: List<SavedGitHubRepo> = if (patToken != null) {
            checkAllWithGraphQl(
                settingsStore = settingsStore,
                trackedRepos = trackedRepos,
                token = patToken,
                supportedAbis = supportedAbis,
                now = now
            )
        } else {
            checkAllWithRest(
                trackedRepos = trackedRepos,
                supportedAbis = supportedAbis,
                now = now
            )
        }

        val finalUpdates = if (notifyOnNewUpdate && patToken != null && updates.isNotEmpty()) {
            val prevByKey = trackedRepos.associateBy { it.storageKey }
            updates.map { updated ->
                val prev = prevByKey[updated.storageKey]
                val alreadyNotified = updated.lastTagName.equals(
                    updated.lastNotifiedTagName,
                    ignoreCase = true
                )
                val tagChangedFromPrev = prev != null &&
                    prev.lastTagName.isNotBlank() &&
                    updated.lastTagName.isNotBlank() &&
                    !prev.lastTagName.equals(updated.lastTagName, ignoreCase = true)
                val shouldNotify = !alreadyNotified &&
                    updated.lastTagName.isNotBlank() &&
                    (updated.hasUpdateAvailable || tagChangedFromPrev)
                if (shouldNotify) {
                    val sent = TrackedRepoUpdateNotifier.notifyUpdateAvailable(appContext, updated)
                    if (sent) updated.copy(lastNotifiedTagName = updated.lastTagName) else updated
                } else {
                    updated
                }
            }
        } else {
            updates
        }

        if (finalUpdates.isNotEmpty()) {
            settingsStore.updateTrackedGitHubRepos(finalUpdates)
        }
        finalUpdates.size
    }

    private suspend fun checkAllWithGraphQl(
        settingsStore: SettingsDataStore,
        trackedRepos: List<SavedGitHubRepo>,
        token: String,
        supportedAbis: List<String>,
        now: Long
    ): List<SavedGitHubRepo> {
        val refs = trackedRepos.mapNotNull { GitHubRepoRef.create(it.owner, it.repo) }
        if (refs.isEmpty()) return emptyList()

        return try {
            val batch = GitHubReleaseClient.fetchLatestReleasesGraphQl(
                refs = refs,
                token = token,
                supportedAbis = supportedAbis
            )
            val account = batch.account
            val rateLimit = batch.rateLimit
            if (account != null) {
                settingsStore.setGitHubAccount(
                    connected = true,
                    username = account.username,
                    displayName = account.displayName,
                    rateLimitRemaining = rateLimit?.remaining ?: -1,
                    rateLimitLimit = rateLimit?.limit ?: -1,
                    rateLimitResetAt = rateLimit?.resetAtIso.orEmpty()
                )
            } else if (rateLimit != null) {
                settingsStore.updateGitHubRateLimit(
                    remaining = rateLimit.remaining,
                    limit = rateLimit.limit,
                    resetAt = rateLimit.resetAtIso
                )
            }

            trackedRepos.mapNotNull { saved ->
                val ref = GitHubRepoRef.create(saved.owner, saved.repo) ?: return@mapNotNull null
                val release = batch.releasesByKey[ref.storageKey] ?: return@mapNotNull null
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
                    lastAssetHint = resolution.hintMessage,
                    isPrivate = release.isPrivate
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Fallback to authenticated REST if GraphQL temporarily fails.
            checkAllWithRest(
                trackedRepos = trackedRepos,
                supportedAbis = supportedAbis,
                now = now,
                authToken = token
            )
        }
    }

    private suspend fun checkAllWithRest(
        trackedRepos: List<SavedGitHubRepo>,
        supportedAbis: List<String>,
        now: Long,
        authToken: String? = null
    ): List<SavedGitHubRepo> {
        val semaphore = Semaphore(MAX_CONCURRENT_CHECKS)
        return coroutineScope {
            trackedRepos.map { saved ->
                async {
                    val ref = GitHubRepoRef.create(saved.owner, saved.repo) ?: return@async null
                    semaphore.withPermit {
                        try {
                            val release = GitHubReleaseClient.fetchLatestRelease(ref, authToken = authToken)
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
                                lastAssetHint = resolution.hintMessage,
                                isPrivate = release.isPrivate || saved.isPrivate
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
    }

    suspend fun checkSingle(
        context: Context,
        saved: SavedGitHubRepo,
        supportedAbis: List<String> = Build.SUPPORTED_ABIS?.toList().orEmpty()
    ): Result<SavedGitHubRepo> = withContext(Dispatchers.IO) {
        runCatching {
            val appContext = context.applicationContext
            val patToken = AndroidSecretStore(appContext).loadGitHubPat()?.takeIf { it.isNotBlank() }
            val ref = GitHubRepoRef.create(saved.owner, saved.repo)
                ?: throw IllegalArgumentException("Invalid repository reference.")
            val release = GitHubReleaseClient.fetchLatestRelease(ref, authToken = patToken)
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
                lastAssetHint = resolution.hintMessage,
                isPrivate = release.isPrivate || saved.isPrivate
            )
            SettingsDataStore(appContext).updateTrackedGitHubRepos(listOf(updated))
            updated
        }
    }
}

object TrackedRepoUpdateScheduler {
    const val ACTION_CHECK_TRACKED_REPOS = "eas.nawv.installer.ACTION_CHECK_TRACKED_REPOS"
    const val INTERVAL_PAT_MS = AlarmManager.INTERVAL_FIFTEEN_MINUTES
    const val INTERVAL_PUBLIC_MS = 8L * 60L * 60L * 1000L
    private const val PREFS_NAME = "nawv_update_scheduler"
    private const val KEY_INTERVAL_MS = "scheduled_interval_ms"
    private const val REQUEST_CODE = 8042
    private const val RECEIVER_CLASS_NAME = "nawv.TrackedRepoUpdateReceiver"

    fun ensureScheduled(context: Context) {
        val appContext = context.applicationContext
        val hasPat = AndroidSecretStore(appContext).hasGitHubPat()
        syncSchedule(appContext, hasPat = hasPat)
    }

    fun syncSchedule(context: Context, hasPat: Boolean) {
        val appContext = context.applicationContext
        val targetInterval = if (hasPat) INTERVAL_PAT_MS else INTERVAL_PUBLIC_MS
        val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val savedInterval = prefs.getLong(KEY_INTERVAL_MS, -1L)
        val existing = PendingIntent.getBroadcast(
            appContext,
            REQUEST_CODE,
            buildAlarmIntent(appContext),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (existing != null && savedInterval == targetInterval) return
        scheduleRepeating(appContext, alarmManager, targetInterval)
        prefs.edit().putLong(KEY_INTERVAL_MS, targetInterval).apply()
    }

    private fun scheduleRepeating(
        context: Context,
        alarmManager: AlarmManager,
        intervalMs: Long
    ) {
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            buildAlarmIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val firstTrigger = SystemClock.elapsedRealtime() + intervalMs
        val alarmType = if (intervalMs <= INTERVAL_PAT_MS) {
            AlarmManager.ELAPSED_REALTIME_WAKEUP
        } else {
            AlarmManager.ELAPSED_REALTIME
        }
        alarmManager.setInexactRepeating(
            alarmType,
            firstTrigger,
            intervalMs,
            pendingIntent
        )
    }

    private fun buildAlarmIntent(context: Context): Intent = Intent(ACTION_CHECK_TRACKED_REPOS).apply {
        setPackage(context.packageName)
        setClassName(context, RECEIVER_CLASS_NAME)
    }
}
