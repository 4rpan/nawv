package nawv.ui

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.zip.ZipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

enum class RemoteDownloadKind {
    APK,
    ZIP
}

data class RemoteDownloadResult(
    val file: File,
    val displayName: String,
    val kind: RemoteDownloadKind,
    val totalBytes: Long
)

sealed interface RemoteDownloadOutcome {
    data class Downloaded(val result: RemoteDownloadResult) : RemoteDownloadOutcome
    data class AlreadyExists(
        val existingFile: File,
        val displayName: String,
        val kind: RemoteDownloadKind,
        val existingSizeBytes: Long,
        val resolvedUrl: String
    ) : RemoteDownloadOutcome
}

data class RemoteDownloadUiState(
    val isDownloading: Boolean = false,
    val sourceUrl: String = "",
    val fileName: String = "",
    val bytesRead: Long = 0L,
    val totalBytes: Long = -1L,
    val errorMessage: String? = null
) {
    val progressFraction: Float?
        get() = if (totalBytes > 0L) (bytesRead.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else null
}

object RemoteUrlDownloader {
    private const val MAX_REDIRECTS = 8
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val BUFFER_SIZE = 32 * 1024
    private const val APK_MIME = "application/vnd.android.package-archive"
    private const val ZIP_MIME = "application/zip"

    private val SUPPORTED_URL_REGEX = Regex(
        """(nawv://\S+|https?://\S+|ftp://\S+|magnet:\?\S+|file://\S+)""",
        setOf(RegexOption.IGNORE_CASE)
    )

    /**
     * Extracts the first URL from shared text (e.g. a browser share like
     * "Check out this release https://example.com/app.apk").
     */
    fun extractSupportedUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val match = SUPPORTED_URL_REGEX.find(raw.trim()) ?: return null
        return match.value.trimEnd('.', ',', ';', ')', ']', '>', '"', '\'')
    }

    fun isHttpOrHttps(url: String): Boolean {
        val lower = url.trim().lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    fun isFtp(url: String): Boolean = url.trim().lowercase().startsWith("ftp://")

    fun isMagnet(url: String): Boolean = url.trim().lowercase().startsWith("magnet:?")

    /**
     * Best-effort filename inferred from a URL path without making a network request.
     * Returns null when the URL does not clearly end with a file name.
     */
    fun inferQuickFileName(rawUrl: String): String? {
        val parsed = runCatching { URL(rawUrl.trim()) }.getOrNull() ?: return null
        val rawSeg = parsed.path.orEmpty().substringAfterLast('/')
        if (rawSeg.isBlank() || rawSeg == "/") return null
        val decoded = runCatching { URLDecoder.decode(rawSeg, "UTF-8") }.getOrDefault(rawSeg)
        val sanitized = sanitizeFileName(decoded)
        return sanitized.takeIf { it.contains('.') }
    }

    /**
     * Looks up a non-empty existing file in [dir] matching [fileName] (sanitized).
     */
    fun findExistingFile(dir: File, fileName: String): File? {
        if (!dir.exists() || fileName.isBlank()) return null
        val sanitized = sanitizeFileName(fileName)
        val direct = File(dir, sanitized)
        if (direct.exists() && direct.isFile && direct.length() > 0L) return direct
        val raw = File(dir, fileName.substringAfterLast('/').substringAfterLast('\\'))
        if (raw.exists() && raw.isFile && raw.length() > 0L) return raw
        return null
    }

    suspend fun download(
        rawUrl: String,
        targetDir: File,
        overwriteExisting: Boolean = false,
        authToken: String? = null,
        onProgress: (fileName: String, bytesRead: Long, totalBytes: Long) -> Unit
    ): RemoteDownloadOutcome = withContext(Dispatchers.IO) {
        val initialUrl = rawUrl.trim()
        require(isHttpOrHttps(initialUrl)) {
            "Only http:// and https:// URLs are supported for remote downloads."
        }
        val parsedInitial = runCatching { URL(initialUrl) }.getOrElse {
            throw IllegalArgumentException("Invalid URL: $initialUrl")
        }
        if (parsedInitial.host.isNullOrBlank()) {
            throw IllegalArgumentException("URL is missing a host name.")
        }

        if (!targetDir.exists()) targetDir.mkdirs()

        val cleanToken = authToken?.trim()?.takeIf { it.isNotEmpty() }
        var currentUrl = parsedInitial
        var connection: HttpURLConnection? = null
        var redirects = 0

        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                val conn = (currentUrl.openConnection() as? HttpURLConnection)
                    ?: throw IllegalStateException("Unsupported URL connection type.")
                conn.instanceFollowRedirects = false
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.requestMethod = "GET"
                conn.setRequestProperty("User-Agent", "nawv-android-installer/1.0")
                val isGitHubApiAsset = currentUrl.protocol.equals("https", ignoreCase = true) &&
                    currentUrl.host.equals("api.github.com", ignoreCase = true)
                val isGitHubArtifactZip = isGitHubApiAsset &&
                    currentUrl.path.orEmpty().contains("/actions/artifacts/", ignoreCase = true)
                val isGitHubWebHost = currentUrl.protocol.equals("https", ignoreCase = true) &&
                    (currentUrl.host.equals("github.com", ignoreCase = true) ||
                        currentUrl.host.equals("www.github.com", ignoreCase = true))
                if (isGitHubApiAsset && cleanToken != null) {
                    conn.setRequestProperty("Authorization", "Bearer $cleanToken")
                    conn.setRequestProperty(
                        "Accept",
                        if (isGitHubArtifactZip) "application/vnd.github+json" else "application/octet-stream"
                    )
                    conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                } else {
                    if (isGitHubWebHost && cleanToken != null) {
                        conn.setRequestProperty("Authorization", "Bearer $cleanToken")
                    }
                    conn.setRequestProperty("Accept", "$APK_MIME,$ZIP_MIME,application/octet-stream,*/*")
                }
                conn.connect()

                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location")
                    conn.disconnect()
                    if (location.isNullOrBlank()) {
                        throw IllegalStateException("Redirect missing Location header (HTTP $code).")
                    }
                    if (++redirects > MAX_REDIRECTS) {
                        throw IllegalStateException("Too many redirects while downloading.")
                    }
                    val nextUrl = URL(currentUrl, location)
                    val nextProtocol = nextUrl.protocol.lowercase()
                    if (nextProtocol != "http" && nextProtocol != "https") {
                        throw IllegalStateException("Redirected to unsupported protocol: $nextProtocol://")
                    }
                    currentUrl = nextUrl
                    continue
                }

                if (code !in 200..299) {
                    val statusMsg = conn.responseMessage?.takeIf { it.isNotBlank() }.orEmpty()
                    conn.disconnect()
                    throw IllegalStateException(
                        "Server returned HTTP $code${if (statusMsg.isNotEmpty()) " ($statusMsg)" else ""}."
                    )
                }

                connection = conn
                break
            }

            val conn = connection ?: throw IllegalStateException("Failed to establish HTTP connection.")
            val contentType = conn.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            val contentDisposition = conn.getHeaderField("Content-Disposition").orEmpty()
            val totalBytes = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                conn.contentLengthLong
            } else {
                conn.contentLength.toLong()
            }

            val inferredName = inferFileName(
                contentDisposition = contentDisposition,
                url = currentUrl,
                contentType = contentType
            )

            // Check for an existing downloaded file before streaming the response body.
            if (!overwriteExisting) {
                val sanitizedBase = sanitizeFileName(inferredName)
                val guessedKind = guessKindFromNameAndMime(sanitizedBase, contentType)
                val candidates = buildList {
                    add(sanitizedBase)
                    if (guessedKind != null) add(ensureExtension(sanitizedBase, guessedKind))
                }.distinct()
                val existing = candidates.firstNotNullOfOrNull { findExistingFile(targetDir, it) }
                if (existing != null) {
                    val detectedExistingKind = detectKind(existing, existing.name, contentType)
                        ?: guessedKind
                        ?: if (existing.name.endsWith(".zip", ignoreCase = true)) {
                            RemoteDownloadKind.ZIP
                        } else {
                            RemoteDownloadKind.APK
                        }
                    return@withContext RemoteDownloadOutcome.AlreadyExists(
                        existingFile = existing,
                        displayName = existing.name,
                        kind = detectedExistingKind,
                        existingSizeBytes = existing.length(),
                        resolvedUrl = currentUrl.toString()
                    )
                }
            }

            onProgress(inferredName, 0L, totalBytes)

            val tempFile = File(targetDir, ".download_${System.currentTimeMillis()}.part")
            var downloaded = 0L
            var lastEmitTime = 0L

            try {
                conn.inputStream.use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmitTime >= 120L) {
                                lastEmitTime = now
                                onProgress(inferredName, downloaded, totalBytes)
                            }
                        }
                    }
                }
                onProgress(inferredName, downloaded, if (totalBytes > 0L) totalBytes else downloaded)

                if (downloaded <= 0L) {
                    throw IllegalStateException("Downloaded file is empty.")
                }

                val isHtml = contentType == "text/html" || looksLikeHtml(tempFile)
                if (isHtml) {
                    throw IllegalStateException(
                        "The URL returned a web page (HTML) instead of an APK or ZIP file."
                    )
                }

                val kind = detectKind(tempFile, inferredName, contentType)
                    ?: throw IllegalStateException(
                        "Downloaded file is not a valid APK or ZIP archive."
                    )

                val finalFileName = ensureExtension(sanitizeFileName(inferredName), kind)
                val finalFile = if (overwriteExisting) {
                    File(targetDir, finalFileName)
                } else {
                    uniqueFile(targetDir, finalFileName)
                }
                if (overwriteExisting && finalFile.exists()) {
                    runCatching { finalFile.delete() }
                }
                if (!tempFile.renameTo(finalFile)) {
                    tempFile.copyTo(finalFile, overwrite = true)
                    tempFile.delete()
                }

                RemoteDownloadOutcome.Downloaded(
                    RemoteDownloadResult(
                        file = finalFile,
                        displayName = finalFile.name,
                        kind = kind,
                        totalBytes = finalFile.length()
                    )
                )
            } catch (t: Throwable) {
                runCatching { tempFile.delete() }
                throw t
            }
        } finally {
            runCatching { connection?.disconnect() }
        }
    }

    private fun inferFileName(
        contentDisposition: String,
        url: URL,
        contentType: String
    ): String {
        val fromHeader = parseContentDispositionFilename(contentDisposition)
        if (!fromHeader.isNullOrBlank()) return fromHeader

        val fromPath = runCatching {
            val rawSeg = url.path.orEmpty().substringAfterLast('/')
            if (rawSeg.isNotBlank()) URLDecoder.decode(rawSeg, "UTF-8") else ""
        }.getOrDefault("")
        if (fromPath.isNotBlank() && fromPath != "/") return fromPath

        return when {
            contentType == APK_MIME -> "downloaded.apk"
            contentType == ZIP_MIME -> "downloaded.zip"
            else -> "downloaded.apk"
        }
    }

    private fun parseContentDispositionFilename(header: String): String? {
        if (header.isBlank()) return null
        val utf8Match = Regex("""filename\*\s*=\s*UTF-8''([^;\r\n]+)""", RegexOption.IGNORE_CASE)
            .find(header)
        if (utf8Match != null) {
            return runCatching {
                URLDecoder.decode(utf8Match.groupValues[1].trim().trim('"'), "UTF-8")
            }.getOrNull()?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        }
        val plainMatch = Regex("""filename\s*=\s*"?([^";\r\n]+)"?""", RegexOption.IGNORE_CASE)
            .find(header)
        return plainMatch?.groupValues?.get(1)?.trim()?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }

    private fun looksLikeHtml(file: File): Boolean = runCatching {
        val headBytes = ByteArray(128)
        val count = file.inputStream().use { it.read(headBytes) }
        if (count <= 0) return@runCatching false
        val head = String(headBytes, 0, count, Charsets.UTF_8).trimStart().lowercase()
        head.startsWith("<!doctype html") || head.startsWith("<html")
    }.getOrDefault(false)

    private fun isZipMagic(file: File): Boolean = runCatching {
        val header = ByteArray(4)
        val count = file.inputStream().use { it.read(header) }
        count >= 4 &&
            header[0] == 0x50.toByte() &&
            header[1] == 0x4B.toByte() &&
            (header[2] == 0x03.toByte() || header[2] == 0x05.toByte() || header[2] == 0x07.toByte())
    }.getOrDefault(false)

    private fun detectKind(file: File, fileName: String, contentType: String): RemoteDownloadKind? {
        val lowerName = fileName.lowercase()
        val zipMagic = isZipMagic(file)
        if (!zipMagic) {
            return null
        }
        val hasManifest = runCatching {
            ZipFile(file).use { zip -> zip.getEntry("AndroidManifest.xml") != null }
        }.getOrDefault(false)

        return when {
            hasManifest -> RemoteDownloadKind.APK
            lowerName.endsWith(".apk") && contentType == APK_MIME -> RemoteDownloadKind.APK
            lowerName.endsWith(".zip") || contentType == ZIP_MIME -> RemoteDownloadKind.ZIP
            ZipCentralDirectoryScanner.containsApkEntry(file) -> RemoteDownloadKind.ZIP
            lowerName.endsWith(".apk") -> RemoteDownloadKind.APK
            else -> RemoteDownloadKind.ZIP
        }
    }

    private fun guessKindFromNameAndMime(fileName: String, contentType: String): RemoteDownloadKind? {
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".apk") || contentType == APK_MIME -> RemoteDownloadKind.APK
            lower.endsWith(".zip") || contentType == ZIP_MIME -> RemoteDownloadKind.ZIP
            else -> null
        }
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw
            .trim()
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
            .trim('_', '.')
            .take(80)
        return cleaned.ifBlank { "downloaded" }
    }

    private fun ensureExtension(name: String, kind: RemoteDownloadKind): String {
        val ext = if (kind == RemoteDownloadKind.APK) ".apk" else ".zip"
        return when {
            name.endsWith(ext, ignoreCase = true) -> name
            name.endsWith(".apk", ignoreCase = true) || name.endsWith(".zip", ignoreCase = true) ->
                name.dropLast(4) + ext
            else -> name + ext
        }
    }

    private fun uniqueFile(dir: File, fileName: String): File {
        val candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dot = fileName.lastIndexOf('.')
        val base = if (dot > 0) fileName.substring(0, dot) else fileName
        val ext = if (dot > 0) fileName.substring(dot) else ""
        var i = 1
        while (i < 500) {
            val next = File(dir, "${base}_$i$ext")
            if (!next.exists()) return next
            i++
        }
        return File(dir, "${base}_${System.currentTimeMillis()}$ext")
    }
}
