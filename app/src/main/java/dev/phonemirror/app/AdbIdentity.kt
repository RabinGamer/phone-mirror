package dev.phonemirror.app

import android.content.Context
import java.io.File
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec

/**
 * Stable ADB identity for this app installation.
 *
 * The private key + self-signed certificate are used both for pairing and for
 * the normal ADB authentication handshake. Phone A remembers the public key
 * after pairing.
 */
class AdbIdentity private constructor(
    val privateKey: PrivateKey,
    val certificate: X509Certificate
) {
    companion object {
        private const val DIR = "adb-identity"
        private const val KEY_FILE = "adbkey.pk8"
        private const val CERT_FILE = "adbkey.crt"
        private const val DEVICE_NAME = "PhoneMirror"

        @Volatile
        private var cached: AdbIdentity? = null

        @Synchronized
        fun load(context: Context): AdbIdentity {
            cached?.let { return it }

            val dir = File(context.filesDir, DIR).apply { mkdirs() }
            val keyFile = File(dir, KEY_FILE)
            val certFile = File(dir, CERT_FILE)

            val loaded = runCatching {
                if (keyFile.exists() && certFile.exists()) {
                    val key = KeyFactory.getInstance("RSA")
                        .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
                    val cert = CertificateFactory.getInstance("X.509")
                        .generateCertificate(certFile.inputStream()) as X509Certificate
                    AdbIdentity(key, cert)
                } else {
                    null
                }
            }.getOrNull()

            val identity = loaded ?: AdbCrypto.generate(DEVICE_NAME).let {
                keyFile.writeBytes(it.privateKey.encoded)
                certFile.writeBytes(it.certificate.encoded)
                AdbIdentity(it.privateKey, it.certificate)
            }
            cached = identity
            return identity
        }
    }
}
