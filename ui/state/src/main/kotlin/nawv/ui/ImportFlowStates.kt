package nawv.ui

import nawv.data.model.GitHubArtifact

enum class ImportTaskPhase {
    IDLE,
    FETCHING,
    DOWNLOADING,
    EXTRACTING,
    SIGNING,
    READY,
    INSTALLING,
    ERROR
}

data class ImportTaskState(
    val phase: ImportTaskPhase = ImportTaskPhase.IDLE,
    val targetRepoKey: String? = null,
    val title: String = "",
    val fileName: String = "",
    val sourceUrl: String = "",
    val bytesRead: Long = 0L,
    val totalBytes: Long = -1L,
    val statusText: String = "",
    val readyApkPath: String? = null,
    val readyPackageName: String = "",
    val readyAppName: String = "",
    val readyVersionName: String = "",
    val wasSignedLocally: Boolean = false,
    val isFromArtifact: Boolean = false,
    val errorMessage: String? = null
) {
    val isBusy: Boolean
        get() = phase == ImportTaskPhase.FETCHING ||
            phase == ImportTaskPhase.DOWNLOADING ||
            phase == ImportTaskPhase.EXTRACTING ||
            phase == ImportTaskPhase.SIGNING

    val isVisible: Boolean
        get() = phase != ImportTaskPhase.IDLE

    val progressFraction: Float?
        get() = if (totalBytes > 0L) (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
}

data class GitHubArtifactPickerState(
    val owner: String,
    val repo: String,
    val artifacts: List<GitHubArtifact>,
    val workflowRunId: Long? = null,
    val reason: String = ""
) {
    val fullName: String get() = "$owner/$repo"
    val repoKey: String get() = "${owner.lowercase()}/${repo.lowercase()}"
}

data class ZipApkPickerState(
    val zipFilePath: String,
    val zipDisplayName: String,
    val entries: List<ZipCentralDirectoryScanner.ZipApkEntryInfo>,
    val reason: String = "",
    val targetRepoKey: String? = null,
    val isFromArtifact: Boolean = false
)
