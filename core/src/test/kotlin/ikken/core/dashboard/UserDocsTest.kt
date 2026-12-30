package ikken.core.dashboard

import ikken.core.auth.test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every complete dashboard in the YAML reference of the user documentation passes the validation a save performs. */
class UserDocsTest {
    @Test
    fun theDashboardsOfTheYamlReferenceAreValid() = test {
        val fixture = DashboardFixture()
        val text = Files.readString(Path.of("../docs/user/dashboard-yaml.md"))
        val documents = Regex("```yaml\n(schema:.*?)```", RegexOption.DOT_MATCHES_ALL).findAll(text).map { it.groupValues[1] }.toList()
        assertTrue(documents.size >= 2, "Expected the minimal and the complete example")
        documents.forEach { yaml ->
            // The reference is a slug in the documentation (ADR 0024): the connection is created with that slug.
            Regex("""connection: (\S+)""").findAll(yaml).forEachIndexed { index, match ->
                fixture.connection(id = "doc$index", slug = match.groupValues[1])
            }
            val check = fixture.validator.check(DocumentInput.Yaml(yaml))
            assertEquals(emptyList(), check.errors + check.warnings, yaml)
        }
    }
}
