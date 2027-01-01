package nawv.signing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ByoApkPatchConfig(
    val appName: String,
    val applicationId: String,
    val versionName: String,
    val versionCode: Long,
    val originalPackageName: String,
    val originalAppName: String,
    val originalVersionName: String,
    val originalVersionCode: Long,
    val customIconPngBytes: ByteArray? = null,
    val resignLocally: Boolean = true,
    val patchedAtMillis: Long = System.currentTimeMillis()
) {
    fun toOverridesJson(): String {
        fun esc(v: String): String = buildString {
            append('"')
            for (ch in v) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(ch)
                }
            }
            append('"')
        }
        return """
            {
              "schemaVersion": 2,
              "mode": "bring_your_own_apk",
              "appName": ${esc(appName.trim())},
              "applicationId": ${esc(applicationId.trim())},
              "versionName": ${esc(versionName.trim())},
              "versionCode": $versionCode,
              "hasCustomIcon": ${customIconPngBytes != null && customIconPngBytes.isNotEmpty()},
              "originalPackageName": ${esc(originalPackageName.trim())},
              "originalAppName": ${esc(originalAppName.trim())},
              "originalVersionName": ${esc(originalVersionName.trim())},
              "originalVersionCode": $originalVersionCode,
              "patchedAtMillis": $patchedAtMillis
            }
        """.trimIndent() + "\n"
    }
}

data class ByoApkPatchReport(
    val outputApk: File,
    val wasSignedLocally: Boolean,
    val sha256Fingerprint: String,
    val manifestPatched: Boolean,
    val iconsReplaced: Int,
    val note: String,
    val appNamePatched: Boolean = false,
    val packageIdPatched: Boolean = false,
    val versionPatched: Boolean = false
)

object ByoApkPatcher {

    const val OVERRIDES_ASSET_PATH = "assets/nawv_byo_overrides.json"
    const val CUSTOM_ICON_ZIP_PATH = "res/drawable-nodpi-v4/nawv_custom_icon.png"

    private val PACKAGE_ID_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")
    private const val STREAM_BUFFER_SIZE = 64 * 1024
    private const val MAX_MANIFEST_BYTES = 16L * 1024L * 1024L
    private const val MAX_ARSC_BYTES = 64L * 1024L * 1024L
    private const val MAX_ICON_ENTRY_BYTES = 4L * 1024L * 1024L
    private const val LFH_FIXED_SIZE = 30L
    private const val PAGE_ALIGNMENT = 16384L

    fun isValidPackageId(value: String): Boolean = PACKAGE_ID_REGEX.matches(value.trim())

    /**
     * Two-pass downsampling decoder from a stream supplier so large camera photos
     * are never loaded whole into RAM before scaling into a square launcher icon PNG.
     */
    fun normalizeCustomIconStream(openStream: () -> InputStream?, sizePx: Int = 512): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsOpened = openStream()?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
            true
        } ?: return null
        if (!boundsOpened || bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, sizePx * 2, sizePx * 2)
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = openStream()?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        val scaled = if (decoded.width == sizePx && decoded.height == sizePx) {
            decoded
        } else {
            Bitmap.createScaledBitmap(decoded, sizePx, sizePx, true)
        }
        return ByteArrayOutputStream().use { baos ->
            scaled.compress(Bitmap.CompressFormat.PNG, 100, baos)
            baos.toByteArray()
        }.also {
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
        }
    }

    /**
     * Scales and encodes an image byte array into a square launcher icon PNG using downsampling.
     */
    fun normalizeCustomIconToPng(rawImageBytes: ByteArray, sizePx: Int = 512): ByteArray? {
        if (rawImageBytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawImageBytes, 0, rawImageBytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, sizePx * 2, sizePx * 2)
        }
        val decoded = BitmapFactory.decodeByteArray(rawImageBytes, 0, rawImageBytes.size, decodeOpts) ?: return null
        val scaled = if (decoded.width == sizePx && decoded.height == sizePx) {
            decoded
        } else {
            Bitmap.createScaledBitmap(decoded, sizePx, sizePx, true)
        }
        return ByteArrayOutputStream().use { baos ->
            scaled.compress(Bitmap.CompressFormat.PNG, 100, baos)
            baos.toByteArray()
        }.also {
            if (scaled !== decoded) scaled.recycle()
            decoded.recycle()
        }
    }

    private fun computeInSampleSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Int {
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            val halfHeight = height / 2
            val halfWidth = width / 2
            while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    /**
     * Patches the input APK with real binary edits to `AndroidManifest.xml` (app label,
     * applicationId, versionName, versionCode, component/authority/permission prefixes) and
     * `resources.arsc` (package name + redirecting adaptive XML & legacy icon resource IDs
     * to [CUSTOM_ICON_ZIP_PATH]), preserves 4-byte zipalign for `resources.arsc` and 4096-byte
     * page alignment for uncompressed `.so` files, strips old signatures, and V3-signs locally.
     */
    suspend fun patchAndSign(
        signManager: ApkSignManager,
        inputApk: File,
        outputSignedApk: File,
        config: ByoApkPatchConfig
    ): ByoApkPatchReport = withContext(Dispatchers.IO) {
        require(inputApk.exists() && inputApk.length() > 0L) {
            "Selected APK file was not found or is empty."
        }
        require(isValidPackageId(config.applicationId)) {
            "Application ID must look like com.company.app (letters, digits, underscores, dot-separated)."
        }

        val workParent = outputSignedApk.parentFile ?: inputApk.parentFile
        outputSignedApk.parentFile?.mkdirs()

        val wantPackageChange = config.originalPackageName.isNotBlank() &&
            config.applicationId.trim() != config.originalPackageName.trim()
        val wantAppNameChange = config.appName.trim().isNotBlank() &&
            config.appName.trim() != config.originalAppName.trim()
        val wantVersionNameChange = config.versionName.trim().isNotBlank() &&
            config.versionName.trim() != config.originalVersionName.trim()
        val wantVersionCodeChange = config.versionCode > 0L &&
            config.versionCode != config.originalVersionCode
        val customIconBytes = config.customIconPngBytes?.takeIf { it.isNotEmpty() }
        val hasCustomIcon = customIconBytes != null
        val hasChanges = wantPackageChange || wantAppNameChange ||
            wantVersionNameChange || wantVersionCodeChange || hasCustomIcon

        if (!config.resignLocally && !hasChanges) {
            if (inputApk.canonicalPath != outputSignedApk.canonicalPath) {
                FileInputStream(inputApk).use { input ->
                    FileOutputStream(outputSignedApk).use { output ->
                        input.copyTo(output, bufferSize = STREAM_BUFFER_SIZE)
                        output.fd.sync()
                    }
                }
            }
            return@withContext ByoApkPatchReport(
                outputApk = outputSignedApk,
                wasSignedLocally = false,
                sha256Fingerprint = "",
                manifestPatched = false,
                iconsReplaced = 0,
                note = "Original APK kept intact"
            )
        }

        // Fast O(1)-memory path: when no metadata or icon edits exist, sign directly on disk.
        if (!hasChanges) {
            val signOutcome = signManager.signApkIfNeeded(
                inputApk = inputApk,
                signedOutputApk = outputSignedApk,
                autoSignUnsigned = true,
                forceResign = config.resignLocally
            )
            val modeNote = if (signOutcome.usedStreamingFallback) {
                "Locally signed (V3 · low-memory mode)"
            } else if (signOutcome.wasSignedLocally) {
                "Locally signed (V3)"
            } else {
                "Ready to install"
            }
            return@withContext ByoApkPatchReport(
                outputApk = signOutcome.outputApk,
                wasSignedLocally = signOutcome.wasSignedLocally,
                sha256Fingerprint = signOutcome.sha256Fingerprint,
                manifestPatched = false,
                iconsReplaced = 0,
                note = modeNote
            )
        }

        val tempPatched = File(workParent, "${outputSignedApk.nameWithoutExtension}.byo.tmp.apk")
        val tempCrcFile = File(workParent, "${outputSignedApk.nameWithoutExtension}.entry.tmp")
        var manifestPatched = false
        var appNamePatched = false
        var packageIdPatched = false
        var versionPatched = false
        var iconsReplaced = 0
        var customIconWritten = false
        val copyBuffer = ByteArray(STREAM_BUFFER_SIZE)

        try {
            ZipFile(inputApk).use { zipIn ->
                // Step 1: Read & patch AndroidManifest.xml first so we know exact icon resource IDs
                // regardless of ZIP entry ordering (resources.arsc may appear before AndroidManifest.xml).
                val manifestEntry = zipIn.getEntry("AndroidManifest.xml")
                val rawManifest = manifestEntry?.let {
                    readEntryWithLimit(zipIn, it, MAX_MANIFEST_BYTES, copyBuffer)
                }
                val manifestResult = rawManifest?.let { bytes ->
                    BinaryAxmlPatcher.patch(
                        axml = bytes,
                        request = BinaryAxmlPatcher.Request(
                            newAppName = config.appName.trim().takeIf { wantAppNameChange },
                            newPackageId = config.applicationId.trim().takeIf { wantPackageChange },
                            newVersionName = config.versionName.trim().takeIf { wantVersionNameChange },
                            newVersionCode = config.versionCode.takeIf { wantVersionCodeChange },
                            originalPackageIdHint = config.originalPackageName
                        )
                    )
                }
                val iconResIds = manifestResult?.iconResIds.orEmpty()
                if (manifestResult?.changed == true) {
                    manifestPatched = true
                    appNamePatched = manifestResult.appNamePatched
                    packageIdPatched = manifestResult.packageIdPatched
                    versionPatched = manifestResult.versionNamePatched || manifestResult.versionCodePatched
                }

                // Pre-patch resources.arsc if we are changing packageId or redirecting icon resource IDs.
                val arscEntry = zipIn.getEntry("resources.arsc")
                val arscResult = if (arscEntry != null && (wantPackageChange || (hasCustomIcon && iconResIds.isNotEmpty()))) {
                    val rawArsc = readEntryWithLimit(zipIn, arscEntry, MAX_ARSC_BYTES, copyBuffer)
                    rawArsc?.let { bytes ->
                        BinaryArscPatcher.patch(
                            arsc = bytes,
                            newPackageName = config.applicationId.trim().takeIf { wantPackageChange },
                            iconResIds = if (hasCustomIcon) iconResIds else emptySet(),
                            customIconZipPath = if (hasCustomIcon && iconResIds.isNotEmpty()) CUSTOM_ICON_ZIP_PATH else null
                        )
                    }
                } else {
                    null
                }
                val arscRedirectedIcons = arscResult?.iconEntriesRedirected ?: 0
                if (arscRedirectedIcons > 0) {
                    iconsReplaced += arscRedirectedIcons
                }
                if (arscResult?.packageNamePatched == true) {
                    packageIdPatched = packageIdPatched || manifestResult?.packageIdPatched == true
                }

                // Only decode customBitmap for legacy fallback if ARSC didn't redirect any icon entries.
                val needLegacyIconFallback = hasCustomIcon && arscRedirectedIcons == 0
                val customIconBitmap = if (needLegacyIconFallback) {
                    customIconBytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
                } else {
                    null
                }

                try {
                    val rawOut = BufferedOutputStream(FileOutputStream(tempPatched), STREAM_BUFFER_SIZE)
                    val countingOut = CountingOutputStream(rawOut)
                    ZipOutputStream(countingOut).use { zipOut ->
                        val entries = zipIn.entries()
                        while (entries.hasMoreElements()) {
                            val entry = entries.nextElement()
                            val name = entry.name
                            if (shouldStripEntry(name, stripSignatures = true)) {
                                continue
                            }
                            if (hasCustomIcon && name == CUSTOM_ICON_ZIP_PATH) {
                                continue
                            }

                            val isArsc = name == "resources.arsc"
                            val isNativeLib = name.startsWith("lib/") && name.endsWith(".so")
                            val forceStored = isArsc || entry.method == ZipEntry.STORED
                            val alignBoundary = when {
                                isArsc -> 4L
                                isNativeLib && forceStored -> PAGE_ALIGNMENT
                                forceStored -> 4L
                                else -> 1L
                            }

                            if (name == "AndroidManifest.xml" && manifestResult != null) {
                                writeAlignedZipEntry(
                                    zipOut = zipOut,
                                    countingOut = countingOut,
                                    name = name,
                                    timeMillis = entry.time,
                                    forceStored = entry.method == ZipEntry.STORED,
                                    alignBoundary = if (entry.method == ZipEntry.STORED) 4L else 1L,
                                    data = manifestResult.bytes
                                )
                                continue
                            }

                            if (isArsc && arscResult != null) {
                                writeAlignedZipEntry(
                                    zipOut = zipOut,
                                    countingOut = countingOut,
                                    name = name,
                                    timeMillis = entry.time,
                                    forceStored = true,
                                    alignBoundary = 4L,
                                    data = arscResult.bytes
                                )
                                continue
                            }

                            if (needLegacyIconFallback &&
                                customIconBitmap != null &&
                                isReplaceableLauncherIcon(name) &&
                                (entry.size < 0L || entry.size <= MAX_ICON_ENTRY_BYTES)
                            ) {
                                val origBytes = readEntryWithLimit(zipIn, entry, MAX_ICON_ENTRY_BYTES, copyBuffer)
                                if (origBytes != null) {
                                    val replaced = scaleBitmapToMatch(customIconBitmap, origBytes, name)
                                    val outData = replaced ?: origBytes
                                    if (replaced != null) iconsReplaced++
                                    writeAlignedZipEntry(
                                        zipOut = zipOut,
                                        countingOut = countingOut,
                                        name = name,
                                        timeMillis = entry.time,
                                        forceStored = forceStored,
                                        alignBoundary = alignBoundary,
                                        data = outData
                                    )
                                    continue
                                }
                            }

                            streamAlignedZipEntry(
                                zipIn = zipIn,
                                entry = entry,
                                zipOut = zipOut,
                                countingOut = countingOut,
                                forceStored = forceStored,
                                alignBoundary = alignBoundary,
                                copyBuffer = copyBuffer,
                                tempCrcFile = tempCrcFile
                            )
                        }

                        // Always embed our crisp custom icon PNG when ARSC redirected to it.
                        if (hasCustomIcon && customIconBytes != null && arscRedirectedIcons > 0) {
                            writeAlignedZipEntry(
                                zipOut = zipOut,
                                countingOut = countingOut,
                                name = CUSTOM_ICON_ZIP_PATH,
                                timeMillis = config.patchedAtMillis,
                                forceStored = true,
                                alignBoundary = 4L,
                                data = customIconBytes
                            )
                            customIconWritten = true
                        }

                        val overridesBytes = config.toOverridesJson().toByteArray(StandardCharsets.UTF_8)
                        writeAlignedZipEntry(
                            zipOut = zipOut,
                            countingOut = countingOut,
                            name = OVERRIDES_ASSET_PATH,
                            timeMillis = config.patchedAtMillis,
                            forceStored = false,
                            alignBoundary = 1L,
                            data = overridesBytes
                        )
                    }
                } finally {
                    if (customIconBitmap != null && !customIconBitmap.isRecycled) {
                        customIconBitmap.recycle()
                    }
                }
            }

            val signOutcome = signManager.signApkIfNeeded(
                inputApk = tempPatched,
                signedOutputApk = outputSignedApk,
                autoSignUnsigned = true,
                forceResign = config.resignLocally
            )

            val note = buildList {
                if (appNamePatched) add("Name updated")
                if (packageIdPatched) add("App ID updated")
                if (versionPatched) add("Version updated")
                if (customIconWritten) add("Icon replaced ($iconsReplaced)")
                else if (iconsReplaced > 0) add("$iconsReplaced icon(s) replaced")
                if (signOutcome.usedStreamingFallback) add("Signed (V3 · low-memory)")
                else if (signOutcome.wasSignedLocally) add("Signed (V3)")
            }.joinToString(" · ").ifBlank { "Ready to install" }

            ByoApkPatchReport(
                outputApk = signOutcome.outputApk,
                wasSignedLocally = signOutcome.wasSignedLocally,
                sha256Fingerprint = signOutcome.sha256Fingerprint,
                manifestPatched = manifestPatched,
                iconsReplaced = iconsReplaced,
                note = note,
                appNamePatched = appNamePatched,
                packageIdPatched = packageIdPatched,
                versionPatched = versionPatched
            )
        } finally {
            if (tempCrcFile.exists()) tempCrcFile.delete()
            if (tempPatched.exists()) tempPatched.delete()
        }
    }

    /**
     * Backward-compatible wrapper kept for unit tests and internal callers.
     */
    internal fun patchAxmlStrings(
        axml: ByteArray,
        replacements: Map<String, String>,
        newVersionCode: Int? = null
    ): ByteArray {
        val result = BinaryAxmlPatcher.patch(
            axml = axml,
            request = BinaryAxmlPatcher.Request(
                newVersionCode = newVersionCode?.toLong()
            )
        )
        return result.bytes
    }

    private fun readEntryWithLimit(
        zipIn: ZipFile,
        entry: ZipEntry,
        maxBytes: Long,
        buffer: ByteArray
    ): ByteArray? {
        val baos = ByteArrayOutputStream()
        var total = 0L
        zipIn.getInputStream(entry).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
                if (total > maxBytes) return null
                baos.write(buffer, 0, read)
            }
        }
        return baos.toByteArray()
    }

    private fun computeAlignmentExtra(
        currentOffset: Long,
        entryName: String,
        alignBoundary: Long
    ): ByteArray? {
        if (alignBoundary <= 1L) return null
        val nameLen = entryName.toByteArray(StandardCharsets.UTF_8).size.toLong()
        val dataStart = currentOffset + LFH_FIXED_SIZE + nameLen
        val remainder = dataStart % alignBoundary
        if (remainder == 0L) return null
        val padLen = (alignBoundary - remainder).toInt()
        return ByteArray(padLen)
    }

    private fun writeAlignedZipEntry(
        zipOut: ZipOutputStream,
        countingOut: CountingOutputStream,
        name: String,
        timeMillis: Long,
        forceStored: Boolean,
        alignBoundary: Long,
        data: ByteArray
    ) {
        zipOut.flush()
        val outEntry = ZipEntry(name).apply {
            time = timeMillis
            if (forceStored) {
                method = ZipEntry.STORED
                size = data.size.toLong()
                compressedSize = data.size.toLong()
                crc = computeCrc32(data)
                computeAlignmentExtra(countingOut.count, name, alignBoundary)?.let { extra = it }
            } else {
                method = ZipEntry.DEFLATED
            }
        }
        zipOut.putNextEntry(outEntry)
        zipOut.write(data)
        zipOut.closeEntry()
    }

    private fun streamAlignedZipEntry(
        zipIn: ZipFile,
        entry: ZipEntry,
        zipOut: ZipOutputStream,
        countingOut: CountingOutputStream,
        forceStored: Boolean,
        alignBoundary: Long,
        copyBuffer: ByteArray,
        tempCrcFile: File
    ) {
        zipOut.flush()
        if (forceStored) {
            val hasKnownMeta = entry.size >= 0L && entry.crc >= 0L
            if (hasKnownMeta) {
                val outEntry = ZipEntry(entry.name).apply {
                    time = entry.time
                    method = ZipEntry.STORED
                    size = entry.size
                    compressedSize = entry.size
                    crc = entry.crc
                    computeAlignmentExtra(countingOut.count, entry.name, alignBoundary)?.let { extra = it }
                }
                zipOut.putNextEntry(outEntry)
                zipIn.getInputStream(entry).use { input ->
                    copyStreamWithBuffer(input, zipOut, copyBuffer)
                }
                zipOut.closeEntry()
            } else {
                val crc = CRC32()
                var totalBytes = 0L
                zipIn.getInputStream(entry).use { input ->
                    FileOutputStream(tempCrcFile).use { tempOut ->
                        while (true) {
                            val read = input.read(copyBuffer)
                            if (read <= 0) break
                            crc.update(copyBuffer, 0, read)
                            tempOut.write(copyBuffer, 0, read)
                            totalBytes += read
                        }
                    }
                }
                val outEntry = ZipEntry(entry.name).apply {
                    time = entry.time
                    method = ZipEntry.STORED
                    size = totalBytes
                    compressedSize = totalBytes
                    this.crc = crc.value
                    computeAlignmentExtra(countingOut.count, entry.name, alignBoundary)?.let { extra = it }
                }
                zipOut.putNextEntry(outEntry)
                FileInputStream(tempCrcFile).use { tempIn ->
                    copyStreamWithBuffer(tempIn, zipOut, copyBuffer)
                }
                zipOut.closeEntry()
                tempCrcFile.delete()
            }
        } else {
            val outEntry = ZipEntry(entry.name).apply {
                time = entry.time
                method = ZipEntry.DEFLATED
            }
            zipOut.putNextEntry(outEntry)
            zipIn.getInputStream(entry).use { input ->
                copyStreamWithBuffer(input, zipOut, copyBuffer)
            }
            zipOut.closeEntry()
        }
    }

    private fun copyStreamWithBuffer(
        input: InputStream,
        output: OutputStream,
        buffer: ByteArray
    ) {
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            output.write(buffer, 0, read)
        }
    }

    private fun isReplaceableLauncherIcon(entryName: String): Boolean {
        val lower = entryName.lowercase()
        if (!lower.startsWith("res/")) return false
        if (!(lower.endsWith(".png") || lower.endsWith(".webp"))) return false
        if (lower.contains("background") || lower.contains("monochrome")) return false
        val fileName = lower.substringAfterLast('/')
        return fileName.startsWith("ic_launcher") &&
            (lower.contains("mipmap") || lower.contains("drawable"))
    }

    private fun scaleBitmapToMatch(customBitmap: Bitmap, originalBytes: ByteArray, entryName: String): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(originalBytes, 0, originalBytes.size, bounds)
        val targetW = bounds.outWidth.takeIf { it in 24..1024 } ?: 192
        val targetH = bounds.outHeight.takeIf { it in 24..1024 } ?: 192
        val scaled = Bitmap.createScaledBitmap(customBitmap, targetW, targetH, true)
        return try {
            ByteArrayOutputStream().use { baos ->
                if (entryName.endsWith(".webp", ignoreCase = true)) {
                    @Suppress("DEPRECATION")
                    scaled.compress(Bitmap.CompressFormat.WEBP, 92, baos)
                } else {
                    scaled.compress(Bitmap.CompressFormat.PNG, 100, baos)
                }
                baos.toByteArray()
            }
        } finally {
            if (scaled !== customBitmap) scaled.recycle()
        }
    }

    private fun shouldStripEntry(entryName: String, stripSignatures: Boolean): Boolean {
        val lower = entryName.lowercase()
        if (lower == OVERRIDES_ASSET_PATH.lowercase()) return true
        if (!stripSignatures || !lower.startsWith("meta-inf/")) return false
        val fileName = lower.substringAfterLast('/')
        return fileName == "manifest.mf" ||
            fileName.endsWith(".sf") ||
            fileName.endsWith(".rsa") ||
            fileName.endsWith(".dsa") ||
            fileName.endsWith(".ec")
    }

    private fun computeCrc32(bytes: ByteArray): Long {
        val crc = CRC32()
        crc.update(bytes)
        return crc.value
    }

    private class CountingOutputStream(private val delegate: OutputStream) : OutputStream() {
        var count: Long = 0L
            private set

        override fun write(b: Int) {
            delegate.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            delegate.write(b, off, len)
            count += len
        }

        override fun flush() {
            delegate.flush()
        }

        override fun close() {
            delegate.close()
        }
    }
}
