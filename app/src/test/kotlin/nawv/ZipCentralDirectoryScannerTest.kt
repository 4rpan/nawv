package nawv

import nawv.ui.ZipCentralDirectoryScanner
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ZipCentralDirectoryScannerTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("nawv_zip_cd_test_").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `detects root and nested apk entries case-insensitively`() {
        val rootApkZip = createZip("root.zip", listOf("README.md", "app-release.apk"))
        val nestedApkZip = createZip("nested.zip", listOf("build/outputs/MyApp.APK"))
        val backslashZip = createZip("win.zip", listOf("splits\\base.apk"))

        assertTrue(ZipCentralDirectoryScanner.containsApkEntry(rootApkZip))
        assertTrue(ZipCentralDirectoryScanner.containsApkEntry(nestedApkZip))
        assertTrue(ZipCentralDirectoryScanner.containsApkEntry(backslashZip))
    }

    @Test
    fun `excludes unrelated zips and misleading names`() {
        val docsZip = createZip("docs.zip", listOf("notes.txt", "invoice.pdf", "photo.jpg"))
        val linuxZip = createZip("linux.zip", listOf("bin/app-x86_64", "lib/libfoo.so"))
        val fakeExtZip = createZip("fake.zip", listOf("app.apk.txt", "bundle.zip", "app.apk.bak"))
        val dirOnlyZip = createZip("dir.zip", listOf("folder.apk/", "nested/fake.apk/"))
        val macJunkZip = createZip(
            "mac.zip",
            listOf("__MACOSX/._app.apk", "._release.apk", "sub/._base.apk")
        )
        val traversalZip = createZip("traversal.zip", listOf("../evil.apk", "a/../../bad.apk"))

        assertFalse(ZipCentralDirectoryScanner.containsApkEntry(docsZip))
        assertFalse(ZipCentralDirectoryScanner.containsApkEntry(linuxZip))
        assertFalse(ZipCentralDirectoryScanner.containsApkEntry(fakeExtZip))
        assertFalse(ZipCentralDirectoryScanner.containsApkEntry(dirOnlyZip))
        assertFalse(ZipCentralDirectoryScanner.containsApkEntry(macJunkZip))
        assertFalse(ZipCentralDirectoryScanner.containsApkEntry(traversalZip))
    }

    @Test
    fun `handles non-zip empty and corrupt files cleanly`() {
        val emptyZip = File(tempDir, "empty.zip").apply { writeBytes(ByteArray(0)) }
        val htmlZip = File(tempDir, "error.zip").apply {
            writeText("<html><body>404 Not Found</body></html>")
        }
        val missingZip = File(tempDir, "missing.zip")

        assertFalse(ZipCentralDirectoryScanner.containsApkEntry(emptyZip))
        assertFalse(ZipCentralDirectoryScanner.containsApkEntry(htmlZip))
        assertFalse(ZipCentralDirectoryScanner.containsApkEntry(missingZip))
    }

    @Test
    fun `handles archive comment containing fake eocd signature`() {
        val apkWithComment = createZip(
            name = "comment_apk.zip",
            entries = listOf("app.apk"),
            comment = "fake-eocd: PK\u0005\u0006 trailing comment"
        )
        val docsWithComment = createZip(
            name = "comment_docs.zip",
            entries = listOf("notes.txt"),
            comment = "fake-eocd: PK\u0005\u0006 trailing comment"
        )

        assertTrue(ZipCentralDirectoryScanner.containsApkEntry(apkWithComment))
        assertFalse(ZipCentralDirectoryScanner.containsApkEntry(docsWithComment))
    }

    @Test
    fun `handles utf8 entry names`() {
        val utf8ApkZip = createZip("utf8_apk.zip", listOf("リリース/アプリ.apk"))
        val utf8DocsZip = createZip("utf8_docs.zip", listOf("資料/メモ.txt"))

        assertTrue(ZipCentralDirectoryScanner.containsApkEntry(utf8ApkZip))
        assertFalse(ZipCentralDirectoryScanner.containsApkEntry(utf8DocsZip))
    }

    @Test
    fun `scans central directory without reading or decompressing entry payload`() {
        val zipFile = createZip("corrupt_payload.zip", listOf("notes.txt", "release.apk"))
        // Overwrite the very beginning (local file header + compressed payload bytes) with garbage.
        // Because scanning only reads the Central Directory at the end, this must still succeed.
        RandomAccessFile(zipFile, "rw").use { raf ->
            raf.seek(0)
            raf.write(byteArrayOf(0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77))
        }

        assertTrue(ZipCentralDirectoryScanner.containsApkEntry(zipFile))
    }

    @Test
    fun `handles zip64 central directory records`() {
        val apkZip64 = createMinimalZip64("app64.zip", "builds/release.apk")
        val docZip64 = createMinimalZip64("doc64.zip", "builds/report.pdf")

        assertTrue(ZipCentralDirectoryScanner.containsApkEntry(apkZip64))
        assertFalse(ZipCentralDirectoryScanner.containsApkEntry(docZip64))
    }

    private fun createZip(
        name: String,
        entries: List<String>,
        comment: String = ""
    ): File {
        val file = File(tempDir, name)
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos, StandardCharsets.UTF_8).use { zos ->
            if (comment.isNotEmpty()) {
                zos.setComment(comment)
            }
            for (entryName in entries) {
                zos.putNextEntry(ZipEntry(entryName))
                if (!entryName.endsWith("/")) {
                    zos.write("payload:$entryName".toByteArray(StandardCharsets.UTF_8))
                }
                zos.closeEntry()
            }
        }
        file.writeBytes(baos.toByteArray())
        return file
    }

    private fun createMinimalZip64(name: String, entryName: String): File {
        val nameBytes = entryName.toByteArray(StandardCharsets.UTF_8)
        val cdBytes = ByteBuffer.allocate(46 + nameBytes.size)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                putInt(0x02014b50) // Central Directory File Header signature
                putShort(45)       // version made by
                putShort(45)       // version needed
                putShort(0x0800)   // UTF-8 flag
                putShort(0)        // compression method
                putShort(0)        // mod time
                putShort(0)        // mod date
                putInt(0)          // crc32
                putInt(0)          // compressed size
                putInt(0)          // uncompressed size
                putShort(nameBytes.size.toShort())
                putShort(0)        // extra len
                putShort(0)        // comment len
                putShort(0)        // disk number start
                putShort(0)        // internal attrs
                putInt(0)          // external attrs
                putInt(0)          // local header offset
                put(nameBytes)
            }.array()

        val cdOffset = 0L
        val cdSize = cdBytes.size.toLong()
        val zip64EocdOffset = cdOffset + cdSize

        val zip64Eocd = ByteBuffer.allocate(56)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                putInt(0x06064b50) // ZIP64 EOCD signature
                putLong(44L)       // remaining record size
                putShort(45)       // version made by
                putShort(45)       // version needed
                putInt(0)          // disk number
                putInt(0)          // cd start disk
                putLong(1L)        // entries on disk
                putLong(1L)        // total entries
                putLong(cdSize)    // cd size
                putLong(cdOffset)  // cd offset
            }.array()

        val zip64Locator = ByteBuffer.allocate(20)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                putInt(0x07064b50) // ZIP64 locator signature
                putInt(0)          // disk containing zip64 eocd
                putLong(zip64EocdOffset)
                putInt(1)          // total disks
            }.array()

        val eocd = ByteBuffer.allocate(22)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                putInt(0x06054b50) // EOCD signature
                putShort(0)        // disk number
                putShort(0)        // cd start disk
                putShort(0xFFFF.toShort())
                putShort(0xFFFF.toShort())
                putInt(0xFFFFFFFF.toInt())
                putInt(0xFFFFFFFF.toInt())
                putShort(0)        // comment length
            }.array()

        return File(tempDir, name).apply {
            outputStream().use { out ->
                out.write(cdBytes)
                out.write(zip64Eocd)
                out.write(zip64Locator)
                out.write(eocd)
            }
        }
    }
}
