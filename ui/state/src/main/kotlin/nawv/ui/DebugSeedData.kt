package nawv.ui

import nawv.appops.ManagedPackageInfo
import nawv.appops.PackageScope
import nawv.signing.KeystoreInfo

/**
 * Sample data used strictly in debug builds (gated by BuildConfig.DEBUG)
 * and JVM screenshot tests so every screen renders populated, realistic state.
 */
object DebugSeedData {

    const val DEBUG_FOLDER_ID_PROJECTS = "debug:folder:projects"
    const val DEBUG_FOLDER_URI_PROJECTS = "debug://folder/projects"
    private const val DEBUG_ID_PREFIX = "debug:"

    fun isDebugId(id: String): Boolean = id.startsWith(DEBUG_ID_PREFIX)

    fun customFolders(): List<ExploreFolder> = listOf(
        ExploreFolder(
            id = DEBUG_FOLDER_ID_PROJECTS,
            label = "Projects",
            kind = ExploreFolderKind.CUSTOM,
            uriString = DEBUG_FOLDER_URI_PROJECTS,
            pathString = null,
            isGranted = true
        )
    )

    fun exploreEntries(nowMillis: Long = System.currentTimeMillis()): List<LocalArchiveEntry> {
        val hour = 3_600_000L
        val day = 24L * hour
        return listOf(
            LocalArchiveEntry(
                id = "debug:apk:nawv-1.4.0",
                rawFileName = "nawv-arm64-v8a.apk",
                displayName = "nawv-arm64-v8a",
                type = LocalEntryType.APK,
                sizeBytes = 14_820_000L,
                lastModifiedMillis = nowMillis - 2 * hour,
                folderId = LocalExplorerController.FOLDER_ID_NAWV,
                folderLabel = "nawv",
                relativeSubPath = "Download",
                isInLocalCache = false,
                packageName = "eas.nawv.installer",
                versionCode = 140L,
                isSigned = true,
                isInstalled = false,
                isLaunchable = false
            ),
            LocalArchiveEntry(
                id = "debug:apk:obtainium-1.1.40",
                rawFileName = "obtainium-v1.1.40-release.apk",
                displayName = "obtainium-v1.1.40-release",
                type = LocalEntryType.APK,
                sizeBytes = 24_900_000L,
                lastModifiedMillis = nowMillis - 6 * hour,
                folderId = LocalExplorerController.FOLDER_ID_DOWNLOADS,
                folderLabel = "Download",
                relativeSubPath = "",
                isInLocalCache = false,
                packageName = "dev.imranr.obtainium",
                versionCode = 1140L,
                isSigned = false,
                isInstalled = false,
                isLaunchable = false
            ),
            LocalArchiveEntry(
                id = "debug:apk:localsend-1.16.1",
                rawFileName = "LocalSend-1.16.1-android-arm64.apk",
                displayName = "LocalSend-1.16.1-android-arm64",
                type = LocalEntryType.APK,
                sizeBytes = 19_450_000L,
                lastModifiedMillis = nowMillis - 1 * day,
                folderId = LocalExplorerController.FOLDER_ID_CACHE,
                folderLabel = "Cache",
                relativeSubPath = "",
                isInLocalCache = true,
                packageName = "org.localsend.localsend_app",
                versionCode = 1161L,
                isSigned = true,
                isInstalled = true,
                isLaunchable = true
            ),
            LocalArchiveEntry(
                id = "debug:apk:revanced-1.23.1",
                rawFileName = "revanced-manager-v1.23.1.apk",
                displayName = "revanced-manager-v1.23.1",
                type = LocalEntryType.APK,
                sizeBytes = 32_400_000L,
                lastModifiedMillis = nowMillis - 2 * day,
                folderId = LocalExplorerController.FOLDER_ID_CACHE,
                folderLabel = "Cache",
                relativeSubPath = "",
                isInLocalCache = true,
                packageName = "app.revanced.manager.flutter",
                versionCode = 1231L,
                isSigned = true,
                isInstalled = true,
                isLaunchable = true
            ),
            LocalArchiveEntry(
                id = "debug:apk:pixel-notes-unsigned",
                rawFileName = "pixel-notes-v0.9.3-unsigned.apk",
                displayName = "pixel-notes-v0.9.3-unsigned",
                type = LocalEntryType.APK,
                sizeBytes = 8_340_000L,
                lastModifiedMillis = nowMillis - 3 * day,
                folderId = DEBUG_FOLDER_ID_PROJECTS,
                folderLabel = "Projects",
                relativeSubPath = "builds",
                isInLocalCache = false,
                packageName = "dev.demo.pixelnotes",
                versionCode = 93L,
                isSigned = false,
                isInstalled = false,
                isLaunchable = false
            ),
            LocalArchiveEntry(
                id = "debug:apk:termux-0.118.1",
                rawFileName = "termux-app_v0.118.1+github-arm64.apk",
                displayName = "termux-app_v0.118.1+github-arm64",
                type = LocalEntryType.APK,
                sizeBytes = 101_200_000L,
                lastModifiedMillis = nowMillis - 5 * day,
                folderId = LocalExplorerController.FOLDER_ID_DOWNLOADS,
                folderLabel = "Download",
                relativeSubPath = "",
                isInLocalCache = false,
                packageName = "com.termux",
                versionCode = 1181L,
                isSigned = true,
                isInstalled = false,
                isLaunchable = false
            ),
            LocalArchiveEntry(
                id = "debug:zip:nightly-bundle",
                rawFileName = "vibe-app-nightly-apks.zip",
                displayName = "vibe-app-nightly-apks.zip",
                type = LocalEntryType.ZIP,
                sizeBytes = 41_600_000L,
                lastModifiedMillis = nowMillis - 10 * hour,
                folderId = LocalExplorerController.FOLDER_ID_DOWNLOADS,
                folderLabel = "Download",
                relativeSubPath = "",
                isInLocalCache = false
            ),
            LocalArchiveEntry(
                id = "debug:zip:ci-artifact",
                rawFileName = "app-release-ci-build-482.zip",
                displayName = "app-release-ci-build-482.zip",
                type = LocalEntryType.ZIP,
                sizeBytes = 27_900_000L,
                lastModifiedMillis = nowMillis - 4 * day,
                folderId = DEBUG_FOLDER_ID_PROJECTS,
                folderLabel = "Projects",
                relativeSubPath = "ci",
                isInLocalCache = false
            )
        )
    }

    fun installedPackages(scope: PackageScope): List<ManagedPackageInfo> = when (scope) {
        PackageScope.MANAGED -> listOf(
            ManagedPackageInfo(
                packageId = "eas.nawv.installer",
                displayName = "nawv",
                versionName = "1.3.2",
                versionCode = 132L,
                scope = PackageScope.MANAGED,
                isManaged = true,
                isEnabled = true,
                isLaunchable = true
            ),
            ManagedPackageInfo(
                packageId = "org.localsend.localsend_app",
                displayName = "LocalSend",
                versionName = "1.16.1",
                versionCode = 1161L,
                scope = PackageScope.MANAGED,
                isManaged = true,
                isEnabled = true,
                isLaunchable = true
            ),
            ManagedPackageInfo(
                packageId = "dev.imranr.obtainium",
                displayName = "Obtainium",
                versionName = "1.1.38",
                versionCode = 1138L,
                scope = PackageScope.MANAGED,
                isManaged = true,
                isEnabled = true,
                isLaunchable = true
            ),
            ManagedPackageInfo(
                packageId = "app.revanced.manager.flutter",
                displayName = "ReVanced Manager",
                versionName = "1.23.1",
                versionCode = 1231L,
                scope = PackageScope.MANAGED,
                isManaged = true,
                isEnabled = true,
                isLaunchable = true
            ),
            ManagedPackageInfo(
                packageId = "com.termux",
                displayName = "Termux",
                versionName = "0.118.1",
                versionCode = 1181L,
                scope = PackageScope.MANAGED,
                isManaged = true,
                isEnabled = true,
                isLaunchable = true
            ),
            ManagedPackageInfo(
                packageId = "dev.demo.pixelnotes",
                displayName = "Pixel Notes",
                versionName = "0.9.2",
                versionCode = 92L,
                scope = PackageScope.MANAGED,
                isManaged = true,
                isEnabled = true,
                isLaunchable = true
            ),
            ManagedPackageInfo(
                packageId = "dev.demo.soundboard",
                displayName = "Pocket Synth",
                versionName = "2.0.0-beta",
                versionCode = 200L,
                scope = PackageScope.MANAGED,
                isManaged = true,
                isEnabled = false,
                isLaunchable = false
            ),
            ManagedPackageInfo(
                packageId = "org.koreader.launcher",
                displayName = "KOReader",
                versionName = "2026.07",
                versionCode = 202607L,
                scope = PackageScope.MANAGED,
                isManaged = true,
                isEnabled = true,
                isLaunchable = true
            )
        )
        PackageScope.USER, PackageScope.SYSTEM -> emptyList()
    }

    fun isDebugPackageId(packageId: String): Boolean =
        installedPackages(PackageScope.MANAGED).any { it.packageId.equals(packageId, ignoreCase = true) }

    fun sampleKeystoreInfo(nowMillis: Long = System.currentTimeMillis()): KeystoreInfo = KeystoreInfo(
        exists = true,
        subject = "CN=nawv Local Signer",
        sha256Fingerprint = "A4:7C:19:F2:0B:6D:E8:31:55:C0:9A:2E:4F:B7:12:88:D3:61:4E:0A:7B:9C:22:F1:5D:38:AE:64:0C:91:73:B5",
        sha1Fingerprint = "3F:81:C2:9E:14:0A:B5:77:D0:42:68:19:EE:3A:51:04:9C:2B:7E:11",
        algorithm = "RSA 2048 · APK Sig v3",
        createdAtMillis = nowMillis - 14L * 24L * 3_600_000L
    )
}
