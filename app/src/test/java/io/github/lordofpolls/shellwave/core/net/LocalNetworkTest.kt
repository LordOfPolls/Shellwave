package io.github.lordofpolls.shellwave.core.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkTest {
    @Test
    fun localAddressesAndNames() {
        listOf(
            "10.0.2.2", "10.255.255.255", "172.16.0.1", "172.31.255.1", "192.168.1.5", "169.254.1.1",
            "100.64.0.1", "100.127.0.1", "fe80::1", "FE80::1%wlan0", "[fe80::1%25eth0]", "febf::1",
            "fc00::1", "[fd12:3456::1]", "nas.local", "Pi.LAN", "box.home", "db.internal",
            "router.home.arpa", "nas.local.", "raspberrypi", "::ffff:192.168.1.5", "[::FFFF:10.0.0.1]",
        ).forEach { assertTrue(it, looksLocal(it)) }
    }

    @Test
    fun everythingElse() {
        listOf(
            "", "localhost", "127.0.0.1", "::1", "[::1]", "8.8.8.8", "172.15.0.1", "172.32.0.1",
            "192.169.0.1", "100.63.0.1", "100.128.0.1", "fec0::1", "2001:db8::1", "example.com",
            "nas.example.com", "10.example.com", "local.example.org", "::ffff:8.8.8.8", "::ffff:127.0.0.1",
        ).forEach { assertFalse(it, looksLocal(it)) }
    }
}
