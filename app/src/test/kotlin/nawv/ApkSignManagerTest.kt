package nawv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import nawv.signing.ApkSignManager
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ApkSignManagerTest {

  @Test
  fun `read string from context`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val appName = context.getString(R.string.app_name)
    assertEquals("nawv - APK signer & installer.", appName)
  }

  @Test
  fun `apk sign manager forceResign signs unsigned and resigns test apks`() = runBlocking {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val signManager = ApkSignManager(context)
    val workDir = java.nio.file.Files.createTempDirectory("nawv_robo_sign_").toFile()
    try {
      val inputApk = File(workDir, "input.apk")
      val firstSigned = File(workDir, "signed1.apk")
      val resigned = File(workDir, "signed2.apk")

      val baos = ByteArrayOutputStream()
      ZipOutputStream(baos).use { zos ->
        zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
        zos.write(byteArrayOf(0x03, 0x00, 0x08, 0x00))
        zos.closeEntry()
      }
      inputApk.writeBytes(baos.toByteArray())

      val outcome1 = signManager.signApkIfNeeded(
        inputApk = inputApk,
        signedOutputApk = firstSigned,
        autoSignUnsigned = true,
        forceResign = false
      )
      assertTrue(outcome1.wasSignedLocally)
      assertTrue(signManager.isApkSigned(firstSigned))

      val outcome2 = signManager.signApkIfNeeded(
        inputApk = firstSigned,
        signedOutputApk = resigned,
        autoSignUnsigned = true,
        forceResign = true
      )
      assertTrue(outcome2.wasSignedLocally)
      assertTrue(signManager.isApkSigned(resigned))
    } finally {
      workDir.deleteRecursively()
    }
  }
}
