package ikken.server

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TrustedProxiesTest {
    private val proxies = TrustedProxies.parse("10.0.0.0/8, 192.0.2.7,2001:db8:1::/48 , 172.16.4.0/22")

    private fun client(peer: String, vararg forwardedFor: String) = proxies.clientAddress(peer, forwardedFor.toList())

    @Test
    fun aHeaderFromAnUntrustedPeerIsIgnored() {
        assertEquals("203.0.113.9", client("203.0.113.9", "198.51.100.1"))
        assertEquals("203.0.113.9", TrustedProxies.parse(null).clientAddress("203.0.113.9", listOf("198.51.100.1")))
        assertEquals("localhost", client("localhost", "198.51.100.1"))
    }

    @Test
    fun theClientIsTheFirstAddressFromTheRightThatIsNotATrustedProxy() {
        assertEquals("198.51.100.1", client("10.1.2.3", "198.51.100.1"))
        // Two trusted proxies; what the client put in front is not believed.
        assertEquals("198.51.100.1", client("10.1.2.3", "1.1.1.1, 198.51.100.1, 192.0.2.7"))
        assertEquals("198.51.100.1", client("10.1.2.3", "1.1.1.1", "198.51.100.1,192.0.2.7"))
    }

    @Test
    fun withoutAnUntrustedEntryTheClientIsTheOriginOfTheChainOrThePeer() {
        assertEquals("10.9.9.9", client("10.1.2.3", "10.9.9.9, 192.0.2.7"))
        assertEquals("10.1.2.3", client("10.1.2.3"))
    }

    @Test
    fun aMalformedHeaderGivesThePeer() {
        for (header in listOf("unknown", "198.51.100.1, garbage", "", "198.51.100.1:port", "198.51.100.1:", "[198.51.100.1", "[2001:db8:2::1]x", "[example.com]:80", "example.com:80", "example.com")) {
            assertEquals("10.1.2.3", client("10.1.2.3", header), header)
        }
        // Malformed entries left of the client are never read.
        assertEquals("198.51.100.1", client("10.1.2.3", "garbage, 198.51.100.1"))
    }

    @Test
    fun entriesMayCarryAPort() {
        assertEquals("198.51.100.1", client("10.1.2.3", "198.51.100.1:4711"))
        assertEquals("198.51.100.1", client("10.1.2.3", "198.51.100.1:4711, 192.0.2.7:80"))
        assertEquals("2001:db8:2:0:0:0:0:1", client("10.1.2.3", "[2001:db8:2::1]:443"))
        assertEquals("2001:db8:2:0:0:0:0:1", client("10.1.2.3", "[2001:db8:2::1]"))
        assertEquals("2001:db8:2:0:0:0:0:1", client("10.1.2.3", "2001:db8:2::1, [2001:db8:1::2]:443"))
    }

    @Test
    fun ipv6PeersAndEntries() {
        assertEquals("2001:db8:2:0:0:0:0:1", client("2001:db8:1:ffff::1", "2001:db8:2::1, 2001:db8:1::2"))
        assertEquals("2001:db8:2::1", client("2001:db8:2::1", "198.51.100.1"))
        assertEquals("198.51.100.1", client("2001:db8:1::1", "198.51.100.1"))
        // An IPv4 range does not cover IPv6 addresses.
        assertEquals("a00::1", client("a00::1", "198.51.100.1"))
    }

    @Test
    fun cidrEdges() {
        for (inside in listOf("172.16.4.0", "172.16.7.255", "192.0.2.7", "2001:db8:1:ffff:ffff:ffff:ffff:ffff")) {
            assertEquals("198.51.100.1", client(inside, "198.51.100.1"), inside)
        }
        for (outside in listOf("172.16.3.255", "172.16.8.0", "192.0.2.6", "192.0.2.8", "2001:db8:2::", "2001:db8:0:ffff::")) {
            assertEquals(outside, client(outside, "198.51.100.1"), outside)
        }
        assertEquals("198.51.100.1", TrustedProxies.parse("0.0.0.0/0").clientAddress("203.0.113.9", listOf("198.51.100.1")))
        assertEquals("198.51.100.1", TrustedProxies.parse("::/0").clientAddress("2001:db8::1", listOf("198.51.100.1")))
    }

    @Test
    fun invalidConfigurationIsRefusedWithTheOffendingValue() {
        for (value in listOf("proxy.example.com", "10.0.0.0/33", "10.0.0.0/-1", "::/129", "10.0.0.0/x", "10.0.0.0/", "/8", "10.0.0.1 10.0.0.2")) {
            val failure = assertFailsWith<IllegalArgumentException>(value) { TrustedProxies.parse("192.0.2.7,$value") }
            assertContains(failure.message!!, "IKKEN_TRUSTED_PROXIES: '$value'")
        }
        assertFailsWith<IllegalArgumentException> { Config.fromEnv(mapOf("IKKEN_TRUSTED_PROXIES" to "nope")::get) }
        assertEquals(TrustedProxies(emptyList()), TrustedProxies.parse(" , "))
    }
}
