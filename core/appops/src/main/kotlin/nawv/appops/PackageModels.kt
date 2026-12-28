package nawv.appops

/**
 * Lightweight package inspection and action models for Android's native PackageManager.
 */

enum class PackageScope(val label: String) {
    MANAGED("Managed"),
    USER("On Device"),
    SYSTEM("System Apps")
}

data class ManagedPackageInfo(
    val packageId: String,
    val displayName: String,
    val versionName: String,
    val versionCode: Long = 0L,
    val scope: PackageScope,
    val isEnabled: Boolean = true,
    val isSystemApp: Boolean = false,
    val isUpdatedSystemApp: Boolean = false,
    val isManaged: Boolean = false,
    val isLaunchable: Boolean = true,
    val installerId: String? = null
)

sealed interface PackageAction {
    val packageId: String

    data class Open(override val packageId: String) : PackageAction
    data class Uninstall(override val packageId: String) : PackageAction
    data class OpenSystemDetails(override val packageId: String) : PackageAction
}

sealed interface PackageActionResult {
    data class Success(val message: String) : PackageActionResult
    data class Failure(val message: String) : PackageActionResult
}
