package ikken.server

import ikken.shared.MAX_NAME_LENGTH
import ikken.shared.MAX_REQUEST_BODY_BYTES
import ikken.shared.MAX_SQL_LENGTH
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The user documentation (`docs/user/`) and the release files quote the code; these tests fail when they disagree. */
class UserDocsTest {
    private fun file(path: String): String = Files.readString(Path.of("..").resolve(path))

    /** Every setting the server reads at startup, recorded while it reads them. */
    private fun settingsRead(): Set<String> {
        val read = LinkedHashSet<String>()
        val env: Environment = { name ->
            read += name
            Base64.getEncoder().encodeToString(ByteArray(32)).takeIf { name == "IKKEN_MASTER_KEY" }
        }
        Config.fromEnv(env)
        AesGcmSecretCipher.fromEnv(env)
        return read
    }

    @Test
    fun theConfigurationReferenceListsExactlyTheSettingsTheServerReads() {
        val rows = Regex("""(?m)^\| `(IKKEN_[A-Z_]+)` \|(.*)$""").findAll(file("docs/user/configuration.md")).associate { it.groupValues[1] to it.groupValues[2] }
        assertEquals(settingsRead(), rows.keys)

        val defaults = Config.fromEnv { null }
        assertTrue("`${defaults.port}`" in rows.getValue("IKKEN_PORT"))
        assertTrue("`./data`" in rows.getValue("IKKEN_DATA_DIR") && defaults.dataDir == Path.of("./data"))
        assertTrue("`${Config.DEFAULT_VERSION_RETENTION}`" in rows.getValue("IKKEN_VERSION_RETENTION"))
        assertTrue("`${Config.DEFAULT_SHARE_TTL_DAYS}`" in rows.getValue("IKKEN_SHARE_TTL_DAYS") && defaults.shareTtlDays == Config.DEFAULT_SHARE_TTL_DAYS)
        assertTrue("`${Config.DEFAULT_CACHE_TTL_SECONDS}`" in rows.getValue("IKKEN_CACHE_TTL_SECONDS") && defaults.cacheTtlSeconds == Config.DEFAULT_CACHE_TTL_SECONDS)
    }

    @Test
    fun theInputLimitsOfTheSecurityPageAreThoseOfTheCode() {
        val text = file("docs/user/security.md")
        val limits = listOf(
            "bodies over ${MAX_REQUEST_BODY_BYTES / (1024 * 1024)} MB are refused",
            "may have $MAX_NAME_LENGTH characters",
            "saved query ${"%,d".format(Locale.US, MAX_SQL_LENGTH)};",
        )
        limits.forEach { assertTrue(it in text, "docs/user/security.md does not say: $it") }
    }

    @Test
    fun noPageMentionsASettingThatDoesNotExist() {
        val known = settingsRead()
        // A `Path` is an `Iterable<Path>` of its segments, so the single files go in a list.
        val pages = Files.list(Path.of("../docs/user")).use { it.toList() } +
            listOf(Path.of("../README.md"), Path.of("../docker-compose.yml"), Path.of("../Dockerfile"))
        pages.forEach { page ->
            val mentioned = Regex("""IKKEN_[A-Z_]+""").findAll(Files.readString(page)).map { it.value }.toSet()
            assertEquals(emptySet(), mentioned - known, "Unknown settings in $page")
        }
    }

    @Test
    fun theReleaseFilesCarryTheVersionOfTheBuild() {
        val version = checkNotNull(javaClass.getResource("/ikken-version.txt")).readText().trim()
        assertTrue("ARG VERSION=$version\n" in file("Dockerfile"))
        assertTrue("image: ikken:$version\n" in file("docker-compose.yml"))
        assertTrue("ikken:$version" in file("README.md") && "ikken:$version" in file("docs/user/install.md"))
    }
}
