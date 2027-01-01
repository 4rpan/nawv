package nawv.signing

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Surgical binary AndroidManifest.xml (AXML) patcher.
 *
 * Unlike blind string-pool replacement, this patcher:
 * - Appends new strings at the end of the string pool so `RES_XML_RESOURCE_MAP_TYPE`
 *   indices (0..resMapCount-1) and existing styled strings remain untouched.
 * - Updates `<manifest>` `package`, `android:versionName`, and `android:versionCode`
 *   explicitly by resource ID / attribute name.
 * - Updates `<application>` `android:label` (even when it is currently a `@string/`
 *   `TYPE_REFERENCE`), replacing it with a direct `TYPE_STRING` value.
 * - Expands relative component names (`.MainActivity` -> `orig.pkg.MainActivity`) before
 *   rewriting `package` so DEX class lookups keep working.
 * - Rewrites `<provider android:authorities>`, `<permission android:name>`,
 *   `<uses-permission android:name>`, and `android:taskAffinity` prefixes so cloned APKs
 *   can install alongside the original app without provider/permission conflicts.
 * - Collects all `android:icon` and `android:roundIcon` resource IDs so [BinaryArscPatcher]
 *   can redirect adaptive XML and legacy bitmap icons reliably.
 */
object BinaryAxmlPatcher {

    private const val AXML_MAGIC = 0x00080003
    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_XML_RESOURCE_MAP_TYPE = 0x0180
    private const val RES_XML_START_NAMESPACE_TYPE = 0x0100
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102
    private const val RES_XML_END_ELEMENT_TYPE = 0x0103

    private const val STRING_POOL_UTF8_FLAG = 1 shl 8

    private const val TYPE_NULL = 0x00
    private const val TYPE_REFERENCE = 0x01
    private const val TYPE_STRING = 0x03
    private const val TYPE_INT_DEC = 0x10
    private const val TYPE_INT_HEX = 0x11

    // Standard Android attribute resource IDs (android:*)
    private const val ATTR_LABEL = 0x01010001
    private const val ATTR_ICON = 0x01010002
    private const val ATTR_NAME = 0x01010003
    private const val ATTR_TASK_AFFINITY = 0x01010012
    private const val ATTR_AUTHORITIES = 0x01010018
    private const val ATTR_TARGET_ACTIVITY = 0x01010202
    private const val ATTR_VERSION_CODE = 0x0101021b
    private const val ATTR_VERSION_NAME = 0x0101021c
    private const val ATTR_ROUND_ICON = 0x0101052c

    private const val NO_INDEX = -1
    private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"

    data class Request(
        val newAppName: String? = null,
        val newPackageId: String? = null,
        val newVersionName: String? = null,
        val newVersionCode: Long? = null,
        val originalPackageIdHint: String? = null
    )

    data class Result(
        val bytes: ByteArray,
        val changed: Boolean,
        val originalPackageId: String,
        val iconResIds: Set<Int>,
        val appNamePatched: Boolean,
        val packageIdPatched: Boolean,
        val versionNamePatched: Boolean,
        val versionCodePatched: Boolean
    )

    private data class AttrRef(
        val offset: Int,
        val nsIdx: Int,
        val nameIdx: Int,
        val rawValueIdx: Int,
        val size: Int,
        val dataType: Int,
        val data: Int,
        val resId: Int,
        val name: String
    )

    fun extractIconResourceIds(axml: ByteArray): Set<Int> {
        val result = patch(axml, Request())
        return result.iconResIds
    }

    fun patch(axml: ByteArray, request: Request): Result {
        if (axml.size < 36) {
            return emptyResult(axml, request.originalPackageIdHint.orEmpty())
        }
        val inBuf = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN)
        if (inBuf.getInt(0) != AXML_MAGIC) {
            return emptyResult(axml, request.originalPackageIdHint.orEmpty())
        }

        val fileHeaderSize = inBuf.getShort(2).toInt() and 0xFFFF
        val poolOffset = fileHeaderSize
        if (poolOffset + 28 > axml.size) {
            return emptyResult(axml, request.originalPackageIdHint.orEmpty())
        }
        val poolType = inBuf.getShort(poolOffset).toInt() and 0xFFFF
        if (poolType != RES_STRING_POOL_TYPE) {
            return emptyResult(axml, request.originalPackageIdHint.orEmpty())
        }

        val poolHeaderSize = inBuf.getShort(poolOffset + 2).toInt() and 0xFFFF
        val poolChunkSize = inBuf.getInt(poolOffset + 4)
        val stringCount = inBuf.getInt(poolOffset + 8)
        val styleCount = inBuf.getInt(poolOffset + 12)
        val flags = inBuf.getInt(poolOffset + 16)
        val stringsStart = inBuf.getInt(poolOffset + 20)
        val stylesStart = inBuf.getInt(poolOffset + 24)
        val isUtf8 = (flags and STRING_POOL_UTF8_FLAG) != 0
        val poolEnd = poolOffset + poolChunkSize
        if (poolEnd > axml.size || stringCount < 0 || styleCount < 0) {
            return emptyResult(axml, request.originalPackageIdHint.orEmpty())
        }

        val stringOffsetsPos = poolOffset + poolHeaderSize
        val stringsDataStart = poolOffset + stringsStart
        val stringsDataEnd = if (styleCount > 0 && stylesStart > 0) poolOffset + stylesStart else poolEnd
        val styleBytes = if (stringsDataEnd < poolEnd) axml.copyOfRange(stringsDataEnd, poolEnd) else ByteArray(0)
        val styleOffsetsBytes = if (styleCount > 0) {
            axml.copyOfRange(stringOffsetsPos + stringCount * 4, stringOffsetsPos + (stringCount + styleCount) * 4)
        } else {
            ByteArray(0)
        }

        val strings = ArrayList<String>(stringCount + 16)
        for (i in 0 until stringCount) {
            val relOffset = inBuf.getInt(stringOffsetsPos + i * 4)
            val absOffset = stringsDataStart + relOffset
            if (absOffset < 0 || absOffset >= stringsDataEnd) {
                strings.add("")
                continue
            }
            strings.add(
                if (isUtf8) readUtf8String(axml, absOffset) else readUtf16String(axml, absOffset)
            )
        }

        val tail = axml.copyOfRange(poolEnd, axml.size)
        val tailBuf = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)

        // Read optional RES_XML_RESOURCE_MAP_TYPE chunk so we know exact attribute resIds.
        val resMapIds = readResourceMap(tail, tailBuf)
        val resMapCount = resMapIds.size

        // Find android namespace string index from START_NAMESPACE chunks or string pool.
        var androidNsIdx = findAndroidNamespaceIndex(tail, tailBuf, strings)
        val iconResIds = linkedSetOf<Int>()

        var originalPoolStringsAdded = false
        val unmappedStringCache = mutableMapOf<String, Int>()
        for (i in maxOf(resMapCount, styleCount) until strings.size) {
            unmappedStringCache.putIfAbsent(strings[i], i)
        }

        fun getOrAddString(value: String): Int {
            unmappedStringCache[value]?.let { return it }
            val idx = strings.size
            strings.add(value)
            unmappedStringCache[value] = idx
            originalPoolStringsAdded = true
            return idx
        }

        // Pass 1: discover originalPackageId, original app label refId, and all icon/roundIcon resIds.
        var origPkg = request.originalPackageIdHint?.trim().orEmpty()
        var origAppLabelRefId: Int? = null
        var pos = 0
        while (pos + 8 <= tail.size) {
            val type = tailBuf.getShort(pos).toInt() and 0xFFFF
            val chunkSize = tailBuf.getInt(pos + 4)
            if (chunkSize < 8 || pos + chunkSize > tail.size) break
            if (type == RES_XML_START_ELEMENT_TYPE && pos + 36 <= tail.size) {
                val tagName = strings.getOrNull(tailBuf.getInt(pos + 20)).orEmpty()
                val attrs = readAttributes(tail, tailBuf, pos, chunkSize, resMapIds, strings)
                when (tagName) {
                    "manifest" -> {
                        val pkgAttr = attrs.firstOrNull { it.name == "package" && it.nsIdx == NO_INDEX }
                            ?: attrs.firstOrNull { it.name == "package" }
                        if (pkgAttr != null) {
                            val valStr = readAttrString(pkgAttr, strings)
                            if (valStr.isNotBlank()) origPkg = valStr
                        }
                    }
                    "application" -> {
                        attrs.forEach { a ->
                            if ((a.resId == ATTR_ICON || a.resId == ATTR_ROUND_ICON ||
                                    a.name == "icon" || a.name == "roundIcon") &&
                                a.dataType == TYPE_REFERENCE && a.data != 0
                            ) {
                                iconResIds.add(a.data)
                            }
                            if ((a.resId == ATTR_LABEL || a.name == "label") &&
                                a.dataType == TYPE_REFERENCE && a.data != 0
                            ) {
                                origAppLabelRefId = a.data
                            }
                        }
                    }
                    "activity", "activity-alias", "service", "receiver", "provider" -> {
                        attrs.forEach { a ->
                            if ((a.resId == ATTR_ICON || a.resId == ATTR_ROUND_ICON ||
                                    a.name == "icon" || a.name == "roundIcon") &&
                                a.dataType == TYPE_REFERENCE && a.data != 0
                            ) {
                                iconResIds.add(a.data)
                            }
                        }
                    }
                }
            }
            pos += chunkSize
        }

        val targetPkg = request.newPackageId?.trim()?.takeIf { it.isNotEmpty() && it != origPkg }
        val targetAppName = request.newAppName?.trim()?.takeIf { it.isNotEmpty() }
        val targetVersionName = request.newVersionName?.trim()?.takeIf { it.isNotEmpty() }
        val targetVersionCode = request.newVersionCode?.takeIf { it > 0L }

        val needsAnyEdit = targetPkg != null || targetAppName != null ||
            targetVersionName != null || targetVersionCode != null
        if (!needsAnyEdit) {
            return Result(
                bytes = axml,
                changed = false,
                originalPackageId = origPkg,
                iconResIds = iconResIds,
                appNamePatched = false,
                packageIdPatched = false,
                versionNamePatched = false,
                versionCodePatched = false
            )
        }

        var appNamePatched = false
        var packageIdPatched = false
        var versionNamePatched = false
        var versionCodePatched = false
        var tailMutated = false

        // Track chunks we need to rebuild (only when inserting missing attributes, e.g. android:label).
        val newTailOut = ByteArrayOutputStream(tail.size + 128)
        val elementStack = ArrayDeque<String>()

        pos = 0
        while (pos + 8 <= tail.size) {
            val type = tailBuf.getShort(pos).toInt() and 0xFFFF
            val chunkSize = tailBuf.getInt(pos + 4)
            if (chunkSize < 8 || pos + chunkSize > tail.size) {
                newTailOut.write(tail, pos, tail.size - pos)
                break
            }

            if (type == RES_XML_END_ELEMENT_TYPE) {
                if (elementStack.isNotEmpty()) elementStack.removeLast()
                newTailOut.write(tail, pos, chunkSize)
                pos += chunkSize
                continue
            }

            if (type != RES_XML_START_ELEMENT_TYPE || pos + 36 > tail.size) {
                newTailOut.write(tail, pos, chunkSize)
                pos += chunkSize
                continue
            }

            val chunkCopy = tail.copyOfRange(pos, pos + chunkSize)
            val chunkBuf = ByteBuffer.wrap(chunkCopy).order(ByteOrder.LITTLE_ENDIAN)
            val tagName = strings.getOrNull(chunkBuf.getInt(20)).orEmpty()
            elementStack.addLast(tagName)
            val attrs = readAttributes(chunkCopy, chunkBuf, 0, chunkSize, resMapIds, strings)
            var extraAttrToInsert: ByteArray? = null

            when (tagName) {
                "manifest" -> {
                    if (targetPkg != null && origPkg.isNotBlank()) {
                        val pkgAttr = attrs.firstOrNull { it.name == "package" && it.nsIdx == NO_INDEX }
                            ?: attrs.firstOrNull { it.name == "package" }
                        if (pkgAttr != null) {
                            val newIdx = getOrAddString(targetPkg)
                            writeStringAttr(chunkBuf, pkgAttr.offset, newIdx)
                            packageIdPatched = true
                            tailMutated = true
                        }
                    }
                    if (targetVersionName != null) {
                        val verNameAttr = attrs.firstOrNull {
                            it.resId == ATTR_VERSION_NAME || it.name == "versionName"
                        }
                        if (verNameAttr != null) {
                            val newIdx = getOrAddString(targetVersionName)
                            writeStringAttr(chunkBuf, verNameAttr.offset, newIdx)
                            versionNamePatched = true
                            tailMutated = true
                        }
                    }
                    if (targetVersionCode != null) {
                        val verCodeAttr = attrs.firstOrNull {
                            it.resId == ATTR_VERSION_CODE || it.name == "versionCode"
                        }
                        if (verCodeAttr != null &&
                            (verCodeAttr.dataType == TYPE_INT_DEC ||
                                verCodeAttr.dataType == TYPE_INT_HEX ||
                                verCodeAttr.dataType == TYPE_NULL)
                        ) {
                            chunkBuf.putInt(verCodeAttr.offset + 8, NO_INDEX) // rawValue = none
                            chunkBuf.put(verCodeAttr.offset + 15, TYPE_INT_DEC.toByte())
                            chunkBuf.putInt(verCodeAttr.offset + 16, targetVersionCode.toInt())
                            versionCodePatched = true
                            tailMutated = true
                        }
                    }
                }

                "application" -> {
                    if (targetAppName != null) {
                        val labelAttr = attrs.firstOrNull {
                            it.resId == ATTR_LABEL || it.name == "label"
                        }
                        if (labelAttr != null) {
                            val newIdx = getOrAddString(targetAppName)
                            writeStringAttr(chunkBuf, labelAttr.offset, newIdx)
                            appNamePatched = true
                            tailMutated = true
                        } else if (androidNsIdx >= 0) {
                            val labelNameIdx = resMapIds.indexOf(ATTR_LABEL).takeIf { it >= 0 }
                            if (labelNameIdx != null) {
                                val newIdx = getOrAddString(targetAppName)
                                extraAttrToInsert = buildStringAttrBytes(androidNsIdx, labelNameIdx, newIdx)
                                appNamePatched = true
                                tailMutated = true
                            }
                        }
                    }
                    if (targetPkg != null && origPkg.isNotBlank()) {
                        attrs.forEach { a ->
                            if (a.resId == ATTR_NAME || a.name == "name") {
                                val current = readAttrString(a, strings)
                                val expanded = expandRelativeClassName(current, origPkg)
                                if (expanded != null && expanded != current) {
                                    writeStringAttr(chunkBuf, a.offset, getOrAddString(expanded))
                                    tailMutated = true
                                }
                            } else if (a.resId == ATTR_TASK_AFFINITY || a.name == "taskAffinity") {
                                val current = readAttrString(a, strings)
                                val replaced = replacePkgPrefix(current, origPkg, targetPkg)
                                if (replaced != null && replaced != current) {
                                    writeStringAttr(chunkBuf, a.offset, getOrAddString(replaced))
                                    tailMutated = true
                                }
                            }
                        }
                    }
                }

                "activity", "activity-alias", "service", "receiver", "provider", "instrumentation" -> {
                    if (targetPkg != null && origPkg.isNotBlank()) {
                        attrs.forEach { a ->
                            when {
                                a.resId == ATTR_NAME || a.name == "name" ||
                                    a.resId == ATTR_TARGET_ACTIVITY || a.name == "targetActivity" -> {
                                    val current = readAttrString(a, strings)
                                    val expanded = expandRelativeClassName(current, origPkg)
                                    if (expanded != null && expanded != current) {
                                        writeStringAttr(chunkBuf, a.offset, getOrAddString(expanded))
                                        tailMutated = true
                                    }
                                }
                                a.resId == ATTR_AUTHORITIES || a.name == "authorities" -> {
                                    val current = readAttrString(a, strings)
                                    if (current.isNotBlank()) {
                                        val updated = current.split(';').joinToString(";") { part ->
                                            val trimmedPart = part.trim()
                                            replacePkgPrefix(trimmedPart, origPkg, targetPkg) ?: trimmedPart
                                        }
                                        if (updated != current) {
                                            writeStringAttr(chunkBuf, a.offset, getOrAddString(updated))
                                            tailMutated = true
                                        }
                                    }
                                }
                                a.resId == ATTR_TASK_AFFINITY || a.name == "taskAffinity" -> {
                                    val current = readAttrString(a, strings)
                                    val replaced = replacePkgPrefix(current, origPkg, targetPkg)
                                    if (replaced != null && replaced != current) {
                                        writeStringAttr(chunkBuf, a.offset, getOrAddString(replaced))
                                        tailMutated = true
                                    }
                                }
                            }
                        }
                    }
                    if (targetAppName != null && (tagName == "activity" || tagName == "activity-alias")) {
                        val labelAttr = attrs.firstOrNull { it.resId == ATTR_LABEL || it.name == "label" }
                        if (labelAttr != null &&
                            origAppLabelRefId != null &&
                            labelAttr.dataType == TYPE_REFERENCE &&
                            labelAttr.data == origAppLabelRefId
                        ) {
                            writeStringAttr(chunkBuf, labelAttr.offset, getOrAddString(targetAppName))
                            appNamePatched = true
                            tailMutated = true
                        }
                    }
                }

                "permission", "uses-permission", "uses-permission-sdk-23", "permission-tree", "permission-group" -> {
                    if (targetPkg != null && origPkg.isNotBlank()) {
                        val nameAttr = attrs.firstOrNull { it.resId == ATTR_NAME || it.name == "name" }
                        if (nameAttr != null) {
                            val current = readAttrString(nameAttr, strings)
                            val replaced = replacePkgPrefix(current, origPkg, targetPkg)
                            if (replaced != null && replaced != current) {
                                writeStringAttr(chunkBuf, nameAttr.offset, getOrAddString(replaced))
                                tailMutated = true
                            }
                        }
                    }
                }
            }

            if (extraAttrToInsert != null) {
                newTailOut.write(insertAttributeIntoStartElement(chunkCopy, extraAttrToInsert, resMapIds))
            } else {
                newTailOut.write(chunkCopy)
            }
            pos += chunkSize
        }

        if (!tailMutated && !originalPoolStringsAdded) {
            return Result(
                bytes = axml,
                changed = false,
                originalPackageId = origPkg,
                iconResIds = iconResIds,
                appNamePatched = false,
                packageIdPatched = false,
                versionNamePatched = false,
                versionCodePatched = false
            )
        }

        val finalTailBytes = newTailOut.toByteArray()
        val finalPoolFlags = if (originalPoolStringsAdded) flags and 1.inv() else flags
        val rebuiltPool = rebuildStringPool(
            originalHeader = axml.copyOfRange(poolOffset, poolOffset + poolHeaderSize),
            poolFlags = finalPoolFlags,
            isUtf8 = isUtf8,
            strings = strings,
            styleCount = styleCount,
            styleOffsetsBytes = styleOffsetsBytes,
            styleBytes = styleBytes
        )

        val newTotalSize = fileHeaderSize + rebuiltPool.size + finalTailBytes.size
        val outBuf = ByteBuffer.allocate(newTotalSize).order(ByteOrder.LITTLE_ENDIAN)
        outBuf.put(axml, 0, fileHeaderSize)
        outBuf.putInt(4, newTotalSize)
        outBuf.put(rebuiltPool)
        outBuf.put(finalTailBytes)

        return Result(
            bytes = outBuf.array(),
            changed = true,
            originalPackageId = origPkg,
            iconResIds = iconResIds,
            appNamePatched = appNamePatched,
            packageIdPatched = packageIdPatched,
            versionNamePatched = versionNamePatched,
            versionCodePatched = versionCodePatched
        )
    }

    private fun emptyResult(axml: ByteArray, hint: String) = Result(
        bytes = axml,
        changed = false,
        originalPackageId = hint,
        iconResIds = emptySet(),
        appNamePatched = false,
        packageIdPatched = false,
        versionNamePatched = false,
        versionCodePatched = false
    )

    private fun readResourceMap(tail: ByteArray, buf: ByteBuffer): IntArray {
        var pos = 0
        while (pos + 8 <= tail.size) {
            val type = buf.getShort(pos).toInt() and 0xFFFF
            val headerSize = buf.getShort(pos + 2).toInt() and 0xFFFF
            val chunkSize = buf.getInt(pos + 4)
            if (chunkSize < 8 || pos + chunkSize > tail.size) break
            if (type == RES_XML_RESOURCE_MAP_TYPE) {
                val count = ((chunkSize - headerSize) / 4).coerceAtLeast(0)
                return IntArray(count) { i -> buf.getInt(pos + headerSize + i * 4) }
            }
            pos += chunkSize
        }
        return IntArray(0)
    }

    private fun findAndroidNamespaceIndex(
        tail: ByteArray,
        buf: ByteBuffer,
        strings: List<String>
    ): Int {
        var pos = 0
        while (pos + 24 <= tail.size) {
            val type = buf.getShort(pos).toInt() and 0xFFFF
            val chunkSize = buf.getInt(pos + 4)
            if (chunkSize < 8 || pos + chunkSize > tail.size) break
            if (type == RES_XML_START_NAMESPACE_TYPE) {
                val uriIdx = buf.getInt(pos + 20)
                if (strings.getOrNull(uriIdx) == ANDROID_NAMESPACE) return uriIdx
            }
            pos += chunkSize
        }
        return strings.indexOf(ANDROID_NAMESPACE)
    }

    private fun readAttributes(
        data: ByteArray,
        buf: ByteBuffer,
        elemPos: Int,
        chunkSize: Int,
        resMapIds: IntArray,
        strings: List<String>
    ): List<AttrRef> {
        val attrStart = buf.getShort(elemPos + 24).toInt() and 0xFFFF
        val attrSize = buf.getShort(elemPos + 26).toInt() and 0xFFFF
        val attrCount = buf.getShort(elemPos + 28).toInt() and 0xFFFF
        if (attrSize < 20 || attrCount <= 0) return emptyList()
        val attrsBase = elemPos + 16 + attrStart
        val list = ArrayList<AttrRef>(attrCount)
        for (i in 0 until attrCount) {
            val aPos = attrsBase + i * attrSize
            if (aPos + 20 > elemPos + chunkSize) break
            val nsIdx = buf.getInt(aPos)
            val nameIdx = buf.getInt(aPos + 4)
            val rawValueIdx = buf.getInt(aPos + 8)
            val valSize = buf.getShort(aPos + 12).toInt() and 0xFFFF
            val dataType = data[aPos + 15].toInt() and 0xFF
            val dataVal = buf.getInt(aPos + 16)
            val resId = if (nameIdx in resMapIds.indices) resMapIds[nameIdx] else 0
            list.add(
                AttrRef(
                    offset = aPos,
                    nsIdx = nsIdx,
                    nameIdx = nameIdx,
                    rawValueIdx = rawValueIdx,
                    size = valSize,
                    dataType = dataType,
                    data = dataVal,
                    resId = resId,
                    name = strings.getOrNull(nameIdx).orEmpty()
                )
            )
        }
        return list
    }

    private fun readAttrString(attr: AttrRef, strings: List<String>): String {
        if (attr.dataType == TYPE_STRING && attr.data in strings.indices) {
            return strings[attr.data]
        }
        if (attr.rawValueIdx in strings.indices) {
            return strings[attr.rawValueIdx]
        }
        return ""
    }

    private fun writeStringAttr(buf: ByteBuffer, attrOffset: Int, stringIndex: Int) {
        buf.putInt(attrOffset + 8, stringIndex) // rawValue
        buf.putShort(attrOffset + 12, 8.toShort()) // typedValue.size
        buf.put(attrOffset + 14, 0.toByte()) // typedValue.res0
        buf.put(attrOffset + 15, TYPE_STRING.toByte()) // typedValue.dataType
        buf.putInt(attrOffset + 16, stringIndex) // typedValue.data
    }

    private fun buildStringAttrBytes(nsIdx: Int, nameIdx: Int, stringIdx: Int): ByteArray {
        val buf = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0, nsIdx)
        buf.putInt(4, nameIdx)
        buf.putInt(8, stringIdx)
        buf.putShort(12, 8.toShort())
        buf.put(14, 0.toByte())
        buf.put(15, TYPE_STRING.toByte())
        buf.putInt(16, stringIdx)
        return buf.array()
    }

    private fun insertAttributeIntoStartElement(
        chunk: ByteArray,
        newAttr: ByteArray,
        resMapIds: IntArray
    ): ByteArray {
        val inBuf = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN)
        val attrStart = inBuf.getShort(24).toInt() and 0xFFFF
        val attrSize = inBuf.getShort(26).toInt() and 0xFFFF
        val attrCount = inBuf.getShort(28).toInt() and 0xFFFF
        val attrsBase = 16 + attrStart
        val newAttrBuf = ByteBuffer.wrap(newAttr).order(ByteOrder.LITTLE_ENDIAN)
        val newNameIdx = newAttrBuf.getInt(4)
        val newResId = if (newNameIdx in resMapIds.indices) resMapIds[newNameIdx] else Int.MAX_VALUE

        // Keep android:* attributes sorted by resource ID so AssetManager binary lookup succeeds.
        var insertAt = attrCount
        for (i in 0 until attrCount) {
            val existingNameIdx = inBuf.getInt(attrsBase + i * attrSize + 4)
            val existingResId = if (existingNameIdx in resMapIds.indices) resMapIds[existingNameIdx] else Int.MAX_VALUE
            if (existingResId > newResId) {
                insertAt = i
                break
            }
        }

        val insertByteOffset = attrsBase + insertAt * attrSize
        val out = ByteArray(chunk.size + newAttr.size)
        System.arraycopy(chunk, 0, out, 0, insertByteOffset)
        System.arraycopy(newAttr, 0, out, insertByteOffset, newAttr.size)
        System.arraycopy(chunk, insertByteOffset, out, insertByteOffset + newAttr.size, chunk.size - insertByteOffset)

        val outBuf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        outBuf.putInt(4, out.size)
        outBuf.putShort(28, (attrCount + 1).toShort())
        return out
    }

    private fun expandRelativeClassName(rawName: String, origPkg: String): String? {
        val trimmed = rawName.trim()
        if (trimmed.isEmpty()) return null
        return when {
            trimmed.startsWith(".") -> "$origPkg$trimmed"
            !trimmed.contains('.') -> "$origPkg.$trimmed"
            else -> null
        }
    }

    private fun replacePkgPrefix(value: String, origPkg: String, newPkg: String): String? {
        if (value == origPkg) return newPkg
        if (value.startsWith("$origPkg.")) return newPkg + value.substring(origPkg.length)
        return null
    }

    internal fun rebuildStringPool(
        originalHeader: ByteArray,
        poolFlags: Int,
        isUtf8: Boolean,
        strings: List<String>,
        styleCount: Int,
        styleOffsetsBytes: ByteArray,
        styleBytes: ByteArray
    ): ByteArray {
        val stringDataOut = ByteArrayOutputStream()
        val offsets = IntArray(strings.size)
        for (i in strings.indices) {
            offsets[i] = stringDataOut.size()
            if (isUtf8) {
                writeUtf8String(stringDataOut, strings[i])
            } else {
                writeUtf16String(stringDataOut, strings[i])
            }
        }
        while (stringDataOut.size() % 4 != 0) {
            stringDataOut.write(0)
        }
        val stringDataBytes = stringDataOut.toByteArray()

        val headerSize = originalHeader.size
        val newStringsStart = headerSize + (strings.size + styleCount) * 4
        val newStylesStart = if (styleCount > 0) newStringsStart + stringDataBytes.size else 0
        val newChunkSize = newStringsStart + stringDataBytes.size + styleBytes.size

        val outBuf = ByteBuffer.allocate(newChunkSize).order(ByteOrder.LITTLE_ENDIAN)
        outBuf.put(originalHeader)
        outBuf.putInt(4, newChunkSize)
        outBuf.putInt(8, strings.size)
        outBuf.putInt(12, styleCount)
        outBuf.putInt(16, poolFlags)
        outBuf.putInt(20, newStringsStart)
        outBuf.putInt(24, newStylesStart)
        for (off in offsets) {
            outBuf.putInt(off)
        }
        if (styleOffsetsBytes.isNotEmpty()) {
            outBuf.put(styleOffsetsBytes)
        }
        outBuf.put(stringDataBytes)
        if (styleBytes.isNotEmpty()) {
            outBuf.put(styleBytes)
        }
        return outBuf.array()
    }

    internal fun readUtf16String(data: ByteArray, offset: Int): String {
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

    internal fun writeUtf16String(out: ByteArrayOutputStream, value: String) {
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

    internal fun readUtf8String(data: ByteArray, offset: Int): String {
        var pos = offset
        val u16 = data[pos++].toInt() and 0xFF
        if ((u16 and 0x80) != 0) pos++
        var byteLen = data[pos++].toInt() and 0xFF
        if ((byteLen and 0x80) != 0) {
            byteLen = ((byteLen and 0x7F) shl 8) or (data[pos++].toInt() and 0xFF)
        }
        return String(data, pos, byteLen, StandardCharsets.UTF_8)
    }

    internal fun writeUtf8String(out: ByteArrayOutputStream, value: String) {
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
}
