package nawv.installer

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import nawv.appops.ManagedPackageInfo
import nawv.appops.PackageAction
import nawv.appops.PackageActionResult
import nawv.appops.PackageController
import nawv.appops.PackageScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android implementation of [PackageController] using native PackageManager intents.
 * Requires no ADB or elevated shell access.
 */
class AndroidPackageController(
    private val context: Context,
    private val managedPackageIdsProvider: () -> Set<String> = { emptySet() }
) : PackageController {

    override suspend fun listPackages(scope: PackageScope): List<ManagedPackageInfo> =
        withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val myPkg = context.packageName
            val managedIds = managedPackageIdsProvider().map { it.lowercase() }.toSet()

            val allInstalled: List<PackageInfo> = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
                } else {
                    @Suppress("DEPRECATION")
                    pm.getInstalledPackages(0)
                }
            }.getOrDefault(emptyList())

            allInstalled.mapNotNull { pkgInfo ->
                val pkg = pkgInfo.packageName ?: return@mapNotNull null
                if (pkg == myPkg) return@mapNotNull null
                val appInfo = pkgInfo.applicationInfo ?: return@mapNotNull null
                val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val isUpdatedSystem = (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                val installerId = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        pm.getInstallSourceInfo(pkg).installingPackageName
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getInstallerPackageName(pkg)
                    }
                }.getOrNull()

                val isManaged = installerId == myPkg || pkg.lowercase() in managedIds

                val belongs = when (scope) {
                    PackageScope.MANAGED -> isManaged
                    PackageScope.USER -> !isSystem || isUpdatedSystem
                    PackageScope.SYSTEM -> isSystem && !isUpdatedSystem
                }
                if (!belongs) return@mapNotNull null

                val label = runCatching {
                    pm.getApplicationLabel(appInfo).toString()
                }.getOrNull().orEmpty().ifBlank { pkg }

                val versionCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    pkgInfo.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    pkgInfo.versionCode.toLong()
                }

                val isLaunchable = pm.getLaunchIntentForPackage(pkg) != null

                ManagedPackageInfo(
                    packageId = pkg,
                    displayName = label,
                    versionName = pkgInfo.versionName.orEmpty().ifBlank { "installed" },
                    versionCode = versionCode,
                    scope = scope,
                    isEnabled = appInfo.enabled,
                    isSystemApp = isSystem,
                    isUpdatedSystemApp = isUpdatedSystem,
                    isManaged = isManaged,
                    isLaunchable = isLaunchable,
                    installerId = installerId
                )
            }.sortedBy { it.displayName.lowercase() }
        }

    override suspend fun execute(action: PackageAction): PackageActionResult = when (action) {
        is PackageAction.Open -> launchPackage(action.packageId)
        is PackageAction.OpenSystemDetails -> openAppDetails(action.packageId)
        is PackageAction.Uninstall -> performUninstall(action.packageId)
    }

    private suspend fun performUninstall(packageId: String): PackageActionResult =
        withContext(Dispatchers.Main) {
            runCatching {
                val intent = Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageId")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                PackageActionResult.Success("Opened system uninstall prompt")
            }.getOrElse { err ->
                PackageActionResult.Failure(
                    message = err.message ?: "Unable to open Android uninstall dialog"
                )
            }
        }

    private fun launchPackage(packageId: String): PackageActionResult = runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(packageId)
            ?: return PackageActionResult.Failure("This app has no launchable activity.")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        PackageActionResult.Success("Opened app")
    }.getOrElse { err ->
        PackageActionResult.Failure(err.message ?: "Could not launch app")
    }

    private fun openAppDetails(packageId: String): PackageActionResult = runCatching {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageId")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        PackageActionResult.Success("Opened App Info")
    }.getOrElse { err ->
        PackageActionResult.Failure(err.message ?: "Could not open App Info")
    }
}
