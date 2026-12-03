package dev.phonemirror.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.interfaces.RSAPublicKey

class AdbCryptoTest {
    @Test
    fun createsValidSelfSignedRsaCertificate() {
        val generated = AdbCrypto.generate("PhoneMirrorTest")

        assertEquals("RSA", generated.privateKey.algorithm)
        assertTrue(generated.certificate.publicKey is RSAPublicKey)
        assertEquals("CN=PhoneMirrorTest", generated.certificate.subjectX500Principal.name)

        // The certificate must verify with its own public key.
        generated.certificate.verify(generated.certificate.publicKey)
        generated.certificate.checkValidity()
    }
}
