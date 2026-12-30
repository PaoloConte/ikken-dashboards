package ikken.server

import kotlinx.io.files.Path
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EnvironmentTest {
    @Test
    fun settingsComeFromTheDotEnvFileOfTheDirectory() {
        val directory = Files.createTempDirectory("ikken-env")
        Files.writeString(directory.resolve(".env"), "IKKEN_PORT=9123\n# a comment\nIKKEN_PUBLIC_URL=\"https://ikken.example\"\n")

        val env = loadEnvironment(Path(directory.toString()))
        assertEquals(9123, Config.fromEnv(env).port)
        assertEquals("https://ikken.example", Config.fromEnv(env).publicOrigin)
        assertNull(env("IKKEN_NOT_SET_ANYWHERE"))
    }

    @Test
    fun aMissingDotEnvFileIsFineAndTheProcessEnvironmentIsStillRead() {
        val env = loadEnvironment(Path(Files.createTempDirectory("ikken-env-empty").toString()))
        assertEquals(System.getenv("PATH"), env("PATH"))
        assertEquals(8080, Config.fromEnv { name -> env(name).takeIf { name.startsWith("IKKEN_") } }.port)
    }
}
