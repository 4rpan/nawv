package nawv.signing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
              "schemaVersion": 1,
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
    val note: String
)

object ByoApkPatcher {

    const val OVERRIDES_ASSET_PATH = "assets/nawv_byo_overrides.json"
    private val PACKAGE_ID_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

    private const val AXML_MAGIC = 0x00080003
    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val STRING_POOL_UTF8_FLAG = 1 shl 8
    private const val STREAM_BUFFER_SIZE = 64 * 1024
    private const val MAX_MANIFEST_BYTES = 16L * 1024L * 1024L
    private const val MAX_ICON_ENTRY_BYTES = 4L * 1024L * 1024L

    fun isValidPackageId(value: String): Boolean = PACKAGE_ID_REGEX.matches(value.trim())

    /**
     * Two-pass downsampling decoder from a stream supplier so large camera photos
     * are never loaded whole into RAM before scaling into a square launcher icon PNG.
     */
    fun normalizeCustomIconStream(openStream: () -> InputStream?, sizePx: Int = 192): ByteArray? {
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
    fun normalizeCustomIconToPng(rawImageBytes: ByteArray, sizePx: Int = 192): ByteArray? {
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
            var halfHeight = height / 2
            var halfWidth = width / 2
            while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    /**
     * Patches the input APK with edited metadata (`applicationId`, `versionName`, `appName`,
     * custom launcher icon PNGs), writes [OVERRIDES_ASSET_PATH], strips old signature files,
     * and V3-signs locally via [signManager].
     *
     * Uses constant-memory 64 KB buffered streaming for all unchanged entries, and bypasses
     * ZIP rewriting completely when no metadata or icon edits are requested.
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

        val replacements = linkedMapOf<String, String>()
        if (config.originalPackageName.isNotBlank() && config.applicationId.trim() != config.originalPackageName.trim()) {
            replacements[config.originalPackageName.trim()] = config.applicationId.trim()
        }
        if (config.originalVersionName.isNotBlank() && config.versionName.trim().isNotBlank() &&
            config.versionName.trim() != config.originalVersionName.trim()
        ) {
            replacements[config.originalVersionName.trim()] = config.versionName.trim()
        }
        if (config.originalAppName.isNotBlank() && config.appName.trim().isNotBlank() &&
            config.appName.trim() != config.originalAppName.trim()
        ) {
            replacements[config.originalAppName.trim()] = config.appName.trim()
        }

        val versionCodeTarget = if (config.versionCode > 0L && config.versionCode != config.originalVersionCode) {
            config.versionCode.toInt()
        } else {
            null
        }

        val hasCustomIcon = config.customIconPngBytes != null && config.customIconPngBytes.isNotEmpty()
        val hasChanges = replacements.isNotEmpty() || versionCodeTarget != null || hasCustomIcon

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

        // Fast O(1)-memory path: when no metadata or icon edits exist, sign directly on disk
        // without decompressing or re-packing any APK entries.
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
        var iconsReplaced = 0
        val customIconBitmap = config.customIconPngBytes?.takeIf { it.isNotEmpty() }?.let { bytes ->
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
        val copyBuffer = ByteArray(STREAM_BUFFER_SIZE)

        try {
            ZipFile(inputApk).use { zipIn ->
                ZipOutputStream(BufferedOutputStream(FileOutputStream(tempPatched), STREAM_BUFFER_SIZE)).use { zipOut ->
                    val entries = zipIn.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        val name = entry.name
                        if (shouldStripEntry(name, true)) {
                            continue
                        }

                        val forceStored = entry.method == ZipEntry.STORED
                        val shouldTryPatchManifest =
                            name == "AndroidManifest.xml" &&
                                (replacements.isNotEmpty() || versionCodeTarget != null) &&
                                (entry.size < 0L || entry.size <= MAX_MANIFEST_BYTES)
                        val shouldTryReplaceIcon =
                            customIconBitmap != null &&
                                isReplaceableLauncherIcon(name) &&
                                (entry.size < 0L || entry.size <= MAX_ICON_ENTRY_BYTES)

                        if (shouldTryPatchManifest || shouldTryReplaceIcon) {
                            var data = readEntryWithLimit(zipIn, entry, if (shouldTryPatchManifest) MAX_MANIFEST_BYTES else MAX_ICON_ENTRY_BYTES, copyBuffer)
                            if (data != null) {
                                if (shouldTryPatchManifest) {
                                    val rewritten = runCatching {
                                        patchAxmlStrings(data, replacements, versionCodeTarget)
                                    }.getOrNull()
                                    if (rewritten != null) {
                                        data = rewritten
                                        manifestPatched = true
                                    }
                                } else if (shouldTryReplaceIcon && customIconBitmap != null) {
                                    val replacedPng = scaleBitmapToMatch(customIconBitmap, data, name)
                                    if (replacedPng != null) {
                                        data = replacedPng
                                        iconsReplaced++
                                    }
                                }
                                writeBufferedZipEntry(zipOut, name, entry.time, forceStored, data)
                                continue
                            }
                        }

                        // Constant-memory streaming path for all other entries (.so, .dex, resources.arsc, assets, etc.)
                        streamZipEntry(
                            zipIn = zipIn,
                            entry = entry,
                            zipOut = zipOut,
                            forceStored = forceStored,
                            copyBuffer = copyBuffer,
                            tempCrcFile = tempCrcFile
                        )
                    }

                    val overridesBytes = config.toOverridesJson().toByteArray(StandardCharsets.UTF_8)
                    val overridesEntry = ZipEntry(OVERRIDES_ASSET_PATH).apply {
                        method = ZipEntry.DEFLATED
                        time = config.patchedAtMillis
                    }
                    zipOut.putNextEntry(overridesEntry)
                    zipOut.write(overridesBytes)
                    zipOut.closeEntry()
                }
            }

            // Release custom icon bitmap before signing to free heap immediately.
            customIconBitmap?.recycle()

            val signOutcome = signManager.signApkIfNeeded(
                inputApk = tempPatched,
                signedOutputApk = outputSignedApk,
                autoSignUnsigned = true,
                forceResign = config.resignLocally
            )

            val note = buildList {
                if (manifestPatched) add("Manifest metadata patched")
                else if (replacements.isNotEmpty() || versionCodeTarget != null) {
                    add("Manifest kept original (override JSON embedded)")
                }
                if (iconsReplaced > 0) add("$iconsReplaced launcher icon(s) updated")
                if (signOutcome.usedStreamingFallback) add("Locally signed (V3 · low-memory mode)")
                else if (signOutcome.wasSignedLocally) add("Locally signed (V3)")
            }.joinToString(" · ").ifBlank { "Ready to install" }

            ByoApkPatchReport(
                outputApk = signOutcome.outputApk,
                wasSignedLocally = signOutcome.wasSignedLocally,
                sha256Fingerprint = signOutcome.sha256Fingerprint,
                manifestPatched = manifestPatched,
                iconsReplaced = iconsReplaced,
                note = note
            )
        } finally {
            if (customIconBitmap != null && !customIconBitmap.isRecycled) {
                customIconBitmap.recycle()
            }
            if (tempCrcFile.exists()) {
                tempCrcFile.delete()
            }
            if (tempPatched.exists()) {
                tempPatched.delete()
            }
        }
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

    private fun writeBufferedZipEntry(
        zipOut: ZipOutputStream,
        name: String,
        timeMillis: Long,
        forceStored: Boolean,
        data: ByteArray
    ) {
        val outEntry = ZipEntry(name).apply {
            time = timeMillis
            if (forceStored) {
                method = ZipEntry.STORED
                size = data.size.toLong()
                compressedSize = data.size.toLong()
                crc = computeCrc32(data)
            } else {
                method = ZipEntry.DEFLATED
            }
        }
        zipOut.putNextEntry(outEntry)
        zipOut.write(data)
        zipOut.closeEntry()
    }

    private fun streamZipEntry(
        zipIn: ZipFile,
        entry: ZipEntry,
        zipOut: ZipOutputStream,
        forceStored: Boolean,
        copyBuffer: ByteArray,
        tempCrcFile: File
    ) {
        if (forceStored) {
            val hasKnownMeta = entry.size >= 0L && entry.crc >= 0L
            if (hasKnownMeta) {
                val outEntry = ZipEntry(entry.name).apply {
                    time = entry.time
                    method = ZipEntry.STORED
                    size = entry.size
                    compressedSize = entry.size
                    crc = entry.crc
                }
                zipOut.putNextEntry(outEntry)
                zipIn.getInputStream(entry).use { input ->
                    copyStreamWithBuffer(input, zipOut, copyBuffer)
                }
                zipOut.closeEntry()
            } else {
                // Unknown size/CRC on a STORED entry: compute in a single temp-file pass (O(1) RAM).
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
        output: java.io.OutputStream,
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

    /**
     * Rewrites verbatim string entries inside the AXML string pool chunk (`RES_STRING_POOL_TYPE`)
     * for compiled `AndroidManifest.xml`, preserving offsets, alignment, styles, and trailing chunks.
     */
    internal fun patchAxmlStrings(
        axml: ByteArray,
        replacements: Map<String, String>,
        newVersionCode: Int? = null
    ): ByteArray {
        if (axml.size < 36) return axml
        val inBuf = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN)
        val magic = inBuf.getInt(0)
        if (magic != AXML_MAGIC) return axml

        val fileHeaderSize = inBuf.getShort(2).toInt() and 0xFFFF
        val poolOffset = fileHeaderSize
        if (poolOffset + 28 > axml.size) return axml

        val poolType = inBuf.getShort(poolOffset).toInt() and 0xFFFF
        if (poolType != RES_STRING_POOL_TYPE) return axml

        val poolHeaderSize = inBuf.getShort(poolOffset + 2).toInt() and 0xFFFF
        val poolChunkSize = inBuf.getInt(poolOffset + 4)
        val stringCount = inBuf.getInt(poolOffset + 8)
        val styleCount = inBuf.getInt(poolOffset + 12)
        val flags = inBuf.getInt(poolOffset + 16)
        val stringsStart = inBuf.getInt(poolOffset + 20)
        val stylesStart = inBuf.getInt(poolOffset + 24)

        val isUtf8 = (flags and STRING_POOL_UTF8_FLAG) != 0
        val poolEnd = poolOffset + poolChunkSize
        if (poolEnd > axml.size || stringCount < 0 || styleCount < 0) return axml

        val stringOffsetsPos = poolOffset + poolHeaderSize
        val stringsDataStart = poolOffset + stringsStart
        val stringsDataEnd = if (styleCount > 0 && stylesStart > 0) {
            poolOffset + stylesStart
        } else {
            poolEnd
        }
        val styleBytes = if (stringsDataEnd < poolEnd) {
            axml.copyOfRange(stringsDataEnd, poolEnd)
        } else {
            ByteArray(0)
        }

        val strings = ArrayList<String>(stringCount)
        var changed = false
        for (i in 0 until stringCount) {
            val relOffset = inBuf.getInt(stringOffsetsPos + i * 4)
            val absOffset = stringsDataStart + relOffset
            val decoded = if (isUtf8) {
                readUtf8String(axml, absOffset)
            } else {
                readUtf16String(axml, absOffset)
            }
            val replaced = replacements[decoded] ?: decoded
            if (replaced != decoded) changed = true
            strings.add(replaced)
        }

        val tailOffset = poolEnd
        val tailBytes = axml.copyOfRange(tailOffset, axml.size)
        val tailPatched = if (newVersionCode != null) {
            patchManifestVersionCodeInTail(tailBytes, strings, newVersionCode)
        } else {
            false
        }

        if (!changed && !tailPatched) return axml

        if (!changed) {
            val out = axml.copyOf()
            System.arraycopy(tailBytes, 0, out, tailOffset, tailBytes.size)
            return out
        }

        val newStringData = ByteArrayOutputStream()
        val newOffsets = IntArray(stringCount)
        for (i in 0 until stringCount) {
            newOffsets[i] = newStringData.size()
            if (isUtf8) {
                writeUtf8String(newStringData, strings[i])
            } else {
                writeUtf16String(newStringData, strings[i])
            }
        }
        // Align string data to 4 bytes
        while (newStringData.size() % 4 != 0) {
            newStringData.write(0)
        }
        val stringDataBytes = newStringData.toByteArray()

        val newStringsStart = poolHeaderSize + (stringCount + styleCount) * 4
        val newStylesStart = if (styleCount > 0) newStringsStart + stringDataBytes.size else 0
        val newPoolChunkSize = newStringsStart + stringDataBytes.size + styleBytes.size
        val newTotalSize = fileHeaderSize + newPoolChunkSize + tailBytes.size

        val outBuf = ByteBuffer.allocate(newTotalSize).order(ByteOrder.LITTLE_ENDIAN)
        // Copy AXML file header and update total file size
        outBuf.put(axml, 0, fileHeaderSize)
        outBuf.putInt(4, newTotalSize)

        // Write updated String Pool header
        outBuf.put(axml, poolOffset, poolHeaderSize)
        outBuf.putInt(poolOffset + 4, newPoolChunkSize)
        outBuf.putInt(poolOffset + 20, newStringsStart)
        outBuf.putInt(poolOffset + 24, newStylesStart)

        // Write updated string offsets + unchanged style offsets
        outBuf.position(poolOffset + poolHeaderSize)
        for (off in newOffsets) {
            outBuf.putInt(off)
        }
        if (styleCount > 0) {
            outBuf.put(axml, poolOffset + poolHeaderSize + stringCount * 4, styleCount * 4)
        }

        // Write encoded string data, style bytes, and trailing XML chunks
        outBuf.put(stringDataBytes)
        if (styleBytes.isNotEmpty()) outBuf.put(styleBytes)
        outBuf.put(tailBytes)
        return outBuf.array()
    }

    private fun patchManifestVersionCodeInTail(
        tail: ByteArray,
        strings: List<String>,
        newVersionCode: Int
    ): Boolean {
        val buf = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 0
        while (pos + 8 <= tail.size) {
            val type = buf.getShort(pos).toInt() and 0xFFFF
            val chunkSize = buf.getInt(pos + 4)
            if (chunkSize < 8 || pos + chunkSize > tail.size) break
            // RES_XML_START_ELEMENT_TYPE = 0x0102
            if (type == 0x0102 && pos + 36 <= tail.size) {
                val nameIdx = buf.getInt(pos + 20)
                val attrStart = buf.getShort(pos + 24).toInt() and 0xFFFF
                val attrSize = buf.getShort(pos + 26).toInt() and 0xFFFF
                val attrCount = buf.getShort(pos + 28).toInt() and 0xFFFF
                val tagName = strings.getOrNull(nameIdx)
                if (tagName == "manifest" && attrSize >= 20) {
                    val attrsBase = pos + 16 + attrStart
                    for (a in 0 until attrCount) {
                        val aPos = attrsBase + a * attrSize
                        if (aPos + 20 > pos + chunkSize) break
                        val aNameIdx = buf.getInt(aPos + 4)
                        val aType = tail[aPos + 15].toInt() and 0xFF
                        // TYPE_INT_DEC = 0x10
                        if (strings.getOrNull(aNameIdx) == "versionCode" && aType == 0x10) {
                            buf.putInt(aPos + 16, newVersionCode)
                            return true
                        }
                    }
                    return false
                }
            }
            pos += chunkSize
        }
        return false
    }

    private fun readUtf16String(data: ByteArray, offset: Int): String {
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        var pos = offset
        var len = buf.getShort(pos).toInt() and 0xFFFF
        pos += 2
        if ((len and 0x8000) != 0) {
            len = ((len and 0x7FFF) shl 16) or (buf.getShort(pos).toInt() and 0xFFFF)
            pos += 2
        }
        return String(data, pos, len * 2, StandardCharsets.UTF_16LE)
    }

    private fun writeUtf16String(out: ByteArrayOutputStream, value: String) {
        val chars = value.toByteArray(StandardCharsets.UTF_16LE)
        val charLen = value.length
        if (charLen > 0x7FFF) {
            val hi = ((charLen shr 16) or 0x8000)
            val lo = charLen and 0xFFFF
            out.write(hi and 0xFF); out.write((hi shr 8) and 0xFF)
            out.write(lo and 0xFF); out.write((lo shr 8) and 0xFF)
        } else {
            out.write(charLen and 0xFF); out.write((charLen shr 8) and 0xFF)
        }
        out.write(chars)
        out.write(0); out.write(0)
    }

    private fun readUtf8String(data: ByteArray, offset: Int): String {
        var pos = offset
        // Skip UTF-16 char length varint
        val u16 = data[pos++].toInt() and 0xFF
        if ((u16 and 0x80) != 0) pos++
        // Read UTF-8 byte length varint
        var byteLen = data[pos++].toInt() and 0xFF
        if ((byteLen and 0x80) != 0) {
            byteLen = ((byteLen and 0x7F) shl 8) or (data[pos++].toInt() and 0xFF)
        }
        return String(data, pos, byteLen, StandardCharsets.UTF_8)
    }

    private fun writeUtf8String(out: ByteArrayOutputStream, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        val u16Len = value.length
        if (u16Len > 0x7F) {
            out.write(((u16Len shr 8) or 0x80) and 0xFF)
            out.write(u16Len and 0xFF)
        } else {
            out.write(u16Len and 0xFF)
        }
        val u8Len = bytes.size
        if (u8Len > 0x7F) {
            out.write(((u8Len shr 8) or 0x80) and 0xFF)
            out.write(u8Len and 0xFF)
        } else {
            out.write(u8Len and 0xFF)
        }
        out.write(bytes)
        out.write(0)
    }

    private fun computeCrc32(bytes: ByteArray): Long {
        val crc = CRC32()
        crc.update(bytes)
        return crc.value
    }
}
