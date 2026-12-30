package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The connections screen against real PostgreSQL and ClickHouse servers (Testcontainers). */
class ConnectionsAdminTest : BrowserTest() {
    private fun adminOnConnections(width: Int = 1280): Page = loggedIn(ADMIN_EMAIL, width).also {
        it.navigate(server.url + "/admin/connections")
        assertThat(it.heading("Connections")).isVisible()
    }

    private fun Page.row(text: String) = locator("tbody tr").filter(Locator.FilterOptions().setHasText(text))

    private fun Page.fillConnection(name: String, database: Database, username: String, password: String) {
        getByLabel("Name").fill(name)
        getByLabel("Type").selectOption(database.type)
        getByLabel("Host").fill(database.host)
        getByLabel("Port").fill(database.port.toString())
        getByLabel("Database").fill(database.database)
        getByLabel("User").fill(username)
        getByLabel("Password").fill(password)
    }

    @Test
    fun `Render - the form asks for the API key only, and the other types bring their fields back`() {
        setUpAdmin()
        val page = adminOnConnections()
        page.button("New connection").click()
        page.getByLabel("Name").fill("Render")
        page.getByLabel("Type").selectOption("render")
        // A type that reaches no server of the admin's has no host, port, database, user or TLS (ADR 0033).
        assertThat(page.getByLabel("API key")).isVisible()
        assertThat(page.getByLabel("Slug")).hasValue("render-render")
        for (field in listOf("Host", "Port", "Database", "User", "Password")) assertThat(page.getByLabel(field)).hasCount(0)
        assertThat(page.getByText("Encryption", Page.GetByTextOptions().setExact(true))).hasCount(0)

        // BigQuery has no endpoint either: its secret is a service account's key file (ADR 0038).
        page.getByLabel("Type").selectOption("bigquery")
        assertThat(page.locator("textarea").and(page.getByLabel("Service account key (JSON)"))).isVisible()
        assertThat(page.getByLabel("API key")).hasCount(0)
        assertThat(page.getByLabel("Host")).hasCount(0)

        page.getByLabel("Type").selectOption("postgres")
        assertThat(page.getByLabel("Host")).isVisible()
        assertThat(page.getByLabel("Password")).isVisible()
        assertThat(page.getByLabel("API key")).hasCount(0)
        assertThat(page.getByText("Encryption", Page.GetByTextOptions().setExact(true))).isVisible()
    }

    @Test
    fun `PostgreSQL - a user that can write is saved with a warning, the SQL shown creates the user that clears it, then edit and delete`() {
        setUpAdmin()
        val postgres = Databases.postgres
        val page = adminOnConnections()
        assertThat(page.getByText("No connections yet")).isVisible()

        page.button("New connection").click()
        page.fillConnection("Warehouse", postgres, "admin", Databases.PASSWORD)
        // The slug documents will name is proposed from the type and the name (ADR 0024).
        assertThat(page.getByLabel("Slug")).hasValue("postgres-warehouse")
        page.button("Test connection").click()
        assertThat(page.getByText("Connection successful")).isVisible()
        assertThat(page.getByText(Pattern.compile("Server version 17\\.\\d+"))).isVisible()
        assertThat(page.getByText("This database user can write")).isVisible()
        assertThat(page.locator("code")).containsText("CREATE ROLE ikken_readonly LOGIN PASSWORD 'change-me';")

        // The save succeeds and stays on the form, now editing the saved connection, with the same warning.
        page.button("Create connection").click()
        assertThat(page.getByText("Connection saved")).isVisible()
        assertThat(page.getByText("This database user can write")).isVisible()
        assertThat(page.heading("Edit Warehouse")).isVisible()
        assertThat(page.getByLabel("Password")).hasValue("")
        page.button("Close").click()
        assertThat(page.row("Warehouse").getByLabel("Can write")).isVisible()
        assertThat(page.getByText("Warehouse: the database user can write")).isVisible()

        // The administrator of the database runs the SQL the page shows; saving with the user it creates clears the warning.
        page.reload()
        assertThat(page.row("Warehouse").getByLabel("Can write")).isVisible()
        postgres.admin(page.locator("code").innerText())
        page.rowAction("Warehouse", "Edit")
        page.getByLabel("User").fill("ikken_readonly")
        page.getByLabel("Password").fill("change-me")
        page.button("Test connection").click()
        assertThat(page.getByText("Connection successful")).isVisible()
        assertThat(page.getByText("This database user can write")).hasCount(0)
        page.button("Save").click()
        assertThat(page.getByText("Changes saved")).isVisible()
        assertThat(page.getByLabel("Can write")).hasCount(0)
        assertThat(page.locator("code")).hasCount(0)
        assertThat(page.row("Warehouse")).containsText("PostgreSQL")
        // The list leaves the address out, so that it fits without scrolling (owner).
        assertThat(page.row("Warehouse")).not().containsText("${postgres.host}:${postgres.port}")
        assertThat(page.row("Warehouse")).containsText(postgres.database)

        assertThat(page.row("Warehouse")).containsText("postgres-warehouse")

        // Editing without typing the password again keeps the stored one, for the test and for the save.
        page.rowAction("Warehouse", "Edit")
        assertThat(page.getByLabel("Type")).isDisabled()
        assertThat(page.getByLabel("User")).hasValue("ikken_readonly")
        assertThat(page.getByLabel("Password")).hasValue("")
        page.getByLabel("Name").fill("Warehouse (read-only)")
        page.button("Test connection").click()
        assertThat(page.getByText("Connection successful")).isVisible()
        page.button("Save").click()
        assertThat(page.getByText("Changes saved")).isVisible()
        assertThat(page.row("Warehouse (read-only)")).isVisible()
        // The slug does not follow the name, and changing it warns that documents naming the old one will not find it.
        assertThat(page.row("Warehouse (read-only)")).containsText("postgres-warehouse")
        page.rowAction("Warehouse (read-only)", "Edit")
        page.getByLabel("Slug").fill("warehouse")
        assertThat(page.getByText("will not find it any more")).isVisible()
        page.button("Save").click()
        // The toast of the save before may still be up, so the list itself is what says the slug changed.
        assertThat(page.row("Warehouse (read-only)")).containsText("warehouse")
        page.rowAction("Warehouse (read-only)", "Edit")
        page.button("Test connection").click()
        assertThat(page.getByText("Connection successful")).isVisible()
        page.button("Cancel").click()

        // The form is an entry of the browser history: back returns to the list, forward opens the form again.
        page.rowAction("Warehouse (read-only)", "Edit")
        assertThat(page.heading("Edit Warehouse (read-only)")).isVisible()
        page.goBack()
        assertThat(page.row("Warehouse (read-only)")).isVisible()
        page.goForward()
        assertThat(page.heading("Edit Warehouse (read-only)")).isVisible()
        page.button("Cancel").click()
        assertThat(page.row("Warehouse (read-only)")).isVisible()

        page.rowAction("Warehouse (read-only)", "Delete")
        assertThat(page.dialog()).containsText("Delete \"Warehouse (read-only)\"?")
        page.dialog().button("Cancel").click()
        assertThat(page.row("Warehouse (read-only)")).isVisible()
        page.rowAction("Warehouse (read-only)", "Delete")
        page.dialog().button("Delete").click()
        assertThat(page.getByText("Connection deleted")).isVisible()
        assertThat(page.getByText("No connections yet")).isVisible()
    }

    @Test
    fun `ClickHouse - a writer is saved with a warning that the SQL shown clears, a plain readonly=1 user is saved with the degraded-guards warning`() {
        setUpAdmin()
        val clickhouse = Databases.clickhouse
        val page = adminOnConnections()

        page.button("New connection").click()
        page.fillConnection("Events", clickhouse, "admin", Databases.PASSWORD)
        page.button("Create connection").click()
        assertThat(page.getByText("Connection saved")).isVisible()
        assertThat(page.getByText("This database user can write")).isVisible()
        assertThat(page.locator("code")).containsText("CREATE USER ikken_readonly IDENTIFIED BY '<password>';")

        // Saved again from the same form with the user that the SQL shown creates: no warning is left.
        clickhouse.admin(page.locator("code").innerText())
        page.getByLabel("User").fill("ikken_readonly")
        page.getByLabel("Password").fill("<password>")
        page.button("Test connection").click()
        assertThat(page.getByText(Pattern.compile("Server version 26\\.8\\."))).isVisible()
        assertThat(page.getByText("This database user can write")).hasCount(0)
        assertThat(page.getByText("Query limits are not enforced by the server")).hasCount(0)
        page.button("Save").click()
        assertThat(page.getByText("Changes saved")).isVisible()
        assertThat(page.row("Events")).containsText("ClickHouse")
        assertThat(page.getByLabel("Can write")).hasCount(0)
        assertThat(page.getByLabel("Limited guards")).hasCount(0)

        page.button("New connection").click()
        page.fillConnection("Events (readonly profile)", clickhouse, "ro1", Databases.PASSWORD)
        page.button("Test connection").click()
        assertThat(page.getByText("Connection successful")).isVisible()
        assertThat(page.getByText("Query limits are not enforced by the server")).isVisible()
        assertThat(page.locator("code")).containsText("ALTER USER `ro1` MODIFY SETTINGS")
        page.button("Create connection").click()
        assertThat(page.getByText("Connection saved")).isVisible()
        assertThat(page.getByText("Query limits are not enforced by the server")).isVisible()
        page.button("Close").click()
        assertThat(page.row("Events (readonly profile)").getByLabel("Limited guards")).isVisible()
        assertThat(page.getByText("Events (readonly profile): query limits are not enforced by the server")).isVisible()

        // The warning survives a reload, and goes away once the suggested SQL is applied and the connection saved again.
        page.reload()
        assertThat(page.row("Events (readonly profile)").getByLabel("Limited guards")).isVisible()
        clickhouse.admin(page.locator("code").innerText())
        page.rowAction("Events (readonly profile)", "Edit")
        page.button("Save").click()
        assertThat(page.getByText("Changes saved")).isVisible()
        assertThat(page.row("Events (readonly profile)")).isVisible()
        assertThat(page.getByLabel("Limited guards")).hasCount(0)
        assertThat(page.locator("code")).hasCount(0)
    }

    @Test
    fun `TLS options follow the switch, with the insecure choice flagged, and validation errors land on their fields`() {
        setUpAdmin()
        val page = adminOnConnections()
        page.button("New connection").click()

        page.getByLabel("Type").selectOption("postgres")
        assertThat(page.getByLabel("Port")).hasValue("5432")
        page.getByLabel("Type").selectOption("clickhouse")
        assertThat(page.getByLabel("Port")).hasValue("8123")
        assertThat(page.getByLabel("Server certificate")).hasCount(0)
        page.getByRole(AriaRole.SWITCH).click()
        assertThat(page.getByLabel("Port")).hasValue("8443")
        assertThat(page.getByLabel("Server certificate")).hasValue("SYSTEM")

        page.getByLabel("Server certificate").selectOption("NONE")
        assertThat(page.getByText("Insecure: the server's identity is not checked")).isVisible()
        page.getByLabel("Server certificate").selectOption("CUSTOM_CA")
        assertThat(page.getByText("Insecure: the server's identity is not checked")).hasCount(0)
        assertThat(page.getByLabel("CA certificate")).isVisible()

        page.getByLabel("Port").fill("70000")
        page.button("Test connection").click()
        assertThat(page.getByText("Must be between 1 and 65535")).isVisible()
        assertThat(page.getByText("Required when settings.tls.verify is custom_ca")).isVisible()
        assertThat(page.getByLabel("Host")).hasAttribute("aria-invalid", "true")

        page.button("Cancel").click()
        assertThat(page.getByText("No connections yet")).isVisible()
    }

    @Test
    fun `the queries a connection runs at once are checked against their ceiling, kept, and an empty field is the default`() {
        setUpAdmin()
        post("/api/connections", Databases.postgres.connectionJson("Warehouse", "admin"), 201).id()
        val page = adminOnConnections()
        page.rowAction("Warehouse", "Edit")
        val field = page.getByRole(AriaRole.TEXTBOX, Page.GetByRoleOptions().setName("Queries at once"))
        assertThat(field).hasValue("")
        assertThat(field).hasAttribute("placeholder", "5")

        field.fill("101")
        page.button("Save").click()
        assertThat(page.getByText("Must be between 1 and 100")).isVisible()
        assertThat(field).hasAttribute("aria-invalid", "true")

        field.fill("12")
        page.button("Save").click()
        // Saved with the warning of a user that can write, as `admin` can.
        assertThat(page.getByText("Connection saved")).isVisible()
        // The address names the open form, so a reload opens it again with what was stored.
        page.reload()
        assertThat(field).hasValue("12")

        // Emptied, it is the default again, and the saved settings say so.
        field.fill("")
        page.button("Save").click()
        assertThat(page.getByText("Connection saved")).isVisible()
        // The address names the open form, so a reload opens it again with what was stored.
        page.reload()
        assertThat(field).hasValue("")
    }

    @Test
    fun `a connection's own query limits are checked against their ceiling, kept, and applied`() {
        setUpAdmin()
        val id = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "admin"), 201).id()
        val page = adminOnConnections()
        page.rowAction("Warehouse", "Edit")
        // An empty field shows the built-in value.
        assertThat(page.getByLabel("Explore: Row limit")).hasAttribute("placeholder", "10000")

        page.getByLabel("Explore: Row limit").fill("2")
        page.getByLabel("MCP and chat: Row limit").fill("20000")
        page.button("Save").click()
        assertThat(page.getByText("Must be between 1 and 10000")).isVisible()
        assertThat(page.getByLabel("MCP and chat: Row limit")).hasAttribute("aria-invalid", "true")
        page.getByLabel("MCP and chat: Row limit").fill("5000")
        page.button("Save").click()
        // Saved with the warning of a user that can write, as `admin` can.
        assertThat(page.getByText("Connection saved")).isVisible()

        // The address names the open form, so a reload opens it again with what was stored.
        page.reload()
        assertThat(page.getByLabel("Explore: Row limit")).hasValue("2")
        assertThat(page.getByLabel("MCP and chat: Row limit")).hasValue("5000")
        assertThat(page.getByLabel("Panels: Timeout (s)")).hasValue("")

        val explored = post(
            "/api/explore/query",
            """{"connection_id":"$id","sql":"SELECT * FROM generate_series(1, 3)","time_range":{"last":"1h"},"timezone":"UTC"}""",
            200,
        )
        assertTrue(""""truncated":true""" in explored, explored)
        assertTrue(""""rows":[[1],[2]]""" in explored, explored)
    }

    @Test
    fun `a connection with one place answers busy to the query that waited as long as its time limit, and never sends it`() {
        setUpAdmin()
        val id = post(
            "/api/connections",
            Databases.postgres.connectionJson("Warehouse", "admin", extraSettings = """"max_concurrent_queries":1""", limits = """{"explore":{"timeout_seconds":4}}"""),
            201,
        ).id()
        fun slow() = """{"connection_id":"$id","sql":"SELECT pg_sleep(10)","time_range":{"last":"1h"},"timezone":"UTC"}"""

        // One place, a 4 s limit, a second between the starts: the first holds the place for 4 s and times out; the second,
        // which has until 5 s, takes it then; the third, which has until 6 s, is still waiting while the second runs, and
        // is told so. Each deadline is a second from the event it must come after.
        val answers = arrayOfNulls<String>(3)
        val callers = List(3) { index ->
            Thread { answers[index] = post("/api/explore/query", slow(), 422) }.also {
                it.start()
                Thread.sleep(1_000)
            }
        }
        callers.forEach { it.join() }
        assertTrue(""""kind":"timeout"""" in answers[0]!!, answers[0])
        assertTrue(""""kind":"timeout"""" in answers[1]!!, answers[1])
        assertTrue(""""kind":"connection_busy"""" in answers[2]!!, answers[2])
        assertTrue("at most 1 at once" in answers[2]!!, answers[2])
    }

    @Test
    fun `changing a slug names the log sources that use the connection`() {
        setUpAdmin()
        val id = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "admin"), 201).id()
        post(
            "/api/sources",
            """{"name":"Application log","connection":"$id","schema":"public","table":"app_log","timestamp_column":"at","default_select":["message"]}""",
            201,
        )
        val page = adminOnConnections()
        page.rowAction("Warehouse", "Edit")
        page.getByLabel("Slug").fill("warehouse")
        assertThat(page.getByText("will not find it any more: 1 log source use it")).isVisible()
    }

    @Test
    fun `a narrow viewport lists the connections as stacked cards`() {
        setUpAdmin()
        post("/api/connections", Databases.postgres.connectionJson("Warehouse", "admin"), 201)
        val page = adminOnConnections(width = 390)
        assertThat(page.locator("table")).hasCount(0)
        assertThat(page.getByRole(AriaRole.LISTITEM)).containsText("Warehouse")
        assertThat(page.getByRole(AriaRole.LISTITEM)).containsText("PostgreSQL")
        assertThat(page.getByRole(AriaRole.LISTITEM).getByLabel("Can write")).isVisible()
        assertThat(page.locator("code")).containsText("CREATE ROLE ikken_readonly")
        assertEquals(0, page.evaluate("document.documentElement.scrollWidth - document.documentElement.clientWidth"))

        page.rowAction("Warehouse", "Edit")
        assertThat(page.getByLabel("Name")).hasValue("Warehouse")
        assertEquals(0, page.evaluate("document.documentElement.scrollWidth - document.documentElement.clientWidth"))
    }
}
