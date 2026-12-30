package ikken.core

import kotlin.test.Test
import kotlin.test.assertEquals

class ServerInfoServiceTest {
    @Test
    fun reportsConfiguredVersion() {
        assertEquals("9.9.9" to 50, ServerInfoService("9.9.9", 50).info().run { version to versionRetention })
    }
}
