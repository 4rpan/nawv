package nawv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.android.apksig.ApkVerifier
import java.io.File
import java.io.FileOutputStream
import java.security.KeyPairGenerator
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import nawv.data.model.ErrorReport
import nawv.data.model.NawvConfig
import nawv.signing.ApkSignManager
import nawv.signing.ByoApkPatchConfig
import nawv.signing.ByoApkPatcher
import nawv.signing.SelfSignedCertGenerator
import nawv.signing.StreamingV3ApkSigner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StreamingSigningAndErrorReportTest {

    @Test
    fun `streaming V3 signer signs multi-chunk apk and passes ApkVerifier`() {
        val workDir = java.nio.file.Files.createTempDirectory("nawv_stream_v3_").toFile()
        try {
            val unsignedApk = File(workDir, "multi_chunk.apk")
            val signedApk = File(workDir, "multi_chunk_signed.apk")
            val resignedApk = File(workDir, "multi_chunk_resigned.apk")

            // Create an APK > 2.5 MiB with both STORED and DEFLATED entries to exercise multi-chunk SHA-256 hashing.
            val storedPayload = ByteArray(2 * 1024 * 1024 + 12345) { idx -> (idx * 31 + 7).toByte() }
            val storedCrc = CRC32().apply { update(storedPayload) }.value
            ZipOutputStream(FileOutputStream(unsignedApk)).use { zos ->
                zos.putNextEntry(ZipEntry("AndroidManifest.xml").apply { method = ZipEntry.DEFLATED })
                zos.write(byteArrayOf(0x03, 0x00, 0x08, 0x00))
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("assets/big_blob.bin").apply {
                    method = ZipEntry.STORED
                    size = storedPayload.size.toLong()
                    compressedSize = storedPayload.size.toLong()
                    crc = storedCrc
                })
                zos.write(storedPayload)
                zos.closeEntry()
            }

            val keyGen1 = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
            val kp1 = keyGen1.generateKeyPair()
            val cert1 = SelfSignedCertGenerator.generateRsaCert(kp1, commonName = "Test Signer 1")

            StreamingV3ApkSigner.sign(
                inputApk = unsignedApk,
                outputApk = signedApk,
                privateKey = kp1.private,
                certificate = cert1,
                minSdkVersion = 28
            )

            val verify1 = ApkVerifier.Builder(signedApk)
                .setMinCheckedPlatformVersion(28)
                .build()
                .verify()
            assertTrue("Expected ApkVerifier to accept StreamingV3ApkSigner output: ${verify1.allErrors}", verify1.isVerified)
            assertTrue(verify1.isVerifiedUsingV3Scheme)
            assertEquals(1, verify1.signerCertificates.size)
            assertEquals(cert1.encoded.toList(), verify1.signerCertificates.first().encoded.toList())

            // Re-sign the already signed APK with a second key (verifies old APK Sig Block 42 is stripped).
            val keyGen2 = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
            val kp2 = keyGen2.generateKeyPair()
            val cert2 = SelfSignedCertGenerator.generateRsaCert(kp2, commonName = "Test Signer 2")

            StreamingV3ApkSigner.sign(
                inputApk = signedApk,
                outputApk = resignedApk,
                privateKey = kp2.private,
                certificate = cert2,
                minSdkVersion = 28
            )

            val verify2 = ApkVerifier.Builder(resignedApk)
                .setMinCheckedPlatformVersion(28)
                .build()
                .verify()
            assertTrue("Expected ApkVerifier to accept re-signed APK: ${verify2.allErrors}", verify2.isVerified)
            assertTrue(verify2.isVerifiedUsingV3Scheme)
            assertEquals(1, verify2.signerCertificates.size)
            assertEquals(cert2.encoded.toList(), verify2.signerCertificates.first().encoded.toList())

            // Confirm STORED entry payload and metadata survived intact.
            ZipFile(resignedApk).use { zf ->
                val blob = zf.getEntry("assets/big_blob.bin")
                assertEquals(ZipEntry.STORED, blob.method)
                assertEquals(storedPayload.size.toLong(), blob.size)
                assertEquals(storedCrc, blob.crc)
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun `patchAndSign streams STORED entries and bypasses repack when unedited`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val signManager = ApkSignManager(context)
        val workDir = java.nio.file.Files.createTempDirectory("nawv_patch_stream_").toFile()
        try {
            val inputApk = File(workDir, "input.apk")
            val bypassOut = File(workDir, "bypass.apk")
            val patchedOut = File(workDir, "patched.apk")

            val storedPayload = ByteArray(1536 * 1024) { idx -> (idx % 251).toByte() }
            val storedCrc = CRC32().apply { update(storedPayload) }.value
            ZipOutputStream(FileOutputStream(inputApk)).use { zos ->
                zos.putNextEntry(ZipEntry("AndroidManifest.xml").apply { method = ZipEntry.DEFLATED })
                zos.write(byteArrayOf(0x03, 0x00, 0x08, 0x00))
                zos.closeEntry()

                zos.putNextEntry(ZipEntry("lib/arm64-v8a/libsample.so").apply {
                    method = ZipEntry.STORED
                    size = storedPayload.size.toLong()
                    compressedSize = storedPayload.size.toLong()
                    crc = storedCrc
                })
                zos.write(storedPayload)
                zos.closeEntry()
            }

            // 1. No edits -> fast bypass path signs directly without adding overrides JSON.
            val bypassReport = ByoApkPatcher.patchAndSign(
                signManager = signManager,
                inputApk = inputApk,
                outputSignedApk = bypassOut,
                config = ByoApkPatchConfig(
                    appName = "Sample",
                    applicationId = "com.example.sample",
                    versionName = "1.0.0",
                    versionCode = 1L,
                    originalPackageName = "com.example.sample",
                    originalAppName = "Sample",
                    originalVersionName = "1.0.0",
                    originalVersionCode = 1L,
                    resignLocally = true
                )
            )
            assertTrue(bypassReport.wasSignedLocally)
            assertTrue(signManager.inspectApkSignature(bypassOut).isSigned)
            ZipFile(bypassOut).use { zf ->
                assertEquals(null, zf.getEntry(ByoApkPatcher.OVERRIDES_ASSET_PATH))
            }

            // 2. With edit -> streaming patch path preserves STORED entry metadata and writes overrides JSON.
            val patchReport = ByoApkPatcher.patchAndSign(
                signManager = signManager,
                inputApk = inputApk,
                outputSignedApk = patchedOut,
                config = ByoApkPatchConfig(
                    appName = "Sample Renamed",
                    applicationId = "com.example.sample",
                    versionName = "1.0.0",
                    versionCode = 1L,
                    originalPackageName = "com.example.sample",
                    originalAppName = "Sample",
                    originalVersionName = "1.0.0",
                    originalVersionCode = 1L,
                    resignLocally = true
                )
            )
            assertTrue(patchReport.wasSignedLocally)
            assertTrue(signManager.inspectApkSignature(patchedOut).isSigned)
            ZipFile(patchedOut).use { zf ->
                val so = zf.getEntry("lib/arm64-v8a/libsample.so")
                assertEquals(ZipEntry.STORED, so.method)
                assertEquals(storedPayload.size.toLong(), so.size)
                assertEquals(storedCrc, so.crc)
                assertTrue(zf.getEntry(ByoApkPatcher.OVERRIDES_ASSET_PATH) != null)
            }
        } finally {
            workDir.deleteRecursively()
        }
    }

    @Test
    fun `error report formats OOM nicely, redacts paths, and caps GitHub URL length`() {
        val rawOom = OutOfMemoryError(
            "failed to allocate a 67108864 byte allocation with 1048576 free bytes and 16MB until OOM, " +
                "target footprint 268435456, growth limit 268435456 in /storage/emulated/0/Download/secret_client_build.apk"
        )
        val wrapped = IllegalStateException("APK signing failed: ${rawOom.message}", rawOom)
        val report = ErrorReport.fromThrowable(
            throwable = wrapped,
            stage = "patch_and_sign",
            apkSizeBytes = 148L * 1024L * 1024L,
            appVersion = "1.0 (1)"
        )

        assertTrue(report.title.contains("memory", ignoreCase = true))
        assertTrue(report.technicalDetails.contains("failed to allocate a 67108864 byte allocation"))

        val clipboardText = report.toClipboardMarkdown()
        assertTrue(clipboardText.contains("148.0 MB"))
        assertTrue(clipboardText.contains("failed to allocate a 67108864 byte allocation"))

        val issueUrl = report.toGitHubIssueUrl(NawvConfig.GITHUB_REPO_URL)
        assertTrue(issueUrl.startsWith("https://github.com/4rpan/nawv/issues/new?labels=bug&title="))
        assertFalse("Local path must be redacted", issueUrl.contains("secret_client_build"))
        assertFalse("Storage prefix must be redacted", issueUrl.contains("%2Fstorage%2F"))
        assertTrue(issueUrl.length <= ErrorReport.MAX_GITHUB_URL_LENGTH)

        // Verify massive stack trace still produces a bounded URL.
        val giantReport = ErrorReport.fromMessage(
            message = "Failure with /data/user/0/eas.nawv.installer/cache/my_private.apk",
            stage = "patch_and_sign",
            technicalDetails = "line\n".repeat(4000)
        )
        val giantUrl = giantReport.toGitHubIssueUrl(NawvConfig.GITHUB_REPO_URL)
        assertTrue(giantUrl.length <= ErrorReport.MAX_GITHUB_URL_LENGTH)
        assertFalse(giantUrl.contains("my_private.apk"))
    }
}
