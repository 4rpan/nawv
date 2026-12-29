package nawv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nawv.ui.TrackedRepoUpdateChecker
import nawv.ui.TrackedRepoUpdateScheduler

class TrackedRepoUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TrackedRepoUpdateScheduler.ACTION_CHECK_TRACKED_REPOS) return
        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                withTimeoutOrNull(CHECK_TIMEOUT_MS) {
                    TrackedRepoUpdateChecker.checkAll(appContext)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        const val CHECK_TIMEOUT_MS = 45_000L
    }
}

class TrackedRepoBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            TrackedRepoUpdateScheduler.ensureScheduled(context.applicationContext)
        }
    }
}
