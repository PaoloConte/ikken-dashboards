package ikken.server

import ikken.core.oauth.ClientMetadata
import io.paoloconte.itsok.getOrNull
import io.paoloconte.itsok.isError
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

class ClientMetadataTest {
    private val clientId = "https://client.example/oauth/client.json"

    @Test
    fun onlyPublicAddressesAreFetched() {
        val public = listOf("93.184.216.34", "160.79.104.10", "100.63.255.255", "100.128.0.0", "172.15.0.1", "172.32.0.1", "2606:4700::6810:84e5")
        val refused = listOf(
            "0.0.0.0", "0.1.2.3", "127.0.0.1", "127.255.255.254", "10.0.0.1", "172.16.0.1", "172.31.255.255", "192.168.1.1",
            "169.254.169.254", "100.64.0.1", "100.127.255.255", "224.0.0.1", "239.255.255.250", "240.0.0.1", "255.255.255.255",
            "::", "::1", "fe80::1", "fc00::1", "fd12:3456::1", "fec0::1", "ff02::1", "::ffff:10.0.0.1", "::ffff:127.0.0.1", "::10.0.0.1",
        )
        for (address in public) assertTrue(isPublicAddress(InetAddress.getByName(address)), address)
        for (address in refused) assertFalse(isPublicAddress(InetAddress.getByName(address)), address)
    }

    @Test
    fun clientIdMustBeAPlainHttpsUrl() {
        assertNotNull(clientIdUri(clientId))
        for (refused in listOf("http://client.example/client.json", "client", "https:///path", "https://user@client.example/", "$clientId#f", "not a url")) {
            assertNull(clientIdUri(refused), refused)
        }
    }

    @Test
    fun hostsWithANonPublicAddressAreRefusedBeforeAnyRequest() = runBlocking {
        val resolved = mutableListOf<String>()
        fun fetcher(vararg addresses: String) = HttpClientMetadataFetcher(MillisecondClock) { host ->
            resolved += host
            addresses.map(InetAddress::getByName)
        }
        assertTrue(fetcher("127.0.0.1").fetch(clientId).isError())
        // Every address counts, not only the first.
        assertTrue(fetcher("93.184.216.34", "10.0.0.1").fetch(clientId).isError())
        assertTrue(fetcher().fetch(clientId).isError())
        assertEquals(List(3) { "client.example" }, resolved)

        assertTrue(fetcher("93.184.216.34").fetch("http://client.example/client.json").isError())
        assertEquals(3, resolved.size)
    }

    @Test
    fun documentMustNameItselfAndListRedirectUris() {
        fun parse(body: String) = parseClientMetadata(clientId, body)
        assertEquals(
            ClientMetadata(clientId, "Example", listOf("https://client.example/cb", "http://localhost/cb")),
            parse("""{"client_id":"$clientId","client_name":"Example","redirect_uris":["https://client.example/cb","http://localhost/cb"],"other":1}""").getOrNull(),
        )
        assertEquals(
            ClientMetadata(clientId, null, listOf("https://client.example/cb")),
            parse("""{"client_id":"$clientId","redirect_uris":["https://client.example/cb"],"token_endpoint_auth_method":"none"}""").getOrNull(),
        )
        for (refused in listOf(
            "not json", "[]", "{}",
            """{"client_id":"$clientId/","redirect_uris":["https://client.example/cb"]}""",
            """{"client_id":"$clientId"}""",
            """{"client_id":"$clientId","redirect_uris":[]}""",
            """{"client_id":"$clientId","redirect_uris":"https://client.example/cb"}""",
            """{"client_id":"$clientId","redirect_uris":[1]}""",
            """{"client_id":"$clientId","redirect_uris":["https://client.example/cb"],"token_endpoint_auth_method":"private_key_jwt"}""",
        )) {
            assertTrue(parse(refused).isError(), refused)
        }
    }

    @Test
    fun cacheFollowsMaxAgeUpToADay() {
        assertEquals(300.seconds, cacheLifetime(listOf("public, max-age=300")))
        assertEquals(300.seconds, cacheLifetime(listOf("public", "Max-Age=300")))
        assertEquals(24.hours, cacheLifetime(listOf("max-age=31536000")))
        for (uncached in listOf(emptyList(), listOf("public"), listOf("max-age=0"), listOf("max-age=x"), listOf("no-store, max-age=300"), listOf("no-cache", "max-age=300"))) {
            assertNull(cacheLifetime(uncached), uncached.toString())
        }
    }
}
