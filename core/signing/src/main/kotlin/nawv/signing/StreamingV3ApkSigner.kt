package nawv.signing

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.cert.X509Certificate

/**
 * Single-threaded, constant-memory APK Signature Scheme v3 signer.
 *
 * Uses strictly bounded buffers (1 reusable 1 MB chunk-digest buffer + 64 KB copy buffer),
 * avoiding multi-threaded digest pools and large contiguous heap allocations so huge APKs
 * can still be signed without triggering OutOfMemoryError on constrained devices.
 */
object StreamingV3ApkSigner {

    private const val EOCD_SIGNATURE = 0x06054b50
    private const val EOCD_MIN_SIZE = 22
    private const val EOCD_MAX_COMMENT_SIZE = 0xFFFF
    private const val EOCD_CD_SIZE_OFFSET = 12
    private const val EOCD_CD_OFFSET_OFFSET = 16
    private const val EOCD_COMMENT_LEN_OFFSET = 20

    private const val APK_SIG_BLOCK_MIN_SIZE = 32L
    private const val APK_SIG_BLOCK_MAGIC = "APK Sig Block 42"
    private const val APK_SIGNATURE_SCHEME_V3_BLOCK_ID = 0xf05368c0.toInt()
    private const val VERITY_PADDING_BLOCK_ID = 0x42726577
    private const val SIGNATURE_RSA_PKCS1_V1_5_WITH_SHA256 = 0x0103

    private const val CHUNK_SIZE = 1024 * 1024 // 1 MiB per APK Sig v2/v3 spec
    private const val COPY_BUFFER_SIZE = 64 * 1024
    private const val ALIGNMENT_MULTIPLE = 4096L

    private const val CHUNK_HASH_PREFIX: Byte = 0xA5.toByte()
    private const val TOP_LEVEL_HASH_PREFIX: Byte = 0x5A.toByte()

    private val MAGIC_BYTES = APK_SIG_BLOCK_MAGIC.toByteArray(StandardCharsets.US_ASCII)

    fun sign(
        inputApk: File,
        outputApk: File,
        privateKey: PrivateKey,
        certificate: X509Certificate,
        minSdkVersion: Int = ApkSignManager.V3_MIN_SDK
    ) {
        require(inputApk.exists() && inputApk.length() >= EOCD_MIN_SIZE) {
            "Input APK is missing or too small to be a valid ZIP archive."
        }
        require(inputApk.canonicalPath != outputApk.canonicalPath) {
            "Output APK path must be distinct from input APK path."
        }
        require(privateKey.algorithm.equals("RSA", ignoreCase = true)) {
            "StreamingV3ApkSigner currently requires an RSA private key."
        }

        outputApk.parentFile?.mkdirs()
        if (outputApk.exists()) {
            outputApk.delete()
        }

        val workChunkBuffer = ByteArray(CHUNK_SIZE)
        val copyBuffer = ByteArray(COPY_BUFFER_SIZE)

        RandomAccessFile(inputApk, "r").use { raf ->
            val fileLength = raf.length()
            val eocdInfo = locateEocd(raf, fileLength)
            val cdOffset = eocdInfo.cdOffset
            val cdSize = eocdInfo.cdSize
            val eocdBytes = eocdInfo.bytes

            require(cdOffset >= 0L && cdSize >= 0L && cdOffset + cdSize <= eocdInfo.eocdOffset) {
                "APK Central Directory bounds are invalid."
            }
            require(cdOffset + cdSize <= 0xFFFFFFFFL && fileLength <= 0xFFFFFFFFL) {
                "ZIP64 APKs larger than 4 GiB are not supported by v3 streaming signer."
            }

            // Strip any pre-existing APK Signing Block immediately preceding the Central Directory.
            val entriesEnd = findEntriesEndWithoutSigBlock(raf, cdOffset)

            // Per APK Signature Scheme v2/v3 spec, the digested EOCD uses cdOffset = start of signing block.
            val digestedEocd = eocdBytes.copyOf()
            putUInt32Le(digestedEocd, EOCD_CD_OFFSET_OFFSET, entriesEnd)

            // Compute top-level 1 MiB chunked SHA-256 content digest across the 3 APK sections.
            val contentDigest = computeChunkedSha256Digest(
                raf = raf,
                entriesEnd = entriesEnd,
                cdOffset = cdOffset,
                cdSize = cdSize,
                digestedEocd = digestedEocd,
                chunkBuffer = workChunkBuffer
            )

            // Build the APK Signature Scheme v3 value block and sign it.
            val v3Value = buildV3BlockValue(
                contentDigest = contentDigest,
                privateKey = privateKey,
                certificate = certificate,
                minSdkVersion = minSdkVersion,
                maxSdkVersion = Int.MAX_VALUE
            )

            // Assemble the full APK Signing Block padded to 4096-byte alignment when possible.
            val signingBlock = buildApkSigningBlock(v3Value)
            val newCdOffset = entriesEnd + signingBlock.size.toLong()
            require(newCdOffset <= 0xFFFFFFFFL) {
                "Signed APK exceeds 4 GiB ZIP32 offset limit."
            }

            val outputEocd = eocdBytes.copyOf()
            putUInt32Le(outputEocd, EOCD_CD_OFFSET_OFFSET, newCdOffset)

            try {
                FileOutputStream(outputApk).use { fos ->
                    // 1. Stream ZIP entries (before old sig block / Central Directory)
                    streamRange(raf, 0L, entriesEnd, fos, copyBuffer)
                    // 2. Write fresh APK Signing Block (V3)
                    fos.write(signingBlock)
                    // 3. Stream Central Directory unchanged
                    streamRange(raf, cdOffset, cdSize, fos, copyBuffer)
                    // 4. Write updated EOCD pointing at new Central Directory offset
                    fos.write(outputEocd)
                    fos.fd.sync()
                }
            } catch (t: Throwable) {
                outputApk.delete()
                throw t
            }
        }
    }

    private data class EocdInfo(
        val eocdOffset: Long,
        val cdOffset: Long,
        val cdSize: Long,
        val bytes: ByteArray
    )

    private fun locateEocd(raf: RandomAccessFile, fileLength: Long): EocdInfo {
        val maxSearchSize = minOf(fileLength, (EOCD_MIN_SIZE + EOCD_MAX_COMMENT_SIZE).toLong()).toInt()
        val searchStart = fileLength - maxSearchSize
        val tail = ByteArray(maxSearchSize)
        raf.seek(searchStart)
        raf.readFully(tail)

        for (i in maxSearchSize - EOCD_MIN_SIZE downTo 0) {
            if (getUInt32Le(tail, i) != EOCD_SIGNATURE.toLong() and 0xFFFFFFFFL) continue
            val commentLen = getUInt16Le(tail, i + EOCD_COMMENT_LEN_OFFSET)
            if (i + EOCD_MIN_SIZE + commentLen != maxSearchSize) continue

            val cdSize = getUInt32Le(tail, i + EOCD_CD_SIZE_OFFSET)
            val cdOffset = getUInt32Le(tail, i + EOCD_CD_OFFSET_OFFSET)
            val eocdBytes = tail.copyOfRange(i, maxSearchSize)
            return EocdInfo(
                eocdOffset = searchStart + i.toLong(),
                cdOffset = cdOffset,
                cdSize = cdSize,
                bytes = eocdBytes
            )
        }
        throw IllegalStateException("ZIP End of Central Directory record not found.")
    }

    private fun findEntriesEndWithoutSigBlock(raf: RandomAccessFile, cdOffset: Long): Long {
        if (cdOffset < APK_SIG_BLOCK_MIN_SIZE) return cdOffset
        val footer = ByteArray(24)
        raf.seek(cdOffset - 24L)
        raf.readFully(footer)

        for (i in MAGIC_BYTES.indices) {
            if (footer[8 + i] != MAGIC_BYTES[i]) return cdOffset
        }

        val sizeInFooter = getUInt64Le(footer, 0)
        if (sizeInFooter < 24L || sizeInFooter > cdOffset - 8L) return cdOffset

        val totalSize = sizeInFooter + 8L
        val blockStart = cdOffset - totalSize
        if (blockStart < 0L) return cdOffset

        val header = ByteArray(8)
        raf.seek(blockStart)
        raf.readFully(header)
        val sizeInHeader = getUInt64Le(header, 0)
        return if (sizeInHeader == sizeInFooter) blockStart else cdOffset
    }

    private fun computeChunkedSha256Digest(
        raf: RandomAccessFile,
        entriesEnd: Long,
        cdOffset: Long,
        cdSize: Long,
        digestedEocd: ByteArray,
        chunkBuffer: ByteArray
    ): ByteArray {
        val chunkMd = MessageDigest.getInstance("SHA-256")
        val chunkDigests = ByteArrayOutputStream()
        val lenBytes = ByteArray(4)
        var chunkCount = 0

        fun hashChunk(bytes: ByteArray, length: Int) {
            putUInt32Le(lenBytes, 0, length.toLong())
            chunkMd.reset()
            chunkMd.update(CHUNK_HASH_PREFIX)
            chunkMd.update(lenBytes, 0, 4)
            chunkMd.update(bytes, 0, length)
            chunkDigests.write(chunkMd.digest())
            chunkCount++
        }

        fun hashFileSection(start: Long, totalLength: Long) {
            var remaining = totalLength
            var pos = start
            while (remaining > 0L) {
                val toRead = minOf(remaining, chunkBuffer.size.toLong()).toInt()
                raf.seek(pos)
                raf.readFully(chunkBuffer, 0, toRead)
                hashChunk(chunkBuffer, toRead)
                pos += toRead
                remaining -= toRead
            }
        }

        fun hashMemorySection(bytes: ByteArray) {
            var offset = 0
            while (offset < bytes.size) {
                val toHash = minOf(bytes.size - offset, chunkBuffer.size)
                if (offset == 0 && toHash == bytes.size) {
                    hashChunk(bytes, toHash)
                } else {
                    System.arraycopy(bytes, offset, chunkBuffer, 0, toHash)
                    hashChunk(chunkBuffer, toHash)
                }
                offset += toHash
            }
        }

        // Section 1: ZIP entries before APK Signing Block / Central Directory
        hashFileSection(0L, entriesEnd)
        // Section 2: Central Directory
        hashFileSection(cdOffset, cdSize)
        // Section 3: EOCD with cdOffset adjusted to entriesEnd
        hashMemorySection(digestedEocd)

        putUInt32Le(lenBytes, 0, chunkCount.toLong())
        chunkMd.reset()
        chunkMd.update(TOP_LEVEL_HASH_PREFIX)
        chunkMd.update(lenBytes, 0, 4)
        val digestBytes = chunkDigests.toByteArray()
        chunkMd.update(digestBytes, 0, digestBytes.size)
        return chunkMd.digest()
    }

    private fun buildV3BlockValue(
        contentDigest: ByteArray,
        privateKey: PrivateKey,
        certificate: X509Certificate,
        minSdkVersion: Int,
        maxSdkVersion: Int
    ): ByteArray {
        val digestEntry = ByteArrayOutputStream().apply {
            writeUInt32Le(SIGNATURE_RSA_PKCS1_V1_5_WITH_SHA256.toLong())
            writeLengthPrefixed(contentDigest)
        }.toByteArray()
        val digestsList = wrapLengthPrefixedList(digestEntry)

        val certBytes = certificate.encoded
        val certsList = wrapLengthPrefixedList(certBytes)

        val signedData = ByteArrayOutputStream().apply {
            write(digestsList)
            write(certsList)
            writeUInt32Le(minSdkVersion.toLong())
            writeUInt32Le(maxSdkVersion.toLong())
            writeLengthPrefixed(ByteArray(0)) // additionalAttributes
        }.toByteArray()

        val sig = Signature.getInstance("SHA256withRSA")
        sig.initSign(privateKey)
        sig.update(signedData)
        val rawSignature = sig.sign()

        val signatureEntry = ByteArrayOutputStream().apply {
            writeUInt32Le(SIGNATURE_RSA_PKCS1_V1_5_WITH_SHA256.toLong())
            writeLengthPrefixed(rawSignature)
        }.toByteArray()
        val signaturesList = wrapLengthPrefixedList(signatureEntry)

        val signer = ByteArrayOutputStream().apply {
            writeLengthPrefixed(signedData)
            writeUInt32Le(minSdkVersion.toLong())
            writeUInt32Le(maxSdkVersion.toLong())
            write(signaturesList)
            writeLengthPrefixed(certificate.publicKey.encoded)
        }.toByteArray()

        return wrapLengthPrefixedList(signer)
    }

    private fun buildApkSigningBlock(v3Value: ByteArray): ByteArray {
        val pairsOut = ByteArrayOutputStream()
        // Pair 1: APK Signature Scheme v3 block
        pairsOut.writeUInt64Le(4L + v3Value.size.toLong())
        pairsOut.writeUInt32Le(APK_SIGNATURE_SCHEME_V3_BLOCK_ID.toLong() and 0xFFFFFFFFL)
        pairsOut.write(v3Value)

        // Optional verity padding pair so total block size is a multiple of 4096 bytes.
        val unpaddedTotalSize = 8L + pairsOut.size().toLong() + 8L + 16L
        val remainder = unpaddedTotalSize % ALIGNMENT_MULTIPLE
        if (remainder != 0L) {
            var paddingBytes = (ALIGNMENT_MULTIPLE - remainder).toInt()
            if (paddingBytes < 12) {
                paddingBytes += ALIGNMENT_MULTIPLE.toInt()
            }
            val padValueLen = paddingBytes - 12
            pairsOut.writeUInt64Le(4L + padValueLen.toLong())
            pairsOut.writeUInt32Le(VERITY_PADDING_BLOCK_ID.toLong())
            if (padValueLen > 0) {
                pairsOut.write(ByteArray(padValueLen))
            }
        }

        val pairsBytes = pairsOut.toByteArray()
        val sizeOfBlockField = pairsBytes.size.toLong() + 8L + 16L

        val out = ByteArrayOutputStream((8L + sizeOfBlockField).toInt())
        out.writeUInt64Le(sizeOfBlockField)
        out.write(pairsBytes)
        out.writeUInt64Le(sizeOfBlockField)
        out.write(MAGIC_BYTES)
        return out.toByteArray()
    }

    private fun streamRange(
        raf: RandomAccessFile,
        offset: Long,
        length: Long,
        fos: FileOutputStream,
        buffer: ByteArray
    ) {
        if (length <= 0L) return
        raf.seek(offset)
        var remaining = length
        while (remaining > 0L) {
            val toRead = minOf(remaining, buffer.size.toLong()).toInt()
            val read = raf.read(buffer, 0, toRead)
            if (read <= 0) {
                throw IllegalStateException("Unexpected end of file while streaming APK bytes.")
            }
            fos.write(buffer, 0, read)
            remaining -= read
        }
    }

    private fun wrapLengthPrefixedList(singleElement: ByteArray): ByteArray =
        ByteArrayOutputStream(4 + 4 + singleElement.size).apply {
            writeUInt32Le(4L + singleElement.size.toLong())
            writeLengthPrefixed(singleElement)
        }.toByteArray()

    private fun ByteArrayOutputStream.writeLengthPrefixed(data: ByteArray) {
        writeUInt32Le(data.size.toLong())
        write(data)
    }

    private fun ByteArrayOutputStream.writeUInt32Le(value: Long) {
        val buf = ByteArray(4)
        putUInt32Le(buf, 0, value)
        write(buf)
    }

    private fun ByteArrayOutputStream.writeUInt64Le(value: Long) {
        val buf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        buf.putLong(0, value)
        write(buf.array())
    }

    private fun putUInt32Le(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = (value and 0xFFL).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
    }

    private fun getUInt16Le(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

    private fun getUInt32Le(buf: ByteArray, offset: Int): Long =
        (buf[offset].toLong() and 0xFFL) or
            ((buf[offset + 1].toLong() and 0xFFL) shl 8) or
            ((buf[offset + 2].toLong() and 0xFFL) shl 16) or
            ((buf[offset + 3].toLong() and 0xFFL) shl 24)

    private fun getUInt64Le(buf: ByteArray, offset: Int): Long {
        var result = 0L
        for (i in 0 until 8) {
            result = result or ((buf[offset + i].toLong() and 0xFFL) shl (i * 8))
        }
        return result
    }
}
