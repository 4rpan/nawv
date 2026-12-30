package nawv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.FileOutputStream
import nawv.appops.PackageScope
import nawv.data.local.NawvSettings
import nawv.data.model.NawvHomeTab
import nawv.data.model.SavedGitHubRepo
import nawv.signing.SecretProtectionStatus
import nawv.ui.DebugSeedData
import nawv.ui.ExploreFolder
import nawv.ui.ExploreFolderKind
import nawv.ui.LocalExplorerController
import nawv.ui.LocalExplorerUiState
import nawv.ui.components.FloatingIslandBottomBar
import nawv.ui.screens.ExploreScreen
import nawv.ui.screens.ImportScreen
import nawv.ui.screens.InstalledScreen
import nawv.ui.screens.InstallerSettingsScreen
import nawv.ui.theme.LocalGitHubColors
import nawv.ui.theme.NawvTheme
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Generates real Compose screenshots of the four primary tabs into docs/screenshots/
 * when run with: CAPTURE_SCREENSHOTS=1 ./gradlew :app:testDebugUnitTest --tests nawv.ScreenshotGeneratorTest
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotGeneratorTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val fixedNowMillis = 1_798_624_800_000L // Deterministic timestamp

    private fun sampleFolders(): List<ExploreFolder> = listOf(
        ExploreFolder(
            id = LocalExplorerController.FOLDER_ID_ALL,
            label = "All",
            kind = ExploreFolderKind.ALL,
            isGranted = true
        ),
        ExploreFolder(
            id = LocalExplorerController.FOLDER_ID_DOWNLOADS,
            label = "Download",
            kind = ExploreFolderKind.DOWNLOADS,
            isGranted = true
        ),
        ExploreFolder(
            id = LocalExplorerController.FOLDER_ID_CACHE,
            label = "Cache",
            kind = ExploreFolderKind.CACHE,
            isGranted = true
        ),
        DebugSeedData.customFolders().first(),
        ExploreFolder(
            id = LocalExplorerController.FOLDER_ID_NAWV,
            label = "nawv",
            kind = ExploreFolderKind.NAWV,
            isGranted = true
        )
    )

    private fun sampleExplorerState(): LocalExplorerUiState = LocalExplorerUiState(
        hasStorageAccess = true,
        folders = sampleFolders(),
        selectedFolderId = LocalExplorerController.FOLDER_ID_ALL,
        entries = DebugSeedData.exploreEntries(nowMillis = fixedNowMillis),
        localCachePathLabel = LocalExplorerController.DISPLAY_CACHE_PATH,
        nawvDownloadPathLabel = LocalExplorerController.DISPLAY_DOWNLOAD_PATH
    )

    private fun sampleSettings(): NawvSettings = NawvSettings(
        autoSignUnsigned = true,
        signedBuildCount = 18,
        savedGitHubRepos = SavedGitHubRepo.debugSeedRepos(nowMillis = fixedNowMillis)
    )

    @Test
    fun `capture primary screens`() {
        assumeTrue(
            "Set CAPTURE_SCREENSHOTS=1 to regenerate docs/screenshots/*.png",
            System.getenv("CAPTURE_SCREENSHOTS") == "1"
        )
        val outDir = resolveScreenshotsDir()
        outDir.mkdirs()

        val targets = listOf(
            "explore.png" to NawvHomeTab.EXPLORE,
            "import.png" to NawvHomeTab.IMPORT,
            "installed.png" to NawvHomeTab.INSTALLED,
            "settings.png" to NawvHomeTab.SETTINGS
        )

        val explorerState = sampleExplorerState()
        val settings = sampleSettings()
        val keystoreInfo = DebugSeedData.sampleKeystoreInfo(nowMillis = fixedNowMillis)

        val rootViewRef = arrayOfNulls<View>(1)
        var currentTab = androidx.compose.runtime.mutableStateOf(NawvHomeTab.EXPLORE)

        composeRule.setContent {
            val view = LocalView.current
            rootViewRef[0] = view
            ScreenshotScaffold(activeTab = currentTab.value) { tab ->
                when (tab) {
                    NawvHomeTab.EXPLORE -> ExploreScreen(
                        state = explorerState,
                        onSelectFolder = {},
                        onRequestAllFilesAccess = {},
                        onLegacyStoragePermissionResult = {},
                        onExtraFolderGranted = {},
                        onRemoveExtraFolder = {},
                        onSetFilter = {},
                        onSearchQueryChange = {},
                        onRefresh = {},
                        onUnzipEntry = {},
                        onOpenApkForSigning = {},
                        onInstallLocalApkDirectly = {},
                        onNotify = {}
                    )
                    NawvHomeTab.IMPORT -> ImportScreen(
                        savedGitHubRepos = settings.savedGitHubRepos,
                        onPickLocalApk = {},
                        onNotify = {}
                    )
                    NawvHomeTab.INSTALLED -> InstalledScreen(
                        onLoadPackages = { scope ->
                            DebugSeedData.installedPackages(scope)
                        },
                        onExecutePackageAction = { _, done -> done() },
                        onOpenByoApk = {},
                        onOpenSigningKeys = {},
                        onNotify = {},
                        managedOnly = true,
                        showHeaderSettingsIcon = false,
                        isActive = true
                    )
                    NawvHomeTab.SETTINGS -> InstallerSettingsScreen(
                        settings = settings,
                        keystoreInfo = keystoreInfo,
                        keyProtectionStatus = SecretProtectionStatus.HARDWARE_BACKED,
                        canInstallUnknownApps = true,
                        hasDetectedBackup = true,
                        explorerState = explorerState,
                        onToggleAutoSign = {},
                        onOpenSecretsDrawer = {},
                        onOpenBackupDrawer = {},
                        onOpenGitHub = {},
                        onSetupInstallPermission = {},
                        onRequestAllFilesAccess = {},
                        onLegacyStoragePermissionResult = {},
                        onExtraFolderGranted = {},
                        onRemoveExtraFolder = {},
                        onNotify = {}
                    )
                }
            }
        }

        targets.forEach { (fileName, tab) ->
            composeRule.runOnIdle { currentTab.value = tab }
            composeRule.waitForIdle()
            // Allow LaunchedEffect loads (e.g. InstalledScreen) and transitions to settle.
            composeRule.mainClock.advanceTimeBy(1_000L)
            composeRule.waitForIdle()

            val view = rootViewRef[0]?.rootView ?: error("Root view unavailable")
            val width = view.width
            val height = view.height
            assertTrue("Expected non-zero view size, got ${width}x${height}", width > 0 && height > 0)

            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            view.draw(canvas)

            val outFile = File(outDir, fileName)
            FileOutputStream(outFile).use { stream ->
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 95, stream))
            }
            bitmap.recycle()
            assertTrue("Missing screenshot ${outFile.absolutePath}", outFile.exists() && outFile.length() > 1_000L)
        }
    }

    @Composable
    private fun ScreenshotScaffold(
        activeTab: NawvHomeTab,
        content: @Composable (NawvHomeTab) -> Unit
    ) {
        NawvTheme {
            val gh = LocalGitHubColors.current
            val backdropBrush = remember(gh) {
                Brush.verticalGradient(listOf(gh.canvas, gh.canvas, gh.canvasDeep))
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(backdropBrush)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(top = 12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                    ) {
                        content(activeTab)
                    }
                }
                Box(modifier = Modifier.align(Alignment.BottomCenter)) {
                    FloatingIslandBottomBar(
                        activeTab = activeTab,
                        onSelectTab = {}
                    )
                }
            }
        }
    }

    private fun resolveScreenshotsDir(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(4) {
            if (File(dir, "settings.gradle.kts").exists()) {
                return File(dir, "docs/screenshots")
            }
            dir = dir.parentFile ?: return@repeat
        }
        return File("docs/screenshots")
    }
}
