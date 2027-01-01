package nawv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.android.apksig.ApkVerifier
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import nawv.data.model.GitHubActionsUrlTarget
import nawv.data.model.GitHubPatTokenType
import nawv.data.model.GitHubRepoRef
import nawv.signing.ApkSignManager
import nawv.signing.BinaryArscPatcher
import nawv.signing.BinaryAxmlPatcher
import nawv.signing.ByoApkPatchConfig
import nawv.signing.ByoApkPatcher
import nawv.ui.GitHubReleaseClient
import nawv.ui.ZipCentralDirectoryScanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BinaryPatcherAndArtifactsTest {

    @Test
    fun `parses GitHub Actions URLs and artifact JSON filtering expired entries`() {
        val runUrl = "https://github.com/acme/demo-app/actions/runs/123456789"
        val parsedRun = GitHubActionsUrlTarget.parse(runUrl)
        assertNotNull(parsedRun)
        assertEquals("acme", parsedRun?.owner)
        assertEquals("demo-app", parsedRun?.repo)
        assertEquals(123456789L, parsedRun?.workflowRunId)
        assertNull(parsedRun?.artifactId)

        val artUrl = "https://github.com/acme/demo-app/actions/runs/123456789/artifacts/987654"
        val parsedArt = GitHubActionsUrlTarget.parse(artUrl)
        assertNotNull(parsedArt)
        assertEquals(987654L, parsedArt?.artifactId)
        assertEquals(
            "https://api.github.com/repos/acme/demo-app/actions/artifacts/987654/zip",
            parsedArt?.apiArtifactZipUrl
        )

        val apiUrl = "https://api.github.com/repos/acme/demo-app/actions/artifacts/555/zip"
        val parsedApi = GitHubActionsUrlTarget.parse(apiUrl)
        assertNotNull(parsedApi)
        assertTrue(parsedApi!!.isApiZipUrl)
        assertEquals(555L, parsedApi.artifactId)

        val fineUrl = GitHubPatTokenType.FINE_GRAINED.createUrl
        assertTrue(fineUrl.contains("expires_in=365"))
        assertTrue(fineUrl.contains("contents=read"))
        assertTrue(fineUrl.contains("actions=read"))

        val json = """
            {
              "total_count": 3,
              "artifacts": [
                {
                  "id": 1,
                  "name": "app-arm64-v8a-debug",
                  "size_in_bytes": 1024000,
                  "expired": false,
                  "created_at": "2026-12-30T10:00:00Z",
                  "archive_download_url": "https://api.github.com/repos/acme/demo-app/actions/artifacts/1/zip",
                  "workflow_run": { "id": 100, "head_branch": "main", "head_sha": "abcdef1234567" }
                },
                {
                  "id": 2,
                  "name": "app-armeabi-v7a-debug",
                  "size_in_bytes": 900000,
                  "expired": false,
                  "created_at": "2026-12-30T10:00:00Z",
                  "archive_download_url": "https://api.github.com/repos/acme/demo-app/actions/artifacts/2/zip",
                  "workflow_run": { "id": 100, "head_branch": "main", "head_sha": "abcdef1234567" }
                },
                {
                  "id": 3,
                  "name": "old-expired-build",
                  "size_in_bytes": 800000,
                  "expired": true,
                  "created_at": "2026-11-01T10:00:00Z",
                  "archive_download_url": "https://api.github.com/repos/acme/demo-app/actions/artifacts/3/zip",
                  "workflow_run": { "id": 90, "head_branch": "main", "head_sha": "1111111222222" }
                }
              ]
            }
        """.trimIndent()
        val parsed = GitHubReleaseClient.parseArtifactsJson(GitHubRepoRef("acme", "demo-app"), json)
        assertEquals(2, parsed.artifacts.size)
        assertTrue(parsed.artifacts.none { it.expired })

        val resolved = GitHubReleaseClient.resolvePreferredArtifact(
            parsed.artifacts,
            supportedAbis = listOf("arm64-v8a")
        )
        assertFalse(resolved.isAmbiguous)
        assertEquals(1L, resolved.preferredArtifact?.id)

        // Two artifacts with no ABI hints -> ambiguous, opens chooser drawer.
        val ambiguous = listOf(
            parsed.artifacts[0].copy(name = "build-flavor-a"),
            parsed.artifacts[1].copy(name = "build-flavor-b")
        )
        val ambRes = GitHubReleaseClient.resolvePreferredArtifact(ambiguous, listOf("arm64-v8a"))
        assertTrue(ambRes.isAmbiguous)
        assertNull(ambRes.preferredArtifact)
    }

    @Test
    fun `lists APK entries from ZIP Central Directory and resolves ambiguity`() {
        val workDir = java.nio.file.Files.createTempDirectory("nawv_zip_list_").toFile()
        try {
            val zipFile = File(workDir, "artifact.zip")
            ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                zos.putNextEntry(ZipEntry("README.txt"))
                zos.write("notes".toByteArray())
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("build/app-arm64-v8a.apk"))
                zos.write(ByteArray(128))
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("build/app-x86_64.apk"))
                zos.write(ByteArray(64))
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("__MACOSX/._app-arm64-v8a.apk"))
                zos.write(ByteArray(16))
                zos.closeEntry()
            }

            val entries = ZipCentralDirectoryScanner.listApkEntries(zipFile)
            assertEquals(2, entries.size)
            assertEquals("app-arm64-v8a.apk", entries[0].leafName)
            assertEquals(128L, entries[0].uncompressedSizeBytes)

            val match = GitHubReleaseClient.resolvePreferredZipEntry(entries, listOf("arm64-v8a"))
            assertFalse(match.isAmbiguous)
            assertEquals("app-arm64-v8a.apk", match.preferredEntry?.leafName)
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun `BinaryAxmlPatcher and BinaryArscPatcher rewrite label, pkg, version, icon and align resources_arsc`() =
        runBlocking {
            val origPkg = "com.orig.sample"
            val newPkg = "com.patched.clone"
            val iconResId = 0x7f0e0000
            val labelResId = 0x7f100001
            val roundIconResId = 0x7f0e0001

            val axml = buildSyntheticAxml(
                origPkg = origPkg,
                labelResId = labelResId,
                iconResId = iconResId,
                roundIconResId = roundIconResId
            )
            val axmlResult = BinaryAxmlPatcher.patch(
                axml = axml,
                request = BinaryAxmlPatcher.Request(
                    newAppName = "Cloned App",
                    newPackageId = newPkg,
                    newVersionName = "2.5.0",
                    newVersionCode = 42L,
                    originalPackageIdHint = origPkg
                )
            )
            assertTrue(axmlResult.packageIdPatched)
            assertTrue(axmlResult.appNamePatched)
            assertTrue(axmlResult.versionNamePatched)
            assertTrue(axmlResult.versionCodePatched)
            assertTrue(axmlResult.iconResIds.contains(iconResId))
            assertTrue(axmlResult.iconResIds.contains(roundIconResId))

            val patchedText = String(axmlResult.bytes, Charsets.UTF_8)
            assertTrue("Expected new package name in AXML", patchedText.contains(newPkg))
            assertTrue("Expected new app name in AXML", patchedText.contains("Cloned App"))
            assertTrue("Expected new version name in AXML", patchedText.contains("2.5.0"))
            assertTrue("Expected expanded relative activity class", patchedText.contains("$origPkg.MainActivity"))
            assertTrue("Expected rewritten provider authority", patchedText.contains("$newPkg.fileprovider"))
            assertTrue("Expected rewritten custom permission", patchedText.contains("$newPkg.DYNAMIC_PERM"))

            val arsc = buildSyntheticArsc(origPkg = origPkg, iconEntryResId = iconResId)
            val arscResult = BinaryArscPatcher.patch(
                arsc = arsc,
                newPackageName = newPkg,
                iconResIds = axmlResult.iconResIds,
                customIconZipPath = ByoApkPatcher.CUSTOM_ICON_ZIP_PATH
            )
            assertTrue(arscResult.packageNamePatched)
            assertTrue(arscResult.iconEntriesRedirected >= 1)
            val arscStr = String(arscResult.bytes, Charsets.UTF_8)
            assertTrue(arscStr.contains(ByoApkPatcher.CUSTOM_ICON_ZIP_PATH))
            // Verify fixed 256-byte package name in UTF-16LE inside RES_TABLE_PACKAGE
            val pkgNameUtf16 = ByteBuffer.wrap(arscResult.bytes).order(ByteOrder.LITTLE_ENDIAN)
            // Table header(12) + string pool chunk + pkg header(12) -> name starts right after pkg id (4 bytes)
            val poolSize = pkgNameUtf16.getInt(12 + 4)
            val pkgNameOff = 12 + poolSize + 12
            val readPkgChars = StringBuilder()
            for (i in 0 until 128) {
                val ch = pkgNameUtf16.getShort(pkgNameOff + i * 2).toInt()
                if (ch == 0) break
                readPkgChars.append(ch.toChar())
            }
            assertEquals(newPkg, readPkgChars.toString())

            // Full end-to-end ByoApkPatcher.patchAndSign + 4-byte alignment + V3 verification
            val context = ApplicationProvider.getApplicationContext<Context>()
            val signManager = ApkSignManager(context)
            val workDir = java.nio.file.Files.createTempDirectory("nawv_byo_patch_").toFile()
            try {
                val inputApk = File(workDir, "orig.apk")
                val outputApk = File(workDir, "patched.apk")
                val fakePng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4)
                ZipOutputStream(FileOutputStream(inputApk)).use { zos ->
                    // Deliberately place resources.arsc BEFORE AndroidManifest.xml to test 2-pass order!
                    zos.putNextEntry(ZipEntry("resources.arsc"))
                    zos.write(arsc)
                    zos.closeEntry()
                    zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
                    zos.write(axml)
                    zos.closeEntry()
                }

                val report = ByoApkPatcher.patchAndSign(
                    signManager = signManager,
                    inputApk = inputApk,
                    outputSignedApk = outputApk,
                    config = ByoApkPatchConfig(
                        appName = "Cloned App",
                        applicationId = newPkg,
                        versionName = "2.5.0",
                        versionCode = 42L,
                        originalPackageName = origPkg,
                        originalAppName = "Orig",
                        originalVersionName = "1.0.0",
                        originalVersionCode = 1L,
                        customIconPngBytes = fakePng,
                        resignLocally = true
                    )
                )
                assertTrue(report.manifestPatched)
                assertTrue(report.appNamePatched)
                assertTrue(report.packageIdPatched)
                assertTrue(report.versionPatched)
                assertTrue(report.iconsReplaced >= 1)

                val verify = ApkVerifier.Builder(outputApk)
                    .setMinCheckedPlatformVersion(28)
                    .build()
                    .verify()
                assertTrue("ApkVerifier failed: ${verify.allErrors}", verify.isVerified)
                assertTrue(verify.isVerifiedUsingV3Scheme)

                ZipFile(outputApk).use { zf ->
                    assertEquals(ZipEntry.STORED, zf.getEntry("resources.arsc").method)
                    assertNotNull(zf.getEntry(ByoApkPatcher.CUSTOM_ICON_ZIP_PATH))
                    assertEquals(ZipEntry.STORED, zf.getEntry(ByoApkPatcher.CUSTOM_ICON_ZIP_PATH).method)
                }

                // Confirm raw data offset of resources.arsc is 4-byte aligned
                val raw = outputApk.readBytes()
                val arscDataOff = findZipEntryDataOffset(raw, "resources.arsc")
                assertTrue("resources.arsc offset $arscDataOff must be 4-byte aligned", arscDataOff > 0 && arscDataOff % 4 == 0)
            } finally {
                workDir.deleteRecursively()
            }
        }

    private fun findZipEntryDataOffset(zipBytes: ByteArray, targetName: String): Int {
        val bb = ByteBuffer.wrap(zipBytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 0
        while (pos + 30 <= zipBytes.size) {
            if (bb.getInt(pos) != 0x04034b50) break
            val nameLen = bb.getShort(pos + 26).toInt() and 0xFFFF
            val extraLen = bb.getShort(pos + 28).toInt() and 0xFFFF
            val name = String(zipBytes, pos + 30, nameLen, Charsets.UTF_8)
            val dataOff = pos + 30 + nameLen + extraLen
            if (name == targetName) return dataOff
            val compSize = bb.getInt(pos + 18)
            pos = dataOff + compSize
        }
        return -1
    }

    private fun encodeUtf8PoolString(s: String): ByteArray {
        val utf8 = s.toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(s.length and 0x7F)
        out.write(utf8.size and 0x7F)
        out.write(utf8)
        out.write(0)
        return out.toByteArray()
    }

    private fun buildStringPoolChunk(strings: List<String>): ByteArray {
        val offsets = IntArray(strings.size)
        val data = ByteArrayOutputStream()
        strings.forEachIndexed { idx, s ->
            offsets[idx] = data.size()
            data.write(encodeUtf8PoolString(s))
        }
        while (data.size() % 4 != 0) data.write(0)
        val strBytes = data.toByteArray()
        val headerSize = 28
        val stringsStart = headerSize + strings.size * 4
        val chunkSize = stringsStart + strBytes.size
        val bb = ByteBuffer.allocate(chunkSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(0x0001.toShort()) // RES_STRING_POOL_TYPE
        bb.putShort(headerSize.toShort())
        bb.putInt(chunkSize)
        bb.putInt(strings.size)
        bb.putInt(0) // styleCount
        bb.putInt(1 shl 8) // UTF-8
        bb.putInt(stringsStart)
        bb.putInt(0) // stylesStart
        offsets.forEach { bb.putInt(it) }
        bb.put(strBytes)
        return bb.array()
    }

    private fun buildSyntheticAxml(
        origPkg: String,
        labelResId: Int,
        iconResId: Int,
        roundIconResId: Int
    ): ByteArray {
        // Indices 0..4 map to resource map entries
        val strings = listOf(
            "versionCode",       // 0 -> 0x0101021b
            "versionName",       // 1 -> 0x0101021c
            "label",             // 2 -> 0x01010001
            "icon",              // 3 -> 0x01010002
            "name",              // 4 -> 0x01010003
            "roundIcon",         // 5 -> 0x0101052c
            "authorities",       // 6 -> 0x01010018
            "android",           // 7
            "http://schemas.android.com/apk/res/android", // 8
            "manifest",          // 9
            "package",           // 10
            origPkg,             // 11
            "1.0.0",             // 12
            "permission",        // 13
            "$origPkg.DYNAMIC_PERM", // 14
            "application",       // 15
            "activity",          // 16
            ".MainActivity",     // 17
            "provider",          // 18
            "$origPkg.fileprovider" // 19
        )
        val pool = buildStringPoolChunk(strings)
        val resIds = intArrayOf(
            0x0101021b, 0x0101021c, 0x01010001, 0x01010002,
            0x01010003, 0x0101052c, 0x01010018
        )
        val resMap = ByteBuffer.allocate(8 + resIds.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0180.toShort())
            putShort(8.toShort())
            putInt(8 + resIds.size * 4)
            resIds.forEach { putInt(it) }
        }.array()

        val nsUri = 8
        fun startElem(nameIdx: Int, attrs: List<IntArray>): ByteArray {
            val size = 36 + attrs.size * 20
            val bb = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
            bb.putShort(0x0102.toShort())
            bb.putShort(16.toShort())
            bb.putInt(size)
            bb.putInt(1)
            bb.putInt(-1)
            bb.putInt(-1)
            bb.putInt(nameIdx)
            bb.putShort(20.toShort())
            bb.putShort(20.toShort())
            bb.putShort(attrs.size.toShort())
            bb.putShort(0.toShort())
            bb.putShort(0.toShort())
            bb.putShort(0.toShort())
            attrs.forEach { a ->
                bb.putInt(a[0]) // ns
                bb.putInt(a[1]) // name
                bb.putInt(a[2]) // raw
                bb.putShort(8.toShort())
                bb.put(0.toByte())
                bb.put(a[3].toByte()) // type
                bb.putInt(a[4]) // data
            }
            return bb.array()
        }
        fun endElem(nameIdx: Int): ByteArray =
            ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(0x0103.toShort())
                putShort(16.toShort())
                putInt(24)
                putInt(1)
                putInt(-1)
                putInt(-1)
                putInt(nameIdx)
            }.array()

        val body = ByteArrayOutputStream()
        body.write(pool)
        body.write(resMap)
        body.write(
            startElem(
                9, listOf(
                    intArrayOf(nsUri, 0, -1, 0x10, 1),     // versionCode=1
                    intArrayOf(nsUri, 1, 12, 0x03, 12),    // versionName="1.0.0"
                    intArrayOf(-1, 10, 11, 0x03, 11)       // package=origPkg
                )
            )
        )
        body.write(startElem(13, listOf(intArrayOf(nsUri, 4, 14, 0x03, 14))))
        body.write(endElem(13))
        body.write(
            startElem(
                15, listOf(
                    intArrayOf(nsUri, 2, -1, 0x01, labelResId),
                    intArrayOf(nsUri, 3, -1, 0x01, iconResId),
                    intArrayOf(nsUri, 5, -1, 0x01, roundIconResId)
                )
            )
        )
        body.write(startElem(16, listOf(intArrayOf(nsUri, 4, 17, 0x03, 17))))
        body.write(endElem(16))
        body.write(startElem(18, listOf(intArrayOf(nsUri, 6, 19, 0x03, 19))))
        body.write(endElem(18))
        body.write(endElem(15))
        body.write(endElem(9))

        val bodyBytes = body.toByteArray()
        val total = 8 + bodyBytes.size
        return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0003.toShort())
            putShort(8.toShort())
            putInt(total)
            put(bodyBytes)
        }.array()
    }

    private fun buildSyntheticArsc(origPkg: String, iconEntryResId: Int): ByteArray {
        val typeId = (iconEntryResId ushr 16) and 0xFF
        val entryIdx = iconEntryResId and 0xFFFF
        val globalPool = buildStringPoolChunk(listOf("res/mipmap-anydpi-v26/ic_launcher.xml"))
        val typePool = buildStringPoolChunk(listOf("mipmap"))
        val keyPool = buildStringPoolChunk(listOf("ic_launcher"))

        // RES_TABLE_TYPE_TYPE with 1 entry referencing string index 0
        val configSize = 48
        val headerSize = 20 + configSize
        val entriesStart = headerSize + 4
        val entrySize = 8 + 8 // ResTable_entry (8) + Res_value (8)
        val typeChunkSize = entriesStart + entrySize
        val typeChunk = ByteBuffer.allocate(typeChunkSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0201.toShort())
            putShort(headerSize.toShort())
            putInt(typeChunkSize)
            put(typeId.toByte())
            put(0.toByte()) // flags = standard
            putShort(0.toShort())
            putInt(1) // entryCount
            putInt(entriesStart)
            putInt(configSize) // config.size
            // rest of config bytes are 0
            position(headerSize)
            putInt(0) // offset[0] = 0
            // entry 0
            putShort(8.toShort()) // entry size
            putShort(0.toShort()) // flags
            putInt(0) // key = "ic_launcher"
            // Res_value
            putShort(8.toShort())
            put(0.toByte())
            put(0x03.toByte()) // TYPE_STRING
            putInt(0) // global string index 0
        }.array()
        assertEquals(0, entryIdx)

        val pkgHeaderSize = 288
        val pkgSize = pkgHeaderSize + typePool.size + keyPool.size + typeChunk.size
        val pkgChunk = ByteBuffer.allocate(pkgSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0200.toShort()) // RES_TABLE_PACKAGE_TYPE
            putShort(pkgHeaderSize.toShort())
            putInt(pkgSize)
            putInt(0x7f) // app package id
            origPkg.forEachIndexed { idx, ch ->
                putShort(12 + idx * 2, ch.code.toShort())
            }
            position(12 + 256)
            putInt(pkgHeaderSize) // typeStrings offset
            putInt(1)
            putInt(pkgHeaderSize + typePool.size) // keyStrings offset
            putInt(1)
            putInt(0)
            position(pkgHeaderSize)
            put(typePool)
            put(keyPool)
            put(typeChunk)
        }.array()

        val totalSize = 12 + globalPool.size + pkgChunk.size
        return ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN).apply {
            putShort(0x0002.toShort()) // RES_TABLE_TYPE
            putShort(12.toShort())
            putInt(totalSize)
            putInt(1) // packageCount
            put(globalPool)
            put(pkgChunk)
        }.array()
    }
}
