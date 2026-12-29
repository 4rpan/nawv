package nawv.data.model

import android.os.Build
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Structured error payload backing copyable diagnostics and sanitized GitHub issue links.
 */
data class ErrorReport(
    val title: String,
    val message: String,
    val technicalDetails: String = "",
    val stage: String = "general",
    val apkSizeBytes: Long? = null,
    val appVersion: String = "",
    val deviceSummary: String = defaultDeviceSummary(),
    val heapSummary: String = captureHeapSummary(),
    val timestampMillis: Long = System.currentTimeMillis()
) {
    /**
     * Full untruncated Markdown diagnostic block intended for the clipboard.
     */
    fun toClipboardMarkdown(): String = buildString {
        appendLine("### $title")
        appendLine()
        appendLine(message.trim())
        appendLine()
        appendLine("- **Stage:** `$stage`")
        if (appVersion.isNotBlank()) appendLine("- **App version:** `$appVersion`")
        if (deviceSummary.isNotBlank()) appendLine("- **Device:** $deviceSummary")
        if (heapSummary.isNotBlank()) appendLine("- **Memory (heap):** `$heapSummary`")
        apkSizeBytes?.takeIf { it > 0L }?.let { bytes ->
            appendLine("- **APK size:** `${formatBytesSimple(bytes)}` ($bytes bytes)")
        }
        appendLine("- **Timestamp (UTC):** `${formatUtcTimestamp(timestampMillis)}`")
        if (technicalDetails.isNotBlank()) {
            appendLine()
            appendLine("#### Technical details")
            appendLine("```text")
            appendLine(technicalDetails.trim())
            appendLine("```")
        }
    }.trim()

    /**
     * Builds a sanitized, URL-length-safe GitHub new-issue URL pointing to [repoUrl]/issues/new.
     * Local filesystem paths and raw APK/ZIP filenames are automatically redacted.
     */
    fun toGitHubIssueUrl(repoUrl: String = NawvConfig.GITHUB_REPO_URL): String {
        val base = repoUrl.trimEnd('/') + "/issues/new"
        val issueTitle = "[Bug] ${redactSensitivePaths(title).take(90)}"
        val sanitizedMessage = redactSensitivePaths(message.trim())
        val sanitizedDetails = redactSensitivePaths(technicalDetails.trim())

        val header = buildString {
            appendLine("## Summary")
            appendLine(sanitizedMessage)
            appendLine()
            appendLine("## Environment")
            appendLine("- **Stage:** `$stage`")
            if (appVersion.isNotBlank()) appendLine("- **App version:** `$appVersion`")
            if (deviceSummary.isNotBlank()) appendLine("- **Device:** $deviceSummary")
            if (heapSummary.isNotBlank()) appendLine("- **Memory (heap):** `$heapSummary`")
            apkSizeBytes?.takeIf { it > 0L }?.let { bytes ->
                appendLine("- **APK size:** `${formatBytesSimple(bytes)}`")
            }
            appendLine("- **Timestamp (UTC):** `${formatUtcTimestamp(timestampMillis)}`")
        }

        val fullBody = buildString {
            append(header)
            if (sanitizedDetails.isNotBlank()) {
                appendLine()
                appendLine("## Technical details")
                appendLine("```text")
                appendLine(sanitizedDetails)
                appendLine("```")
            }
            appendLine()
            appendLine("## Steps to reproduce")
            appendLine("1. ")
        }

        val encodedTitle = encodeQueryValue(issueTitle)
        val encodedLabels = encodeQueryValue("bug")
        val prefix = "$base?labels=$encodedLabels&title=$encodedTitle&body="
        val maxBodyEncodedLen = (MAX_GITHUB_URL_LENGTH - prefix.length).coerceAtLeast(256)

        val encodedBody = encodeQueryValue(fullBody)
        val finalEncodedBody = if (encodedBody.length <= maxBodyEncodedLen) {
            encodedBody
        } else {
            val truncatedNote = "\n\n_(Details truncated to fit URL limits. Paste the copied error report for the full trace.)_"
            val targetRawLen = (maxBodyEncodedLen / 2).coerceAtLeast(200)
            var candidate = fullBody.take(targetRawLen) + truncatedNote
            while (encodeQueryValue(candidate).length > maxBodyEncodedLen && candidate.length > truncatedNote.length + 40) {
                candidate = candidate.dropLast(truncatedNote.length + 40) + truncatedNote
            }
            encodeQueryValue(candidate)
        }
        return "$prefix$finalEncodedBody"
    }

    companion object {
        const val MAX_GITHUB_URL_LENGTH = 5800
        private const val MAX_STACK_LINES = 14

        private val ABSOLUTE_PATH_REGEX = Regex(
            """(file://[^\s'"`,)\]]+|/(?:storage|sdcard|data|mnt|system|Users|home)/[^\s'"`,)\]]+)"""
        )
        private val ARCHIVE_FILENAME_REGEX = Regex(
            """\b[A-Za-z0-9._-]{2,}\.(?:apk|zip|p12|jks|keystore|nawvkey)\b""",
            RegexOption.IGNORE_CASE
        )

        fun fromThrowable(
            throwable: Throwable,
            stage: String,
            apkSizeBytes: Long? = null,
            fallbackMessage: String = "Operation failed.",
            appVersion: String = ""
        ): ErrorReport {
            val isOom = hasOutOfMemoryCause(throwable)
            val title = if (isOom) {
                "Out of memory during operation"
            } else {
                stageDisplayTitle(stage)
            }
            val message = if (isOom) {
                "Your device ran low on free memory while processing this file. Try closing background apps and retrying—or copy/report the details below."
            } else {
                throwable.message?.takeIf { it.isNotBlank() } ?: fallbackMessage
            }
            val details = buildCompactStackTrace(throwable)
            return ErrorReport(
                title = title,
                message = message,
                technicalDetails = details,
                stage = stage,
                apkSizeBytes = apkSizeBytes,
                appVersion = appVersion
            )
        }

        fun fromMessage(
            message: String,
            stage: String,
            title: String = stageDisplayTitle(stage),
            technicalDetails: String = "",
            apkSizeBytes: Long? = null,
            appVersion: String = ""
        ): ErrorReport = ErrorReport(
            title = title,
            message = message,
            technicalDetails = technicalDetails.ifBlank { message },
            stage = stage,
            apkSizeBytes = apkSizeBytes,
            appVersion = appVersion
        )

        fun redactSensitivePaths(input: String): String {
            if (input.isBlank()) return ""
            return input
                .replace(ABSOLUTE_PATH_REGEX, "<redacted-path>")
                .replace(ARCHIVE_FILENAME_REGEX) { match ->
                    val ext = match.value.substringAfterLast('.', "file")
                    "<redacted>.$ext"
                }
        }

        private fun hasOutOfMemoryCause(throwable: Throwable): Boolean {
            var curr: Throwable? = throwable
            var depth = 0
            while (curr != null && depth < 10) {
                if (curr is OutOfMemoryError) return true
                val msg = curr.message
                if (msg != null && msg.contains("OOM", ignoreCase = true)) return true
                curr = curr.cause
                depth++
            }
            return false
        }

        private fun buildCompactStackTrace(throwable: Throwable): String = buildString {
            var curr: Throwable? = throwable
            var depth = 0
            while (curr != null && depth < 3) {
                if (depth > 0) appendLine("Caused by: ")
                appendLine("${curr.javaClass.name}: ${curr.message.orEmpty()}")
                curr.stackTrace.take(if (depth == 0) MAX_STACK_LINES else 6).forEach { frame ->
                    appendLine("  at $frame")
                }
                curr = curr.cause
                depth++
            }
        }.trim()

        private fun stageDisplayTitle(stage: String): String = when (stage) {
            "inspect_apk" -> "Could not read APK"
            "load_icon" -> "Could not load icon"
            "patch_and_sign" -> "Signing failed"
            "export_apk" -> "Could not export APK"
            "import_url" -> "Import failed"
            "github_release" -> "GitHub fetch failed"
            "explore" -> "File operation failed"
            else -> "Something went wrong"
        }

        fun captureHeapSummary(): String = runCatching {
            val rt = Runtime.getRuntime()
            val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
            val maxMb = rt.maxMemory() / (1024L * 1024L)
            "${usedMb} MB / ${maxMb} MB"
        }.getOrDefault("unknown")

        private fun defaultDeviceSummary(): String = runCatching {
            val model = listOfNotNull(
                Build.MANUFACTURER?.takeIf { it.isNotBlank() },
                Build.MODEL?.takeIf { it.isNotBlank() }
            ).joinToString(" ").ifBlank { "Android device" }
            val sdk = Build.VERSION.SDK_INT
            val release = Build.VERSION.RELEASE?.takeIf { it.isNotBlank() } ?: "?"
            "$model (Android $release, API $sdk)"
        }.getOrDefault("Android device")

        private fun formatUtcTimestamp(millis: Long): String {
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            return sdf.format(Date(millis))
        }

        private fun formatBytesSimple(bytes: Long): String = when {
            bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
            else -> "$bytes B"
        }

        private fun encodeQueryValue(value: String): String =
            URLEncoder.encode(value, StandardCharsets.UTF_8.name()).replace("+", "%20")
    }
}
