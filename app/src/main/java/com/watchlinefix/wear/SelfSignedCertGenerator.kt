package com.watchlinefix.wear

import android.content.Context
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 純標準 Java Security API 產生並持久化 ADB 認證用 RSA-2048 金鑰與自簽 X.509 v3 憑證。
 * 不依賴龐大的 BouncyCastle，且同一支手機永久共用同一把金鑰，首次配對手錶後即可免重配一鍵更新。
 */
internal object SelfSignedCertGenerator {
    private const val KEY_FILE_NAME = "watchlinefix_adb_key.pk8"
    private const val CERT_FILE_NAME = "watchlinefix_adb_cert.der"

    data class AdbIdentity(
        val privateKey: PrivateKey,
        val certificate: X509Certificate
    )

    @Synchronized
    fun loadOrCreateIdentity(context: Context): AdbIdentity {
        val keyFile = File(context.filesDir, KEY_FILE_NAME)
        val certFile = File(context.filesDir, CERT_FILE_NAME)

        if (keyFile.exists() && certFile.exists()) {
            runCatching {
                val kf = KeyFactory.getInstance("RSA")
                val priv = kf.generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                val cf = CertificateFactory.getInstance("X.509")
                val cert = cf.generateCertificate(ByteArrayInputStream(certFile.readBytes())) as X509Certificate
                return AdbIdentity(priv, cert)
            }
        }

        val fresh = generateIdentity()
        keyFile.writeBytes(fresh.privateKey.encoded)
        certFile.writeBytes(fresh.certificate.encoded)
        return fresh
    }

    internal fun generateIdentity(commonName: String = "WatchLineFix"): AdbIdentity {
        val kpg = KeyPairGenerator.getInstance("RSA")
        kpg.initialize(2048, SecureRandom())
        val keyPair = kpg.generateKeyPair()
        val cert = buildSelfSignedX509(keyPair, commonName)
        return AdbIdentity(keyPair.private, cert)
    }

    private fun buildSelfSignedX509(keyPair: KeyPair, commonName: String): X509Certificate {
        val nowMs = System.currentTimeMillis() - 60_000L // 提早 1 分鐘避免手錶時鐘微差
        val notBefore = Date(nowMs)
        val notAfter = Date(nowMs + 20L * 365L * 24L * 3600L * 1000L) // 20 年有效

        // Version: [0] EXPLICIT INTEGER 2 (X.509 v3)
        val version = derExplicitTag(0, derInteger(BigInteger.valueOf(2)))

        // SerialNumber: positive random 63-bit integer
        val serialBytes = ByteArray(8).also { SecureRandom().nextBytes(it) }
        val serial = derInteger(BigInteger(1, serialBytes).max(BigInteger.ONE))

        // Signature Algorithm: sha256WithRSAEncryption (1.2.840.113549.1.1.11) + NULL
        val sigAlg = derSequence(
            derOid(intArrayOf(1, 2, 840, 113549, 1, 1, 11)),
            byteArrayOf(0x05, 0x00)
        )

        // Issuer / Subject: CN=<commonName>
        val dn = derSequence(
            derSet(
                derSequence(
                    derOid(intArrayOf(2, 5, 4, 3)),
                    derUtf8String(commonName)
                )
            )
        )

        // Validity
        val validity = derSequence(
            derTime(notBefore),
            derTime(notAfter)
        )

        // SubjectPublicKeyInfo (already valid DER)
        val spki = keyPair.public.encoded

        val tbsCert = derSequence(
            version,
            serial,
            sigAlg,
            dn,
            validity,
            dn,
            spki
        )

        val signer = Signature.getInstance("SHA256withRSA")
        signer.initSign(keyPair.private)
        signer.update(tbsCert)
        val sigBytes = signer.sign()

        val fullCertDer = derSequence(
            tbsCert,
            sigAlg,
            derBitString(sigBytes)
        )

        val cf = CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(ByteArrayInputStream(fullCertDer)) as X509Certificate
        cert.verify(keyPair.public)
        return cert
    }

    private fun derSequence(vararg elements: ByteArray): ByteArray = derTag(0x30, concat(*elements))

    private fun derSet(vararg elements: ByteArray): ByteArray = derTag(0x31, concat(*elements))

    private fun derExplicitTag(tagNumber: Int, content: ByteArray): ByteArray =
        derTag(0xA0 or tagNumber, content)

    private fun derInteger(value: BigInteger): ByteArray = derTag(0x02, value.toByteArray())

    private fun derBitString(bytes: ByteArray): ByteArray {
        val body = ByteArray(bytes.size + 1)
        body[0] = 0x00 // 0 unused bits
        System.arraycopy(bytes, 0, body, 1, bytes.size)
        return derTag(0x03, body)
    }

    private fun derUtf8String(text: String): ByteArray =
        derTag(0x0C, text.toByteArray(Charsets.UTF_8))

    private fun derTime(date: Date): ByteArray {
        val yearFmt = SimpleDateFormat("yyyy", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val year = yearFmt.format(date).toInt()
        return if (year in 1950..2049) {
            val fmt = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            derTag(0x17, fmt.format(date).toByteArray(Charsets.US_ASCII)) // UTCTime
        } else {
            val fmt = SimpleDateFormat("yyyyMMddHHmmss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            derTag(0x18, fmt.format(date).toByteArray(Charsets.US_ASCII)) // GeneralizedTime
        }
    }

    private fun derOid(arcs: IntArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (i in 2 until arcs.size) {
            var v = arcs[i]
            val stack = IntArray(5)
            var len = 0
            do {
                stack[len++] = v and 0x7F
                v = v ushr 7
            } while (v != 0)
            for (j in len - 1 downTo 0) {
                val b = stack[j]
                out.write(if (j > 0) (b or 0x80) else b)
            }
        }
        return derTag(0x06, out.toByteArray())
    }

    private fun derTag(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(tag)
        val len = content.size
        when {
            len < 128 -> out.write(len)
            len < 256 -> {
                out.write(0x81)
                out.write(len)
            }
            len < 65536 -> {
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

    private fun concat(vararg arrays: ByteArray): ByteArray {
        val total = arrays.sumOf { it.size }
        val result = ByteArray(total)
        var offset = 0
        for (arr in arrays) {
            System.arraycopy(arr, 0, result, offset, arr.size)
            offset += arr.size
        }
        return result
    }
}
