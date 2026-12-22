package dev.screenshotapi.infrastructure.config

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetAddress

class EgressPolicyTest {

    @Test
    fun `non public addresses are rejected`() {
        listOf(
            "0.0.0.0", "10.1.2.3", "100.100.100.200", "127.0.0.1", "169.254.169.254", "172.17.0.1", "172.31.255.255",
            "192.168.1.1", "198.18.0.1", "224.0.0.1", "255.255.255.255",
            "::", "::1", "fe80::1", "fc00::1", "fd00:ec2::254", "ff02::1",
            "::ffff:127.0.0.1", "64:ff9b::7f00:1", "2002:7f00:1::", "2001:0:1::", "2001:db8::1"
        ).forEach { assertFalse(EgressPolicy().isAddressAllowed(InetAddress.getByName(it)), it) }
    }

    @Test
    fun `public addresses are accepted`() {
        listOf("1.1.1.1", "8.8.8.8", "100.63.0.1", "172.32.0.1", "2606:4700:4700::1111")
            .forEach { assertTrue(EgressPolicy().isAddressAllowed(InetAddress.getByName(it)), it) }
    }

    @Test
    fun `only web ports are allowed by default`() {
        assertTrue(EgressPolicy().isPortAllowed(443))
        assertFalse(EgressPolicy().isPortAllowed(5432))
        assertTrue(EgressPolicy(allowedPorts = emptySet()).isPortAllowed(5432))
    }
}
