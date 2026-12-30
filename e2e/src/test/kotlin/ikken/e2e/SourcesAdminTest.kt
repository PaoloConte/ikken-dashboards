package ikken.e2e

import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import java.util.regex.Pattern
import kotlin.test.Test

/** The Sources screen (M17): an administrator exposes a log table, and every role may then search it (ADR 0025). */
class SourcesAdminTest : BrowserTest() {
    private fun Page.field(label: String) = getByLabel(label, Page.GetByLabelOptions().setExact(true))

    /** Picks a schema and then a table, waiting for the tables of that schema to have arrived. */
    private fun Page.fillTable(schema: String, table: String) {
        field("Schema").selectOption(schema)
        assertThat(field("Table").locator("option[value='$table']")).hasCount(1)
        field("Table").selectOption(table)
        // The columns of the table follow, and the form guesses the instant among them.
        assertThat(field("Timestamp column")).isEnabled()
    }

    /**
     * Picks each column through the picker's own filter, one at a time: picking re-orders the list, so a name is
     * filtered down to one option before it is clicked.
     */
    private fun Page.pickColumns(vararg names: String) {
        names.forEach { name ->
            getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(Pattern.compile("^Default columns:"))).click()
            field("Filter columns").fill(name)
            getByRole(AriaRole.OPTION, Page.GetByRoleOptions().setName(name).setExact(true)).click()
            keyboard().press("Escape")
        }
    }

    @Test
    fun `an administrator makes a source, renames it without moving its address and deletes it`() {
        setUpAdmin()
        post("/api/connections", Databases.clickhouse.connectionJson("Events", "sel"), 201)
        val page = loggedIn(ADMIN_EMAIL)
        page.link("Sources").click()
        assertThat(page.getByText("No sources yet")).isVisible()

        page.button("New source").click()
        // The warning is on the form, because this is where a table becomes readable by everyone who can log in.
        assertThat(page.getByText("Everyone who can log in may search this table")).isVisible()
        page.field("Name").fill("App logs")
        // The slug is made from the name while nobody has typed one of their own.
        assertThat(page.field("Slug")).hasValue("app-logs")
        page.fillTable("default", "logs")

        // The columns come from the table itself, each labelled with its native type and its key role.
        assertThat(page.field("Timestamp column").locator("option:checked"))
            .hasText("timestamp — DateTime64(3, 'UTC'), primary key")
        assertThat(page.field("Severity column").locator("option[value='day']")).hasText("day — Date, partition key")
        page.field("Severity column").selectOption("level")
        page.field("Message column").selectOption("message")
        page.pickColumns("level", "app", "message")
        page.button("New source").click()
        assertThat(page.getByText("Source saved")).isVisible()

        // Listed with what a search needs, and the Logs page finds it by the slug.
        val row = page.locator("tbody tr").first()
        assertThat(row).containsText("App logs")
        assertThat(row).containsText("app-logs")
        assertThat(row).containsText("default.logs")
        page.navigate("${server.url}/logs?source=app-logs&from=${Databases.LOG_FROM}&to=${Databases.LOG_TO}")
        assertThat(page.locator("tr[data-log-row]").first()).isVisible()
        assertThat(page.locator("thead th")).hasText(arrayOf("timestamp", "level", "app", "message"))

        // Renaming keeps the slug: an address someone shared goes on working (ADR 0024).
        page.link("Sources").click()
        page.rowAction("App logs", "Edit")
        // The form is an entry of the browser history: back returns to the list, forward opens the form again.
        assertThat(page.field("Name")).hasValue("App logs")
        page.goBack()
        assertThat(page.locator("tbody tr").first()).containsText("App logs")
        page.goForward()
        assertThat(page.field("Name")).hasValue("App logs")
        page.field("Name").fill("Application logs")
        // The filters of the logs page are chosen automatically until a list is made (contract 08 §3c).
        page.getByRole(AriaRole.SWITCH, Page.GetByRoleOptions().setName("Chosen automatically")).click()
        page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(Pattern.compile("^Columns to filter by:"))).click()
        page.field("Filter columns").fill("app")
        page.getByRole(AriaRole.OPTION, Page.GetByRoleOptions().setName("app").setExact(true)).click()
        page.keyboard().press("Escape")
        page.button("Save").click()
        assertThat(page.getByText("Source saved")).isVisible()
        assertThat(page.locator("tbody tr").first()).containsText("app-logs")
        page.navigate("${server.url}/logs?source=app-logs&from=${Databases.LOG_FROM}&to=${Databases.LOG_TO}")
        assertThat(page.locator("[data-facets]").getByRole(AriaRole.HEADING)).hasText(arrayOf("app3"))
        page.link("Sources").click()

        // Deleting asks first, and says that the table itself is not touched.
        page.rowAction("Application logs", "Delete")
        assertThat(page.dialog()).containsText("The table itself is not touched.")
        page.dialog().button("Delete").click()
        assertThat(page.getByText("Source deleted")).isVisible()
        assertThat(page.getByText("No sources yet")).isVisible()
    }

    @Test
    fun `the database has the last word on a column that cannot do the job`() {
        setUpAdmin()
        post("/api/connections", Databases.clickhouse.connectionJson("Events", "sel"), 201)
        val page = loggedIn(ADMIN_EMAIL)
        page.navigate("${server.url}/admin/sources")
        page.button("New source").click()
        page.field("Name").fill("Wrong")
        page.fillTable("default", "logs")
        page.pickColumns("message")

        // Every column is offered, the instants first: a type the normaliser did not recognise may still be the
        // right one, so what is refused is refused by the server, at the field that named it.
        page.field("Timestamp column").selectOption("message")
        page.button("New source").click()
        assertThat(page.getByText("Message holds string, and datetime is needed")).isVisible()
        assertThat(page.getByText("Source saved")).hasCount(0)
    }
}
