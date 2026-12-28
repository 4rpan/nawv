package nawv.signing

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Generates a valid DER-encoded X.509 v3 self-signed certificate for an RSA KeyPair
 * using only standard JCA APIs (no BouncyCastle dependency required).
 */
object SelfSignedCertGenerator {

    private val OID_SHA256_WITH_RSA = intArrayOf(1, 2, 840, 113549, 1, 1, 11)
    private val OID_COMMON_NAME = intArrayOf(2, 5, 4, 3)
    private val OID_ORGANIZATION = intArrayOf(2, 5, 4, 10)
    private val OID_BASIC_CONSTRAINTS = intArrayOf(2, 5, 29, 19)

    fun generateRsaCert(
        keyPair: KeyPair,
        commonName: String = "nawv Local Dev",
        organization: String = "nawv",
        validityYears: Int = 25
    ): X509Certificate {
        val now = System.currentTimeMillis() - 60_000L
        val notBefore = Date(now)
        val notAfter = Date(now + validityYears * 365L * 24L * 60L * 60L * 1000L)

        val serialBytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        serialBytes[0] = (serialBytes[0].toInt() and 0x7F).toByte()
        if (serialBytes[0].toInt() == 0) serialBytes[0] = 1
        val serial = BigInteger(1, serialBytes)

        val sigAlgId = derSequence(
            derOid(OID_SHA256_WITH_RSA),
            byteArrayOf(0x05, 0x00) // NULL
        )

        val nameDer = derName(commonName = commonName, organization = organization)
        val validityDer = derSequence(
            derUtcTime(notBefore),
            derUtcTime(notAfter)
        )
        val subjectPublicKeyInfo = keyPair.public.encoded

        // v3 extension: BasicConstraints (CA=false)
        val basicConstraintsExt = derSequence(
            derOid(OID_BASIC_CONSTRAINTS),
            derOctetString(derSequence())
        )
        val extensionsExplicit = derExplicitTag(0xA3, derSequence(basicConstraintsExt))

        val tbsCertificate = derSequence(
            derExplicitTag(0xA0, derInteger(BigInteger.valueOf(2))), // v3 = 2
            derInteger(serial),
            sigAlgId,
            nameDer, // issuer
            validityDer,
            nameDer, // subject
            subjectPublicKeyInfo,
            extensionsExplicit
        )

        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(keyPair.private)
        signer.update(tbsCertificate)
        val signatureBytes = signer.sign()

        val fullCertDer = derSequence(
            tbsCertificate,
            sigAlgId,
            derBitString(signatureBytes)
        )

        val factory = CertificateFactory.getInstance("X.509")
        return factory.generateCertificate(ByteArrayInputStream(fullCertDer)) as X509Certificate
    }

    private fun derName(commonName: String, organization: String): ByteArray {
        val rdnCn = derSet(
            derSequence(
                derOid(OID_COMMON_NAME),
                derUtf8String(commonName)
            )
        )
        val rdnOrg = derSet(
            derSequence(
                derOid(OID_ORGANIZATION),
                derUtf8String(organization)
            )
        )
        return derSequence(rdnOrg, rdnCn)
    }

    private fun derUtcTime(date: Date): ByteArray {
        val sdf = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val bytes = sdf.format(date).toByteArray(StandardCharsets.US_ASCII)
        return derTag(0x17, bytes)
    }

    private fun derUtf8String(value: String): ByteArray =
        derTag(0x0C, value.toByteArray(StandardCharsets.UTF_8))

    private fun derInteger(value: BigInteger): ByteArray =
        derTag(0x02, value.toByteArray())

    private fun derOctetString(content: ByteArray): ByteArray =
        derTag(0x04, content)

    private fun derBitString(content: ByteArray): ByteArray {
        val withUnusedBits = ByteArray(content.size + 1)
        withUnusedBits[0] = 0x00
        System.arraycopy(content, 0, withUnusedBits, 1, content.size)
        return derTag(0x03, withUnusedBits)
    }

    private fun derOid(arc: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arc[0] * 40 + arc[1])
        for (i in 2 until arc.size) {
            writeBase128(out, arc[i])
        }
        return derTag(0x06, out.toByteArray())
    }

    private fun writeBase128(out: ByteArrayOutputStream, value: Int) {
        if (value == 0) {
            out.write(0)
            return
        }
        val stack = IntArray(5)
        var count = 0
        var v = value
        while (v > 0) {
            stack[count++] = v and 0x7F
            v = v ushr 7
        }
        for (i in count - 1 downTo 0) {
            val b = stack[i] or if (i > 0) 0x80 else 0
            out.write(b)
        }
    }

    private fun derSequence(vararg parts: ByteArray): ByteArray =
        derCompound(0x30, *parts)

    private fun derSet(vararg parts: ByteArray): ByteArray =
        derCompound(0x31, *parts)

    private fun derExplicitTag(tag: Int, inner: ByteArray): ByteArray =
        derTag(tag, inner)

    private fun derCompound(tag: Int, vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in parts) out.write(part)
        return derTag(tag, out.toByteArray())
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 128 -> out.write(len)
            len <= 0xFF -> {
                out.write(0x81)
                out.write(len)
            }
            len <= 0xFFFF -> {
                out.write(0x82)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x83)
                out.write((len ushr 16) and 0xFF)
                out.write((len ushr 8) and 0xFF)
                out.write(len and 0xFF)
            }
        }
        out.write(content)
        return out.toByteArray()
    }
}
