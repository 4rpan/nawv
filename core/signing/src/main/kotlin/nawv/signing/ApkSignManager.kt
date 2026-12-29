package nawv.signing

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.android.apksig.ApkSigner
import com.android.apksig.ApkVerifier
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Arrays
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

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
    val sha256Fingerprint: String,
    val usedStreamingFallback: Boolean = false
)

data class ApkSignatureInfo(
    val isSigned: Boolean,
    val certSha256: String?
)

class ApkSignManager(private val context: Context) {

    private val secretStore = AndroidSecretStore(context)

    @Volatile
    private var cachedDistinctPasswordsSupported: Boolean? = null
    private val keystoreOperationsMutex = Mutex()

    private val keystoreFile: File
        get() = File(context.filesDir, KEYSTORE_FILE_NAME)

    private val credentialsFile: File
        get() = File(context.filesDir, CREDENTIALS_FILE_NAME)

    fun getSecretProtectionStatus(): SecretProtectionStatus = secretStore.getProtectionStatus()

    /**
     * Returns true only when this platform's PKCS#12 provider truly enforces distinct
     * storePassword and keyPassword values (neither rejecting them nor silently ignoring keyPassword).
     */
    suspend fun supportsDistinctPkcs12Passwords(): Boolean = withKeystoreLock {
        supportsDistinctPkcs12PasswordsLocked()
    }

    private fun supportsDistinctPkcs12PasswordsLocked(): Boolean {
        cachedDistinctPasswordsSupported?.let { return it }
        val material = loadOrCreateKeyMaterial()
        val supported = probeDistinctPasswordsSupported(
            privateKey = material.privateKey,
            cert = material.cert,
            alias = material.credentials.keyAlias
        )
        cachedDistinctPasswordsSupported = supported
        return supported
    }

    private fun probeDistinctPasswordsSupported(
        privateKey: PrivateKey,
        cert: X509Certificate,
        alias: String
    ): Boolean {
        val probeCreds = KeystoreCredentials(
            storePassword = SigningEnvBackup.generateStrongPassword(),
            keyAlias = alias.trim().ifBlank { SigningEnvBackup.generateDefaultAlias() },
            keyPassword = SigningEnvBackup.generateStrongPassword()
        )
        val packed = runCatching { packKeystoreBytes(privateKey, cert, probeCreds) }.getOrNull()
            ?: return false
        return try {
            val worksWithDistinct = runCatching { verifyRawKeystore(packed, probeCreds) }.isSuccess
            if (!worksWithDistinct) return false
            // Detect providers (e.g., Android BouncyCastle PKCS12) that silently ignore keyPassword
            // and still unlock the private key when storePassword is passed instead.
            val swappedKeyCreds = probeCreds.copy(keyPassword = probeCreds.storePassword)
            val silentlyIgnoredKeyPass = runCatching { verifyRawKeystore(packed, swappedKeyCreds) }.isSuccess
            !silentlyIgnoredKeyPass
        } finally {
            Arrays.fill(packed, 0.toByte())
        }
    }

    suspend fun ensureKeystoreInfo(): KeystoreInfo = withKeystoreLock {
        val material = loadOrCreateKeyMaterial()
        buildKeystoreInfo(material.cert)
    }

    suspend fun rotateKeystore(): KeystoreInfo = withKeystoreLock {
        if (keystoreFile.exists()) {
            keystoreFile.delete()
        }
        clearActiveCredentials()
        secretStore.deleteSealedKeySnapshot()
        val material = loadOrCreateKeyMaterial()
        buildKeystoreInfo(material.cert)
    }

    suspend fun exportRawKeystoreBytes(): ByteArray = withKeystoreLock {
        loadOrCreateKeyMaterial()
        keystoreFile.readBytes()
    }

    suspend fun exportSecretsBundle(): SigningSecretsBundle = withKeystoreLock {
        exportSecretsBundleLocked()
    }

    suspend fun exportSecretsState(): Pair<SigningSecretsBundle, Boolean> = withKeystoreLock {
        val bundle = exportSecretsBundleLocked()
        bundle to supportsDistinctPkcs12PasswordsLocked()
    }

    private fun exportSecretsBundleLocked(): SigningSecretsBundle {
        val material = loadOrCreateKeyMaterial()
        val rawBytes = keystoreFile.readBytes()
        try {
            return SigningSecretsBundle.fromRawKeystore(rawBytes, material.credentials)
        } finally {
            Arrays.fill(rawBytes, 0.toByte())
        }
    }

    /**
     * Repacks the existing RSA private key and X.509 certificate into a new PKCS#12 keystore
     * with the user's chosen [newCredentials] (editable alias and RNG/custom passwords).
     * The signing certificate and SHA-256 fingerprint remain completely unchanged.
     */
    suspend fun updateKeystoreCredentials(
        newCredentials: KeystoreCredentials
    ): SigningSecretsBundle = withKeystoreLock {
        val trimmedAlias = newCredentials.keyAlias.trim()
        require(SigningEnvBackup.isValidAlias(trimmedAlias)) {
            "Enter a valid alias (no spaces or control characters, max ${SigningEnvBackup.MAX_ALIAS_LENGTH} chars)."
        }
        require(newCredentials.storePassword.length >= SigningEnvBackup.MIN_PASSWORD_LENGTH) {
            "SIGNING_STORE_PASSWORD must be at least ${SigningEnvBackup.MIN_PASSWORD_LENGTH} characters."
        }
        require(newCredentials.keyPassword.length >= SigningEnvBackup.MIN_PASSWORD_LENGTH) {
            "SIGNING_KEY_PASSWORD must be at least ${SigningEnvBackup.MIN_PASSWORD_LENGTH} characters."
        }

        val normalized = KeystoreCredentials(
            storePassword = newCredentials.storePassword,
            keyAlias = trimmedAlias,
            keyPassword = newCredentials.keyPassword
        )

        val current = loadOrCreateKeyMaterial()
        if (normalized.storePassword != normalized.keyPassword) {
            val supportsDistinct = cachedDistinctPasswordsSupported ?: probeDistinctPasswordsSupported(
                privateKey = current.privateKey,
                cert = current.cert,
                alias = normalized.keyAlias
            ).also { cachedDistinctPasswordsSupported = it }
            if (!supportsDistinct) {
                throw IllegalStateException(
                    "This Android version requires SIGNING_KEY_PASSWORD to match SIGNING_STORE_PASSWORD for PKCS#12."
                )
            }
        }

        val oldFp = certFingerprint(current.cert, "SHA-256")
        val repacked = try {
            packKeystoreBytes(current.privateKey, current.cert, normalized)
        } catch (e: Exception) {
            if (normalized.storePassword != normalized.keyPassword) {
                throw IllegalStateException(
                    "This Android version does not allow different store and key passwords in PKCS#12.",
                    e
                )
            }
            throw IllegalStateException("Could not repack keystore: ${e.message}", e)
        }

        try {
            val verifiedCert = try {
                verifyRawKeystore(repacked, normalized)
            } catch (e: Exception) {
                if (normalized.storePassword != normalized.keyPassword) {
                    throw IllegalStateException(
                        "This Android version requires SIGNING_KEY_PASSWORD to match SIGNING_STORE_PASSWORD for PKCS#12.",
                        e
                    )
                }
                throw e
            }
            check(certFingerprint(verifiedCert, "SHA-256") == oldFp) {
                "Keystore verification failed: certificate fingerprint changed."
            }
            replaceKeystoreAtomically(repacked)
            saveActiveCredentials(normalized)
            secretStore.saveSealedKeySnapshot(repacked)
            SigningSecretsBundle.fromRawKeystore(repacked, normalized)
        } finally {
            Arrays.fill(repacked, 0.toByte())
        }
    }

    suspend fun previewSecretsBundle(bundle: SigningSecretsBundle): String = withContext(Dispatchers.IO) {
        require(bundle.isComplete) { "Fill in all 4 SIGNING_* fields." }
        val rawBytes = bundle.decodeKeystoreBytes()
        try {
            val cert = verifyRawKeystore(rawBytes, bundle.toCredentials())
            certFingerprint(cert, "SHA-256")
        } finally {
            Arrays.fill(rawBytes, 0.toByte())
        }
    }

    suspend fun importSecretsBundle(bundle: SigningSecretsBundle): KeystoreInfo = withKeystoreLock {
        require(bundle.isComplete) { "Fill in all 4 SIGNING_* fields." }
        val creds = bundle.toCredentials()
        val rawBytes = bundle.decodeKeystoreBytes()
        try {
            val verifiedCert = verifyRawKeystore(rawBytes, creds)
            replaceKeystoreAtomically(rawBytes)
            saveActiveCredentials(creds)
            secretStore.saveSealedKeySnapshot(rawBytes)
            buildKeystoreInfo(verifiedCert)
        } finally {
            Arrays.fill(rawBytes, 0.toByte())
        }
    }

    /**
     * Restores raw keystore bytes from either the currently active keystore or a legacy `.enc` backup.
     */
    suspend fun importVerifiedKeystoreBytes(rawBytes: ByteArray): KeystoreInfo = withKeystoreLock {
        require(rawBytes.isNotEmpty()) { "Decrypted keystore is empty." }
        val candidates = listOfNotNull(loadActiveCredentials(), LEGACY_COMPAT_CREDENTIALS)
        var matched: Pair<KeystoreCredentials, X509Certificate>? = null
        var lastError: Exception? = null
        for (candidate in candidates) {
            try {
                matched = candidate to verifyRawKeystore(rawBytes, candidate)
                break
            } catch (e: Exception) {
                lastError = e
            }
        }
        val (creds, verifiedCert) = matched
            ?: throw IllegalStateException(
                "Could not unlock legacy backup keystore. Use the Import tab with your SIGNING_* credentials.",
                lastError
            )
        replaceKeystoreAtomically(rawBytes)
        saveActiveCredentials(creds)
        secretStore.saveSealedKeySnapshot(rawBytes)
        buildKeystoreInfo(verifiedCert)
    }

    private fun verifyRawKeystore(
        rawBytes: ByteArray,
        credentials: KeystoreCredentials
    ): X509Certificate {
        val storePass = credentials.storePassword.toCharArray()
        val keyPass = credentials.keyPassword.toCharArray()
        try {
            val ks = try {
                KeyStore.getInstance("PKCS12").apply {
                    ByteArrayInputStream(rawBytes).use { bais -> load(bais, storePass) }
                }
            } catch (e: Exception) {
                // Support legacy JKS keystores imported from GitHub Secrets too.
                runCatching {
                    KeyStore.getInstance("JKS").apply {
                        ByteArrayInputStream(rawBytes).use { bais -> load(bais, storePass) }
                    }
                }.getOrElse {
                    throw IllegalStateException(
                        "Could not unlock keystore with SIGNING_STORE_PASSWORD.",
                        e
                    )
                }
            }
            val alias = credentials.keyAlias
            val key = runCatching { ks.getKey(alias, keyPass) as? PrivateKey }.getOrNull()
                ?: throw IllegalStateException(
                    "Could not read private key for alias \"$alias\". Check SIGNING_KEY_ALIAS and SIGNING_KEY_PASSWORD."
                )
            val cert = ks.getCertificate(alias) as? X509Certificate
                ?: throw IllegalStateException("Keystore does not contain a valid certificate for alias \"$alias\".")
            require(key.algorithm.equals(cert.publicKey.algorithm, ignoreCase = true)) {
                "Key and certificate algorithms do not match."
            }
            return cert
        } finally {
            Arrays.fill(storePass, '\u0000')
            Arrays.fill(keyPass, '\u0000')
        }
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
        val existingSig = if (forceResign) null else inspectApkSignature(inputApk)
        if (existingSig?.isSigned == true) {
            if (inputApk.canonicalPath != signedOutputApk.canonicalPath) {
                signedOutputApk.parentFile?.mkdirs()
                FileInputStream(inputApk).use { input ->
                    FileOutputStream(signedOutputApk).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                        output.fd.sync()
                    }
                }
            }
            return@withContext SignOutcome(
                outputApk = signedOutputApk,
                wasSignedLocally = false,
                sha256Fingerprint = existingSig.certSha256 ?: "Pre-signed APK"
            )
        }

        if (!autoSignUnsigned) {
            throw IllegalStateException(
                "APK is unsigned and auto-signing is disabled in Updates options."
            )
        }

        val material = keystoreOperationsMutex.withLock { loadOrCreateKeyMaterial() }
        val privateKey = material.privateKey
        val cert = material.cert
        val activeAlias = material.credentials.keyAlias
        signedOutputApk.parentFile?.mkdirs()

        // Ensure input and output files are distinct so streaming fallback can read safely.
        val samePath = inputApk.canonicalPath == signedOutputApk.canonicalPath
        val actualOutput = if (samePath) {
            File(signedOutputApk.parentFile, "${signedOutputApk.nameWithoutExtension}.signing.tmp.apk")
        } else {
            signedOutputApk
        }

        var usedFallback = false
        try {
            if (actualOutput.exists()) actualOutput.delete()

            val lowHeadroom = availableHeapBytes() < LOW_HEAP_THRESHOLD_BYTES
            if (lowHeadroom) {
                usedFallback = true
                StreamingV3ApkSigner.sign(
                    inputApk = inputApk,
                    outputApk = actualOutput,
                    privateKey = privateKey,
                    certificate = cert,
                    minSdkVersion = V3_MIN_SDK
                )
            } else {
                try {
                    val signerConfig = ApkSigner.SignerConfig.Builder(
                        activeAlias,
                        privateKey,
                        listOf(cert)
                    ).build()
                    val signer = ApkSigner.Builder(listOf(signerConfig))
                        .setInputApk(inputApk)
                        .setOutputApk(actualOutput)
                        .setV1SigningEnabled(false)
                        .setV2SigningEnabled(false)
                        .setV3SigningEnabled(true)
                        .setMinSdkVersion(V3_MIN_SDK)
                        .build()
                    signer.sign()
                } catch (oom: OutOfMemoryError) {
                    // Recover automatically using single-threaded, constant-memory V3 signing.
                    actualOutput.delete()
                    System.gc()
                    usedFallback = true
                    StreamingV3ApkSigner.sign(
                        inputApk = inputApk,
                        outputApk = actualOutput,
                        privateKey = privateKey,
                        certificate = cert,
                        minSdkVersion = V3_MIN_SDK
                    )
                } catch (t: Throwable) {
                    if (t.hasOutOfMemoryCause()) {
                        actualOutput.delete()
                        System.gc()
                        usedFallback = true
                        StreamingV3ApkSigner.sign(
                            inputApk = inputApk,
                            outputApk = actualOutput,
                            privateKey = privateKey,
                            certificate = cert,
                            minSdkVersion = V3_MIN_SDK
                        )
                    } else {
                        throw t
                    }
                }
            }

            if (samePath) {
                if (signedOutputApk.exists()) signedOutputApk.delete()
                if (!actualOutput.renameTo(signedOutputApk)) {
                    actualOutput.copyTo(signedOutputApk, overwrite = true)
                    actualOutput.delete()
                }
            }
        } catch (t: Throwable) {
            actualOutput.delete()
            throw IllegalStateException("APK signing failed: ${t.message ?: t.javaClass.simpleName}", t)
        }

        SignOutcome(
            outputApk = signedOutputApk,
            wasSignedLocally = true,
            sha256Fingerprint = certFingerprint(cert, "SHA-256"),
            usedStreamingFallback = usedFallback
        )
    }

    /**
     * Runs a single ApkVerifier pass to determine whether [apkFile] is validly signed
     * and extract its primary signer certificate SHA-256 fingerprint.
     */
    fun inspectApkSignature(apkFile: File): ApkSignatureInfo {
        return runCatching {
            val result = ApkVerifier.Builder(apkFile)
                .setMinCheckedPlatformVersion(V3_MIN_SDK)
                .build()
                .verify()
            val signed = result.isVerified && result.signerCertificates.isNotEmpty()
            val fp = if (signed) {
                result.signerCertificates.firstOrNull()?.let { certFingerprint(it, "SHA-256") }
            } else {
                null
            }
            ApkSignatureInfo(isSigned = signed, certSha256 = fp)
        }.getOrDefault(ApkSignatureInfo(isSigned = false, certSha256 = null))
    }

    fun isApkSigned(apkFile: File): Boolean = inspectApkSignature(apkFile).isSigned

    fun extractApkCertSha256(apkFile: File): String? = inspectApkSignature(apkFile).certSha256

    private fun availableHeapBytes(): Long {
        val rt = Runtime.getRuntime()
        val used = rt.totalMemory() - rt.freeMemory()
        return (rt.maxMemory() - used).coerceAtLeast(0L)
    }

    private suspend fun <T> withKeystoreLock(block: () -> T): T =
        withContext(Dispatchers.IO) {
            keystoreOperationsMutex.withLock(action = block)
        }

    private fun Throwable.hasOutOfMemoryCause(): Boolean {
        var curr: Throwable? = this
        var depth = 0
        while (curr != null && depth < 10) {
            if (curr is OutOfMemoryError) return true
            val msg = curr.message
            if (msg != null && msg.contains("OOM", ignoreCase = true)) return true
            curr = curr.cause
            depth++
        }
        return false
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

    private data class KeyMaterial(
        val privateKey: PrivateKey,
        val cert: X509Certificate,
        val credentials: KeystoreCredentials
    )

    private fun packKeystoreBytes(
        privateKey: PrivateKey,
        cert: X509Certificate,
        credentials: KeystoreCredentials
    ): ByteArray {
        val storePass = credentials.storePassword.toCharArray()
        val keyPass = credentials.keyPassword.toCharArray()
        return try {
            val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
            ks.setKeyEntry(credentials.keyAlias.trim(), privateKey, keyPass, arrayOf(cert))
            ByteArrayOutputStream().use { baos ->
                ks.store(baos, storePass)
                baos.toByteArray()
            }
        } finally {
            Arrays.fill(storePass, '\u0000')
            Arrays.fill(keyPass, '\u0000')
        }
    }

    private fun generateRandomCredentials(): KeystoreCredentials {
        return KeystoreCredentials(
            storePassword = SigningEnvBackup.generateStrongPassword(),
            keyAlias = SigningEnvBackup.generateDefaultAlias(),
            keyPassword = SigningEnvBackup.generateStrongPassword()
        )
    }

    private fun loadActiveCredentials(): KeystoreCredentials? {
        val file = credentialsFile
        if (!file.exists() || file.length() <= 0L) return null
        return runCatching {
            val raw = file.readBytes()
            val jsonBytes = when {
                raw.size > 4 && raw.copyOfRange(0, 4).contentEquals(CREDS_MAGIC_SEALED) -> {
                    secretStore.unseal(raw.copyOfRange(4, raw.size)) ?: return null
                }
                raw.size > 4 && raw.copyOfRange(0, 4).contentEquals(CREDS_MAGIC_PLAIN) -> {
                    raw.copyOfRange(4, raw.size)
                }
                else -> return null
            }
            try {
                val obj = JSONObject(String(jsonBytes, Charsets.UTF_8))
                val storePass = obj.optString("storePassword")
                val alias = obj.optString("keyAlias")
                val keyPass = obj.optString("keyPassword")
                if (storePass.isEmpty() || alias.isBlank() || keyPass.isEmpty()) {
                    null
                } else {
                    KeystoreCredentials(storePass, alias.trim(), keyPass)
                }
            } finally {
                Arrays.fill(jsonBytes, 0.toByte())
                Arrays.fill(raw, 0.toByte())
            }
        }.getOrNull()
    }

    private fun saveActiveCredentials(credentials: KeystoreCredentials) {
        val jsonBytes = JSONObject().apply {
            put("storePassword", credentials.storePassword)
            put("keyAlias", credentials.keyAlias.trim())
            put("keyPassword", credentials.keyPassword)
        }.toString().toByteArray(Charsets.UTF_8)
        try {
            val sealed = secretStore.seal(jsonBytes)
            val payload = if (sealed != null) CREDS_MAGIC_SEALED + sealed else CREDS_MAGIC_PLAIN + jsonBytes
            val target = credentialsFile
            val tmp = File(context.filesDir, "$CREDENTIALS_FILE_NAME.tmp")
            FileOutputStream(tmp).use { fos ->
                fos.write(payload)
                fos.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }
        } finally {
            Arrays.fill(jsonBytes, 0.toByte())
        }
    }

    private fun clearActiveCredentials() {
        runCatching {
            val file = credentialsFile
            if (file.exists()) file.delete()
        }
    }

    private fun loadKeyPairFromBytes(
        rawBytes: ByteArray,
        credentials: KeystoreCredentials
    ): Pair<PrivateKey, X509Certificate>? {
        val storePass = credentials.storePassword.toCharArray()
        val keyPass = credentials.keyPassword.toCharArray()
        return try {
            val ks = runCatching {
                KeyStore.getInstance("PKCS12").apply {
                    ByteArrayInputStream(rawBytes).use { load(it, storePass) }
                }
            }.getOrElse {
                runCatching {
                    KeyStore.getInstance("JKS").apply {
                        ByteArrayInputStream(rawBytes).use { load(it, storePass) }
                    }
                }.getOrNull() ?: return null
            }
            val key = ks.getKey(credentials.keyAlias, keyPass) as? PrivateKey
            val cert = ks.getCertificate(credentials.keyAlias) as? X509Certificate
            if (key != null && cert != null) key to cert else null
        } catch (_: Exception) {
            null
        } finally {
            Arrays.fill(storePass, '\u0000')
            Arrays.fill(keyPass, '\u0000')
        }
    }

    private fun tryLoadMaterial(rawBytes: ByteArray, storedCreds: KeystoreCredentials?): KeyMaterial? {
        val candidates = listOfNotNull(storedCreds, LEGACY_COMPAT_CREDENTIALS)
        for (candidate in candidates) {
            val loaded = loadKeyPairFromBytes(rawBytes, candidate)
            if (loaded != null) {
                if (storedCreds == null || storedCreds != candidate) {
                    saveActiveCredentials(candidate)
                }
                return KeyMaterial(loaded.first, loaded.second, candidate)
            }
        }
        return null
    }

    @Synchronized
    private fun loadOrCreateKeyMaterial(): KeyMaterial {
        val storedCreds = loadActiveCredentials()
        val file = keystoreFile
        if (file.exists() && file.length() > 0L) {
            val raw = runCatching { file.readBytes() }.getOrNull()
            if (raw != null) {
                try {
                    val loaded = tryLoadMaterial(raw, storedCreds)
                    if (loaded != null) {
                        if (!secretStore.hasSnapshot()) {
                            secretStore.saveSealedKeySnapshot(raw)
                        }
                        return loaded
                    }
                } finally {
                    Arrays.fill(raw, 0.toByte())
                }
            }
        }

        // Automatically recover from the AndroidKeyStore-sealed local snapshot if available (zero PIN).
        val snapshotBytes = secretStore.loadSealedKeySnapshot()
        if (snapshotBytes != null) {
            try {
                val recovered = tryLoadMaterial(snapshotBytes, storedCreds)
                if (recovered != null) {
                    replaceKeystoreAtomically(snapshotBytes)
                    return recovered
                }
            } finally {
                Arrays.fill(snapshotBytes, 0.toByte())
            }
        }

        val keyPairGen = KeyPairGenerator.getInstance("RSA")
        keyPairGen.initialize(2048)
        val keyPair = keyPairGen.generateKeyPair()
        val cert = SelfSignedCertGenerator.generateRsaCert(
            keyPair = keyPair,
            commonName = "nawv Signing Key",
            organization = "nawv"
        )

        var chosenCreds = generateRandomCredentials()
        var packedBytes = packKeystoreBytes(keyPair.private, cert, chosenCreds)
        val verifiedDistinct = runCatching { verifyRawKeystore(packedBytes, chosenCreds) }.isSuccess
        val ignoredKeyPass = verifiedDistinct && runCatching {
            verifyRawKeystore(packedBytes, chosenCreds.copy(keyPassword = chosenCreds.storePassword))
        }.isSuccess
        val trulyDistinct = verifiedDistinct && !ignoredKeyPass
        cachedDistinctPasswordsSupported = trulyDistinct
        if (!trulyDistinct) {
            // Fall back to a single fresh CSPRNG password if the platform PKCS#12 provider
            // rejects or silently ignores a distinct keyPassword.
            Arrays.fill(packedBytes, 0.toByte())
            val sharedRandomPass = SigningEnvBackup.generateStrongPassword()
            chosenCreds = chosenCreds.copy(storePassword = sharedRandomPass, keyPassword = sharedRandomPass)
            packedBytes = packKeystoreBytes(keyPair.private, cert, chosenCreds)
        }

        try {
            replaceKeystoreAtomically(packedBytes)
            saveActiveCredentials(chosenCreds)
            secretStore.saveSealedKeySnapshot(packedBytes)
        } finally {
            Arrays.fill(packedBytes, 0.toByte())
        }
        return KeyMaterial(keyPair.private, cert, chosenCreds)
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
        private const val LOW_HEAP_THRESHOLD_BYTES = 48L * 1024L * 1024L
        private const val KEYSTORE_FILE_NAME = "nawv_dev_keystore.p12"
        private const val CREDENTIALS_FILE_NAME = ".nawv_ks_creds.bin"
        private val CREDS_MAGIC_SEALED = "AKS1".toByteArray(Charsets.US_ASCII)
        private val CREDS_MAGIC_PLAIN = "RAW1".toByteArray(Charsets.US_ASCII)
        // Read-only fallback solely to unlock pre-existing keystores created before CSPRNG credentials existed.
        private val LEGACY_COMPAT_CREDENTIALS = KeystoreCredentials(
            storePassword = "nawv-local-dev-store",
            keyAlias = "nawv_dev",
            keyPassword = "nawv-local-dev-store"
        )

        fun shortFingerprint(fullSha256: String): String {
            val parts = fullSha256.split(":").filter { it.isNotBlank() }
            if (parts.size <= 8) return fullSha256
            return "${parts.take(4).joinToString(":")}…${parts.takeLast(4).joinToString(":")}"
        }
    }
}
