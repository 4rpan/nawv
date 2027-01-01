package nawv.ui

import android.content.ContentResolver
import android.net.Uri
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets

/**
 * Scans ZIP archives by reading only the End of Central Directory (EOCD) record
 * and Central Directory file headers—never extracting or decompressing entry payloads.
 */
object ZipCentralDirectoryScanner {
    private const val EOCD_SIGNATURE = 0x06054b50
    private const val ZIP64_EOCD_LOCATOR_SIGNATURE = 0x07064b50
    private const val ZIP64_EOCD_SIGNATURE = 0x06064b50
    private const val CD_FILE_HEADER_SIGNATURE = 0x02014b50

    private const val EOCD_MIN_SIZE = 22
    private const val MAX_ZIP_COMMENT_LENGTH = 65_535
    private const val ZIP64_LOCATOR_SIZE = 20
    private const val ZIP64_EOCD_MIN_SIZE = 56
    private const val CD_FILE_HEADER_SIZE = 46

    private const val FLAG_UTF8 = 0x0800
    private const val MAX_U16 = 0xFFFF
    private const val MAX_U32 = 0xFFFFFFFFL
    private const val BUFFER_SIZE = 64 * 1024

    /**
     * Returns true iff [zipFile] is a readable, non-split ZIP archive whose Central Directory
     * contains at least one safe `.apk` filename entry (excluding directories and macOS metadata).
     */
    fun containsApkEntry(zipFile: File): Boolean {
        if (!zipFile.isFile || !zipFile.canRead()) return false
        return runCatching {
            RandomAccessFile(zipFile, "r").use { raf ->
                containsApkEntry(raf.channel)
            }
        }.getOrDefault(false)
    }

    /**
     * Returns true iff the SAF/content [uri] exposes a seekable ZIP archive whose Central Directory
     * contains at least one safe `.apk` filename entry.
     */
    fun containsApkEntry(contentResolver: ContentResolver, uri: Uri): Boolean {
        return runCatching {
            contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                FileInputStream(pfd.fileDescriptor).use { fis ->
                    containsApkEntry(fis.channel)
                }
            } ?: false
        }.getOrDefault(false)
    }

    /**
     * Scans only the Central Directory of [channel] for at least one valid `.apk` filename.
     * Exits immediately on the first matching header without reading or inflating entry data.
     */
    internal fun containsApkEntry(channel: FileChannel): Boolean {
        val fileSize = channel.size()
        if (fileSize < EOCD_MIN_SIZE.toLong()) return false

        val cdInfo = readCentralDirectoryLocation(channel, fileSize) ?: return false
        if (cdInfo.totalEntries <= 0L || cdInfo.cdSize < CD_FILE_HEADER_SIZE.toLong()) return false

        val reader = BufferedChannelReader(channel, cdInfo.cdOffset, cdInfo.cdSize)
        val header = ByteArray(CD_FILE_HEADER_SIZE)
        var nameBuf = ByteArray(256)
        var entriesSeen = 0L

        while (entriesSeen < cdInfo.totalEntries && reader.remaining >= CD_FILE_HEADER_SIZE.toLong()) {
            if (!reader.readExactly(header, CD_FILE_HEADER_SIZE)) return false
            if (readIntLE(header, 0) != CD_FILE_HEADER_SIGNATURE) return false

            val generalPurposeFlag = readU16LE(header, 8)
            val nameLen = readU16LE(header, 28)
            val extraLen = readU16LE(header, 30)
            val commentLen = readU16LE(header, 32)

            val varLen = nameLen.toLong() + extraLen.toLong() + commentLen.toLong()
            if (varLen > reader.remaining) return false

            if (nameLen > 0) {
                if (nameLen > nameBuf.size) {
                    nameBuf = ByteArray(nameLen)
                }
                if (!reader.readExactly(nameBuf, nameLen)) return false
                val charset = if ((generalPurposeFlag and FLAG_UTF8) != 0) {
                    StandardCharsets.UTF_8
                } else {
                    StandardCharsets.ISO_8859_1
                }
                val entryName = String(nameBuf, 0, nameLen, charset)
                if (isValidApkEntryName(entryName)) {
                    return true
                }
            }

            val skipBytes = extraLen.toLong() + commentLen.toLong()
            if (!reader.skip(skipBytes)) return false
            entriesSeen++
        }

        return false
    }

    data class ZipApkEntryInfo(
        val entryName: String,
        val leafName: String,
        val uncompressedSizeBytes: Long
    )

    /**
     * Lists all safe `.apk` entries inside [zipFile] by reading only the Central Directory.
     */
    fun listApkEntries(zipFile: File): List<ZipApkEntryInfo> {
        if (!zipFile.isFile || !zipFile.canRead()) return emptyList()
        return runCatching {
            RandomAccessFile(zipFile, "r").use { raf ->
                listApkEntries(raf.channel)
            }
        }.getOrDefault(emptyList())
    }

    internal fun listApkEntries(channel: FileChannel): List<ZipApkEntryInfo> {
        val fileSize = channel.size()
        if (fileSize < EOCD_MIN_SIZE.toLong()) return emptyList()

        val cdInfo = readCentralDirectoryLocation(channel, fileSize) ?: return emptyList()
        if (cdInfo.totalEntries <= 0L || cdInfo.cdSize < CD_FILE_HEADER_SIZE.toLong()) {
            return emptyList()
        }

        val reader = BufferedChannelReader(channel, cdInfo.cdOffset, cdInfo.cdSize)
        val header = ByteArray(CD_FILE_HEADER_SIZE)
        var nameBuf = ByteArray(256)
        var entriesSeen = 0L
        val results = mutableListOf<ZipApkEntryInfo>()

        while (entriesSeen < cdInfo.totalEntries && reader.remaining >= CD_FILE_HEADER_SIZE.toLong()) {
            if (!reader.readExactly(header, CD_FILE_HEADER_SIZE)) break
            if (readIntLE(header, 0) != CD_FILE_HEADER_SIGNATURE) break

            val generalPurposeFlag = readU16LE(header, 8)
            val uncompressedSize = readU32LE(header, 24)
            val nameLen = readU16LE(header, 28)
            val extraLen = readU16LE(header, 30)
            val commentLen = readU16LE(header, 32)

            val varLen = nameLen.toLong() + extraLen.toLong() + commentLen.toLong()
            if (varLen > reader.remaining) break

            if (nameLen > 0) {
                if (nameLen > nameBuf.size) {
                    nameBuf = ByteArray(nameLen)
                }
                if (!reader.readExactly(nameBuf, nameLen)) break
                val charset = if ((generalPurposeFlag and FLAG_UTF8) != 0) {
                    StandardCharsets.UTF_8
                } else {
                    StandardCharsets.ISO_8859_1
                }
                val entryName = String(nameBuf, 0, nameLen, charset)
                if (isValidApkEntryName(entryName)) {
                    val leaf = sanitizeZipEntryLeaf(entryName)
                    if (leaf != null) {
                        results.add(
                            ZipApkEntryInfo(
                                entryName = entryName,
                                leafName = leaf,
                                uncompressedSizeBytes = uncompressedSize
                            )
                        )
                    }
                }
            }

            val skipBytes = extraLen.toLong() + commentLen.toLong()
            if (!reader.skip(skipBytes)) break
            entriesSeen++
        }

        return results.sortedBy { it.leafName.lowercase() }
    }

    internal fun isValidApkEntryName(entryName: String): Boolean {
        if (entryName.endsWith('/') || entryName.endsWith('\\')) return false
        val safeLeaf = sanitizeZipEntryLeaf(entryName) ?: return false
        return safeLeaf.endsWith(".apk", ignoreCase = true)
    }

    internal fun sanitizeZipEntryLeaf(entryName: String): String? {
        val normalized = entryName.replace('\\', '/').trim()
        if (normalized.isEmpty() || normalized.contains("../") || normalized.startsWith("..")) {
            return null
        }
        val leaf = normalized.substringAfterLast('/').trim()
        if (leaf.isEmpty() || leaf == "." || leaf == "..") return null
        if (leaf.startsWith("._") || normalized.startsWith("__MACOSX/")) return null
        return leaf
    }

    private data class CentralDirectoryLocation(
        val totalEntries: Long,
        val cdSize: Long,
        val cdOffset: Long
    )

    private fun readCentralDirectoryLocation(
        channel: FileChannel,
        fileSize: Long
    ): CentralDirectoryLocation? {
        // Fast path: 99%+ of ZIP files have a zero-length archive comment.
        val eocdAndOffset = findEocd(channel, fileSize) ?: return null
        val (eocdBuf, eocdPosInBuf, eocdFileOffset) = eocdAndOffset

        val diskNumber = readU16LE(eocdBuf, eocdPosInBuf + 4)
        val cdStartDisk = readU16LE(eocdBuf, eocdPosInBuf + 6)
        var totalEntries = readU16LE(eocdBuf, eocdPosInBuf + 10).toLong()
        var cdSize = readU32LE(eocdBuf, eocdPosInBuf + 12)
        var cdOffset = readU32LE(eocdBuf, eocdPosInBuf + 16)
        var cdLimit = eocdFileOffset

        val needsZip64 = diskNumber == MAX_U16 ||
            cdStartDisk == MAX_U16 ||
            totalEntries == MAX_U16.toLong() ||
            cdSize == MAX_U32 ||
            cdOffset == MAX_U32

        if (needsZip64) {
            if (eocdFileOffset < ZIP64_LOCATOR_SIZE.toLong()) return null
            val locatorOffset = eocdFileOffset - ZIP64_LOCATOR_SIZE.toLong()
            val locator = ByteArray(ZIP64_LOCATOR_SIZE)
            if (!readFullyAt(channel, locatorOffset, locator, ZIP64_LOCATOR_SIZE)) return null
            if (readIntLE(locator, 0) != ZIP64_EOCD_LOCATOR_SIGNATURE) return null

            val zip64EocdOffset = readLongLE(locator, 8)
            if (zip64EocdOffset < 0L || zip64EocdOffset > locatorOffset - ZIP64_EOCD_MIN_SIZE.toLong()) {
                return null
            }

            val z64 = ByteArray(ZIP64_EOCD_MIN_SIZE)
            if (!readFullyAt(channel, zip64EocdOffset, z64, ZIP64_EOCD_MIN_SIZE)) return null
            if (readIntLE(z64, 0) != ZIP64_EOCD_SIGNATURE) return null

            val z64Disk = readU32LE(z64, 16)
            val z64CdStartDisk = readU32LE(z64, 20)
            if (z64Disk != 0L || z64CdStartDisk != 0L) return null

            val z64TotalEntries = readLongLE(z64, 32)
            val z64CdSize = readLongLE(z64, 40)
            val z64CdOffset = readLongLE(z64, 48)
            if (z64TotalEntries < 0L || z64CdSize < 0L || z64CdOffset < 0L) return null

            totalEntries = z64TotalEntries
            cdSize = z64CdSize
            cdOffset = z64CdOffset
            cdLimit = zip64EocdOffset
        } else if (diskNumber != 0 || cdStartDisk != 0) {
            return null
        }

        if (cdOffset < 0L || cdSize < 0L || cdOffset > cdLimit || cdSize > cdLimit - cdOffset) {
            return null
        }

        return CentralDirectoryLocation(
            totalEntries = totalEntries,
            cdSize = cdSize,
            cdOffset = cdOffset
        )
    }

    private data class EocdMatch(
        val buffer: ByteArray,
        val offsetInBuffer: Int,
        val fileOffset: Long
    )

    private fun findEocd(channel: FileChannel, fileSize: Long): EocdMatch? {
        val quickBuf = ByteArray(EOCD_MIN_SIZE)
        val quickOffset = fileSize - EOCD_MIN_SIZE.toLong()
        if (readFullyAt(channel, quickOffset, quickBuf, EOCD_MIN_SIZE)) {
            if (readIntLE(quickBuf, 0) == EOCD_SIGNATURE && readU16LE(quickBuf, 20) == 0) {
                return EocdMatch(quickBuf, 0, quickOffset)
            }
        }

        val maxTail = (EOCD_MIN_SIZE + MAX_ZIP_COMMENT_LENGTH).toLong()
        val tailLen = minOf(fileSize, maxTail).toInt()
        if (tailLen <= EOCD_MIN_SIZE) return null

        val tailOffset = fileSize - tailLen.toLong()
        val tailBuf = ByteArray(tailLen)
        if (!readFullyAt(channel, tailOffset, tailBuf, tailLen)) return null

        for (pos in (tailLen - EOCD_MIN_SIZE) downTo 0) {
            if (tailBuf[pos] == 0x50.toByte() &&
                tailBuf[pos + 1] == 0x4B.toByte() &&
                tailBuf[pos + 2] == 0x05.toByte() &&
                tailBuf[pos + 3] == 0x06.toByte()
            ) {
                val commentLen = readU16LE(tailBuf, pos + 20)
                if (pos + EOCD_MIN_SIZE + commentLen == tailLen) {
                    return EocdMatch(tailBuf, pos, tailOffset + pos.toLong())
                }
            }
        }
        return null
    }

    private fun readFullyAt(
        channel: FileChannel,
        startOffset: Long,
        dest: ByteArray,
        length: Int
    ): Boolean {
        var totalRead = 0
        val byteBuffer = ByteBuffer.wrap(dest, 0, length)
        while (totalRead < length) {
            val read = channel.read(byteBuffer, startOffset + totalRead.toLong())
            if (read <= 0) return false
            totalRead += read
        }
        return true
    }

    private class BufferedChannelReader(
        private val channel: FileChannel,
        startOffset: Long,
        totalLength: Long
    ) {
        private val buffer = ByteArray(minOf(totalLength, BUFFER_SIZE.toLong()).toInt().coerceAtLeast(1))
        private var bufPos = 0
        private var bufLimit = 0
        private var nextFileOffset = startOffset
        private val endFileOffset = startOffset + totalLength

        val remaining: Long
            get() = (endFileOffset - nextFileOffset) + (bufLimit - bufPos).toLong()

        fun readExactly(dest: ByteArray, length: Int): Boolean {
            var destOffset = 0
            var left = length
            while (left > 0) {
                val avail = bufLimit - bufPos
                if (avail > 0) {
                    val toCopy = minOf(avail, left)
                    System.arraycopy(buffer, bufPos, dest, destOffset, toCopy)
                    bufPos += toCopy
                    destOffset += toCopy
                    left -= toCopy
                } else if (!refill()) {
                    return false
                }
            }
            return true
        }

        fun skip(count: Long): Boolean {
            if (count <= 0L) return true
            if (count > remaining) return false
            val avail = (bufLimit - bufPos).toLong()
            if (count <= avail) {
                bufPos += count.toInt()
                return true
            }
            val jump = count - avail
            bufPos = 0
            bufLimit = 0
            nextFileOffset += jump
            return true
        }

        private fun refill(): Boolean {
            val unreadInFile = endFileOffset - nextFileOffset
            if (unreadInFile <= 0L) return false
            val toRead = minOf(unreadInFile, buffer.size.toLong()).toInt()
            var totalRead = 0
            val bb = ByteBuffer.wrap(buffer, 0, toRead)
            while (totalRead < toRead) {
                val read = channel.read(bb, nextFileOffset + totalRead.toLong())
                if (read <= 0) return false
                totalRead += read
            }
            nextFileOffset += totalRead.toLong()
            bufPos = 0
            bufLimit = totalRead
            return true
        }
    }

    private fun readU16LE(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8)

    private fun readIntLE(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)

    private fun readU32LE(buf: ByteArray, offset: Int): Long =
        readIntLE(buf, offset).toLong() and 0xFFFFFFFFL

    private fun readLongLE(buf: ByteArray, offset: Int): Long {
        val lo = readU32LE(buf, offset)
        val hi = readU32LE(buf, offset + 4)
        return lo or (hi shl 32)
    }
}
