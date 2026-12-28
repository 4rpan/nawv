package nawv.installer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

data class InstallSessionResult(
    val sessionId: Int,
    val packageName: String,
    val status: Int,
    val message: String,
    val rawMessage: String = "",
    val confirmIntent: Intent?
)

object InstallEventBus {
    private val _events = MutableSharedFlow<InstallSessionResult>(extraBufferCapacity = 32)
    val events: SharedFlow<InstallSessionResult> = _events.asSharedFlow()

    fun emit(result: InstallSessionResult) {
        _events.tryEmit(result)
    }
}

class InstallResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE
        )
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        val packageName = intent.getStringExtra(EXTRA_TARGET_PACKAGE)?.takeIf { it.isNotBlank() }
            ?: intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)?.takeIf { it.isNotBlank() }
            ?: ""
        val rawMessage = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()

        val confirmIntent: Intent? = if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
        } else {
            null
        }

        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION && confirmIntent != null) {
            confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(confirmIntent) }
        }

        InstallEventBus.emit(
            InstallSessionResult(
                sessionId = sessionId,
                packageName = packageName,
                status = status,
                message = friendlyMessage(status, rawMessage),
                rawMessage = rawMessage,
                confirmIntent = confirmIntent
            )
        )
    }

    private fun friendlyMessage(status: Int, raw: String): String {
        val upper = raw.uppercase()
        val detail = raw.trim()
        val parsedHint = when {
            "NO_CERTIFICATES" in upper -> "APK has no valid signature certificate (enable auto-signing and retry)."
            "INCONSISTENT_CERTIFICATES" in upper -> "Signature mismatch with an already installed build — uninstall the existing app first."
            "OLDER_SDK" in upper -> "App requires a newer Android version than this device runs."
            "NO_MATCHING_ABIS" in upper -> "APK does not include native libraries for this device's CPU ABI."
            "VERSION_DOWNGRADE" in upper -> "A newer version of this app is already installed."
            "MANIFEST_MALFORMED" in upper -> "APK AndroidManifest.xml is malformed or uses unsupported attributes."
            "BAD_PACKAGE_NAME" in upper -> "APK has an invalid package name."
            "MISSING_SHARED_LIBRARY" in upper -> "APK requires a missing system shared library."
            "NOT_APK" in upper -> "Downloaded file is not a valid Android APK (may be a zip, AAB, or error page)."
            else -> null
        }

        return when (status) {
            PackageInstaller.STATUS_SUCCESS -> "Installed cleanly"
            PackageInstaller.STATUS_PENDING_USER_ACTION -> "Awaiting system confirmation"
            PackageInstaller.STATUS_FAILURE_ABORTED -> "Installation cancelled by user"
            PackageInstaller.STATUS_FAILURE_BLOCKED ->
                listOfNotNull("Blocked by device policy or Play Protect", detail.takeIf { it.isNotBlank() }).joinToString(": ")
            PackageInstaller.STATUS_FAILURE_CONFLICT ->
                parsedHint ?: "Signature conflict with existing app. Uninstall the older build once so nawv's dev key becomes the owner."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                parsedHint ?: listOfNotNull("APK is incompatible with this device or Android version", detail.takeIf { it.isNotBlank() }).joinToString(": ")
            PackageInstaller.STATUS_FAILURE_INVALID ->
                parsedHint ?: if (detail.isNotBlank()) "Invalid APK: $detail" else "APK archive failed Android parser validation"
            PackageInstaller.STATUS_FAILURE_STORAGE -> "Insufficient storage space for installation"
            else -> parsedHint ?: detail.ifBlank { "Installation failed (code $status)" }
        }
    }

    companion object {
        const val EXTRA_TARGET_PACKAGE = "nawv.installer.EXTRA_TARGET_PACKAGE"
    }
}
