package nawv.signing

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Surgical binary `resources.arsc` patcher.
 *
 * - Updates the fixed-size 128-char UTF-16LE package name inside `RES_TABLE_PACKAGE_TYPE`
 *   when `applicationId` is changed.
 * - Redirects ALL config entries (including `mipmap-anydpi-v26` adaptive icon XMLs and
 *   shortened R8/aapt2 resource paths like `res/4G.xml` or `res/a1.webp`) for every icon
 *   resource ID collected from `AndroidManifest.xml` to a newly appended PNG path in the
 *   global string pool (e.g. `res/drawable-nodpi-v4/nawv_custom_icon.png`).
 */
object BinaryArscPatcher {

    private const val RES_TABLE_TYPE = 0x0002
    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_TABLE_PACKAGE_TYPE = 0x0200
    private const val RES_TABLE_TYPE_TYPE = 0x0201

    private const val STRING_POOL_UTF8_FLAG = 1 shl 8
    private const val TYPE_STRING = 0x03

    private const val TYPE_FLAG_SPARSE = 0x01
    private const val TYPE_FLAG_OFFSET16 = 0x02

    private const val ENTRY_FLAG_COMPLEX = 0x0001
    private const val ENTRY_FLAG_COMPACT = 0x0008

    private const val NO_ENTRY_32 = -1
    private const val NO_ENTRY_16 = 0xFFFF

    data class Result(
        val bytes: ByteArray,
        val packageNamePatched: Boolean,
        val iconEntriesRedirected: Int
    ) {
        val changed: Boolean get() = packageNamePatched || iconEntriesRedirected > 0
    }

    fun patch(
        arsc: ByteArray,
        newPackageName: String? = null,
        iconResIds: Set<Int> = emptySet(),
        customIconZipPath: String? = null
    ): Result {
        if (arsc.size < 12) {
            return Result(arsc, packageNamePatched = false, iconEntriesRedirected = 0)
        }
        val inBuf = ByteBuffer.wrap(arsc).order(ByteOrder.LITTLE_ENDIAN)
        val tableType = inBuf.getShort(0).toInt() and 0xFFFF
        val tableHeaderSize = inBuf.getShort(2).toInt() and 0xFFFF
        val tableChunkSize = inBuf.getInt(4)
        if (tableType != RES_TABLE_TYPE || tableHeaderSize < 12 || tableChunkSize > arsc.size) {
            return Result(arsc, packageNamePatched = false, iconEntriesRedirected = 0)
        }

        val poolOffset = tableHeaderSize
        if (poolOffset + 28 > tableChunkSize) {
            return Result(arsc, packageNamePatched = false, iconEntriesRedirected = 0)
        }
        val poolType = inBuf.getShort(poolOffset).toInt() and 0xFFFF
        if (poolType != RES_STRING_POOL_TYPE) {
            return Result(arsc, packageNamePatched = false, iconEntriesRedirected = 0)
        }

        val poolHeaderSize = inBuf.getShort(poolOffset + 2).toInt() and 0xFFFF
        val poolChunkSize = inBuf.getInt(poolOffset + 4)
        val stringCount = inBuf.getInt(poolOffset + 8)
        val styleCount = inBuf.getInt(poolOffset + 12)
        val poolFlags = inBuf.getInt(poolOffset + 16)
        val stringsStart = inBuf.getInt(poolOffset + 20)
        val stylesStart = inBuf.getInt(poolOffset + 24)
        val isUtf8 = (poolFlags and STRING_POOL_UTF8_FLAG) != 0
        val poolEnd = poolOffset + poolChunkSize
        if (poolEnd > tableChunkSize || stringCount < 0 || styleCount < 0) {
            return Result(arsc, packageNamePatched = false, iconEntriesRedirected = 0)
        }

        val targetIconPath = customIconZipPath?.trim()?.takeIf { it.isNotEmpty() && iconResIds.isNotEmpty() }
        val targetPkg = newPackageName?.trim()?.takeIf { it.isNotEmpty() && it.length <= 127 }

        if (targetIconPath == null && targetPkg == null) {
            return Result(arsc, packageNamePatched = false, iconEntriesRedirected = 0)
        }

        // Work on a mutable copy of the chunks after the global string pool.
        val tail = arsc.copyOfRange(poolEnd, tableChunkSize)
        val tailBuf = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)

        var packageNamePatched = false
        var iconEntriesRedirected = 0

        // We only append to the global string pool if we actually redirect at least one icon entry.
        val newIconStringIdx = stringCount

        var pkgPos = 0
        while (pkgPos + 8 <= tail.size) {
            val chunkType = tailBuf.getShort(pkgPos).toInt() and 0xFFFF
            val pkgHeaderSize = tailBuf.getShort(pkgPos + 2).toInt() and 0xFFFF
            val pkgChunkSize = tailBuf.getInt(pkgPos + 4)
            if (pkgChunkSize < 8 || pkgPos + pkgChunkSize > tail.size) break

            if (chunkType == RES_TABLE_PACKAGE_TYPE && pkgHeaderSize >= 268) {
                val pkgId = tailBuf.getInt(pkgPos + 8)
                // Only patch package name on the main app package (0x7f).
                if (targetPkg != null && pkgId == 0x7f) {
                    val pkgNameFieldStart = pkgPos + 12
                    val encoded = targetPkg.toByteArray(StandardCharsets.UTF_16LE)
                    // Clear full 256-byte (128 UTF-16LE chars) fixed slot, then write new name.
                    for (i in 0 until 256) {
                        tail[pkgNameFieldStart + i] = 0
                    }
                    System.arraycopy(encoded, 0, tail, pkgNameFieldStart, minOf(encoded.size, 254))
                    packageNamePatched = true
                }

                if (targetIconPath != null) {
                    iconEntriesRedirected += redirectIconsInPackage(
                        tail = tail,
                        tailBuf = tailBuf,
                        pkgPos = pkgPos,
                        pkgHeaderSize = pkgHeaderSize,
                        pkgChunkSize = pkgChunkSize,
                        pkgId = pkgId,
                        iconResIds = iconResIds,
                        newIconStringIdx = newIconStringIdx
                    )
                }
            }
            pkgPos += pkgChunkSize
        }

        if (!packageNamePatched && iconEntriesRedirected == 0) {
            return Result(arsc, packageNamePatched = false, iconEntriesRedirected = 0)
        }

        val finalPool = if (iconEntriesRedirected > 0 && targetIconPath != null) {
            appendStringToPool(
                arsc = arsc,
                poolOffset = poolOffset,
                poolHeaderSize = poolHeaderSize,
                poolEnd = poolEnd,
                stringCount = stringCount,
                styleCount = styleCount,
                poolFlags = poolFlags,
                stringsStart = stringsStart,
                stylesStart = stylesStart,
                isUtf8 = isUtf8,
                newString = targetIconPath
            )
        } else {
            arsc.copyOfRange(poolOffset, poolEnd)
        }

        val newTotalSize = tableHeaderSize + finalPool.size + tail.size
        val outBuf = ByteBuffer.allocate(newTotalSize).order(ByteOrder.LITTLE_ENDIAN)
        outBuf.put(arsc, 0, tableHeaderSize)
        outBuf.putInt(4, newTotalSize)
        outBuf.put(finalPool)
        outBuf.put(tail)

        return Result(
            bytes = outBuf.array(),
            packageNamePatched = packageNamePatched,
            iconEntriesRedirected = iconEntriesRedirected
        )
    }

    private fun redirectIconsInPackage(
        tail: ByteArray,
        tailBuf: ByteBuffer,
        pkgPos: Int,
        pkgHeaderSize: Int,
        pkgChunkSize: Int,
        pkgId: Int,
        iconResIds: Set<Int>,
        newIconStringIdx: Int
    ): Int {
        var redirected = 0
        var subPos = pkgPos + pkgHeaderSize
        val pkgEnd = pkgPos + pkgChunkSize
        while (subPos + 8 <= pkgEnd) {
            val subType = tailBuf.getShort(subPos).toInt() and 0xFFFF
            val subHeaderSize = tailBuf.getShort(subPos + 2).toInt() and 0xFFFF
            val subChunkSize = tailBuf.getInt(subPos + 4)
            if (subChunkSize < 8 || subPos + subChunkSize > pkgEnd) break

            if (subType == RES_TABLE_TYPE_TYPE && subHeaderSize >= 20) {
                val typeId = tail[subPos + 8].toInt() and 0xFF
                val flags = tail[subPos + 9].toInt() and 0xFF
                val entryCount = tailBuf.getInt(subPos + 12)
                val entriesStart = tailBuf.getInt(subPos + 16)
                val resPrefix = (pkgId shl 24) or (typeId shl 16)

                val isSparse = (flags and TYPE_FLAG_SPARSE) != 0
                val isOffset16 = (flags and TYPE_FLAG_OFFSET16) != 0
                val offsetsBase = subPos + subHeaderSize
                val dataBase = subPos + entriesStart
                val chunkEnd = subPos + subChunkSize

                if (isSparse) {
                    for (i in 0 until entryCount) {
                        val recPos = offsetsBase + i * 4
                        if (recPos + 4 > dataBase || recPos + 4 > chunkEnd) break
                        val entryIdx = tailBuf.getShort(recPos).toInt() and 0xFFFF
                        val scaledOff = tailBuf.getShort(recPos + 2).toInt() and 0xFFFF
                        val resId = resPrefix or entryIdx
                        if (resId !in iconResIds || scaledOff == NO_ENTRY_16) continue
                        val entryPos = dataBase + scaledOff * 4
                        if (overwriteEntryAsString(tail, tailBuf, entryPos, chunkEnd, newIconStringIdx)) {
                            redirected++
                        }
                    }
                } else {
                    for (entryIdx in 0 until entryCount) {
                        val resId = resPrefix or entryIdx
                        if (resId !in iconResIds) continue
                        val entryPos = if (isOffset16) {
                            val offPos = offsetsBase + entryIdx * 2
                            if (offPos + 2 > dataBase || offPos + 2 > chunkEnd) continue
                            val raw = tailBuf.getShort(offPos).toInt() and 0xFFFF
                            if (raw == NO_ENTRY_16) continue
                            dataBase + raw * 4
                        } else {
                            val offPos = offsetsBase + entryIdx * 4
                            if (offPos + 4 > dataBase || offPos + 4 > chunkEnd) continue
                            val raw = tailBuf.getInt(offPos)
                            if (raw == NO_ENTRY_32) continue
                            dataBase + raw
                        }
                        if (overwriteEntryAsString(tail, tailBuf, entryPos, chunkEnd, newIconStringIdx)) {
                            redirected++
                        }
                    }
                }
            }
            subPos += subChunkSize
        }
        return redirected
    }

    private fun overwriteEntryAsString(
        tail: ByteArray,
        buf: ByteBuffer,
        entryPos: Int,
        chunkEnd: Int,
        stringIdx: Int
    ): Boolean {
        if (entryPos < 0 || entryPos + 8 > chunkEnd) return false
        val entrySizeOrKey = buf.getShort(entryPos).toInt() and 0xFFFF
        val entryFlags = buf.getShort(entryPos + 2).toInt() and 0xFFFF
        // Skip complex/bag entries; compact entries (API 35+) pack value directly in bytes 4..7.
        if ((entryFlags and ENTRY_FLAG_COMPLEX) != 0) return false
        if ((entryFlags and ENTRY_FLAG_COMPACT) != 0) {
            val dataType = (entryFlags ushr 8) and 0xFF
            if (dataType == TYPE_STRING || dataType == 0x01 || dataType == 0x00) {
                val updatedFlags = (entryFlags and 0x00FF) or (TYPE_STRING shl 8)
                buf.putShort(entryPos + 2, updatedFlags.toShort())
                buf.putInt(entryPos + 4, stringIdx)
                return true
            }
            return false
        }
        val valuePos = entryPos + entrySizeOrKey
        if (entrySizeOrKey < 8 || valuePos + 8 > chunkEnd) return false
        val valSize = buf.getShort(valuePos).toInt() and 0xFFFF
        if (valSize < 8) return false
        buf.putShort(valuePos, 8.toShort())
        tail[valuePos + 2] = 0
        tail[valuePos + 3] = TYPE_STRING.toByte()
        buf.putInt(valuePos + 4, stringIdx)
        return true
    }

    private fun appendStringToPool(
        arsc: ByteArray,
        poolOffset: Int,
        poolHeaderSize: Int,
        poolEnd: Int,
        stringCount: Int,
        styleCount: Int,
        poolFlags: Int,
        stringsStart: Int,
        stylesStart: Int,
        isUtf8: Boolean,
        newString: String
    ): ByteArray {
        val stringOffsetsPos = poolOffset + poolHeaderSize
        val stringsDataStart = poolOffset + stringsStart
        val stringsDataEnd = if (styleCount > 0 && stylesStart > 0) poolOffset + stylesStart else poolEnd
        val styleOffsetsBytes = if (styleCount > 0) {
            arsc.copyOfRange(stringOffsetsPos + stringCount * 4, stringOffsetsPos + (stringCount + styleCount) * 4)
        } else {
            ByteArray(0)
        }
        val styleBytes = if (stringsDataEnd < poolEnd) arsc.copyOfRange(stringsDataEnd, poolEnd) else ByteArray(0)

        val inBuf = ByteBuffer.wrap(arsc).order(ByteOrder.LITTLE_ENDIAN)
        val strings = ArrayList<String>(stringCount + 1)
        for (i in 0 until stringCount) {
            val rel = inBuf.getInt(stringOffsetsPos + i * 4)
            val abs = stringsDataStart + rel
            if (abs < 0 || abs >= stringsDataEnd) {
                strings.add("")
                continue
            }
            strings.add(
                if (isUtf8) BinaryAxmlPatcher.readUtf8String(arsc, abs)
                else BinaryAxmlPatcher.readUtf16String(arsc, abs)
            )
        }
        strings.add(newString)

        return BinaryAxmlPatcher.rebuildStringPool(
            originalHeader = arsc.copyOfRange(poolOffset, poolOffset + poolHeaderSize),
            poolFlags = poolFlags and 1.inv(),
            isUtf8 = isUtf8,
            strings = strings,
            styleCount = styleCount,
            styleOffsetsBytes = styleOffsetsBytes,
            styleBytes = styleBytes
        )
    }
}
