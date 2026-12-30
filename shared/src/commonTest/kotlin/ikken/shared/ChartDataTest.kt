package ikken.shared

import io.paoloconte.itsok.getErrorOrNull
import io.paoloconte.itsok.getOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class ChartDataTest {
    private fun result(vararg columns: Pair<String, ColumnType>, rows: List<List<Any?>>) = QueryResult(
        columns.map { QueryColumn(it.first, it.second) },
        rows.map { row -> row.map<Any?, JsonElement> { cell -> when (cell) { null -> JsonNull; is Number -> JsonPrimitive(cell); else -> JsonPrimitive(cell.toString()) } } },
        truncated = false,
        durationMs = 1,
    )

    private val long = result(
        "t" to ColumnType.DATETIME, "channel" to ColumnType.STRING, "signups" to ColumnType.INT,
        rows = listOf(
            listOf("2026-09-02T00:00:00Z", "Paid", 4), listOf("2026-09-01T00:00:00Z", "Organic", 1),
            listOf("2026-09-02T00:00:00Z", "Organic", 2), listOf(null, "Organic", 9), listOf("2026-09-03T00:00:00Z", "Organic", null),
        ),
    )

    @Test
    fun longFormIsPivotedBySeriesInNameOrderOnASortedTimeAxisWithGapsForWhatIsMissing() {
        val data = chartData(LineView(x = "t", y = listOf("signups"), series = "channel"), long).getOrNull()!!
        assertEquals(ChartAxis.Time(listOf("2026-09-01", "2026-09-02", "2026-09-03").map { Instant.parse("${it}T00:00:00Z") }, calendar = false), data.axis)
        assertEquals(listOf("Organic" to listOf(1.0, 2.0, null), "Paid" to listOf(null, 4.0, null)), data.series.map { it.name to it.values })
    }

    @Test
    fun aSeriesColumnSplitsEveryYColumnAndItsValuesShareAColorAcrossThem() {
        val metrics = result(
            "t" to ColumnType.DATETIME, "supplier" to ColumnType.STRING, "orders" to ColumnType.INT, "margin" to ColumnType.FLOAT,
            rows = listOf(
                listOf("2026-09-01T00:00:00Z", "Sigma", 80, 910.0), listOf("2026-09-01T00:00:00Z", "Alpha", 120, 1540.0),
                listOf("2026-09-02T00:00:00Z", "Alpha", 100, null),
            ),
        )
        val view = LineView(
            x = "t", y = listOf("orders", "margin"), series = "supplier", colors = mapOf("Alpha" to "green"), labels = mapOf("orders" to "Orders sold"),
            yOptions = mapOf("orders" to YOption(SeriesType.BAR, AxisSide.RIGHT, stacked = true)),
        )
        val series = chartData(view, metrics).getOrNull()!!.series
        // In the order of y; within a column, by series value.
        assertEquals(
            listOf(
                listOf("Alpha", "Orders sold", "green", SeriesType.BAR, AxisSide.RIGHT, true, listOf(120.0, 100.0)),
                listOf("Sigma", "Orders sold", series[1].color, SeriesType.BAR, AxisSide.RIGHT, true, listOf(80.0, null)),
                listOf("Alpha", "margin", "green", SeriesType.LINE, AxisSide.LEFT, false, listOf(1540.0, null)),
                listOf("Sigma", "margin", series[1].color, SeriesType.LINE, AxisSide.LEFT, false, listOf(910.0, null)),
            ),
            series.map { listOf(it.name, it.part, it.color, it.type, it.axis, it.stacked, it.values) },
        )
        assertEquals(listOf("Alpha\u0000column:orders", "Sigma\u0000column:orders", "Alpha\u0000column:margin", "Sigma\u0000column:margin"), series.map { it.id })
        // Two columns with one label are still two series.
        val sameLabel = chartData(view.copy(labels = mapOf("orders" to "Count", "margin" to "Count")), metrics).getOrNull()!!.series
        assertEquals(4, sameLabel.map { it.id }.distinct().size)
        // One y column has no part: its series are named by the values alone, as before.
        assertEquals(listOf(null, null), chartData(view.copy(y = listOf("margin")), metrics).getOrNull()!!.series.map { it.part })
    }

    @Test
    fun theOptionLabelNamesASplitColumnThatTheViewDoesNotLabel() {
        fun filter(name: String, option: Pair<String, String>) =
            Filter(name, name, VariableType.COLUMN, FilterInput.SELECT, options = FilterOptions(static = listOf(StaticOption(JsonPrimitive(option.first), option.second))))
        val filters = listOf(filter("bar_metric", "orders_sold" to "Orders sold"), filter("metric", "margin" to "Margin"))
        val columns = columnFilterValues(filters, mapOf("bar_metric" to JsonPrimitive("orders_sold"), "metric" to JsonPrimitive("margin")))
        val view = LineView(x = "t", y = listOf("{{bar_metric}}", "{{metric}}"), series = "supplier", labels = mapOf("margin" to "Gross margin"))
        assertEquals(mapOf("orders_sold" to "Orders sold", "margin" to "Gross margin"), (resolveViewColumns(view, columns) as LineView).labels)
        // Without a split the option's label is not the view's: its series keep the names they had.
        assertEquals(emptyMap(), (resolveViewColumns(view.copy(y = listOf("{{metric}}"), labels = emptyMap()), columns) as LineView).labels)
        // A label keyed by the y entry as written, as the editor saves it, names the column it picks.
        assertEquals(
            mapOf("orders_sold" to "Orders sold", "margin" to "Margin"),
            (resolveViewColumns(view.copy(labels = mapOf("{{metric}}" to "Margin")), columns) as LineView).labels,
        )
        assertEquals(mapOf("margin" to "Margin"), (resolveViewColumns(view.copy(y = listOf("{{metric}}"), labels = mapOf("{{metric}}" to "Margin")), columns) as LineView).labels)
    }

    @Test
    fun aColumnVariableInAViewFieldResolvesToTheChosenColumn() {
        // series: {{dim}} draws the chosen column; the query used {{dim}} unaliased, so the result column is "channel".
        val columns = mapOf("dim" to PickedColumn("channel"))
        val resolved = resolveViewColumns(LineView(x = "t", y = listOf("signups"), series = "{{dim}}"), columns)
        assertEquals("channel", (resolved as LineView).series)
        assertEquals(
            chartData(LineView(x = "t", y = listOf("signups"), series = "channel"), long).getOrNull()!!.series.map { it.name },
            chartData(resolved, long).getOrNull()!!.series.map { it.name },
        )
        // An empty map (no column filters) leaves the view untouched; a literal field is never treated as a reference.
        val plain = LineView(x = "t", y = listOf("signups"), series = "channel")
        assertEquals(plain, resolveViewColumns(plain, emptyMap()))
        assertEquals(plain, resolveViewColumns(plain, columns))
    }

    @Test
    fun theChosenOptionSaysHowItsColumnReadsAndTheViewTakesItOverItsOwn() {
        val money = ValueFormat(FormatKind.CURRENCY, decimals = 2, currency = "USD")
        val ratio = ValueFormat(FormatKind.PERCENT, decimals = 1)
        val filter = Filter(
            "metric", "Metric", VariableType.COLUMN, FilterInput.SELECT,
            options = FilterOptions(
                static = listOf(
                    StaticOption(JsonPrimitive("mrr"), "MRR", money),
                    StaticOption(JsonPrimitive("churn"), "Churn", ratio),
                    StaticOption(JsonPrimitive("signups"), "Signups"),
                ),
            ),
            default = JsonPrimitive("mrr"),
        )
        val plain = ValueFormat(FormatKind.NUMBER)

        // The y axis of a chart, that column of a table and a donut's slices take the format of the choice.
        val picked = { value: String -> columnFilterValues(listOf(filter), mapOf("metric" to JsonPrimitive(value))) }
        val line = LineView(x = "t", y = listOf("{{metric}}"), yAxis = YAxis(format = plain))
        assertEquals(money, (resolveViewColumns(line, picked("mrr")) as LineView).yAxis.format)
        assertEquals(ratio, (resolveViewColumns(line, picked("churn")) as LineView).yAxis.format)
        // A choice that says nothing leaves the view's own format where it is.
        assertEquals(plain, (resolveViewColumns(line, picked("signups")) as LineView).yAxis.format)

        val table = TableView(columns = listOf(TableColumn("name"), TableColumn("{{metric}}", format = plain)))
        val resolved = (resolveViewColumns(table, picked("mrr")) as TableView).columns!!
        assertEquals(listOf(null, money), resolved.map { it.format })
        assertEquals(listOf("name", "mrr"), resolved.map { it.column })

        val donut = DonutView(label = "channel", value = "{{metric}}", format = plain)
        assertEquals(ratio, (resolveViewColumns(donut, picked("churn")) as DonutView).format)
    }

    @Test
    fun theColumnMapTakesOnlyColumnFiltersAndTheirCurrentValue() {
        val filters = listOf(
            Filter("dim", "Dim", VariableType.COLUMN, FilterInput.SELECT, default = JsonPrimitive("channel")),
            Filter("plan", "Plan", VariableType.STRING, FilterInput.INPUT),
        )
        assertEquals(mapOf("dim" to PickedColumn("channel")), columnFilterValues(filters, emptyMap()))
        assertEquals(mapOf("dim" to PickedColumn("plan")), columnFilterValues(filters, mapOf("dim" to JsonPrimitive("plan"), "plan" to JsonPrimitive("pro"))))
    }

    @Test
    fun wideFormHasOneSeriesPerYColumnNamedByItsLabelOnACategoryAxisInQueryOrder() {
        val wide = result("plan" to ColumnType.STRING, "a" to ColumnType.INT, "b" to ColumnType.FLOAT, rows = listOf(listOf("pro", 1, 0.5), listOf("ent", 2, null)))
        val data = chartData(BarView(x = "plan", y = listOf("b", "a"), labels = mapOf("a" to "Accounts")), wide).getOrNull()!!
        assertEquals(ChartAxis.Category(listOf("pro", "ent")), data.axis)
        assertEquals(listOf("b" to listOf(0.5, null), "Accounts" to listOf(1.0, 2.0)), data.series.map { it.name to it.values })
    }

    @Test
    fun aSeriesIsDrawnAsItsYOptionSaysElseAsTheViewOnTheLeftAxis() {
        val wide = result("plan" to ColumnType.STRING, "revenue" to ColumnType.FLOAT, "orders" to ColumnType.INT, "refunds" to ColumnType.INT, rows = listOf(listOf("pro", 10.5, 3, 1)))
        val view = BarView(
            x = "plan", y = listOf("revenue", "orders", "refunds"), labels = mapOf("orders" to "Orders"),
            yOptions = mapOf("orders" to YOption(SeriesType.LINE, AxisSide.RIGHT), "refunds" to YOption(axis = AxisSide.RIGHT)),
        )
        val data = chartData(view, wide).getOrNull()!!
        assertEquals(
            listOf(
                Triple("revenue", SeriesType.BAR, AxisSide.LEFT),
                Triple("Orders", SeriesType.LINE, AxisSide.RIGHT),
                Triple("refunds", SeriesType.BAR, AxisSide.RIGHT),
            ),
            data.series.map { Triple(it.name, it.type, it.axis) },
        )
        assertEquals(true, view.drawsBars)
        assertEquals(false, LineView(x = "plan", y = listOf("revenue")).drawsBars)
        assertEquals(true, LineView(x = "plan", y = listOf("revenue"), yOptions = mapOf("revenue" to YOption(SeriesType.BAR))).drawsBars)
        assertEquals(listOf("orders", "refunds"), view.columnsOn(AxisSide.RIGHT))
    }

    @Test
    fun aSeriesStacksAsItsYOptionSaysElseAsTheView() {
        val wide = result("plan" to ColumnType.STRING, "b2b" to ColumnType.INT, "b2c" to ColumnType.INT, "rate" to ColumnType.FLOAT, rows = listOf(listOf("pro", 1, 2, 0.5)))
        val stackedBars = mapOf("b2b" to YOption(SeriesType.BAR, AxisSide.RIGHT, stacked = true), "b2c" to YOption(SeriesType.BAR, AxisSide.RIGHT, stacked = true))
        val bars = LineView(x = "plan", y = listOf("b2b", "b2c", "rate"), yOptions = stackedBars)
        assertEquals(listOf(true, true, false), chartData(bars, wide).getOrNull()!!.series.map { it.stacked })
        // A view that stacks leaves out the column that says it does not.
        val lines = LineView(x = "plan", y = listOf("b2b", "b2c", "rate"), stacked = true, yOptions = mapOf("rate" to YOption(stacked = false)))
        assertEquals(listOf(true, true, false), chartData(lines, wide).getOrNull()!!.series.map { it.stacked })
    }

    @Test
    fun aColumnVariableResolvesInTheKeysOfYOptionsAndItsFormatGoesToTheAxisItIsOn() {
        val percent = ValueFormat(FormatKind.PERCENT)
        val view = LineView(x = "t", y = listOf("revenue", "{{rate}}"), yOptions = mapOf("{{rate}}" to YOption(axis = AxisSide.RIGHT)))
        val resolved = resolveViewColumns(view, mapOf("rate" to PickedColumn("conversion", percent))) as LineView
        assertEquals(mapOf("conversion" to YOption(axis = AxisSide.RIGHT)), resolved.yOptions)
        assertEquals(percent, resolved.y2Axis.format)
        assertEquals(null, resolved.yAxis.format)
    }

    @Test
    fun aDateColumnIsACalendarTimeAxis() {
        val days = result("day" to ColumnType.DATE, "n" to ColumnType.INT, rows = listOf(listOf("2026-01-02", 1)))
        assertEquals(ChartAxis.Time(listOf(Instant.parse("2026-01-02T00:00:00Z")), calendar = true), chartData(LineView(x = "day", y = listOf("n")), days).getOrNull()!!.axis)
    }

    @Test
    fun everyResultShapeProblemNamesItsColumn() {
        val errors = chartData(LineView(x = "day", y = listOf("signups", "channel"), series = "plan"), long).getErrorOrNull()!!
        assertEquals(
            listOf(
                Triple("x", "column_not_in_result", "names the column \"day\", which the query result does not have"),
                Triple("y[1]", "column_not_numeric", "names the column \"channel\", which is string and not a number"),
                Triple("series", "column_not_in_result", "names the column \"plan\", which the query result does not have"),
            ),
            errors.map { Triple(it.path, it.code, it.message) },
        )
    }

    @Test
    fun unmappedSeriesTakeTheFreePaletteColorsInNameOrderWhateverTheOrderOfTheData() {
        val mapped = mapOf("Organic" to "blue", "Paid" to "#4C6FFF")
        val expected = mapOf("Organic" to "blue", "Paid" to "#4C6FFF", "Direct" to "orange", "Referral" to "green")
        assertEquals(expected, seriesColors(listOf("Referral", "Organic", "Direct", "Paid"), mapped))
        assertEquals(expected, seriesColors(listOf("Paid", "Direct", "Referral", "Organic"), mapped))
        // More series than colors: the palette starts again.
        val many = (1..9).map { "s$it" }
        assertEquals(PALETTE_COLORS + "blue", many.map(seriesColors(many, emptyMap())::getValue))
    }

    @Test
    fun resultShapeErrorsCoverChartsDonutsAndTableColumns() {
        val chart = resultShapeErrors(LineView(x = "day", y = listOf("signups", "channel")), long).map { it.path to it.code }
        assertEquals(listOf("x" to "column_not_in_result", "y[1]" to "column_not_numeric"), chart)
        val table = TableView(columns = listOf(TableColumn("channel"), TableColumn("mrr")))
        assertEquals(listOf("columns[1].column" to "column_not_in_result"), resultShapeErrors(table, long).map { it.path to it.code })
        assertEquals(listOf("value" to "column_not_numeric"), resultShapeErrors(DonutView(label = "t", value = "channel"), long).map { it.path to it.code })
        assertEquals(listOf("tree.level" to "column_not_in_result"), resultShapeErrors(TableView(tree = TableTree("level")), long).map { it.path to it.code })
        assertEquals(listOf("tree.level" to "wrong_column_type"), resultShapeErrors(TableView(tree = TableTree("channel")), long).map { it.path to it.code })
        assertEquals(emptyList(), resultShapeErrors(TableView(tree = TableTree("signups")), long))
        assertEquals(
            emptyList(),
            resultShapeErrors(TableView(), long) + resultShapeErrors(TextView("x"), long) + resultShapeErrors(LineView(x = "t", y = listOf("signups")), long) +
                resultShapeErrors(DonutView(label = "channel", value = "signups"), long),
        )
    }

    private val paths = result(
        "channel" to ColumnType.STRING, "plan" to ColumnType.STRING, "outcome" to ColumnType.STRING, "signups" to ColumnType.INT,
        rows = listOf(
            listOf("Paid", "Pro", "Kept", 4), listOf("Organic", "Pro", "Kept", 3), listOf("Paid", "Free", "Churned", 2),
            listOf("Paid", "Pro", "Kept", 1), listOf("Organic", "Free", null, 5),
        ),
    )

    @Test
    fun aSankeyHasANodePerValueOfEachStepAndAddsUpTheFlowsOfThePaths() {
        val data = sankeyData(SankeyView(listOf("channel", "plan", "outcome"), "signups"), paths).getOrNull()!!
        assertEquals(
            listOf(0 to "Paid", 0 to "Organic", 1 to "Pro", 1 to "Free", 2 to "Kept", 2 to "Churned"),
            data.nodes.map { it.step to it.name },
        )
        fun flow(from: String, to: String) = data.links.single { data.nodes[it.source].name == from && data.nodes[it.target].name == to }.value
        // Paid → Pro twice (4 + 1); the path of Organic → Free ends at Free, whose outcome is null.
        assertEquals(5.0, flow("Paid", "Pro"))
        assertEquals(5.0, flow("Organic", "Free"))
        assertEquals(8.0, flow("Pro", "Kept"))
        assertEquals(6, data.links.size)
        // What passes through a node: the larger of what comes in and what goes out.
        assertEquals(listOf(7.0, 8.0, 8.0, 7.0, 8.0, 2.0), data.nodes.map { it.value })
        assertEquals(6, data.total)
    }

    @Test
    fun aSankeyNameAtTwoStepsIsTwoNodesWithOneColor() {
        val journey = result(
            "step1" to ColumnType.STRING, "step2" to ColumnType.STRING, "step3" to ColumnType.STRING, "n" to ColumnType.INT,
            rows = listOf(listOf("Home", "Search", "Home", 3), listOf("Search", "Home", "Search", 2)),
        )
        val data = sankeyData(SankeyView(listOf("step1", "step2", "step3"), "n", colors = mapOf("Home" to "red")), journey).getOrNull()!!
        assertEquals(6, data.nodes.size)
        assertEquals(setOf("red"), data.nodes.filter { it.name == "Home" }.map { it.color }.toSet())
        assertEquals(1, data.nodes.filter { it.name == "Search" }.map { it.color }.distinct().size)
        // No flow goes back to an earlier step: the flows cannot loop.
        assertEquals(true, data.links.all { data.nodes[it.target].step == data.nodes[it.source].step + 1 })
    }

    @Test
    fun aSankeyLeavesOutRowsWithoutAPositiveValueOrASecondStep() {
        val rows = result(
            "a" to ColumnType.STRING, "b" to ColumnType.STRING, "n" to ColumnType.FLOAT,
            rows = listOf(listOf("x", "y", 0), listOf("x", "y", -1), listOf("x", "y", null), listOf("x", null, 4), listOf(null, "y", 4), listOf("x", "z", 1.5)),
        )
        val data = sankeyData(SankeyView(listOf("a", "b"), "n"), rows).getOrNull()!!
        assertEquals(listOf("x", "z"), data.nodes.map { it.name })
        assertEquals(listOf(SankeyLink(0, 1, 1.5)), data.links)
    }

    @Test
    fun aSankeyKeepsTheNodesWithTheMostPassingThroughAndCountsTheRest() {
        val rows = result(
            "a" to ColumnType.STRING, "b" to ColumnType.STRING, "n" to ColumnType.INT,
            rows = (0 until MAX_SANKEY_NODES).map { listOf("from", "to$it", it + 1) },
        )
        val data = sankeyData(SankeyView(listOf("a", "b"), "n"), rows).getOrNull()!!
        assertEquals(MAX_SANKEY_NODES + 1, data.total)
        assertEquals(MAX_SANKEY_NODES, data.nodes.size)
        // The smallest target, to0, is the one left out, with its flow.
        assertEquals(false, data.nodes.any { it.name == "to0" })
        assertEquals(MAX_SANKEY_NODES - 1, data.links.size)
    }

    @Test
    fun everySankeyShapeProblemNamesItsColumn() {
        val errors = sankeyData(SankeyView(listOf("channel", "missing"), "plan"), paths).getErrorOrNull()!!
        assertEquals(listOf("steps[1]" to "column_not_in_result", "value" to "column_not_numeric"), errors.map { it.path to it.code })
        assertEquals(errors, resultShapeErrors(SankeyView(listOf("channel", "missing"), "plan"), paths))
    }

    @Test
    fun aSankeyResolvesItsColumnVariablesAndTakesTheFormatOfItsValue() {
        val ratio = ValueFormat(FormatKind.PERCENT)
        val resolved = resolveViewColumns(SankeyView(listOf("{{dim}}", "plan"), "{{metric}}"), mapOf("dim" to PickedColumn("channel"), "metric" to PickedColumn("churn", ratio))) as SankeyView
        assertEquals(SankeyView(listOf("channel", "plan"), "churn", format = ratio), resolved)
    }

    @Test
    fun aDonutHasOneSlicePerLabelInQueryOrder() {
        val data = donutData(DonutView(label = "channel", value = "signups"), long).getOrNull()!!
        // "Paid" comes first in the result; every row of "Organic" is added up, whatever the other columns say.
        assertEquals(listOf("Paid" to 4.0, "Organic" to 12.0), data.slices.map { it.name to it.value })
        assertEquals(16.0, data.total)
        // Palette colours go by name, as they do for series: Organic before Paid.
        assertEquals(listOf("Paid" to "orange", "Organic" to "blue"), data.slices.map { it.name to it.color })
    }

    @Test
    fun aDonutLeavesOutRowsWithoutAValueAndSlicesThatEndUpNegative() {
        val refunds = result(
            "reason" to ColumnType.STRING, "amount" to ColumnType.FLOAT,
            rows = listOf(listOf("Late", 3.0), listOf("Damaged", 2.0), listOf("Damaged", -5.0), listOf("Wrong size", null), listOf(null, 8.0), listOf("Free", 0.0)),
        )
        val data = donutData(DonutView(label = "reason", value = "amount"), refunds).getOrNull()!!
        // "Damaged" nets -3 and cannot be drawn; "Wrong size" has no value and "Free" is a slice of nothing.
        assertEquals(listOf("Late" to 3.0, "Free" to 0.0), data.slices.map { it.name to it.value })
        assertEquals(3.0, data.total)
    }

    @Test
    fun everyDonutShapeProblemNamesItsColumn() {
        val errors = donutData(DonutView(label = "day", value = "channel"), long).getErrorOrNull()!!
        assertEquals(listOf("label" to "column_not_in_result", "value" to "column_not_numeric"), errors.map { it.path to it.code })
    }

    @Test
    fun aDonutMapsTheColorsOfItsSlicesLikeSeries() {
        val data = donutData(DonutView(label = "channel", value = "signups", colors = mapOf("Organic" to "#4C6FFF")), long).getOrNull()!!
        // Only "Paid" is unmapped, so it takes the first free palette colour.
        assertEquals(listOf("Paid" to "blue", "Organic" to "#4C6FFF"), data.slices.map { it.name to it.color })
    }

    private val byApp = result(
        "app" to ColumnType.STRING, "searches" to ColumnType.INT, "bookings" to ColumnType.FLOAT, "quota" to ColumnType.INT,
        rows = listOf(listOf("web", 26500, 120.5, 30000), listOf(null, 1, 1, 1), listOf("api", 900, null, null)),
    )

    @Test
    fun aBillboardShowsTheFirstRowWithoutALabelAndEveryRowWithOne() {
        val single = billboardData(BillboardView(listOf("searches"), labels = mapOf("searches" to "Searches")), byApp).getOrNull()!!
        assertEquals(ValueTiles(listOf(ValueTile("Searches", 26500.0, null)), 1), single)
        // One value column: the row names the tile. More: the row, then the column. A row without a label is left out.
        assertEquals(
            listOf("web" to 26500.0, "api" to 900.0),
            billboardData(BillboardView(listOf("searches"), label = "app"), byApp).getOrNull()!!.tiles.map { it.caption to it.value },
        )
        assertEquals(
            listOf("web · searches" to 26500.0, "web · Bookings" to 120.5, "api · searches" to 900.0, "api · Bookings" to null),
            billboardData(BillboardView(listOf("searches", "bookings"), label = "app", labels = mapOf("bookings" to "Bookings")), byApp)
                .getOrNull()!!.tiles.map { it.caption to it.value },
        )
    }

    @Test
    fun thresholdsAreCrossedAtTheirValueInTheirDirection() {
        val above = Thresholds(warning = 900.0, critical = 26500.0)
        assertEquals(
            listOf(ThresholdLevel.CRITICAL, ThresholdLevel.WARNING),
            billboardData(BillboardView(listOf("searches"), label = "app", thresholds = above), byApp).getOrNull()!!.tiles.map { it.level },
        )
        val below = Thresholds(warning = 1000.0, direction = ThresholdDirection.BELOW)
        assertEquals(listOf(null, ThresholdLevel.WARNING), billboardData(BillboardView(listOf("searches"), label = "app", thresholds = below), byApp).getOrNull()!!.tiles.map { it.level })
        assertEquals(null, Thresholds().levelOf(1.0))
    }

    @Test
    fun theTilesAreCappedAndCounted() {
        val many = result("n" to ColumnType.STRING, "v" to ColumnType.INT, rows = (1..30).map { listOf("r$it", it) })
        val data = billboardData(BillboardView(listOf("v"), label = "n"), many).getOrNull()!!
        assertEquals(MAX_VALUE_TILES, data.tiles.size)
        assertEquals(30, data.total)
    }

    @Test
    fun aGaugeEndsAtItsMaxOrAtTheMaxColumnOfItsRow() {
        assertEquals(listOf(30000.0), gaugeData(GaugeView(listOf("searches"), max = 30000.0), byApp).getOrNull()!!.tiles.map { it.max })
        assertEquals(
            listOf(30000.0, null),
            gaugeData(GaugeView(listOf("searches"), label = "app", maxColumn = "quota"), byApp).getOrNull()!!.tiles.map { it.max },
        )
        assertEquals(listOf("max" to "exactly_one_of"), gaugeData(GaugeView(listOf("searches")), byApp).getErrorOrNull()!!.map { it.path to it.code })
    }

    @Test
    fun everyBillboardAndGaugeShapeProblemNamesItsColumn() {
        assertEquals(
            listOf("values[0]" to "column_not_numeric", "values[1]" to "column_not_in_result", "label" to "column_not_in_result"),
            resultShapeErrors(BillboardView(listOf("app", "nope"), label = "gone"), byApp).map { it.path to it.code },
        )
        assertEquals(listOf("max_column" to "column_not_numeric"), resultShapeErrors(GaugeView(listOf("searches"), maxColumn = "app"), byApp).map { it.path to it.code })
        // A gauge without a scale is save validation's to report.
        assertEquals(emptyList(), resultShapeErrors(GaugeView(listOf("searches")), byApp))
    }

    @Test
    fun aColumnVariableResolvesInABillboardAndAGaugeWithTheFormatOfTheChoice() {
        val ratio = ValueFormat(FormatKind.PERCENT)
        val columns = mapOf("metric" to PickedColumn("churn", ratio))
        assertEquals(BillboardView(listOf("churn"), label = "app", format = ratio), resolveViewColumns(BillboardView(listOf("{{metric}}"), label = "app"), columns))
        assertEquals(
            GaugeView(listOf("churn"), maxColumn = "churn", format = ratio),
            resolveViewColumns(GaugeView(listOf("{{metric}}"), maxColumn = "{{metric}}"), columns),
        )
    }

    private val happened = result(
        "at" to ColumnType.DATETIME, "message" to ColumnType.STRING, "id" to ColumnType.INT,
        rows = listOf(
            listOf("2026-09-01T00:00:02Z", "paid", 1), listOf("2026-09-01T00:00:01Z", "login", 2), listOf("2026-09-01T00:00:01Z", "paid", 3),
            listOf("2026-09-01T00:00:01Z", "paid", 4), listOf(null, "paid", 5), listOf("2026-09-01T00:00:03Z", null, 6),
        ),
    )

    @Test
    fun everyRowIsAnEventOfItsLaneInTimeOrderLanesAreInTheResultsOrderAndRowsAtTheSameMomentAreNotMerged() {
        val data = eventsData(EventsView(time = "at", lane = "message", colors = mapOf("paid" to "red")), happened).getOrNull()!!
        fun at(second: Int) = Instant.parse("2026-09-01T00:00:0${second}Z")
        assertEquals(
            listOf(
                // In the order the rows first name them, not by name.
                EventLane("paid", "red", listOf(Event(at(1), 2), Event(at(1), 3), Event(at(2), 0))),
                EventLane("login", "blue", listOf(Event(at(1), 1))),
            ),
            data.lanes,
        )
        assertEquals(2, data.total)
        assertEquals(false, data.calendar)
    }

    @Test
    fun lanesPastTheMostThatCanBeDrawnAreCountedAndADateColumnIsACalendarAxis() {
        val many = result(
            "day" to ColumnType.DATE, "kind" to ColumnType.INT,
            rows = (1..MAX_EVENT_LANES + 3).map { listOf("2026-09-01", it) },
        )
        val data = eventsData(EventsView(time = "day", lane = "kind"), many).getOrNull()!!
        assertEquals(MAX_EVENT_LANES, data.lanes.size)
        assertEquals(MAX_EVENT_LANES + 3, data.total)
        assertEquals(true, data.calendar)
    }

    @Test
    fun everyEventsShapeProblemNamesItsColumnAndAColumnVariableResolves() {
        assertEquals(
            listOf("time" to "column_not_time", "lane" to "column_not_in_result"),
            resultShapeErrors(EventsView(time = "message", lane = "nope"), happened).map { it.path to it.code }.sortedByDescending { it.first },
        )
        assertEquals(
            "names the column \"message\", which is string and not a date or a datetime",
            eventsData(EventsView(time = "message", lane = "id"), happened).getErrorOrNull()!!.single().message,
        )
        assertEquals(emptyList(), resultShapeErrors(EventsView(time = "at", lane = "message"), happened))
        assertEquals(
            EventsView(time = "at", lane = "message", source = "app"),
            resolveViewColumns(EventsView(time = "at", lane = "{{dim}}", source = "app"), mapOf("dim" to PickedColumn("message"))),
        )
    }
}
