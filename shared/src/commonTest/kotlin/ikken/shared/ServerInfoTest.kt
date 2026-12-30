package ikken.shared

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals

class ServerInfoTest {
    @Test
    fun roundTripsThroughJson() {
        val info = ServerInfo(name = "Ikken", version = "1.2.3", versionRetention = 200)
        assertEquals(info, Json.decodeFromString<ServerInfo>(Json.encodeToString(info)))
    }
}
