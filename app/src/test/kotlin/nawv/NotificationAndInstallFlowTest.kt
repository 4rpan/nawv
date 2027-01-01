package nawv

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import nawv.data.model.SavedGitHubRepo
import nawv.installer.InstallNotificationHelper
import nawv.installer.InstallResultReceiver
import nawv.ui.TrackedRepoUpdateNotifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationAndInstallFlowTest {

    @Test
    fun updateNotificationInstallActionUsesBroadcastReceiver() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val repo = SavedGitHubRepo(
            owner = "octocat",
            repo = "hello-world",
            lastTagName = "v2.0.0",
            downloadedTagName = "v1.0.0",
            lastAssetSizeBytes = 1024L * 1024L
        )

        val posted = TrackedRepoUpdateNotifier.notifyUpdateAvailable(context, repo)
        assertTrue("Expected update notification to be posted", posted)

        val id = TrackedRepoUpdateNotifier.notificationIdFor(repo.owner, repo.repo)
        val notification = shadowOf(notificationManager).getNotification(id)
        assertNotNull("Notification should exist in manager", notification)

        val installAction = notification.actions.firstOrNull { it.title == "Install" }
        assertNotNull("Install action should exist", installAction)
        val shadowPending = shadowOf(installAction!!.actionIntent)
        assertTrue("Install action must be a broadcast PendingIntent", shadowPending.isBroadcastIntent)
        assertEquals(
            TrackedRepoUpdateNotifier.ACTION_BACKGROUND_INSTALL_REPO_UPDATE,
            shadowPending.savedIntent.action
        )
        assertEquals(
            TrackedRepoUpdateNotifier.INSTALL_RECEIVER_CLASS_NAME,
            shadowPending.savedIntent.component?.className
        )
    }

    @Test
    fun installNotificationLifecycleTransitionsProperly() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(context).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val id = 42424

        val installing = InstallNotificationHelper.buildInstallingNotification(
            context = context,
            displayName = "DemoApp",
            packageName = "com.example.demo"
        )
        assertTrue((installing.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertEquals("Installing DemoApp…", installing.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())

        val receiver = InstallResultReceiver()
        receiver.onReceive(
            context,
            Intent("test.action").apply {
                putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED)
                putExtra(PackageInstaller.EXTRA_SESSION_ID, 1)
                putExtra(InstallResultReceiver.EXTRA_TARGET_PACKAGE, "com.example.demo")
                putExtra(InstallResultReceiver.EXTRA_TARGET_LABEL, "DemoApp")
                putExtra(InstallResultReceiver.EXTRA_NOTIFICATION_ID, id)
            }
        )
        val cancelled = shadowOf(notificationManager).getNotification(id)
        assertNotNull(cancelled)
        assertEquals("Installation cancelled", cancelled.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertTrue((cancelled.flags and Notification.FLAG_ONGOING_EVENT) == 0)

        receiver.onReceive(
            context,
            Intent("test.action").apply {
                putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS)
                putExtra(PackageInstaller.EXTRA_SESSION_ID, 1)
                putExtra(InstallResultReceiver.EXTRA_TARGET_PACKAGE, "com.example.demo")
                putExtra(InstallResultReceiver.EXTRA_TARGET_LABEL, "DemoApp")
                putExtra(InstallResultReceiver.EXTRA_NOTIFICATION_ID, id)
            }
        )
        val succeeded = shadowOf(notificationManager).getNotification(id)
        assertNotNull(succeeded)
        assertEquals("Installed DemoApp", succeeded.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
        assertTrue((succeeded.flags and Notification.FLAG_ONGOING_EVENT) == 0)
    }
}
