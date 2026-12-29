package nawv

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import kotlinx.coroutines.runBlocking
import nawv.signing.ApkSignManager
import nawv.signing.SecretProtectionStatus
import nawv.signing.SelfSignedCertGenerator
import nawv.signing.SigningEnvBackup
import nawv.signing.SigningSecretsBundle
import nawv.signing.WrongPinException
import nawv.ui.ByoApkUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SelfUpdateAndSecretStoreTest {

    @Test
    fun `same signature signed self apk triggers direct in-place update without reinstall flow`() {
        val state = ByoApkUiState(
            apkFilePath = "/cache/nawv-2.0.apk",
            isOriginallySigned = true,
            isAlreadyInstalled = true,
            installedVersionName = "1.0",
            installedVersionCode = 1L,
            originalPackageName = "eas.nawv.installer",
            originalVersionName = "2.0",
            originalVersionCode = 2L,
            editedApplicationId = "eas.nawv.installer",
            editedVersionName = "2.0",
            editedVersionCode = "2",
            resignLocally = false,
            isSelfPackage = true,
            apkCertSha256 = "AA:BB:CC:DD",
            installedAppCertSha256 = "AA:BB:CC:DD",
            localKeystoreSha256 = "11:22:33:44",
            isSelfSignatureMismatch = false
        )

        assertTrue(state.isSameSelfSignature)
        assertTrue(state.isUpdateAvailable)
        assertFalse(state.needsSelfReinstallFlow)
        assertFalse(state.shouldResign)
    }

    @Test
    fun `mismatched signature self apk triggers calm replace flow`() {
        val state = ByoApkUiState(
            apkFilePath = "/cache/nawv-2.0.apk",
            isOriginallySigned = true,
            isAlreadyInstalled = true,
            installedVersionName = "1.0",
            installedVersionCode = 1L,
            originalPackageName = "eas.nawv.installer",
            originalVersionName = "2.0",
            originalVersionCode = "2".toLong(),
            editedApplicationId = "eas.nawv.installer",
            editedVersionName = "2.0",
            editedVersionCode = "2",
            resignLocally = false,
            isSelfPackage = true,
            apkCertSha256 = "AA:BB:CC:DD",
            installedAppCertSha256 = "EE:FF:00:11",
            localKeystoreSha256 = "11:22:33:44",
            isSelfSignatureMismatch = true
        )

        assertFalse(state.isSameSelfSignature)
        assertTrue(state.needsSelfReinstallFlow)
    }

    @Test
    fun `apk sign manager exposes protection status and gracefully initializes without PIN`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ApkSignManager(context)

        val info = manager.ensureKeystoreInfo()
        assertTrue(info.exists)
        assertTrue(info.sha256Fingerprint.isNotBlank())

        val status = manager.getSecretProtectionStatus()
        assertNotNull(status)
        assertTrue(status in SecretProtectionStatus.entries)

        val raw = manager.exportRawKeystoreBytes()
        assertTrue(raw.isNotEmpty())
        val imported = manager.importVerifiedKeystoreBytes(raw)
        assertEquals(info.sha256Fingerprint, imported.sha256Fingerprint)
    }

    @Test
    fun `env backup formats parses and round-trips through AES-256 encrypted zip`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ApkSignManager(context)
        val initialInfo = manager.ensureKeystoreInfo()
        val exported = manager.exportSecretsBundle()
        assertTrue(exported.isComplete)

        val envText = exported.toEnvText()
        assertTrue(envText.contains("SIGNING_KEYSTORE_BASE64="))
        assertTrue(envText.contains("SIGNING_STORE_PASSWORD="))
        assertTrue(envText.contains("SIGNING_KEY_ALIAS="))
        assertTrue(envText.contains("SIGNING_KEY_PASSWORD="))

        val parsed = SigningEnvBackup.parseEnv(envText)
        assertEquals(exported, parsed)

        val tempDir = java.nio.file.Files.createTempDirectory("nawv_zip_env_test_").toFile()
        try {
            val zipFile = File(tempDir, SigningEnvBackup.ZIP_FILE_NAME)
            SigningEnvBackup.createEncryptedZip(zipFile, exported, "pass#1234".toCharArray())
            val inspection = SigningEnvBackup.inspectZip(zipFile)
            assertEquals(SigningEnvBackup.ENV_ENTRY_NAME, inspection.envEntryName)
            assertTrue(inspection.isEncrypted)

            try {
                SigningEnvBackup.readBundleFromZip(zipFile, "wrong-pw".toCharArray())
                fail("Expected WrongPinException for wrong zip password")
            } catch (_: WrongPinException) {
                // expected
            }

            val unlocked = SigningEnvBackup.readBundleFromZip(zipFile, "pass#1234".toCharArray())
            assertEquals(exported, unlocked)
            assertEquals(initialInfo.sha256Fingerprint, manager.previewSecretsBundle(unlocked))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `importSecretsBundle accepts custom GitHub Secrets alias and passwords`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ApkSignManager(context)

        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val cert = SelfSignedCertGenerator.generateRsaCert(kp, commonName = "Custom CI Key")
        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        val customStorePass = "Store#Pass 123"
        val customKeyPass = "Key\"Pass\$456"
        val customAlias = "ci_release_key"
        ks.setKeyEntry(customAlias, kp.private, customKeyPass.toCharArray(), arrayOf(cert))
        val rawBytes = ByteArrayOutputStream().use { out ->
            ks.store(out, customStorePass.toCharArray())
            out.toByteArray()
        }

        val bundle = SigningSecretsBundle.fromRawKeystore(
            rawBytes = rawBytes,
            credentials = nawv.signing.KeystoreCredentials(
                storePassword = customStorePass,
                keyAlias = customAlias,
                keyPassword = customKeyPass
            )
        )

        // Ensure quoting/unquoting survives .env serialization.
        val reparsed = SigningEnvBackup.parseEnv(bundle.toEnvText())
        assertEquals(customStorePass, reparsed.storePassword)
        assertEquals(customKeyPass, reparsed.keyPassword)
        assertEquals(customAlias, reparsed.keyAlias)

        val importedInfo = manager.importSecretsBundle(reparsed)
        val reexported = manager.exportSecretsBundle()
        assertEquals(customAlias, reexported.keyAlias)
        assertEquals(customStorePass, reexported.storePassword)
        assertEquals(customKeyPass, reexported.keyPassword)
        assertEquals(importedInfo.sha256Fingerprint, manager.ensureKeystoreInfo().sha256Fingerprint)
    }

    @Test
    fun `new keystore uses CSPRNG passwords and unique alias rather than hardcoded defaults`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ApkSignManager(context)
        manager.rotateKeystore()

        val exported = manager.exportSecretsBundle()
        assertTrue(exported.isComplete)
        assertTrue(exported.keyAlias != "nawv_dev")
        assertTrue(exported.keyAlias.startsWith("nawv_"))
        assertTrue(exported.storePassword != "nawv-local-dev-store")
        assertTrue(exported.keyPassword != "nawv-local-dev-store")
        assertEquals(SigningEnvBackup.DEFAULT_PASSWORD_LENGTH, exported.storePassword.length)
        assertEquals(SigningEnvBackup.DEFAULT_PASSWORD_LENGTH, exported.keyPassword.length)

        val p1 = SigningEnvBackup.generateStrongPassword()
        val p2 = SigningEnvBackup.generateStrongPassword()
        assertTrue(p1 != p2)
    }

    @Test
    fun `updateKeystoreCredentials repacks same keypair with custom alias and RNG passwords`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ApkSignManager(context)
        val beforeInfo = manager.ensureKeystoreInfo()

        val newStorePass = SigningEnvBackup.generateStrongPassword()
        val newKeyPass = SigningEnvBackup.generateStrongPassword()
        val newAlias = "my_github_release_key"

        val updated = manager.updateKeystoreCredentials(
            nawv.signing.KeystoreCredentials(
                storePassword = newStorePass,
                keyAlias = newAlias,
                keyPassword = newKeyPass
            )
        )

        assertEquals(newAlias, updated.keyAlias)
        assertEquals(newStorePass, updated.storePassword)
        assertEquals(newKeyPass, updated.keyPassword)
        assertEquals(beforeInfo.sha256Fingerprint, manager.ensureKeystoreInfo().sha256Fingerprint)
        assertEquals(beforeInfo.sha256Fingerprint, manager.previewSecretsBundle(updated))
    }

    @Test
    fun `updateKeystoreCredentials updates keystoreBase64 and checksum on alias and password refreshes`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = ApkSignManager(context)
        val initialInfo = manager.ensureKeystoreInfo()
        val initial = manager.exportSecretsBundle()
        val supportsDistinct = manager.supportsDistinctPkcs12Passwords()

        // 1. Refresh storePassword (syncing keyPassword if provider links them)
        val newStorePass = SigningEnvBackup.generateStrongPassword()
        val afterStorePass = manager.updateKeystoreCredentials(
            nawv.signing.KeystoreCredentials(
                storePassword = newStorePass,
                keyAlias = initial.keyAlias,
                keyPassword = if (supportsDistinct) initial.keyPassword else newStorePass
            )
        )
        assertTrue(
            "Expected keystoreBase64 to change after updating storePassword",
            initial.keystoreBase64 != afterStorePass.keystoreBase64
        )
        assertTrue(
            SigningEnvBackup.base64Checksum(initial.keystoreBase64) !=
                SigningEnvBackup.base64Checksum(afterStorePass.keystoreBase64)
        )
        assertEquals(afterStorePass, manager.exportSecretsState().first)
        assertEquals(initialInfo.sha256Fingerprint, manager.previewSecretsBundle(afterStorePass))

        // 2. Refresh keyPassword (syncing storePassword if provider links them)
        val newKeyPass = SigningEnvBackup.generateStrongPassword()
        val afterKeyPass = manager.updateKeystoreCredentials(
            nawv.signing.KeystoreCredentials(
                storePassword = if (supportsDistinct) afterStorePass.storePassword else newKeyPass,
                keyAlias = afterStorePass.keyAlias,
                keyPassword = newKeyPass
            )
        )
        assertTrue(
            "Expected keystoreBase64 to change after updating keyPassword",
            afterStorePass.keystoreBase64 != afterKeyPass.keystoreBase64
        )
        assertTrue(
            SigningEnvBackup.base64Checksum(afterStorePass.keystoreBase64) !=
                SigningEnvBackup.base64Checksum(afterKeyPass.keystoreBase64)
        )
        assertEquals(afterKeyPass, manager.exportSecretsState().first)
        assertEquals(initialInfo.sha256Fingerprint, manager.previewSecretsBundle(afterKeyPass))

        // 3. Change alias
        val afterAlias = manager.updateKeystoreCredentials(
            nawv.signing.KeystoreCredentials(
                storePassword = afterKeyPass.storePassword,
                keyAlias = "updated_alias_check",
                keyPassword = afterKeyPass.keyPassword
            )
        )
        assertTrue(
            "Expected keystoreBase64 to change after updating alias",
            afterKeyPass.keystoreBase64 != afterAlias.keystoreBase64
        )
        assertEquals(afterAlias, manager.exportSecretsState().first)
        assertEquals(initialInfo.sha256Fingerprint, manager.previewSecretsBundle(afterAlias))
    }
}
