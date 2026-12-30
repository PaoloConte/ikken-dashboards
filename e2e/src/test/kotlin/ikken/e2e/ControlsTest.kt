package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.Response
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import java.util.regex.Pattern

/** "Controls lab": a dashboard that exercises the time range, every kind of filter and the refresh (M5 part 2). */
abstract class ControlsTest : ViewerTest() {
    /**
     * Filters: `plan` (multi, static, default pro + ent), `country` (query, default IT), `account` (query that depends
     * on `country`, no default), `min_mrr` (int, 0), `since` (date, 2026-01-01), `seen_after` (datetime, none),
     * `positive` (bool, true). Tabs: Main, Notes.
     */
    protected fun createLab(refresh: String = "off"): String {
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        val events = post("/api/connections", Databases.clickhouse.connectionJson("Events", "sel"), 201).id()
        return createDashboard(
            """
            {
              "schema": 1, "title": "Controls lab", "time": { "default": { "last": "7d" } }, "refresh": "$refresh",
              "filters": [
                { "name": "plan", "label": "Plan", "type": "string", "input": "select", "multi": true,
                  "options": { "static": [ { "value": "pro", "label": "Pro" }, { "value": "ent", "label": "Enterprise" }, { "value": "free" } ] },
                  "default": ["pro", "ent"] },
                { "name": "country", "label": "Country", "type": "string", "input": "select", "default": "IT",
                  "options": { "query": { "connection": "$warehouse", "sql": "SELECT code AS value, name AS label FROM countries ORDER BY name" } } },
                { "name": "account", "label": "Account", "type": "string", "input": "select",
                  "options": { "query": { "connection": "$warehouse", "sql": "SELECT name AS value FROM accounts WHERE country = {{country}} ORDER BY name" } } },
                { "name": "min_mrr", "label": "Min MRR", "type": "int", "input": "input", "default": 0 },
                { "name": "since", "label": "Since", "type": "date", "input": "input", "default": "2026-01-01" },
                { "name": "seen_after", "label": "Seen after", "type": "datetime", "input": "input" },
                { "name": "positive", "label": "Positive", "type": "bool", "input": "input", "default": true }
              ],
              "tabs": [
                { "id": "main", "title": "Main", "panels": [
                  { "id": "signups", "title": "Signups", "layout": { "x": 0, "y": 0, "w": 4, "h": 5 },
                    "query": { "connection": "$events", "sql": "SELECT channel, count() AS signups FROM signups WHERE ts >= {{from}} AND ts < {{to}} AND plan IN {{plan}} GROUP BY channel ORDER BY channel" },
                    "view": { "type": "table" } },
                  { "id": "seen", "title": "Seen in range", "layout": { "x": 4, "y": 0, "w": 4, "h": 5 },
                    "query": { "connection": "$warehouse", "sql": "SELECT name FROM accounts WHERE last_seen >= {{from}} AND last_seen < {{to}} ORDER BY name" },
                    "view": { "type": "table" } },
                  { "id": "by_country", "title": "By country", "layout": { "x": 8, "y": 0, "w": 4, "h": 5 },
                    "query": { "connection": "$warehouse", "sql": "SELECT name FROM accounts WHERE country = {{country}} AND mrr >= {{min_mrr}} AND signed_up >= {{since}} ORDER BY name" },
                    "view": { "type": "table", "page_size": 50 } },
                  { "id": "one_account", "title": "One account", "layout": { "x": 0, "y": 5, "w": 4, "h": 4 },
                    "query": { "connection": "$warehouse", "sql": "SELECT name, country FROM accounts WHERE name = {{account}}" },
                    "view": { "type": "table" } },
                  { "id": "seen_after", "title": "Seen after", "layout": { "x": 4, "y": 5, "w": 4, "h": 4 },
                    "query": { "connection": "$warehouse", "sql": "SELECT count(*) AS n FROM accounts WHERE last_seen >= {{seen_after}} AND (mrr > 0) = {{positive}}" },
                    "view": { "type": "table" } }
                ] },
                { "id": "notes", "title": "Notes", "panels": [
                  { "id": "text", "layout": { "x": 0, "y": 0, "w": 12, "h": 3 }, "view": { "type": "text", "markdown": "Only a note." } } ] }
              ]
            }
            """,
        )
    }

    protected fun setTimezone(email: String, timezone: String, language: String = "en") {
        send("PUT", "/api/me/preferences", """{"timezone":"$timezone","language":"$language"}""", 200, sessionOf(email))
    }

    /** A chip of the header or of the filter bar, by the start of what it shows ([start] is used in a JavaScript regex). */
    protected fun Page.chip(start: String): Locator = getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(Pattern.compile("^$start")))

    /** The free input of the filter labelled [label]. */
    protected fun Page.filterInput(label: String): Locator = getByLabel("$label:", Page.GetByLabelOptions().setExact(true))

    protected fun Page.option(name: String): Locator = getByRole(AriaRole.OPTION, Page.GetByRoleOptions().setName(name).setExact(true))

    protected fun Page.popover(name: String): Locator = getByRole(AriaRole.DIALOG, Page.GetByRoleOptions().setName(name).setExact(true))

    /** Waits until the first column of the panel's table is [names]. */
    protected fun Locator.expectNames(vararg names: String) = assertThat(locator("tbody tr td:first-child")).hasText(names)

    /** Waits until the first row of the panel's table is [cells]. */
    protected fun Locator.expectFirstRow(vararg cells: String) = assertThat(locator("tbody tr").first().locator("td")).hasText(cells)

    /** The response of the panel query of [panelId] that [action] causes. */
    protected fun Page.panelResponse(panelId: String, action: () -> Unit): Response =
        waitForResponse({ it.url().endsWith("/query") && it.request().postData().orEmpty().contains("\"panel_ids\":[\"$panelId\"]") }, action)
}
