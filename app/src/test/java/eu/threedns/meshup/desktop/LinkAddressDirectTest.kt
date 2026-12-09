package eu.threedns.meshup.desktop

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Direktverbindungen zu Computern und neuen Geräten bei eingestelltem Proxy ([LinkAddress.direct]): nur lokale IP-Adressen. */
class LinkAddressDirectTest {
    @Test
    fun withoutAProxyEverythingIsDialledDirectly() {
        listOf("192.168.1.20", "8.8.8.8", "rechner.example.org", "2001:db8::1", "[fe80::1]").forEach {
            assertTrue(it, LinkAddress.direct(it, proxied = false))
        }
    }

    @Test
    fun withAProxyOnlyLocalAddressesAreDialledDirectly() {
        listOf("192.168.1.20", "10.0.0.5", "172.16.3.4", "100.64.0.7", "169.254.1.1", "127.0.0.1", "fe80::1", "[fd12::5]", "fe80::1%wlan0").forEach {
            assertTrue(it, LinkAddress.direct(it, proxied = true))
        }
        listOf("8.8.8.8", "172.32.0.1", "2001:db8::1", "[2a00::1]").forEach {
            assertFalse(it, LinkAddress.direct(it, proxied = true))
        }
    }

    @Test
    fun withAProxyNamesAreNeverResolvedOnTheDevice() {
        listOf("rechner.example.org", "rechner.local", "rechner", "").forEach {
            assertFalse(it, LinkAddress.direct(it, proxied = true))
        }
    }
}
