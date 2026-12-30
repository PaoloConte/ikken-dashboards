package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import kotlin.test.Test

/** The alert pages (contract 09 §8, M19): a policy and a condition, its preview, the issue the scheduler opens. */
class AlertsTest : BrowserTest() {
    private fun Page.field(label: String) = getByLabel(label, Page.GetByLabelOptions().setExact(true))

    private fun Page.editor(): Locator = locator("[data-code-editor] [role=textbox]")

    /** CPU at 95 for host `a`, a row per minute over the last two days, bucketed as a condition must. */
    private val cpuQuery =
        "SELECT date_bin(make_interval(secs => {{interval_seconds}}), ts, timestamptz '2001-01-01') AS t, 'a' AS host, max(95) AS cpu " +
            "FROM generate_series(now() - interval '2 days', now(), interval '1 minute') AS ts " +
            "WHERE ts >= {{from}} AND ts < {{to}} GROUP BY t"

    private fun loadConditionJson(policyId: String, connectionId: String): String {
        val sql = "WITH s AS (SELECT ts FROM generate_series(now() - interval '2 days', now(), interval '1 minute') AS ts) " +
            "SELECT date_bin(make_interval(secs => {{interval_seconds}}), ts, timestamptz '2001-01-01') AS t, 'b' AS host, max(95) AS cpu " +
            "FROM s WHERE ts >= {{from}} AND ts < {{to}} GROUP BY t"
        return """{"policy": "$policyId", "name": "Load", "definition": {"connection": "$connectionId", "sql": "$sql", """ +
            """"time_column": "t", "value_column": "cpu", "group_columns": ["host"], "window_seconds": 60, "operator": "above", """ +
            """"threshold": 90, "mode": "for_at_least", "duration_seconds": 300, "delay_seconds": 0}}"""
    }

    @Test
    fun `an editor makes a policy and a condition, previews it, and a viewer closes the issue the scheduler opens`() {
        setUpAdmin()
        val connectionId = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        val editorEmail = createUser("editor")
        val viewerEmail = createUser("viewer")

        val page = loggedIn(editorEmail)
        page.link("Policies").click()
        assertThat(page.getByText("No alert policies yet")).isVisible()
        page.button("New policy").click()
        page.field("Name").fill("Servers")
        page.field("Issues").selectOption("PER_SIGNAL")
        page.button("New policy").click()
        assertThat(page.getByText("Policy saved")).isVisible()
        assertThat(page.heading("Servers")).isVisible()

        // Conditions stand on their own and refer to a policy (contract 09 Q16): made under Conditions, the only
        // policy chosen at first.
        page.link("Conditions").click()
        assertThat(page.getByText("No conditions")).isVisible()
        page.button("New condition").click()
        assertThat(page.field("Policy").locator("option:checked")).hasText("Servers")
        page.field("Name").fill("CPU")
        assertThat(page.field("Severity").locator("option:checked")).hasText("Warning")
        page.field("Severity").selectOption("CRITICAL")
        page.field("Description").fill("Possibly a runaway process")
        // An empty editor gets the starter of the connection's database, its bucket on the window.
        assertThat(page.editor()).containsText("date_bin(make_interval(secs => {{interval_seconds}}), ts")
        assertThat(page.field("Time column")).hasValue("t")
        page.editor().fill(cpuQuery)
        page.field("Value column").fill("cpu")
        page.field("Group columns").fill("host")
        page.field("Threshold").fill("90")
        page.field("Duration (minutes)").fill("5")

        // The preview draws the series with the threshold and says whether it would have fired.
        page.button("Run preview").click()
        assertThat(page.getByText("Would have fired once over this range.")).isVisible()
        assertThat(page.locator("canvas").first()).isVisible()

        page.button("New condition").click()
        assertThat(page.getByText("Condition saved")).isVisible()
        val row = page.locator("tbody tr").first()
        assertThat(row).containsText("CPU")
        assertThat(row).containsText("Servers")
        // No rule in the list, and the time of the last evaluation under its header alone.
        assertThat(page.locator("thead")).hasText("NamePolicyLast evaluatedEnabled")
        // (The scheduler may have run it already: "Not evaluated yet" or a time, never the header again.)
        assertThat(row).not().containsText("Last evaluated")

        // Turned off and on again from its row, without opening it; kept by the server. The switch says it to an
        // editor, with no Disabled badge as well.
        val enabled = row.getByRole(AriaRole.SWITCH, Locator.GetByRoleOptions().setName("Enabled"))
        assertThat(enabled).hasAttribute("aria-checked", "true")
        enabled.click()
        assertThat(enabled).hasAttribute("aria-checked", "false")
        assertThat(row).not().containsText("Disabled")
        page.reload()
        assertThat(enabled).hasAttribute("aria-checked", "false")
        enabled.click()
        assertThat(enabled).hasAttribute("aria-checked", "true")

        // The policy's page lists it under Used by, with no policy column and no New condition (contract 09 Q16),
        // and the policy is not deleted while it refers to it.
        page.link("Servers").click()
        assertThat(page.heading("Servers")).isVisible()
        assertThat(page.heading("Used by")).isVisible()
        assertThat(page.locator("tbody tr")).hasCount(1)
        assertThat(page.locator("tbody tr").first()).containsText("CPU")
        assertThat(page.locator("thead")).not().containsText("Policy")
        assertThat(page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("New condition"))).hasCount(0)
        // Deleting it is refused while CPU refers to it, the refusal naming CPU.
        page.button("Delete").click()
        page.dialog().button("Delete").click()
        assertThat(page.getByText("Conditions refer to this policy: CPU")).isVisible()
        assertThat(page.heading("Servers")).isVisible()

        // A second condition whose query begins with WITH, which *Show logs* cannot rewrite (ADR 0031).
        val policyId = send("GET", "/api/alerts/policies", null, 200).id()
        val loadId = post("/api/alerts/conditions", loadConditionJson(policyId, connectionId), 201).id()

        // The scheduler of the server evaluates it within seconds and opens the issue; the list shows what it had
        // when it was opened, so it is opened once the issue is there.
        val deadline = System.currentTimeMillis() + 30_000
        while (send("GET", "/api/alerts/issues?state=open", null, 200).let { "CPU > 90 (host=a)" !in it || "Load > 90 (host=b)" !in it }) {
            check(System.currentTimeMillis() < deadline) { "The scheduler opened no issue in 30 s" }
            Thread.sleep(500)
        }
        // An editor investigates it: the preview over the issue's time, then the query in Explore, its window pinned.
        page.link("Issues").click()
        // The list names each issue's conditions, and is not filtered by policy (contract 09 Q16).
        assertThat(page.locator("tbody tr").filter(Locator.FilterOptions().setHasText("host=a"))).containsText("CPU")
        assertThat(page.getByText("All policies")).hasCount(0)
        page.link("CPU > 90 (host=a)").click()
        val issueUrl = page.url()
        // The issue names the condition that triggered it, a link for an editor, and not its policy (contract 09 Q16).
        assertThat(page.link("CPU", exact = true)).isVisible()
        assertThat(page.link("Servers")).hasCount(0)
        page.button("Preview this issue").click()
        assertThat(page.heading("Condition “CPU”")).isVisible()
        assertThat(page.getByText("Would have fired once over this range.")).isVisible()
        page.goBack()
        // Both of the issue's handoffs run on arrival, with no click on Run (owner, 2026-11-06).
        page.button("Open in Explore").click()
        assertThat(page.editor()).containsText("make_interval(secs => 60)")
        assertThat(page.editor()).not().containsText("interval_seconds")
        assertThat(page.getByRole(AriaRole.STATUS).first()).containsText("Done")

        // *Show logs* (ADR 0031): the rows behind the buckets — the condition's FROM and WHERE kept, its aggregation
        // gone, its signal filtered on — already run.
        page.navigate(issueUrl)
        assertThat(page.button("Open in Explore")).isVisible()
        page.button("Show logs").click()
        assertThat(page.editor()).containsText("SELECT *")
        assertThat(page.editor()).containsText("('a') = 'a'")
        assertThat(page.editor()).not().containsText("GROUP BY")
        assertThat(page.getByRole(AriaRole.STATUS).first()).containsText("Done")
        // The breaching signal's own button opens the same rows.
        page.navigate(issueUrl)
        page.button("Show the logs of host=a").click()
        assertThat(page.editor()).containsText("('a') = 'a'")
        // A query it cannot rewrite: the button is there, disabled, and says why beside it.
        val loadIssue = Regex("\"id\":\"([^\"]+)\"(?:(?!\"id\":).)*?\"title\":\"Load > 90", RegexOption.DOT_MATCHES_ALL)
            .find(send("GET", "/api/alerts/issues?state=open", null, 200))!!.groupValues[1]
        page.navigate(issueUrl.substringBefore("/alerts/") + "/alerts/issues/$loadIssue")
        assertThat(page.button("Open in Explore")).isVisible()
        assertThat(page.button("Show logs")).isDisabled()
        assertThat(page.getByText("The logs cannot be shown: its query does not begin with SELECT.")).isVisible()
        // Gone, and its issue closed, so that what follows sees the CPU issue alone.
        send("DELETE", "/api/alerts/conditions/$loadId", null, 204)
        send("POST", "/api/alerts/issues/$loadIssue/close", null, 200)

        val viewer = loggedIn(viewerEmail)
        viewer.link("Issues").click()
        viewer.link("CPU > 90 (host=a)").click()
        assertThat(viewer.getByText("Breaching signals")).isVisible()
        // The issue names the condition that triggered it, not its policy (contract 09 Q16); a viewer reads its name.
        assertThat(viewer.link("Servers")).hasCount(0)
        assertThat(viewer.getByText("CPU", Page.GetByTextOptions().setExact(true)).first()).isVisible()
        assertThat(viewer.locator("tbody tr").first()).containsText("host=a")
        // The condition's severity and description, on the issue too.
        assertThat(viewer.getByText("Critical", Page.GetByTextOptions().setExact(true))).isVisible()
        assertThat(viewer.getByText("Possibly a runaway process")).isVisible()
        // Explore and the preview are editors': a viewer is not offered them.
        assertThat(viewer.button("Preview this issue")).hasCount(0)

        // Any role closes it; the timeline says so, and the open list is empty.
        viewer.button("Close issue").click()
        viewer.dialog().button("Close issue").click()
        assertThat(viewer.getByText("Issue closed")).isVisible()
        assertThat(viewer.getByText("Closed by you")).isVisible()
        viewer.link("Issues").click()
        assertThat(viewer.getByText("No open issues").or(viewer.link("CPU > 90 (host=a)"))).isVisible()
    }

    @Test
    fun `Show logs on a log source's table selects the columns that identify a row and those the condition names`() {
        // Lines of the last ten minutes, so that the scheduler finds them; the fixtures' own logs are of a fixed hour.
        Databases.clickhouse.admin(
            """
            CREATE TABLE IF NOT EXISTS default.alert_lines (
              timestamp DateTime64(3, 'UTC'), day Date, app LowCardinality(String), level LowCardinality(String), message String
            ) ENGINE = MergeTree PARTITION BY day PRIMARY KEY (timestamp, app) ORDER BY (timestamp, app);
            INSERT INTO default.alert_lines
              SELECT now64(3, 'UTC') - INTERVAL number SECOND AS timestamp, toDate(timestamp), 'web', 'error', concat('line ', toString(number))
              FROM numbers(600);
            """.trimIndent(),
        )
        setUpAdmin()
        val connectionId = post("/api/connections", Databases.clickhouse.connectionJson("Events", "sel"), 201).id()
        post(
            "/api/sources",
            """{"name":"Alert lines","connection":"$connectionId","schema":"default","table":"alert_lines",
               "timestamp_column":"timestamp","default_select":["app","message"],"body_column":"message"}""",
            201,
        )
        val policyId = post("/api/alerts/policies", """{"name":"Apps","grouping":"per_signal"}""", 201).id()
        val sql = "SELECT toStartOfInterval(timestamp, INTERVAL {{interval_seconds}} SECOND) AS t, app, count() AS value " +
            "FROM default.alert_lines WHERE timestamp >= {{from}} AND timestamp < {{to}} AND level = 'error' GROUP BY t, app"
        post(
            "/api/alerts/conditions",
            """{"policy": "$policyId", "name": "Errors", "definition": {"connection": "$connectionId", "sql": "$sql", """ +
                """"time_column": "t", "value_column": "value", "group_columns": ["app"], "window_seconds": 60, "operator": "above", """ +
                """"threshold": 5, "mode": "at_least_once", "duration_seconds": 300, "delay_seconds": 0}}""",
            201,
        )
        val deadline = System.currentTimeMillis() + 30_000
        while ("Errors > 5 (app=web)" !in send("GET", "/api/alerts/issues?state=open", null, 200)) {
            check(System.currentTimeMillis() < deadline) { "The scheduler opened no issue in 30 s" }
            Thread.sleep(500)
        }

        val page = loggedIn(ADMIN_EMAIL)
        page.link("Issues").click()
        page.link("Errors > 5 (app=web)").click()
        page.button("Show logs").click()
        // The instant, the table's key (its partition and primary key), then what the condition names: not `message`.
        assertThat(page.editor()).containsText("SELECT timestamp, day, app, level")
        assertThat(page.editor()).containsText("ORDER BY timestamp DESC")
        assertThat(page.getByRole(AriaRole.STATUS).first()).containsText("Done")
        // Every column that identifies a row is there, so a row opens its whole line, `message` included.
        page.locator("tbody tr").first().click()
        assertThat(page.getByRole(AriaRole.COMPLEMENTARY, Page.GetByRoleOptions().setName("Row")).locator("[data-log-field='message']")).isVisible()
    }

    @Test
    fun `an administrator adds a Slack destination whose token is never shown, with people to tag, and deletes it once confirmed`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.link("Alert destinations").click()
        assertThat(page.getByText("No alert destinations yet")).isVisible()

        page.button("New destination").click()
        // A password manager must not offer logins on the name or the token.
        assertThat(page.field("Name")).hasAttribute("data-1p-ignore", "")
        page.field("Name").fill("Ops Slack")
        page.field("Kind").selectOption("SLACK")
        page.field("Slack channel ID").fill("C123")
        page.field("Bot token").fill("xoxb-secret")
        // People to tag, a name and a Slack ID each: a refused ID is shown on its field.
        page.button("Add person").click()
        page.field("Person").nth(0).fill("Mario")
        page.field("Slack ID").nth(0).fill("@paolo")
        page.button("Add person").click()
        page.field("Person").nth(1).fill("Ops team")
        page.field("Slack ID").nth(1).fill("S034CD")
        page.button("New destination").click()
        assertThat(page.getByText("Must match [UWS][A-Z0-9]{1,40}")).isVisible()
        page.field("Slack ID").nth(0).fill("U012AB")
        page.button("New destination").click()
        assertThat(page.getByText("Destination saved")).isVisible()
        assertThat(page.locator("tbody tr").first()).containsText("C123")

        // Editing shows that a token is stored, never the token.
        page.rowAction("Ops Slack", "Edit")
        assertThat(page.field("Bot token")).hasValue("")
        assertThat(page.getByText("A token is stored; leave this empty to keep it.")).isVisible()
        assertThat(page.field("Person").nth(1)).hasValue("Ops team")
        assertThat(page.field("Slack ID").nth(0)).hasValue("U012AB")
        page.button("Cancel").click()

        // A policy that sends to it chooses whom to tag among its people, by name.
        val id = Regex(""""id":"([^"]+)"""").find(send("GET", "/api/alerts/destinations", null, 200))!!.groupValues[1]
        post("/api/alerts/policies", """{"name":"Servers","grouping":"per_policy","destinations":["$id"]}""", 201)
        page.link("Policies").click()
        page.link("Servers").click()
        page.button("Edit").click()
        page.getByLabel("Mario", Page.GetByLabelOptions().setExact(true)).check()
        page.button("Save").click()
        assertThat(page.getByText("Destinations: Ops Slack (Mario)")).isVisible()

        // Removing Mario, whom the policy tags, names the policy and asks again.
        page.link("Alert destinations").click()
        page.rowAction("Ops Slack", "Edit")
        page.button("Remove").nth(0).click()
        page.button("Save").click()
        assertThat(page.dialog()).containsText("These policies tag people you removed: Servers.")
        page.dialog().button("Save anyway").click()
        assertThat(page.getByText("Destination saved")).isVisible()
        page.link("Policies").click()
        page.link("Servers").click()
        assertThat(page.getByText("Destinations: Ops Slack", Page.GetByTextOptions().setExact(true))).isVisible()

        // A policy sends to it: the delete names the policy and asks again.
        page.link("Alert destinations").click()
        page.rowAction("Ops Slack", "Delete")
        page.dialog().button("Delete").click()
        assertThat(page.dialog()).containsText("These policies send to it: Servers.")
        page.dialog().button("Delete anyway").click()
        assertThat(page.getByText("Destination deleted")).isVisible()
        assertThat(page.getByText("No alert destinations yet")).isVisible()
    }

    @Test
    fun `a viewer sees issues and policies but writes neither`() {
        setUpAdmin()
        post("/api/alerts/policies", """{"name":"Servers","grouping":"per_signal"}""", 201)
        val viewer = loggedIn(createUser("viewer"))
        viewer.link("Policies").click()
        viewer.link("Servers").click()
        assertThat(viewer.heading("Servers")).isVisible()
        assertThat(viewer.getByText("No condition uses this policy.")).isVisible()
        assertThat(viewer.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("New condition"))).hasCount(0)
        assertThat(viewer.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Edit"))).hasCount(0)
        assertThat(viewer.link("Alert destinations")).hasCount(0)
        viewer.link("Conditions").click()
        assertThat(viewer.getByText("No conditions")).isVisible()
        assertThat(viewer.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("New condition"))).hasCount(0)
    }
}
