package dev.toli.core.link

import java.math.BigInteger
import java.security.interfaces.ECPublicKey
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class IdentityTest {
    @Test fun `certificate parses, is version 3 and is signed by its own key`() {
        val id = newIdentity("Desk phone")
        id.cert.verify(id.cert.publicKey)
        assertEquals(3, id.cert.version)
        assertEquals("CN=Toli", id.cert.subjectX500Principal.name)
        assertEquals(id.cert.subjectX500Principal, id.cert.issuerX500Principal)
        assertEquals("SHA256withECDSA", id.cert.sigAlgName)
        assertEquals(256, (id.cert.publicKey as ECPublicKey).params.order.bitLength())
        assertTrue(id.cert.serialNumber > BigInteger.ZERO)
        id.cert.checkValidity()
        assertEquals(16, id.node.length)
        assertTrue("Desk" !in id.cert.encoded.decodeToString(), "the phone's name must not be in the certificate")
    }

    @Test fun `identity survives storage, and two identities differ`() {
        val id = newIdentity("a")
        val back = loadIdentity("a", id.key.encoded, id.cert.encoded)
        assertEquals(id.certHash, back.certHash)
        assertContentEquals(id.key.encoded, back.key.encoded)
        assertNotEquals(id.certHash, newIdentity("a").certHash)
    }

    @Test fun `DER lengths are minimal`() {
        assertContentEquals(byteArrayOf(4, 0x7F), der(4, ByteArray(127)).copyOf(2))
        assertContentEquals(byteArrayOf(4, 0x81.toByte(), 0x80.toByte()), der(4, ByteArray(128)).copyOf(3))
        assertContentEquals(byteArrayOf(4, 0x82.toByte(), 1, 0), der(4, ByteArray(256)).copyOf(4))
    }
}
