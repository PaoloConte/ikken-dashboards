package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page

/**
 * "Charts lab": every chart variant of M6 on deterministic PostgreSQL data (`generate_series`, no clock involved).
 * Tabs: Main (time series), Categories (bars, formats), Problems (result-shape errors, empty result), Numbers,
 * Many series, Two axes (bars and lines on a left and a right axis), Events: the five lines of the fixtures' `app_log`, of which the lab makes a log source,
 * and Flows (sankeys).
 */
abstract class ChartsLab : ViewerTest() {
    /** 72 hourly points from 2026-03-01 00:00 UTC for three regions; `Asia` has a gap of seven hours and one lone point. */
    private val revenue = """
        SELECT TIMESTAMPTZ '2026-03-01 00:00:00+00' + h * INTERVAL '1 hour' AS t, region,
               CASE WHEN k = 2 AND (h BETWEEN 30 AND 36 OR h IN (39, 41)) THEN NULL
                    ELSE round((1200 + 300 * k + 420 * sin(h / 5.0 + k) + 6 * h)::numeric, 2)::float8 END AS revenue
        FROM generate_series(0, 71) AS h, (VALUES (0, 'Americas'), (1, 'Europe'), (2, 'Asia')) AS r(k, region)
    """.oneLine()

    /** 14 days from 2026-01-01 for three plans. */
    private val signups = """
        SELECT DATE '2026-01-01' + d AS day, plan, 10 + (d * 7 + k * 13) % 17 + k * 6 AS signups
        FROM generate_series(0, 13) AS d, (VALUES (0, 'Free'), (1, 'Pro'), (2, 'Enterprise')) AS p(k, plan)
    """.oneLine()

    /** 180 days, two measures in wide form. */
    private val traffic = """
        SELECT TIMESTAMPTZ '2026-01-01 00:00:00+00' + d * INTERVAL '1 day' AS t,
               (42000 + 900 * d + 9000 * sin(d / 9.0))::float8 AS organic, (18000 + 300 * d + 5000 * cos(d / 7.0))::float8 AS paid
        FROM generate_series(0, 179) AS d
    """.oneLine()

    /** Paths from channel to plan to outcome; Organic → Free ends at Free, whose outcome is null. */
    private val paths = """
        SELECT * FROM (VALUES ('Paid', 'Pro', 'Kept', 40), ('Organic', 'Pro', 'Kept', 30), ('Paid', 'Free', 'Churned', 20),
                              ('Organic', 'Free', NULL, 10), ('Paid', 'Pro', 'Kept', 0)) AS p(channel, plan, outcome, signups)
    """.oneLine()

    /** Twenty series of 24 hourly points: a tooltip card and a legend taller than a short panel. */
    private val twentyRegions = """
        SELECT TIMESTAMPTZ '2026-03-01 00:00:00+00' + h * INTERVAL '1 hour' AS t, 'Region ' || lpad(k::text, 2, '0') AS region,
               (100 * k + h)::float8 AS sales
        FROM generate_series(0, 23) AS h, generate_series(1, 20) AS k
    """.oneLine()

    /** Three plans, one below both thresholds of the billboard, one past the warning, one past the critical. */
    private val plans = "SELECT plan, accounts FROM (VALUES (1, 'Free', 120), (2, 'Pro', 950), (3, 'Enterprise', 1800)) AS p(k, plan, accounts) ORDER BY k"

    /** Two measures per week and supplier, one row each: long form for a series column that splits two y columns. */
    private val bySupplier = "SELECT * FROM (VALUES ('W1', 'Alpha', 120, 1540.0::float8), ('W1', 'Sigma', 80, 910.0::float8), ('W2', 'Alpha', 100, 1320.0::float8), " +
        "('W2', 'Sigma', 90, 1005.0::float8)) AS v(week, supplier, orders, margin)"

    private val byCountry = "SELECT c.name AS country, count(*) AS accounts, sum(a.mrr)::float8 * 250 AS mrr, avg(a.churn)::float8 + 0.2 AS churn FROM accounts a JOIN countries c ON c.code = a.country GROUP BY c.name ORDER BY c.name"

    protected fun createChartsLab(): String {
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        val log = post(
            "/api/sources",
            """
            {"name":"Application log","connection":"$warehouse","schema":"public","table":"app_log",
             "timestamp_column":"at","default_select":["service","message"],"body_column":"message"}
            """,
            201,
        ).id()
        fun panel(id: String, title: String, x: Int, y: Int, w: Int, sql: String, view: String, description: String? = null, h: Int = 7) =
            """{ "id": "$id", "title": "$title", ${description?.let { "\"description\": \"$it\"," }.orEmpty()} "layout": { "x": $x, "y": $y, "w": $w, "h": $h },
                 "query": { "connection": "$warehouse", "sql": "${sql.replace("\"", "\\\"")}" }, "view": $view }"""
        return createDashboard(
            """
            { "schema": 1, "title": "Charts lab", "time": { "default": { "last": "7d" } },
              "tabs": [
                { "id": "main", "title": "Main", "panels": [
                  ${panel("revenue", "Revenue by region", 0, 0, 8, revenue, """{ "type": "line", "x": "t", "y": ["revenue"], "series": "region",
                      "legend": { "position": "top" }, "colors": { "Europe": "orange", "Asia": "#4C6FFF" },
                      "x_axis": { "label": "Hour" }, "y_axis": { "label": "Revenue per hour", "format": { "kind": "currency", "currency": "USD", "decimals": 2 } } }""", "Hourly revenue of the three sales regions.")},
                  ${panel("signups", "Signups by plan", 8, 0, 4, signups, """{ "type": "bar", "x": "day", "y": ["signups"], "series": "plan", "stacked": true, "legend": { "position": "right" } }""")},
                  ${panel("traffic", "Traffic", 0, 7, 6, traffic, """{ "type": "line", "x": "t", "y": ["organic", "paid"], "stacked": true,
                      "labels": { "organic": "Organic", "paid": "Paid search" }, "colors": { "Paid search": "teal" } }""")},
                  ${panel("traffic_lines", "Traffic, not stacked", 6, 7, 6, traffic, """{ "type": "line", "x": "t", "y": ["organic", "paid"], "smooth": true, "legend": { "position": "left" } }""")}
                ] },
                { "id": "categories", "title": "Categories", "panels": [
                  ${panel("accounts", "Accounts by country", 0, 0, 4, byCountry, """{ "type": "bar", "x": "country", "y": ["accounts"], "legend": { "show": false }, "y_axis": { "min": 0, "max": 20 } }""")},
                  ${panel("mrr", "MRR by country", 4, 0, 4, byCountry, """{ "type": "bar", "x": "country", "y": ["mrr"], "labels": { "mrr": "MRR" }, "x_axis": { "rotate": 45 }, "y_axis": { "format": { "kind": "currency", "currency": "EUR", "decimals": 0 } } }""")},
                  ${panel("churn", "Churn by country", 8, 0, 4, byCountry, """{ "type": "line", "x": "country", "y": ["churn"], "y_axis": { "label": "Churn", "format": { "kind": "percent", "decimals": 1 } } }""")},
                  ${panel("side_by_side", "Signups, side by side", 0, 7, 8, signups, """{ "type": "bar", "x": "day", "y": ["signups"], "series": "plan" }""")},
                  ${panel("years", "Accounts by year", 8, 7, 4, "SELECT 2023 + n AS year, 2000 + n * 13 AS accounts FROM generate_series(1, 3) AS n ORDER BY year",
                      """{ "type": "table", "columns": [ { "column": "year", "format": { "kind": "number", "grouping": false } }, { "column": "accounts" } ] }""")}
                ] },
                { "id": "problems", "title": "Problems", "panels": [
                  ${panel("no_x", "Missing columns", 0, 0, 4, byCountry, """{ "type": "bar", "x": "nation", "y": ["accounts", "profit"] }""")},
                  ${panel("text_y", "Text as y", 4, 0, 4, byCountry, """{ "type": "line", "x": "accounts", "y": ["country"] }""")},
                  ${panel("empty", "Nothing to draw", 8, 0, 4, "SELECT name, mrr FROM accounts WHERE mrr < 0", """{ "type": "bar", "x": "name", "y": ["mrr"] }""")},
                  ${panel("text_time", "Text as time", 0, 7, 4, "SELECT at, service FROM app_log", """{ "type": "events", "time": "service", "lane": "at" }""")}
                ] },
                { "id": "numbers", "title": "Numbers", "panels": [
                  ${panel("searches", "Searches today", 0, 0, 4, "SELECT 26512 AS searches", """{ "type": "billboard", "values": ["searches"], "labels": { "searches": "Searches" } }""")},
                  ${panel("plans", "Accounts by plan", 4, 0, 8, plans, """{ "type": "billboard", "values": ["accounts"], "label": "plan",
                      "thresholds": { "warning": 900, "critical": 1500 } }""")},
                  ${panel("arc", "Searches, arc", 0, 7, 4, "SELECT 854000 AS searches", """{ "type": "gauge", "values": ["searches"], "max": 1000000, "color": "orange",
                      "labels": { "searches": "Searches" } }""")},
                  ${panel("circle", "Searches, circle", 4, 7, 4, "SELECT 854000 AS searches", """{ "type": "gauge", "shape": "circle", "values": ["searches"], "max": 1000000,
                      "thresholds": { "warning": 800000 } }""")},
                  ${panel("bar", "Searches, bar", 8, 7, 4, "SELECT 854000 AS searches, 1000000 AS quota", """{ "type": "gauge", "shape": "bar", "values": ["searches"], "max_column": "quota" }""")},
                  ${panel("searches_large", "Searches today, large", 0, 14, 4, "SELECT 26512 AS searches", """{ "type": "billboard", "values": ["searches"], "size": "large" }""")},
                  ${panel("funnel_small", "Funnel, short and small", 0, 21, 12, "SELECT 196435 AS visits, 12745 AS carts, 10329 AS orders", """{ "type": "billboard", "values": ["visits", "carts", "orders"], "size": "small" }""", h = 2)},
                  ${panel("funnel_medium", "Funnel, short", 0, 23, 12, "SELECT 196435 AS visits, 12745 AS carts, 10329 AS orders", """{ "type": "billboard", "values": ["visits", "carts", "orders"] }""", h = 2)},
                  ${panel("spend", "Spend, in full", 0, 25, 6, "SELECT 13941233 AS spend, 207672 AS kickback, 1045321 AS lost", """{ "type": "billboard", "values": ["spend", "kickback", "lost"],
                      "format": { "kind": "currency", "currency": "EUR", "decimals": 0 } }""", h = 4)}
                ] },
                { "id": "many", "title": "Many series", "panels": [
                  ${panel("twenty", "Twenty regions", 0, 0, 12, twentyRegions, """{ "type": "line", "x": "t", "y": ["sales"], "series": "region", "legend": { "position": "right" } }""", h = 4)}
                ] },
                { "id": "axes", "title": "Two axes", "panels": [
                  ${panel("mrr_accounts", "MRR and accounts", 0, 0, 6, byCountry, """{ "type": "bar", "x": "country", "y": ["mrr", "accounts"], "labels": { "mrr": "MRR" },
                      "y_options": { "accounts": { "type": "line", "axis": "right" } },
                      "y_axis": { "label": "Revenue", "format": { "kind": "currency", "currency": "EUR", "decimals": 0 } }, "y2_axis": { "label": "Accounts", "min": 0 } }""")},
                  ${panel("traffic_mixed", "Traffic, mixed", 6, 0, 6, traffic, """{ "type": "line", "x": "t", "y": ["organic", "paid"], "stacked": true,
                      "y_options": { "paid": { "type": "bar" } } }""")},
                  ${panel("traffic_bars_stacked", "Traffic, bars stacked", 0, 7, 6, "SELECT t, organic, paid, organic + paid AS total, (organic + paid) / 2 AS half FROM ($traffic) AS d",
                      """{ "type": "line", "x": "t", "y": ["organic", "paid", "total", "half"],
                      "y_options": { "organic": { "type": "bar", "stacked": true }, "paid": { "type": "bar", "stacked": true } } }""")},
                  ${panel("supplier_split", "Orders and Margin by supplier", 6, 7, 6, bySupplier, """{ "type": "line", "x": "week", "y": ["orders", "margin"], "series": "supplier",
                      "labels": { "orders": "Orders sold" }, "colors": { "Alpha": "green" },
                      "y_options": { "orders": { "type": "bar", "axis": "right", "stacked": true }, "margin": { "type": "line", "axis": "left" } },
                      "y_axis": { "format": { "kind": "currency", "currency": "EUR", "decimals": 0 } }, "y2_axis": { "min": 0 } }""")},
                  ${panel("supplier_one", "Orders and Margin of one supplier", 0, 14, 6, "SELECT * FROM ($bySupplier) AS s WHERE supplier = 'Alpha'", """{ "type": "line", "x": "week", "y": ["orders", "margin"],
                      "series": "supplier", "y_options": { "orders": { "type": "bar", "axis": "right" } }, "y_axis": { "label": "Margin" }, "y2_axis": { "label": "Orders" } }""")}
                ] },
                { "id": "events", "title": "Events", "panels": [
                  ${panel("lines", "Log lines", 0, 0, 12, "SELECT at, service FROM app_log ORDER BY service, at", """{ "type": "events", "time": "at", "lane": "service", "colors": { "web": "teal" }, "source": "$log" }""", h = 5)},
                  ${panel("lines_by_hour", "Log lines by hour", 0, 5, 6, "SELECT date_trunc('hour', at) AS hour, service FROM app_log ORDER BY service, at", """{ "type": "events", "time": "hour", "lane": "service", "source": "$log" }""", h = 5)},
                  ${panel("lines_alone", "Log lines, no source", 6, 5, 6, "SELECT at, service, message FROM app_log ORDER BY service, at", """{ "type": "events", "time": "at", "lane": "service" }""", h = 5)}
                ] },
                { "id": "flows", "title": "Flows", "panels": [
                  ${panel("paths", "Signups by path", 0, 0, 12, paths, """{ "type": "sankey", "steps": ["channel", "plan", "outcome"], "value": "signups", "colors": { "Paid": "red" } }""")}
                ] }
              ] }
            """,
        )
    }

    protected fun Page.tab(name: String): Locator = getByRole(com.microsoft.playwright.options.AriaRole.TAB, Page.GetByRoleOptions().setName(name))

    private fun String.oneLine() = trimIndent().replace("\n", " ")
}
