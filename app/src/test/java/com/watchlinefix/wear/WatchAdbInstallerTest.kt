package com.watchlinefix.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchAdbInstallerTest {

    @Test
    fun selfSignedCertGeneratorProducesValidX509AndRsaKey() {
        val identity = SelfSignedCertGenerator.generateIdentity("WatchLineFixTest")
        assertNotNull(identity.privateKey)
        assertNotNull(identity.certificate)
        assertEquals("RSA", identity.privateKey.algorithm)
        assertTrue(identity.certificate.subjectX500Principal.name.contains("CN=WatchLineFixTest"))
        identity.certificate.checkValidity()
        identity.certificate.verify(identity.certificate.publicKey)
    }

    @Test
    fun isPrivateLanHostAllowsOnlyPrivateIpv4Ranges() {
        assertTrue(WatchAdbInstaller.isPrivateLanHost("192.168.1.118"))
        assertTrue(WatchAdbInstaller.isPrivateLanHost("10.0.0.5"))
        assertTrue(WatchAdbInstaller.isPrivateLanHost("172.16.0.1"))
        assertTrue(WatchAdbInstaller.isPrivateLanHost("172.31.255.254"))
        assertTrue(WatchAdbInstaller.isPrivateLanHost("169.254.10.20"))

        assertFalse(WatchAdbInstaller.isPrivateLanHost("8.8.8.8"))
        assertFalse(WatchAdbInstaller.isPrivateLanHost("1.1.1.1"))
        assertFalse(WatchAdbInstaller.isPrivateLanHost("172.15.0.1"))
        assertFalse(WatchAdbInstaller.isPrivateLanHost("172.32.0.1"))
        assertFalse(WatchAdbInstaller.isPrivateLanHost("127.0.0.1"))
        assertFalse(WatchAdbInstaller.isPrivateLanHost("example.com"))
        assertFalse(WatchAdbInstaller.isPrivateLanHost(""))
    }

    @Test
    fun parseHostPortValidatesPrivateIpAndPortRange() {
        assertEquals("192.168.1.118" to 44547, WatchAdbInstaller.parseHostPort(" 192.168.1.118:44547 "))
        assertNull(WatchAdbInstaller.parseHostPort("8.8.8.8:5555"))
        assertNull(WatchAdbInstaller.parseHostPort("192.168.1.118:0"))
        assertNull(WatchAdbInstaller.parseHostPort("192.168.1.118:70000"))
        assertNull(WatchAdbInstaller.parseHostPort("192.168.1.118"))
    }
}
