package nawv.signing

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class KeystoreInfo(
    val exists: Boolean,
    val subject: String,
    val sha256Fingerprint: String,
    val sha1Fingerprint: String,
    val algorithm: String,
    val createdAtMillis: Long
)

data class SignOutcome(
    val outputApk: File,
    val wasSignedLocally: Boolean,
    val sha256Fingerprint: String
)

class ApkSignManager(private val context: Context) {

    private val keystoreFile: File
        get() = File(context.filesDir, KEYSTORE_FILE_NAME)

    suspend fun ensureKeystoreInfo(): KeystoreInfo = withContext(Dispatchers.IO) {
        val (_, cert) = loadOrCreateKeyMaterial()
        buildKeystoreInfo(cert)
    }

    suspend fun rotateKeystore(): KeystoreInfo = withContext(Dispatchers.IO) {
        if (keystoreFile.exists()) {
            keystoreFile.delete()
        }
        val (_, cert) = loadOrCreateKeyMaterial()
        buildKeystoreInfo(cert)
    }

    suspend fun exportRawKeystoreBytes(): ByteArray = withContext(Dispatchers.IO) {
        loadOrCreateKeyMaterial()
        keystoreFile.readBytes()
    }

    suspend fun importVerifiedKeystoreBytes(rawBytes: ByteArray): KeystoreInfo = withContext(Dispatchers.IO) {
        require(rawBytes.isNotEmpty()) { "Decrypted keystore is empty." }
        val verifiedCert = verifyRawKeystore(rawBytes)
        replaceKeystoreAtomically(rawBytes)
        buildKeystoreInfo(verifiedCert)
    }

    private fun verifyRawKeystore(rawBytes: ByteArray): X509Certificate {
        val ks = KeyStore.getInstance("PKCS12")
        ByteArrayInputStream(rawBytes).use { bais ->
            ks.load(bais, KEYSTORE_PASSWORD)
        }
        val key = ks.getKey(KEY_ALIAS, KEYSTORE_PASSWORD) as? PrivateKey
            ?: throw IllegalStateException("Backup does not contain a valid nawv signing key.")
        val cert = ks.getCertificate(KEY_ALIAS) as? X509Certificate
            ?: throw IllegalStateException("Backup does not contain a valid signing certificate.")
        // Confirm RSA key material is intact before overwriting the active keystore
        require(key.algorithm.equals(cert.publicKey.algorithm, ignoreCase = true)) {
            "Key and certificate algorithms do not match."
        }
        return cert
    }

    @Synchronized
    private fun replaceKeystoreAtomically(rawBytes: ByteArray) {
        val target = keystoreFile
        val tmp = File(context.filesDir, "$KEYSTORE_FILE_NAME.tmp")
        FileOutputStream(tmp).use { fos ->
            fos.write(rawBytes)
            fos.fd.sync()
        }
        if (tmp.renameTo(target)) return
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    suspend fun signApkIfNeeded(
        inputApk: File,
        signedOutputApk: File,
        autoSignUnsigned: Boolean,
        forceResign: Boolean = false
    ): SignOutcome = withContext(Dispatchers.IO) {
        val alreadySigned = if (forceResign) false else isApkSigned(inputApk)
        if (alreadySigned) {
            if (inputApk.absolutePath != signedOutputApk.absolutePath) {
                inputApk.copyTo(signedOutputApk, overwrite = true)
            }
            val certFp = extractApkCertSha256(signedOutputApk) ?: "Pre-signed APK"
            return@withContext SignOutcome(
                outputApk = signedOutputApk,
                wasSignedLocally = false,
                sha256Fingerprint = certFp
            )
        }

        if (!autoSignUnsigned) {
            throw IllegalStateException(
                "APK is unsigned and auto-signing is disabled in Updates options."
            )
        }

        val (privateKey, cert) = loadOrCreateKeyMaterial()
        val signerConfig = ApkSigner.SignerConfig.Builder(
            KEY_ALIAS,
            privateKey,
            listOf(cert)
        ).build()

        if (signedOutputApk.exists()) {
            signedOutputApk.delete()
        }

        val signer = ApkSigner.Builder(listOf(signerConfig))
            .setInputApk(inputApk)
            .setOutputApk(signedOutputApk)
            .setV1SigningEnabled(false)
            .setV2SigningEnabled(false)
            .setV3SigningEnabled(true)
            .setMinSdkVersion(V3_MIN_SDK)
            .build()

        try {
            signer.sign()
        } catch (t: Throwable) {
            signedOutputApk.delete()
            throw IllegalStateException("APK signing failed: ${t.message ?: t.javaClass.simpleName}", t)
        }

        SignOutcome(
            outputApk = signedOutputApk,
            wasSignedLocally = true,
            sha256Fingerprint = certFingerprint(cert, "SHA-256")
        )
    }

    fun isApkSigned(apkFile: File): Boolean {
        return runCatching {
            val result = ApkVerifier.Builder(apkFile)
                .setMinCheckedPlatformVersion(V3_MIN_SDK)
                .build()
                .verify()
            result.isVerified && result.signerCertificates.isNotEmpty()
        }.getOrDefault(false)
    }

    fun extractApkCertSha256(apkFile: File): String? {
        return runCatching {
            val result = ApkVerifier.Builder(apkFile)
                .setMinCheckedPlatformVersion(V3_MIN_SDK)
                .build()
                .verify()
            result.signerCertificates.firstOrNull()?.let { certFingerprint(it, "SHA-256") }
        }.getOrNull()
    }

    fun getInstalledAppCertSha256(packageName: String): String? {
        if (packageName.isBlank()) return null
        val pm = context.packageManager
        return runCatching {
            val rawCertBytes: ByteArray? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(
                        packageName,
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                }
                val signingInfo = info.signingInfo
                val sigs = if (signingInfo?.hasMultipleSigners() == true) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo?.signingCertificateHistory
                }
                sigs?.firstOrNull()?.toByteArray()
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                    .signatures
                    ?.firstOrNull()
                    ?.toByteArray()
            }
            rawCertBytes?.let { bytes ->
                MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString(":") { b -> "%02X".format(b) }
            }
        }.getOrNull()
    }

    @Synchronized
    private fun loadOrCreateKeyMaterial(): Pair<PrivateKey, X509Certificate> {
        val ks = KeyStore.getInstance("PKCS12")
        val file = keystoreFile
        if (file.exists() && file.length() > 0L) {
            FileInputStream(file).use { fis ->
                ks.load(fis, KEYSTORE_PASSWORD)
            }
            val key = ks.getKey(KEY_ALIAS, KEYSTORE_PASSWORD) as? PrivateKey
            val cert = ks.getCertificate(KEY_ALIAS) as? X509Certificate
            if (key != null && cert != null) {
                return key to cert
            }
        }

        ks.load(null, null)
        val keyPairGen = KeyPairGenerator.getInstance("RSA")
        keyPairGen.initialize(2048)
        val keyPair = keyPairGen.generateKeyPair()
        val cert = SelfSignedCertGenerator.generateRsaCert(
            keyPair = keyPair,
            commonName = "nawv Local Dev",
            organization = "nawv"
        )
        ks.setKeyEntry(KEY_ALIAS, keyPair.private, KEYSTORE_PASSWORD, arrayOf(cert))
        FileOutputStream(file).use { fos ->
            ks.store(fos, KEYSTORE_PASSWORD)
        }
        return keyPair.private to cert
    }

    private fun buildKeystoreInfo(cert: X509Certificate): KeystoreInfo {
        return KeystoreInfo(
            exists = keystoreFile.exists(),
            subject = cert.subjectX500Principal.name,
            sha256Fingerprint = certFingerprint(cert, "SHA-256"),
            sha1Fingerprint = certFingerprint(cert, "SHA-1"),
            algorithm = "${cert.publicKey.algorithm} 2048 · APK Sig v3",
            createdAtMillis = cert.notBefore.time
        )
    }

    private fun certFingerprint(cert: X509Certificate, algo: String): String {
        val digest = MessageDigest.getInstance(algo).digest(cert.encoded)
        return digest.joinToString(":") { byte -> "%02X".format(byte) }
    }

    companion object {
        const val V3_MIN_SDK = 28
        private const val KEYSTORE_FILE_NAME = "nawv_dev_keystore.p12"
        private const val KEY_ALIAS = "nawv_dev"
        private val KEYSTORE_PASSWORD = "nawv-local-dev-store".toCharArray()

        fun shortFingerprint(fullSha256: String): String {
            val parts = fullSha256.split(":").filter { it.isNotBlank() }
            if (parts.size <= 8) return fullSha256
            return "${parts.take(4).joinToString(":")}…${parts.takeLast(4).joinToString(":")}"
        }
    }
}
