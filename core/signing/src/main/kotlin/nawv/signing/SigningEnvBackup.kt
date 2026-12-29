package nawv.signing

import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod

data class KeystoreCredentials(
    val storePassword: String,
    val keyAlias: String,
    val keyPassword: String
)

/**
 * Exact 4-key bundle matching GitHub Actions release workflow secrets and `.env` backup files.
 */
data class SigningSecretsBundle(
    val keystoreBase64: String,
    val storePassword: String,
    val keyAlias: String,
    val keyPassword: String
) {
    val isComplete: Boolean
        get() = keystoreBase64.isNotBlank() &&
            storePassword.isNotEmpty() &&
            keyAlias.isNotBlank() &&
            keyPassword.isNotEmpty()

    fun decodeKeystoreBytes(): ByteArray {
        val cleaned = keystoreBase64.filterNot { it.isWhitespace() }
        if (cleaned.isEmpty()) throw IllegalArgumentException("SIGNING_KEYSTORE_BASE64 is empty.")
        return try {
            Base64.decode(cleaned, Base64.DEFAULT)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException("SIGNING_KEYSTORE_BASE64 is not valid base64.", e)
        }
    }

    fun toCredentials(): KeystoreCredentials = KeystoreCredentials(
        storePassword = storePassword,
        keyAlias = keyAlias.trim(),
        keyPassword = keyPassword
    )

    fun toEnvText(): String = SigningEnvBackup.formatEnv(this)

    companion object {
        fun fromRawKeystore(rawBytes: ByteArray, credentials: KeystoreCredentials): SigningSecretsBundle {
            require(rawBytes.isNotEmpty()) { "Keystore data is empty." }
            val b64 = Base64.encodeToString(rawBytes, Base64.NO_WRAP)
            return SigningSecretsBundle(
                keystoreBase64 = b64,
                storePassword = credentials.storePassword,
                keyAlias = credentials.keyAlias,
                keyPassword = credentials.keyPassword
            )
        }
    }
}

data class ZipBackupInspection(
    val envEntryName: String,
    val isEncrypted: Boolean
)

/**
 * Handles `.env` serialization/parsing and AES-256 password-protected `.zip` backups
 * using the exact key names consumed by `.github/workflows/release.yml`.
 */
object SigningEnvBackup {

    const val KEY_STORE_B64 = "SIGNING_KEYSTORE_BASE64"
    const val KEY_STORE_PASSWORD = "SIGNING_STORE_PASSWORD"
    const val KEY_ALIAS = "SIGNING_KEY_ALIAS"
    const val KEY_PASSWORD = "SIGNING_KEY_PASSWORD"

    const val ENV_ENTRY_NAME = "signing.env"
    const val ZIP_FILE_NAME = "nawv-signing-backup.zip"
    const val MIN_PASSWORD_LENGTH = 4
    const val DEFAULT_PASSWORD_LENGTH = 24
    const val MAX_ALIAS_LENGTH = 64

    private const val PASSWORD_ALPHABET =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    private const val ALIAS_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789"
    private val secureRandom = SecureRandom()

    fun isValidPassword(password: String): Boolean = password.length >= MIN_PASSWORD_LENGTH

    fun isValidAlias(alias: String): Boolean {
        val trimmed = alias.trim()
        return trimmed.isNotEmpty() &&
            trimmed.length <= MAX_ALIAS_LENGTH &&
            trimmed.none { it.isISOControl() || it.isWhitespace() }
    }

    /**
     * Generates a cryptographically strong, .env/shell-safe password using [SecureRandom].
     */
    fun generateStrongPassword(length: Int = DEFAULT_PASSWORD_LENGTH): String {
        val safeLen = length.coerceAtLeast(MIN_PASSWORD_LENGTH)
        val chars = CharArray(safeLen) { PASSWORD_ALPHABET[secureRandom.nextInt(PASSWORD_ALPHABET.length)] }
        return String(chars)
    }

    /**
     * Generates a unique, readable default alias (editable by the user anytime).
     */
    fun generateDefaultAlias(): String {
        val suffix = CharArray(6) { ALIAS_ALPHABET[secureRandom.nextInt(ALIAS_ALPHABET.length)] }
        return "nawv_${String(suffix)}"
    }

    /**
     * Returns a short uppercase hex SHA-256 checksum of the cleaned Base64 keystore payload
     * so users can verify repacks even when the PKCS#12 header prefix looks identical.
     */
    fun base64Checksum(keystoreBase64: String, hexChars: Int = 8): String {
        val cleaned = keystoreBase64.filterNot { it.isWhitespace() }
        if (cleaned.isEmpty()) return ""
        val digest = MessageDigest.getInstance("SHA-256").digest(cleaned.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02X".format(it) }.take(hexChars.coerceIn(4, 64))
    }

    fun formatEnv(bundle: SigningSecretsBundle): String = buildString {
        appendLine("$KEY_STORE_B64=${bundle.keystoreBase64.filterNot { it.isWhitespace() }}")
        appendLine("$KEY_STORE_PASSWORD=${formatEnvValue(bundle.storePassword)}")
        appendLine("$KEY_ALIAS=${formatEnvValue(bundle.keyAlias.trim())}")
        append("$KEY_PASSWORD=${formatEnvValue(bundle.keyPassword)}")
    }

    fun parseEnv(rawText: String): SigningSecretsBundle {
        val values = LinkedHashMap<String, String>()
        rawText.lineSequence().forEach { originalLine ->
            var line = originalLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach
            if (line.startsWith("export ") || line.startsWith("export\t")) {
                line = line.removePrefix("export").trimStart()
            }
            val eq = line.indexOf('=')
            if (eq <= 0) return@forEach
            val key = line.substring(0, eq).trim()
            val rawVal = line.substring(eq + 1).trim()
            values[key] = unquoteEnvValue(rawVal)
        }
        return SigningSecretsBundle(
            keystoreBase64 = values[KEY_STORE_B64].orEmpty().filterNot { it.isWhitespace() },
            storePassword = values[KEY_STORE_PASSWORD].orEmpty(),
            keyAlias = values[KEY_ALIAS].orEmpty().trim(),
            keyPassword = values[KEY_PASSWORD].orEmpty()
        )
    }

    /**
     * Writes an AES-256 password-protected `.zip` containing `signing.env`.
     * Standard zip tools (7-Zip, Files apps, macOS/Linux) can extract it with [password].
     */
    fun createEncryptedZip(
        targetZipFile: File,
        bundle: SigningSecretsBundle,
        password: CharArray
    ) {
        require(bundle.isComplete) { "Signing secrets are incomplete." }
        require(password.size >= MIN_PASSWORD_LENGTH) {
            "Use a password of at least $MIN_PASSWORD_LENGTH characters."
        }
        if (targetZipFile.exists()) {
            targetZipFile.delete()
        }
        targetZipFile.parentFile?.mkdirs()

        val envBytes = bundle.toEnvText().toByteArray(Charsets.UTF_8)
        val zipFile = ZipFile(targetZipFile, password)
        val params = ZipParameters().apply {
            fileNameInZip = ENV_ENTRY_NAME
            compressionMethod = CompressionMethod.DEFLATE
            isEncryptFiles = true
            encryptionMethod = EncryptionMethod.AES
            aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
        }
        ByteArrayInputStream(envBytes).use { input ->
            zipFile.addStream(input, params)
        }
    }

    /**
     * Inspects a `.zip` file to locate the `.env` entry and determine if a password is required.
     */
    fun inspectZip(zipFile: File): ZipBackupInspection {
        val zf = ZipFile(zipFile)
        if (!zf.isValidZipFile) {
            throw IllegalArgumentException("Selected file is not a valid .zip archive.")
        }
        val headers = zf.fileHeaders
        val target = headers.firstOrNull { !it.isDirectory && it.fileName.substringAfterLast('/').equals(ENV_ENTRY_NAME, ignoreCase = true) }
            ?: headers.firstOrNull { !it.isDirectory && it.fileName.endsWith(".env", ignoreCase = true) }
            ?: throw IllegalArgumentException("Archive does not contain a signing.env file.")
        return ZipBackupInspection(
            envEntryName = target.fileName,
            isEncrypted = target.isEncrypted
        )
    }

    /**
     * Extracts and parses the `.env` entry inside [zipFile].
     * Throws [WrongPinException] when the supplied password is incorrect.
     */
    fun readBundleFromZip(
        zipFile: File,
        password: CharArray? = null
    ): SigningSecretsBundle {
        val inspection = inspectZip(zipFile)
        val zf = if (inspection.isEncrypted) {
            if (password == null || password.isEmpty()) {
                throw WrongPinException("Enter the archive password.")
            }
            ZipFile(zipFile, password)
        } else {
            ZipFile(zipFile)
        }
        val header = zf.getFileHeader(inspection.envEntryName)
            ?: throw IllegalArgumentException("Could not locate ${inspection.envEntryName} inside archive.")
        return try {
            val text = zf.getInputStream(header).use { input ->
                input.bufferedReader(Charsets.UTF_8).readText()
            }
            val bundle = parseEnv(text)
            if (!bundle.isComplete) {
                throw IllegalArgumentException("signing.env is missing one or more required SIGNING_* keys.")
            }
            bundle
        } catch (e: ZipException) {
            if (e.type == ZipException.Type.WRONG_PASSWORD ||
                e.message?.contains("password", ignoreCase = true) == true
            ) {
                throw WrongPinException("Incorrect archive password.")
            }
            throw IllegalArgumentException("Could not read archive: ${e.message ?: "corrupted zip"}", e)
        }
    }

    private fun formatEnvValue(value: String): String {
        val needsQuotes = value.isEmpty() || value.any { ch ->
            ch.isWhitespace() || ch == '#' || ch == '"' || ch == '\'' || ch == '=' || ch == '$' || ch == '\\'
        }
        if (!needsQuotes) return value
        val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
        return "\"$escaped\""
    }

    private fun unquoteEnvValue(raw: String): String {
        if (raw.length >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            return raw.substring(1, raw.length - 1)
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
        }
        if (raw.length >= 2 && raw.startsWith("'") && raw.endsWith("'")) {
            return raw.substring(1, raw.length - 1)
        }
        return raw
    }
}
