package nawv.signing

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.security.SecureRandom
import java.util.Arrays
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class KeyBackupMetadata(
    val createdAtMillis: Long,
    val fingerprintPreview: String,
    val version: Int
)

/**
 * Encrypts and decrypts the local V3 PKCS#12 signing keystore using a user-supplied PIN.
 *
 * Envelope format (big-endian):
 *  - 8 bytes ASCII magic: "NAWVKBK1"
 *  - 1 byte format version (1)
 *  - 8 bytes creation timestamp (epoch millis)
 *  - 2 bytes unsigned length + UTF-8 fingerprint preview (non-secret label)
 *  - 4 bytes PBKDF2 iteration count
 *  - 16 bytes random salt
 *  - 12 bytes random GCM IV
 *  - 4 bytes ciphertext length + AES-256-GCM ciphertext (with 128-bit tag)
 *
 * The entire header prior to the ciphertext is bound as GCM Additional Authenticated Data (AAD),
 * so tampering with metadata or ciphertext fails decryption.
 */
object KeyBackupCrypto {

    private val MAGIC = "NAWVKBK1".toByteArray(Charsets.US_ASCII)
    private const val FORMAT_VERSION: Byte = 1
    private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_ITERATIONS = 120_000
    private const val MIN_ITERATIONS = 50_000
    private const val MAX_ITERATIONS = 500_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private const val MAX_PREVIEW_BYTES = 128
    private const val MAX_CIPHERTEXT_BYTES = 1024 * 1024 // 1 MB safety cap

    const val MIN_PIN_LENGTH = 4
    const val MAX_PIN_LENGTH = 8
    const val BACKUP_FILE_NAME = ".nawv_key_backup.enc"

    fun isValidPin(pin: String): Boolean =
        pin.length in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it in '0'..'9' }

    fun encryptKeystore(
        rawKeystoreBytes: ByteArray,
        pin: CharArray,
        fingerprintPreview: String,
        createdAtMillis: Long = System.currentTimeMillis()
    ): ByteArray {
        require(rawKeystoreBytes.isNotEmpty()) { "Keystore data is empty." }
        require(pin.size in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it in '0'..'9' }) {
            "PIN must be $MIN_PIN_LENGTH–$MAX_PIN_LENGTH digits."
        }

        val secureRandom = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
        val previewBytes = fingerprintPreview.take(48).toByteArray(Charsets.UTF_8)

        val headerBytes = ByteArrayOutputStream().use { headerOut ->
            DataOutputStream(headerOut).use { dos ->
                dos.write(MAGIC)
                dos.writeByte(FORMAT_VERSION.toInt())
                dos.writeLong(createdAtMillis)
                dos.writeShort(previewBytes.size)
                dos.write(previewBytes)
                dos.writeInt(PBKDF2_ITERATIONS)
                dos.write(salt)
                dos.write(iv)
            }
            headerOut.toByteArray()
        }

        val derivedKey = deriveAesKeyBytes(pin, salt, PBKDF2_ITERATIONS)
        val ciphertext = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val keySpec = SecretKeySpec(derivedKey, "AES")
            cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(headerBytes)
            cipher.doFinal(rawKeystoreBytes)
        } finally {
            Arrays.fill(derivedKey, 0.toByte())
        }

        return ByteArrayOutputStream().use { out ->
            DataOutputStream(out).use { dos ->
                dos.write(headerBytes)
                dos.writeInt(ciphertext.size)
                dos.write(ciphertext)
            }
            out.toByteArray()
        }
    }

    fun peekMetadata(envelopeBytes: ByteArray): KeyBackupMetadata {
        return parseEnvelope(envelopeBytes).metadata
    }

    fun decryptKeystore(envelopeBytes: ByteArray, pin: CharArray): ByteArray {
        require(pin.size in MIN_PIN_LENGTH..MAX_PIN_LENGTH && pin.all { it in '0'..'9' }) {
            "Enter a valid $MIN_PIN_LENGTH–$MAX_PIN_LENGTH digit PIN."
        }
        val parsed = parseEnvelope(envelopeBytes)
        val derivedKey = deriveAesKeyBytes(pin, parsed.salt, parsed.iterations)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val keySpec = SecretKeySpec(derivedKey, "AES")
            cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(GCM_TAG_BITS, parsed.iv))
            cipher.updateAAD(parsed.headerBytes)
            cipher.doFinal(parsed.ciphertext)
        } catch (_: AEADBadTagException) {
            throw WrongPinException("Incorrect PIN or corrupted backup file.")
        } catch (_: Exception) {
            throw WrongPinException("Could not decrypt backup file.")
        } finally {
            Arrays.fill(derivedKey, 0.toByte())
        }
    }

    private data class ParsedEnvelope(
        val metadata: KeyBackupMetadata,
        val headerBytes: ByteArray,
        val iterations: Int,
        val salt: ByteArray,
        val iv: ByteArray,
        val ciphertext: ByteArray
    )

    private fun parseEnvelope(envelopeBytes: ByteArray): ParsedEnvelope {
        if (envelopeBytes.size < MAGIC.size + 1 + 8 + 2 + 4 + SALT_BYTES + IV_BYTES + 4) {
            throw IllegalArgumentException("Backup file is invalid or incomplete.")
        }
        val bais = ByteArrayInputStream(envelopeBytes)
        val dis = DataInputStream(bais)

        val magic = ByteArray(MAGIC.size)
        dis.readFully(magic)
        if (!magic.contentEquals(MAGIC)) {
            throw IllegalArgumentException("Not a valid nawv encrypted key backup.")
        }

        val version = dis.readByte()
        if (version != FORMAT_VERSION) {
            throw IllegalArgumentException("Unsupported key backup version ($version).")
        }

        val createdAtMillis = dis.readLong()
        val previewLen = dis.readUnsignedShort()
        if (previewLen > MAX_PREVIEW_BYTES || previewLen > dis.available()) {
            throw IllegalArgumentException("Backup metadata is corrupted.")
        }
        val previewBytes = ByteArray(previewLen)
        dis.readFully(previewBytes)
        val fingerprintPreview = String(previewBytes, Charsets.UTF_8)

        val iterations = dis.readInt()
        if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) {
            throw IllegalArgumentException("Invalid encryption parameters in backup file.")
        }

        val salt = ByteArray(SALT_BYTES)
        dis.readFully(salt)
        val iv = ByteArray(IV_BYTES)
        dis.readFully(iv)

        val headerLen = MAGIC.size + 1 + 8 + 2 + previewLen + 4 + SALT_BYTES + IV_BYTES
        val headerBytes = envelopeBytes.copyOfRange(0, headerLen)

        val ciphertextLen = dis.readInt()
        if (ciphertextLen <= 0 || ciphertextLen > MAX_CIPHERTEXT_BYTES || ciphertextLen > dis.available()) {
            throw IllegalArgumentException("Backup payload is corrupted.")
        }
        val ciphertext = ByteArray(ciphertextLen)
        dis.readFully(ciphertext)

        return ParsedEnvelope(
            metadata = KeyBackupMetadata(
                createdAtMillis = createdAtMillis,
                fingerprintPreview = fingerprintPreview,
                version = version.toInt()
            ),
            headerBytes = headerBytes,
            iterations = iterations,
            salt = salt,
            iv = iv,
            ciphertext = ciphertext
        )
    }

    private fun deriveAesKeyBytes(pin: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin, salt, iterations, KEY_BITS)
        return try {
            SecretKeyFactory.getInstance(PBKDF2_ALGORITHM).generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}

class WrongPinException(message: String) : IllegalStateException(message)
