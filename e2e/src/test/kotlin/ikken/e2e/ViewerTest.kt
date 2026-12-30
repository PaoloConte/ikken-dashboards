package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.options.AriaRole

/** Dashboards created through the HTTP API on the seeded databases of [Databases]. */
abstract class ViewerTest : BrowserTest() {
    protected class Example(val id: String, val warehouseId: String, val legacyId: String)

    protected fun createFolder(name: String): String = post("/api/folders", """{"name":"$name"}""", 201).id()

    protected fun createDashboard(document: String, folderId: String? = null): String =
        post("/api/dashboards", """{"document":$document,"folder_id":${folderId?.let { "\"$it\"" }}}""", 201).id()

    /** A dashboard with one text panel. */
    protected fun createNote(title: String, folderId: String? = null, markdown: String = "Hello"): String = createDashboard(
        """
        { "schema": 1, "title": "$title", "time": { "default": { "last": "7d" } },
          "tabs": [ { "id": "main", "title": "Main", "panels": [
            { "id": "notes", "layout": { "x": 0, "y": 0, "w": 12, "h": 4 }, "view": { "type": "text", "markdown": ${json(markdown)} } } ] } ] }
        """,
        folderId,
    )

    /**
     * "Revenue overview", modelled on the example of contract 02: PostgreSQL and ClickHouse panels on two tabs, a
     * query-driven filter without default (`country`), and a panel on the connection `Legacy`, which stays in use.
     */
    protected fun createExample(folderId: String? = null): Example {
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        val events = post("/api/connections", Databases.clickhouse.connectionJson("Events", "sel"), 201).id()
        val legacy = post("/api/connections", Databases.postgres.connectionJson("Legacy", "reader"), 201).id()
        return Example(createDashboard(exampleDocument(warehouse, events, legacy), folderId), warehouse, legacy)
    }

    protected fun exampleDocument(warehouse: String, events: String, legacy: String, title: String = "Revenue overview") =
        """
        {
          "schema": 1, "title": "$title", "description": "Accounts and signups for the sales team.",
          "time": { "default": { "last": "7d" } },
          "filters": [
            { "name": "plan", "label": "Plan", "type": "string", "input": "select", "multi": true,
              "options": { "static": [ { "value": "pro", "label": "Pro" }, { "value": "ent", "label": "Enterprise" }, { "value": "free" } ] },
              "default": ["pro", "ent"] },
            { "name": "country", "label": "Country", "type": "string", "input": "select",
              "options": { "query": { "connection": "$warehouse", "sql": "SELECT code AS value, name AS label FROM countries ORDER BY name" } } }
          ],
          "tabs": [
            { "id": "overview", "title": "Overview", "panels": [
              { "id": "notes", "layout": { "x": 0, "y": 0, "w": 12, "h": 3 },
                "view": { "type": "text", "markdown": "## Acquisition\nSignups are counted at **email verification**. See the [handbook](https://example.com/handbook)." } },
              { "id": "accounts", "title": "Accounts", "description": "Every account with its recurring revenue.",
                "layout": { "x": 0, "y": 3, "w": 8, "h": 10 },
                "query": { "connection": "$warehouse", "sql": "SELECT name, country, mrr, churn, signed_up, last_seen, note FROM accounts ORDER BY name" },
                "view": { "type": "table", "page_size": 10, "columns": [
                  { "column": "name", "label": "Account" },
                  { "column": "mrr", "label": "MRR", "format": { "kind": "currency", "currency": "USD", "decimals": 2 } },
                  { "column": "churn", "label": "Churn", "format": { "kind": "percent", "decimals": 0 } },
                  { "column": "signed_up", "label": "Signed up" },
                  { "column": "last_seen", "label": "Last seen" },
                  { "column": "note", "label": "Note" } ] } },
              { "id": "signups_by_channel", "title": "Signups by channel", "layout": { "x": 8, "y": 3, "w": 4, "h": 5 },
                "query": { "connection": "$events", "sql": "SELECT channel, count() AS signups FROM signups WHERE ts >= {{from}} AND ts < {{to}} AND plan IN {{plan}} GROUP BY channel ORDER BY channel" },
                "view": { "type": "bar", "x": "channel", "y": ["signups"] } },
              { "id": "signups_over_time", "title": "Signups over time", "layout": { "x": 8, "y": 8, "w": 4, "h": 5 },
                "query": { "connection": "$events", "sql": "SELECT toStartOfInterval(ts, INTERVAL {{interval_seconds}} SECOND) AS t, count() AS signups FROM signups WHERE ts >= {{from}} AND ts < {{to}} GROUP BY t ORDER BY t" },
                "view": { "type": "line", "x": "t", "y": ["signups"] } },
              { "id": "by_country", "title": "Accounts of the country", "layout": { "x": 0, "y": 13, "w": 6, "h": 5 },
                "query": { "connection": "$warehouse", "sql": "SELECT name FROM accounts WHERE country = {{country}}" },
                "view": { "type": "table" } },
              { "id": "orphan", "title": "Legacy numbers", "layout": { "x": 6, "y": 13, "w": 6, "h": 5 },
                "query": { "connection": "$legacy", "sql": "SELECT 1 AS n" },
                "view": { "type": "table" } }
            ] },
            { "id": "states", "title": "Details", "panels": [
              { "id": "failing", "title": "Failing query", "layout": { "x": 0, "y": 0, "w": 4, "h": 6 },
                "query": { "connection": "$warehouse", "sql": "SELECT * FROM missing_table" }, "view": { "type": "table" } },
              { "id": "empty", "title": "Empty result", "layout": { "x": 4, "y": 0, "w": 4, "h": 6 },
                "query": { "connection": "$warehouse", "sql": "SELECT name FROM accounts WHERE mrr < 0" }, "view": { "type": "table" } },
              { "id": "truncated", "title": "Truncated result", "layout": { "x": 8, "y": 0, "w": 4, "h": 6 },
                "query": { "connection": "$warehouse", "sql": "SELECT n FROM generate_series(1, 10001) AS n" }, "view": { "type": "table" } }
            ] }
          ]
        }
        """

    protected fun Page.openDashboard(id: String) {
        navigate(server.url + "/d/$id")
    }

    /** The frame of the panel titled [title]. */
    protected fun Page.panel(title: String): Locator = getByRole(AriaRole.REGION, Page.GetByRoleOptions().setName(title).setExact(true))

    protected fun Locator.cells(row: Int): List<String> = locator("tbody tr").nth(row).locator("td").allInnerTexts()

    protected fun Page.menuItem(name: String) = getByRole(AriaRole.MENUITEM, Page.GetByRoleOptions().setName(name))

    private fun json(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""
}
