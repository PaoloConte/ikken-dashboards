package ikken.shared

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class DashboardDocumentTest {
    private val full = """
        {
          "schema": 1,
          "title": "Revenue overview",
          "description": "Notes",
          "time": { "default": { "last": "7d" } },
          "refresh": "5m",
          "filters": [
            { "name": "plan", "label": "Plan", "type": "string", "input": "select", "multi": true,
              "options": { "static": [ { "value": "pro", "label": "Pro" }, { "value": "ent" } ] }, "default": ["pro", "ent"] },
            { "name": "country", "label": "Country", "type": "string", "input": "select",
              "options": { "query": { "connection": "c1", "sql": "SELECT code AS value FROM countries" } } },
            { "name": "min_seats", "label": "Min seats", "type": "int", "input": "input", "default": 0 }
          ],
          "tabs": [
            { "id": "overview", "title": "Overview", "description": "Main", "panels": [
              { "id": "signups", "title": "Signups", "layout": { "x": 4, "y": 0, "w": 8, "h": 8 },
                "query": { "connection": "c1", "sql": "SELECT 1" },
                "view": { "type": "bar", "x": "t", "y": ["signups"], "series": "channel", "stacked": true,
                          "legend": { "show": true, "position": "top" },
                          "colors": { "Organic": "orange", "Paid search": "#4C6FFF" }, "labels": { "signups": "New" },
                          "x_axis": { "label": "" },
                          "y_axis": { "label": "Signups", "min": 0, "max": null, "format": { "kind": "number", "decimals": 0 } } } },
              { "id": "trend", "title": "Trend", "layout": { "x": 0, "y": 0, "w": 4, "h": 8 },
                "query": { "connection": "c1", "sql": "SELECT 1" }, "view": { "type": "line", "x": "t", "y": ["a", "b"] } },
              { "id": "accounts", "title": "Accounts", "layout": { "x": 0, "y": 8, "w": 12, "h": 6 },
                "query": { "connection": "c2", "sql": "SELECT 1" },
                "view": { "type": "table", "page_size": 10, "columns": [
                  { "column": "account", "label": "Account" },
                  { "column": "mrr", "align": "right", "format": { "kind": "currency", "currency": "USD", "decimals": 0 } } ] } },
              { "id": "notes", "layout": { "x": 0, "y": 14, "w": 12, "h": 2 }, "view": { "type": "text", "markdown": "## Hi" } }
            ] }
          ]
        }
    """.trimIndent()

    private fun parse(json: String) = parseDashboard(Json.parseToJsonElement(json))

    private fun errorsOf(json: String) = parse(json).errors.map { it.path to it.code }

    @Test
    fun aFullDocumentIsReadWithItsDefaultsAndWrittenBackWithoutThem() {
        val parsed = parse(full)
        assertEquals(emptyList(), parsed.errors)
        val document = parsed.document!!
        assertEquals(Refresh.EVERY_5_MINUTES, document.refresh)
        assertEquals(JsonArray(listOf(JsonPrimitive("pro"), JsonPrimitive("ent"))), document.filters[0].default)
        assertEquals(setOf("c1", "c2"), document.connectionIds)
        val bar = document.panels[0].view as BarView
        assertEquals(LegendPosition.TOP, bar.legend.position)
        assertNull(bar.yAxis.max)
        val line = document.panels[1].view as LineView
        assertEquals(Legend(show = true, LegendPosition.BOTTOM), line.legend)
        assertEquals(false, line.stacked)
        assertEquals(25, TableView().pageSize)

        val canonical = DocumentJson.encodeToString(DashboardDocument.serializer(), document)
        assertEquals(document, parse(canonical).document)
        assertEquals(
            """{"id":"trend","title":"Trend","layout":{"x":0,"y":0,"w":4,"h":8},"query":{"connection":"c1","sql":"SELECT 1"},""" +
                """"view":{"type":"line","x":"t","y":["a","b"]}}""",
            DocumentJson.encodeToString(Panel.serializer(), document.panels[1]),
        )
    }

    @Test
    fun anAbsoluteDefaultRangeIsRead() {
        val absolute = full.replace("""{ "last": "7d" }""", """{ "from": "2026-09-01T00:00:00Z", "to": "2026-09-08T00:00:00Z" }""")
        assertEquals(
            TimeDefault(from = Instant.parse("2026-09-01T00:00:00Z"), to = Instant.parse("2026-09-08T00:00:00Z")),
            parse(absolute).document?.time?.default,
        )
    }

    @Test
    fun onlyASingleValueFilterMayBeOptional() {
        fun errors(filter: String) = errorsOf("""
            { "schema": 1, "title": "x", "time": { "default": { "last": "7d" } }, "filters": [ $filter ],
              "tabs": [ { "id": "a", "title": "A", "panels": [] } ] }
        """.trimIndent())
        val options = """"options": { "static": [ { "value": "a" } ] }"""
        assertEquals(emptyList(), errors("""{ "name": "f", "label": "F", "type": "string", "input": "input", "optional": true }"""))
        assertEquals(emptyList(), errors("""{ "name": "f", "label": "F", "type": "string", "input": "select", $options, "optional": true }"""))
        assertEquals(
            listOf("filters[0].optional" to "not_allowed_when"),
            errors("""{ "name": "f", "label": "F", "type": "string", "input": "select", "multi": true, $options, "optional": true }"""),
        )
    }

    @Test
    fun aColumnFilterIsASingleStaticSelect() {
        fun errors(filter: String) = errorsOf("""
            { "schema": 1, "title": "x", "time": { "default": { "last": "7d" } }, "filters": [ $filter ],
              "tabs": [ { "id": "a", "title": "A", "panels": [] } ] }
        """.trimIndent())
        val cols = """"options": { "static": [ { "value": "amount", "label": "Amount" }, { "value": "count" } ] }"""
        assertEquals(emptyList(), errors("""{ "name": "c", "label": "C", "type": "column", "input": "select", $cols }"""))
        assertEquals(
            listOf("filters[0].options.static" to "required_when"),
            errors("""{ "name": "c", "label": "C", "type": "column", "input": "input" }"""),
        )
        assertEquals(
            listOf("filters[0].multi" to "not_allowed_when", "filters[0].options.static" to "required_when"),
            errors("""{ "name": "c", "label": "C", "type": "column", "input": "select", "multi": true, "options": { "query": { "connection": "x", "sql": "SELECT 1" } } }"""),
        )
        assertEquals(
            listOf("filters[0].optional" to "not_allowed_when"),
            errors("""{ "name": "c", "label": "C", "type": "column", "input": "select", "optional": true, $cols }"""),
        )
    }

    @Test
    fun anOptionOfAColumnFilterMaySayHowItsColumnReads() {
        fun errors(filter: String) = errorsOf("""
            { "schema": 1, "title": "x", "time": { "default": { "last": "7d" } }, "filters": [ $filter ],
              "tabs": [ { "id": "a", "title": "A", "panels": [] } ] }
        """.trimIndent())
        val formats = """"options": { "static": [
            { "value": "mrr", "label": "MRR", "format": { "kind": "currency", "currency": "USD", "decimals": 2 } },
            { "value": "churn", "format": { "kind": "percent" } },
            { "value": "signups" } ] }"""
        assertEquals(emptyList(), errors("""{ "name": "m", "label": "M", "type": "column", "input": "select", $formats }"""))

        // A format is how a column's values read, so it is a column filter's to say, and the rules of one hold here too.
        assertEquals(
            listOf("filters[0].options.static[0].format" to "not_allowed_when"),
            errors("""{ "name": "m", "label": "M", "type": "string", "input": "select", "options": { "static": [ { "value": "a", "format": { "kind": "number" } } ] } }"""),
        )
        assertEquals(
            listOf("filters[0].options.static[0].format.currency" to "required_when"),
            errors("""{ "name": "m", "label": "M", "type": "column", "input": "select", "options": { "static": [ { "value": "mrr", "format": { "kind": "currency" } } ] } }"""),
        )
    }

    @Test
    fun aViewFieldMayNameAColumnWithAColumnVariable() {
        fun errors(series: String, filter: String) = errorsOf("""
            { "schema": 1, "title": "x", "time": { "default": { "last": "7d" } }, "filters": [ $filter ],
              "tabs": [ { "id": "a", "title": "A", "panels": [
                { "id": "p", "title": "P", "layout": { "x": 0, "y": 0, "w": 6, "h": 6 },
                  "query": { "connection": "c", "sql": "SELECT 1" },
                  "view": { "type": "line", "x": "t", "y": ["n"], "series": "$series" } }
              ] } ] }
        """.trimIndent())
        val col = """{ "name": "dim", "label": "Dim", "type": "column", "input": "select", "options": { "static": [ { "value": "channel" } ] } }"""
        val str = """{ "name": "dim", "label": "Dim", "type": "string", "input": "input" }"""
        assertEquals(emptyList(), errors("{{dim}}", col))
        assertEquals(listOf("tabs[0].panels[0].view.series" to "not_a_column_variable"), errors("{{dim}}", str))
        assertEquals(listOf("tabs[0].panels[0].view.series" to "not_a_column_variable"), errors("{{missing}}", col))
    }

    @Test
    fun aQueryMayOverrideItsInterval() {
        fun errors(interval: String) = errorsOf("""
            { "schema": 1, "title": "x", "time": { "default": { "last": "7d" } },
              "tabs": [ { "id": "a", "title": "A", "panels": [
                { "id": "p", "title": "P", "layout": { "x": 0, "y": 0, "w": 6, "h": 6 },
                  "query": { "connection": "c", "sql": "SELECT 1", "interval": $interval }, "view": { "type": "table" } }
              ] } ] }
        """.trimIndent())
        val at = "tabs[0].panels[0].query.interval"
        assertEquals(emptyList(), errors("""{ "fixed_seconds": 600 }"""))
        assertEquals(emptyList(), errors("""{ "min_seconds": 60, "max_points": 24 }"""))
        assertEquals(listOf("$at.fixed_seconds" to "out_of_range", "$at.max_points" to "out_of_range"), errors("""{ "fixed_seconds": 0, "max_points": 5 }""").take(2))
        assertEquals(listOf("$at.min_seconds" to "not_allowed_when"), errors("""{ "fixed_seconds": 600, "min_seconds": 60 }"""))
        assertEquals(listOf("$at.every" to "unknown_field"), errors("""{ "every": "10m" }"""))
    }

    @Test
    fun aQueryMayHaveItsOwnTimeRange() {
        fun document(timeRange: String) = """
            { "schema": 1, "title": "x", "time": { "default": { "last": "24h" } },
              "tabs": [ { "id": "a", "title": "A", "panels": [
                { "id": "p", "title": "P", "layout": { "x": 0, "y": 0, "w": 6, "h": 6 },
                  "query": { "connection": "c", "sql": "SELECT 1"$timeRange }, "view": { "type": "table" } }
              ] } ] }
        """.trimIndent()
        val at = "tabs[0].panels[0].query.time_range"
        val parsed = parse(document(""", "time_range": { "last": "7d" }"""))
        assertEquals(emptyList(), parsed.errors)
        assertEquals(PanelTimeRange("7d"), parsed.document!!.panels.single().query!!.timeRange)
        val canonical = DocumentJson.encodeToString(DashboardDocument.serializer(), parsed.document!!)
        assertEquals(parsed.document, parse(canonical).document)
        val without = parse(document("")).document!!
        assertNull(without.panels.single().query!!.timeRange)
        assertEquals(false, "time_range" in DocumentJson.encodeToString(DashboardDocument.serializer(), without))
        assertEquals(listOf("$at.last" to "invalid_value"), errorsOf(document(""", "time_range": { "last": "30d" }""")))
        assertEquals(listOf("$at.from" to "unknown_field"), errorsOf(document(""", "time_range": { "last": "7d", "from": "2026-09-01T00:00:00Z" }""")))
    }

    @Test
    fun smoothIsASettingOfLinePanelsOnly() {
        fun document(view: String) = """
            { "schema": 1, "title": "x", "time": { "default": { "last": "7d" } },
              "tabs": [ { "id": "a", "title": "A", "panels": [
                { "id": "p", "layout": { "x": 0, "y": 0, "w": 6, "h": 6 }, "query": { "connection": "c", "sql": "SELECT 1" }, "view": $view }
              ] } ] }
        """.trimIndent()
        val line = parse(document("""{ "type": "line", "x": "t", "y": ["v"], "smooth": true }""")).document!!
        assertEquals(true, (line.tabs.single().panels.single().view as LineView).smooth)
        assertEquals(false, (parse(document("""{ "type": "line", "x": "t", "y": ["v"] }""")).document!!.tabs.single().panels.single().view as LineView).smooth)

        val bar = parse(document("""{ "type": "bar", "x": "t", "y": ["v"], "smooth": true }"""))
        assertEquals(listOf("tabs[0].panels[0].view.smooth" to "unknown_field"), bar.errors.map { it.path to it.code })
    }

    @Test
    fun sizeIsASettingOfBillboardPanelsOnly() {
        fun document(view: String) = """
            { "schema": 1, "title": "x", "time": { "default": { "last": "7d" } },
              "tabs": [ { "id": "a", "title": "A", "panels": [
                { "id": "p", "layout": { "x": 0, "y": 0, "w": 6, "h": 6 }, "query": { "connection": "c", "sql": "SELECT 1" }, "view": $view }
              ] } ] }
        """.trimIndent()
        fun billboard(json: String) = parse(document(json)).document!!.tabs.single().panels.single().view as BillboardView
        assertEquals(ValueSize.LARGE, billboard("""{ "type": "billboard", "values": ["v"], "size": "large" }""").size)
        assertEquals(ValueSize.MEDIUM, billboard("""{ "type": "billboard", "values": ["v"] }""").size)
        assertEquals(
            listOf("tabs[0].panels[0].view.size" to "invalid_value"),
            parse(document("""{ "type": "billboard", "values": ["v"], "size": "huge" }""")).errors.map { it.path to it.code },
        )
        assertEquals(
            listOf("tabs[0].panels[0].view.size" to "unknown_field"),
            parse(document("""{ "type": "gauge", "values": ["v"], "max": 1, "size": "large" }""")).errors.map { it.path to it.code },
        )
    }

    @Test
    fun everyShapeErrorIsReportedAtOnceWithItsPath() {
        val broken = """
            {
              "schema": "1", "titel": "x", "refresh": "2m", "time": { "default": { "from": "yesterday" } },
              "filters": [ { "name": "plan", "label": null, "type": "text", "input": "select", "multi": "yes", "extra": 1 } ],
              "tabs": [ { "id": "a", "title": "A", "panels": [
                { "id": "p1", "layout": { "x": 0, "y": 0, "w": 1.5 }, "view": { "type": "pie" } },
                { "id": "p2", "layout": [], "view": { "x": "t" } },
                { "id": "p3", "layout": { "x": 0, "y": 0, "w": 1, "h": 3000000000 },
                  "view": { "type": "table", "columns": {}, "markdown": "x" } },
                { "id": "p4", "layout": { "x": 0, "y": 0, "w": 1, "h": 1 },
                  "view": { "type": "line", "x": "t", "y": ["a", 1], "colors": { "A": 1 }, "y_axis": { "min": "0" } } }
              ] } ]
            }
        """.trimIndent()
        val parsed = parse(broken)
        assertNull(parsed.document)
        assertEquals(
            listOf(
                "titel" to "unknown_field",
                "schema" to "wrong_type",
                "title" to "required",
                "time.default.from" to "wrong_type",
                "refresh" to "invalid_value",
                "filters[0].extra" to "unknown_field",
                "filters[0].label" to "wrong_type",
                "filters[0].type" to "invalid_value",
                "filters[0].multi" to "wrong_type",
                "tabs[0].panels[0].layout.w" to "wrong_type",
                "tabs[0].panels[0].layout.h" to "required",
                "tabs[0].panels[0].view.type" to "invalid_value",
                "tabs[0].panels[1].layout" to "wrong_type",
                "tabs[0].panels[1].view.type" to "required",
                "tabs[0].panels[2].layout.h" to "wrong_type",
                "tabs[0].panels[2].view.markdown" to "unknown_field",
                "tabs[0].panels[2].view.columns" to "wrong_type",
                "tabs[0].panels[3].view.y[1]" to "wrong_type",
                "tabs[0].panels[3].view.colors.A" to "wrong_type",
                "tabs[0].panels[3].view.y_axis.min" to "wrong_type",
            ),
            parsed.errors.map { it.path to it.code },
        )
        val unknown = parsed.errors.first()
        assertEquals("schema, title, description, time, refresh, filters, filters_position, filter_groups, panel_filter_chips, tabs", unknown.params["allowed"]?.content)
        assertEquals("events, billboard, bar, line, donut, gauge, sankey, table, text", parsed.errors.first { it.path.endsWith("view.type") }.params["allowed"]?.content)
        assertEquals("integer", parsed.errors.first { it.path == "schema" }.params["expected"]?.content)
        assertEquals("must be an integer", parsed.errors.first { it.path == "schema" }.message)
        assertEquals(listOf("" to "wrong_type"), errorsOf("[]"))
    }

    // Structural rules, each on a copy of a valid document.

    private val valid = parse(full).document!!
    private val chart = valid.panels[1]
    private val lineView = chart.view as LineView

    private fun withPanels(vararg panels: Panel) = valid.copy(tabs = listOf(valid.tabs[0].copy(panels = panels.toList())))

    private fun errors(document: DashboardDocument) = structuralErrors(document).map { it.path to it.code }

    @Test
    fun topLevelRules() {
        assertEquals(listOf("schema" to "unsupported_schema"), errors(valid.copy(schema = 2)))
        assertEquals(listOf("title" to "blank"), errors(valid.copy(title = " ")))
        assertEquals(listOf("tabs" to "empty"), errors(valid.copy(tabs = emptyList())))

        fun time(default: TimeDefault) = errors(valid.copy(time = TimeSettings(default)))
        val from = Instant.parse("2026-09-01T00:00:00Z")
        assertEquals(listOf("time.default" to "exactly_one_of"), time(TimeDefault()))
        assertEquals(listOf("time.default" to "exactly_one_of"), time(TimeDefault(last = "7d", from = from)))
        assertEquals(listOf("time.default.last" to "invalid_value"), time(TimeDefault(last = "2d")))
        assertEquals(listOf("time.default.to" to "required"), time(TimeDefault(from = from)))
        assertEquals(listOf("time.default.from" to "required"), time(TimeDefault(to = from)))
        assertEquals(listOf("time.default.from" to "not_before"), time(TimeDefault(from = from, to = from)))
    }

    @Test
    fun filterGroupsAreReadAndLeftOutWhenThereAreNone() {
        assertEquals(emptyList(), valid.filterGroups)
        assertEquals(false, "filter_groups" in DocumentJson.encodeToString(DashboardDocument.serializer(), valid))
        val json = full.replace("\"refresh\": \"5m\",", "\"refresh\": \"5m\", \"filter_groups\": [ { \"id\": \"geo\", \"label\": \"Geography\", \"color\": \"teal\" } ],")
            .replace("\"name\": \"country\",", "\"name\": \"country\", \"group\": \"geo\",")
        val parsed = parse(json)
        assertEquals(emptyList(), parsed.errors)
        assertEquals(listOf(FilterGroup("geo", "Geography", "teal")), parsed.document!!.filterGroups)
        assertEquals("geo", parsed.document!!.filters[1].group)
    }

    @Test
    fun filterItemsPutAGroupWhereItsFirstFilterIsAndEmptyGroupsLast() {
        val (plan, country, seats) = valid.filters
        val document = valid.copy(
            filterGroups = listOf(FilterGroup("empty", "Empty", "red"), FilterGroup("geo", "Geography", "teal")),
            filters = listOf(plan, country.copy(group = "geo"), seats.copy(group = "geo")),
        )
        val items = document.filterItems()
        assertEquals(3, items.size)
        assertEquals("plan", (items[0] as FilterItem.Single).filter.name)
        assertEquals(listOf("country", "min_seats"), (items[1] as FilterItem.Group).filters.map { it.name })
        assertEquals("empty", (items[2] as FilterItem.Group).group.id)
        assertEquals(emptyList(), (items[2] as FilterItem.Group).filters)
    }

    @Test
    fun filterGroupRules() {
        val (plan, country, seats) = valid.filters
        val geo = FilterGroup("geo", "Geography", "teal")
        fun grouped(groups: List<FilterGroup>, vararg filters: Filter) = errors(valid.copy(filterGroups = groups, filters = filters.toList()))

        assertEquals(emptyList(), grouped(listOf(geo), plan, country.copy(group = "geo"), seats.copy(group = "geo")))
        assertEquals(listOf("filters[1].group" to "unknown_group"), grouped(listOf(geo), plan, country.copy(group = "nope"), seats))
        assertEquals(listOf("filters[2].group" to "group_not_contiguous"), grouped(listOf(geo), plan.copy(group = "geo"), country, seats.copy(group = "geo")))
        assertEquals(
            listOf("filter_groups[0].id" to "invalid_id", "filter_groups[0].label" to "blank", "filter_groups[0].color" to "invalid_value"),
            grouped(listOf(FilterGroup("Geo", " ", "#4C6FFF")), plan, country, seats),
        )
        assertEquals(listOf("filter_groups[1].id" to "duplicate_id"), grouped(listOf(geo, geo.copy(label = "Again")), plan, country, seats))
    }

    @Test
    fun filterRules() {
        val select = valid.filters[0]
        val input = valid.filters[2]
        fun filters(vararg filters: Filter) = errors(valid.copy(filters = filters.toList()))

        assertEquals(listOf("filters[0].name" to "invalid_variable_name"), filters(input.copy(name = "Min-Seats")))
        assertEquals(listOf("filters[0].name" to "built_in_variable"), filters(input.copy(name = "from")))
        assertEquals(listOf("filters[1].name" to "duplicate_variable"), filters(input, select.copy(name = "min_seats")))
        assertEquals(listOf("filters[0].label" to "blank"), filters(input.copy(label = "")))
        assertEquals(listOf("filters[0].options" to "required_when"), filters(select.copy(options = null)))
        assertEquals(listOf("filters[0].options" to "exactly_one_of"), filters(select.copy(options = FilterOptions())))
        assertEquals(
            listOf("filters[0].options" to "exactly_one_of"),
            filters(select.copy(options = select.options!!.copy(query = PanelQuery("c1", "SELECT 1")))),
        )
        assertEquals(listOf("filters[0].options.static" to "empty"), filters(select.copy(options = FilterOptions(static = emptyList()))))
        assertEquals(
            listOf("filters[0].options.query.connection" to "blank", "filters[0].options.query.sql" to "blank"),
            filters(select.copy(options = FilterOptions(query = PanelQuery("", " ")))),
        )
        assertEquals(
            listOf("filters[0].multi" to "not_allowed_when", "filters[0].options" to "not_allowed_when"),
            filters(input.copy(multi = true, options = select.options)),
        )
    }

    @Test
    fun idRules() {
        assertEquals(listOf("tabs[0].id" to "invalid_id"), errors(valid.copy(tabs = listOf(valid.tabs[0].copy(id = "1st")))))
        assertEquals(listOf("tabs[0].title" to "blank"), errors(valid.copy(tabs = listOf(valid.tabs[0].copy(title = "")))))
        assertEquals(listOf("tabs[0].panels[0].id" to "invalid_id"), errors(withPanels(chart.copy(id = "Trend"))))

        val second = Tab("overview", "Again", panels = listOf(chart))
        val duplicates = structuralErrors(valid.copy(tabs = valid.tabs + second))
        assertEquals(listOf("tabs[1].id" to "duplicate_id", "tabs[1].panels[0].id" to "duplicate_id"), duplicates.map { it.path to it.code })
        assertEquals("tabs[0].panels[1].id", duplicates[1].params["first"]?.content)
        assertEquals("is already used by tabs[0].panels[1].id", duplicates[1].message)
    }

    @Test
    fun layoutRules() {
        fun layout(x: Int, y: Int, w: Int, h: Int) = errors(withPanels(chart.copy(layout = Layout(x, y, w, h))))
        assertEquals(emptyList(), layout(0, 0, 12, 1))
        assertEquals(emptyList(), layout(11, 0, 1, 1))
        assertEquals(listOf("tabs[0].panels[0].layout.x" to "out_of_range"), layout(12, 0, 1, 1))
        assertEquals(listOf("tabs[0].panels[0].layout.x" to "out_of_range"), layout(-1, 0, 1, 1))
        assertEquals(listOf("tabs[0].panels[0].layout.w" to "out_of_range"), layout(0, 0, 0, 1))
        assertEquals(listOf("tabs[0].panels[0].layout.w" to "out_of_range"), layout(0, 0, 13, 1))
        assertEquals(listOf("tabs[0].panels[0].layout.y" to "too_small"), layout(0, -1, 1, 1))
        assertEquals(listOf("tabs[0].panels[0].layout.h" to "too_small"), layout(0, 0, 1, 0))
        assertEquals(listOf("tabs[0].panels[0].layout" to "grid_overflow"), layout(6, 0, 7, 1))
    }

    @Test
    fun overlapsAreFoundPerTab() {
        fun panel(id: String, x: Int, y: Int, w: Int, h: Int) = chart.copy(id = id, layout = Layout(x, y, w, h))
        val overlapping = structuralErrors(
            withPanels(panel("a", 0, 0, 6, 4), panel("b", 6, 0, 6, 4), panel("c", 5, 3, 2, 2), panel("d", 0, 4, 5, 1)),
        )
        assertEquals(listOf("tabs[0].panels[2].layout" to "overlap"), overlapping.map { it.path to it.code })
        assertEquals("a", overlapping.single().params["panel"]?.content)
        assertEquals("overlaps panel a", overlapping.single().message)

        val otherTab = Tab("other", "Other", panels = listOf(panel("e", 0, 0, 12, 12)))
        assertEquals(emptyList(), errors(valid.copy(tabs = valid.tabs + otherTab)))
    }

    @Test
    fun panelAndViewRules() {
        val text = valid.panels[3]
        assertEquals(listOf("tabs[0].panels[0].query" to "not_allowed_when"), errors(withPanels(text.copy(query = chart.query))))
        val incomplete = structuralErrors(withPanels(chart.copy(title = null, query = null)))
        assertEquals(listOf("tabs[0].panels[0].title" to "required_when", "tabs[0].panels[0].query" to "required_when"), incomplete.map { it.path to it.code })
        assertEquals("is required when view.type is line", incomplete[0].message)
        assertEquals(
            listOf("tabs[0].panels[0].query.connection" to "blank", "tabs[0].panels[0].query.sql" to "blank"),
            errors(withPanels(chart.copy(query = PanelQuery(" ", "")))),
        )

        fun view(view: View) = errors(withPanels(chart.copy(view = view)))
        assertEquals(listOf("tabs[0].panels[0].view.x" to "blank"), view(lineView.copy(x = "")))
        assertEquals(listOf("tabs[0].panels[0].view.y" to "empty"), view(lineView.copy(y = emptyList())))
        assertEquals(listOf("tabs[0].panels[0].view.y[1]" to "blank"), view(lineView.copy(y = listOf("a", ""))))
        assertEquals(listOf("tabs[0].panels[0].view.series" to "blank"), view(lineView.copy(y = listOf("a"), series = "")))
        assertEquals(emptyList(), view(lineView.copy(y = listOf("a", "b"), series = "channel")))
        val right = mapOf("b" to YOption(SeriesType.BAR, AxisSide.RIGHT))
        assertEquals(emptyList(), view(lineView.copy(y = listOf("a", "b"), yOptions = right, y2Axis = YAxis(label = "B"))))
        assertEquals(listOf("tabs[0].panels[0].view.y_options.c" to "invalid_value"), view(lineView.copy(y = listOf("a", "b"), yOptions = mapOf("c" to YOption(axis = AxisSide.RIGHT)))))
        assertEquals(emptyList(), view(lineView.copy(y = listOf("a", "b"), series = "channel", yOptions = right, y2Axis = YAxis(label = "B"))))
        assertEquals(
            listOf("tabs[0].panels[0].view.y2_axis.format.currency" to "required_when"),
            view(lineView.copy(y = listOf("a", "b"), yOptions = right, y2Axis = YAxis(format = ValueFormat(FormatKind.CURRENCY)))),
        )
        assertEquals(
            listOf("tabs[0].panels[0].view.colors.B" to "invalid_color", "tabs[0].panels[0].view.colors.C" to "invalid_color"),
            view(BarView("t", listOf("a"), colors = mapOf("A" to "teal", "B" to "crimson", "C" to "#FFF", "D" to "#a1B2c3"))),
        )

        listOf(0, 45, 90).forEach { assertEquals(emptyList(), view(lineView.copy(xAxis = XAxis(rotate = it)))) }
        assertEquals(listOf("tabs[0].panels[0].view.x_axis.rotate" to "invalid_value"), view(BarView("t", listOf("a"), xAxis = XAxis(rotate = 30))))

        fun format(format: ValueFormat) = view(lineView.copy(yAxis = YAxis(format = format)))
        val path = "tabs[0].panels[0].view.y_axis.format"
        assertEquals(emptyList(), format(ValueFormat(FormatKind.PERCENT, decimals = 20)))
        assertEquals(listOf("$path.decimals" to "out_of_range"), format(ValueFormat(FormatKind.NUMBER, decimals = -1)))
        assertEquals(listOf("$path.decimals" to "out_of_range"), format(ValueFormat(FormatKind.NUMBER, decimals = 21)))
        assertEquals(listOf("$path.currency" to "required_when"), format(ValueFormat(FormatKind.CURRENCY)))
        assertEquals(listOf("$path.currency" to "invalid_currency"), format(ValueFormat(FormatKind.CURRENCY, currency = "usd")))
        assertEquals(listOf("$path.currency" to "not_allowed_when"), format(ValueFormat(FormatKind.NUMBER, currency = "USD")))
        assertEquals(emptyList(), format(ValueFormat(FormatKind.NUMBER, grouping = false)))
        assertEquals(listOf("$path.grouping" to "not_allowed_when"), format(ValueFormat(FormatKind.PERCENT, grouping = false)))

        assertEquals(listOf("tabs[0].panels[0].view.columns" to "empty"), view(TableView(columns = emptyList())))
        assertEquals(
            listOf("tabs[0].panels[0].view.columns[0].column" to "blank", "tabs[0].panels[0].view.columns[0].format.currency" to "required_when"),
            view(TableView(listOf(TableColumn("", format = ValueFormat(FormatKind.CURRENCY))))),
        )
        assertEquals(listOf("tabs[0].panels[0].view.page_size" to "too_small"), view(TableView(pageSize = 0)))
        assertEquals(emptyList(), view(TableView(tree = TableTree("level", expanded = 2))))
        assertEquals(
            listOf("tabs[0].panels[0].view.tree.level" to "blank", "tabs[0].panels[0].view.tree.expanded" to "too_small"),
            view(TableView(tree = TableTree(" ", expanded = -1))),
        )

        assertEquals(emptyList(), view(DonutView("channel", "signups")))
        assertEquals(
            listOf("tabs[0].panels[0].view.label" to "blank", "tabs[0].panels[0].view.value" to "blank"),
            view(DonutView(" ", "")),
        )
        assertEquals(listOf("tabs[0].panels[0].view.colors.B" to "invalid_color"), view(DonutView("channel", "signups", colors = mapOf("A" to "teal", "B" to "crimson"))))
        assertEquals(
            listOf("tabs[0].panels[0].view.format.currency" to "required_when"),
            view(DonutView("channel", "signups", format = ValueFormat(FormatKind.CURRENCY))),
        )
        assertEquals(emptyList(), view(SankeyView(listOf("channel", "plan"), "signups")))
        assertEquals(
            listOf("tabs[0].panels[0].view.steps" to "too_few", "tabs[0].panels[0].view.steps[0]" to "blank", "tabs[0].panels[0].view.value" to "blank"),
            view(SankeyView(listOf(" "), "")),
        )
        assertEquals(listOf("tabs[0].panels[0].view.colors.B" to "invalid_color"), view(SankeyView(listOf("a", "b"), "n", colors = mapOf("B" to "crimson"))))
        assertEquals(listOf("tabs[0].panels[0].view.steps[1]" to "not_a_column_variable"), view(SankeyView(listOf("a", "{{nope}}"), "n")))
        val donut = structuralErrors(withPanels(chart.copy(view = DonutView("channel", "signups"), title = null, query = null)))
        assertEquals("is required when view.type is donut", donut[0].message)

        val v = "tabs[0].panels[0].view"
        assertEquals(emptyList(), view(BillboardView(listOf("searches"), label = "app", thresholds = Thresholds(warning = 1.0, critical = 2.0))))
        assertEquals(
            listOf("$v.values" to "empty", "$v.label" to "blank"),
            view(BillboardView(emptyList(), label = " ")),
        )
        assertEquals(listOf("$v.values[0]" to "not_a_column_variable"), view(BillboardView(listOf("{{nope}}"))))
        assertEquals(listOf("$v.thresholds.critical" to "threshold_order"), view(BillboardView(listOf("n"), thresholds = Thresholds(warning = 2.0, critical = 1.0))))
        assertEquals(emptyList(), view(BillboardView(listOf("n"), thresholds = Thresholds(warning = 2.0, critical = 1.0, direction = ThresholdDirection.BELOW))))
        assertEquals(
            listOf("$v.thresholds.critical" to "threshold_order"),
            view(BillboardView(listOf("n"), thresholds = Thresholds(warning = 1.0, critical = 2.0, direction = ThresholdDirection.BELOW))),
        )

        assertEquals(emptyList(), view(GaugeView(listOf("n"), max = 10.0, color = "teal")))
        assertEquals(emptyList(), view(GaugeView(listOf("n"), maxColumn = "quota", shape = GaugeShape.BAR)))
        assertEquals(listOf("$v.max" to "exactly_one_of"), view(GaugeView(listOf("n"))))
        assertEquals(listOf("$v.max" to "exactly_one_of"), view(GaugeView(listOf("n"), max = 1.0, maxColumn = "quota")))
        assertEquals(listOf("$v.max" to "not_greater"), view(GaugeView(listOf("n"), min = 5.0, max = 5.0)))
        assertEquals(listOf("$v.color" to "invalid_color"), view(GaugeView(listOf("n"), max = 1.0, color = "crimson")))

        assertEquals(emptyList(), view(EventsView(time = "t", lane = "n", colors = mapOf("a" to "teal"), source = "app")))
        assertEquals(
            listOf("$v.time" to "blank", "$v.lane" to "not_a_column_variable", "$v.colors.a" to "invalid_color", "$v.source" to "blank"),
            view(EventsView(time = "", lane = "{{nope}}", colors = mapOf("a" to "crimson"), source = " ")),
        )
    }
}
