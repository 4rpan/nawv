package nawv.appops

/**
 * Contract for listing installed apps and performing standard native package actions
 * (open, open app info, uninstall).
 */
interface PackageController {
    suspend fun listPackages(scope: PackageScope): List<ManagedPackageInfo>

    suspend fun execute(action: PackageAction): PackageActionResult
}
