package nawv.signing

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.KeyStore
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

enum class SecretProtectionStatus(val label: String) {
    STRONGBOX("StrongBox Keystore"),
    HARDWARE_BACKED("Hardware-backed Keystore"),
    ANDROID_KEYSTORE("Android Keystore"),
    STANDARD("App-private storage")
}

/**
 * Manages device-bound AES-256-GCM secrets in the platform AndroidKeyStore with zero user PIN.
 *
 * Used automatically on startup to:
 *  - Keep a hardware-sealed local snapshot of the V3 signing keystore inside app-private storage
 *    so unexpected corruption recovers silently.
 *  - Report real device-level key protection capabilities to the UI.
 *
 * Note: Android clears AndroidKeyStore keys when an app is uninstalled, so same-signature in-place
 * updates preserve both the keystore and its AndroidKeyStore seal automatically.
 */
class AndroidSecretStore(private val context: Context) {

    private val snapshotFile: File
        get() = File(context.filesDir, SNAPSHOT_FILE_NAME)

    fun hasSnapshot(): Boolean = snapshotFile.exists() && snapshotFile.length() > 0L

    fun getProtectionStatus(): SecretProtectionStatus {
        return runCatching {
            val key = getOrCreateMasterKey() ?: return SecretProtectionStatus.STANDARD
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val factory = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE_PROVIDER)
                val info = factory.getKeySpec(key, KeyInfo::class.java) as? KeyInfo
                if (info != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        when (info.securityLevel) {
                            KeyProperties.SECURITY_LEVEL_STRONGBOX ->
                                return SecretProtectionStatus.STRONGBOX
                            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ->
                                return SecretProtectionStatus.HARDWARE_BACKED
                        }
                    }
                    @Suppress("DEPRECATION")
                    if (info.isInsideSecureHardware) {
                        return SecretProtectionStatus.HARDWARE_BACKED
                    }
                }
            }
            SecretProtectionStatus.ANDROID_KEYSTORE
        }.getOrDefault(SecretProtectionStatus.STANDARD)
    }

    /**
     * Encrypts [plainBytes] using the AndroidKeyStore AES-256-GCM master key.
     * Returns null if AndroidKeyStore is unavailable in the current runtime environment.
     */
    fun seal(plainBytes: ByteArray): ByteArray? {
        if (plainBytes.isEmpty()) return null
        return runCatching {
            val key = getOrCreateMasterKey() ?: return null
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plainBytes)

            ByteArrayOutputStream().use { out ->
                DataOutputStream(out).use { dos ->
                    dos.writeByte(ENVELOPE_VERSION)
                    dos.writeShort(iv.size)
                    dos.write(iv)
                    dos.writeInt(ciphertext.size)
                    dos.write(ciphertext)
                }
                out.toByteArray()
            }
        }.getOrNull()
    }

    /**
     * Decrypts bytes previously produced by [seal]. Returns null on missing key,
     * tampering, or AndroidKeyStore unavailability.
     */
    fun unseal(sealedBytes: ByteArray): ByteArray? {
        if (sealedBytes.size < 1 + 2 + 4) return null
        return runCatching {
            val key = getExistingMasterKey() ?: return null
            DataInputStream(ByteArrayInputStream(sealedBytes)).use { dis ->
                val version = dis.readUnsignedByte()
                if (version != ENVELOPE_VERSION) return null
                val ivLen = dis.readUnsignedShort()
                if (ivLen !in 12..32 || ivLen > dis.available()) return null
                val iv = ByteArray(ivLen)
                dis.readFully(iv)
                val ctLen = dis.readInt()
                if (ctLen <= 0 || ctLen > MAX_PAYLOAD_BYTES || ctLen > dis.available()) return null
                val ciphertext = ByteArray(ctLen)
                dis.readFully(ciphertext)

                val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                cipher.doFinal(ciphertext)
            }
        }.getOrNull()
    }

    /**
     * Saves a sealed snapshot of the raw PKCS#12 V3 signing keystore inside app-private storage.
     */
    fun saveSealedKeySnapshot(rawKeystoreBytes: ByteArray): Boolean {
        val sealed = seal(rawKeystoreBytes) ?: return false
        return runCatching {
            val target = snapshotFile
            target.parentFile?.mkdirs()
            val tmp = File(context.filesDir, "$SNAPSHOT_FILE_NAME.tmp")
            FileOutputStream(tmp).use { fos ->
                fos.write(sealed)
                fos.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }
            true
        }.getOrDefault(false)
    }

    /**
     * Attempts to unseal and return the locally stored V3 keystore snapshot.
     * Caller should verify and wipe the returned array when finished.
     */
    fun loadSealedKeySnapshot(): ByteArray? {
        val file = snapshotFile
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return runCatching {
            val sealed = file.readBytes()
            try {
                unseal(sealed)
            } finally {
                Arrays.fill(sealed, 0.toByte())
            }
        }.getOrNull()
    }

    fun deleteSealedKeySnapshot() {
        runCatching {
            val file = snapshotFile
            if (file.exists()) file.delete()
        }
    }

    private val gitHubPatFile: File
        get() = File(context.filesDir, GITHUB_PAT_FILE_NAME)

    fun hasGitHubPat(): Boolean = gitHubPatFile.exists() && gitHubPatFile.length() > 0L

    /**
     * Encrypts and stores a GitHub Personal Access Token inside app-private storage
     * using the device-bound AndroidKeyStore AES-256-GCM master key.
     */
    fun saveGitHubPat(token: String): Boolean {
        val trimmed = token.trim()
        if (trimmed.isEmpty()) return false
        val plain = trimmed.toByteArray(Charsets.UTF_8)
        return try {
            val sealed = seal(plain) ?: return false
            writeFileAtomically(gitHubPatFile, "$GITHUB_PAT_FILE_NAME.tmp", sealed)
        } finally {
            Arrays.fill(plain, 0.toByte())
        }
    }

    /**
     * Decrypts and returns the saved GitHub Personal Access Token, or null if absent or unreadable.
     */
    fun loadGitHubPat(): String? {
        val file = gitHubPatFile
        if (!file.exists() || !file.isFile || file.length() <= 0L) return null
        return runCatching {
            val sealed = file.readBytes()
            val plain = try {
                unseal(sealed)
            } finally {
                Arrays.fill(sealed, 0.toByte())
            } ?: return@runCatching null
            try {
                String(plain, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
            } finally {
                Arrays.fill(plain, 0.toByte())
            }
        }.getOrNull()
    }

    fun clearGitHubPat() {
        runCatching {
            val file = gitHubPatFile
            if (file.exists()) file.delete()
        }
    }

    private fun writeFileAtomically(target: File, tempName: String, bytes: ByteArray): Boolean =
        runCatching {
            target.parentFile?.mkdirs()
            val tmp = File(context.filesDir, tempName)
            FileOutputStream(tmp).use { fos ->
                fos.write(bytes)
                fos.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            }
            true
        }.getOrDefault(false)

    private fun getExistingMasterKey(): SecretKey? {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply { load(null) }
        return ks.getKey(KEY_ALIAS, null) as? SecretKey
    }

    @Synchronized
    private fun getOrCreateMasterKey(): SecretKey? {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE_PROVIDER
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(AES_KEY_BITS)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        const val SNAPSHOT_FILE_NAME = ".nawv_key_snapshot.bin"
        const val GITHUB_PAT_FILE_NAME = ".nawv_github_pat.bin"
        private const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "nawv_device_secret_key_v1"
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val AES_KEY_BITS = 256
        private const val GCM_TAG_BITS = 128
        private const val ENVELOPE_VERSION = 1
        private const val MAX_PAYLOAD_BYTES = 1024 * 1024
    }
}
