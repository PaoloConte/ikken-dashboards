package ikken.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class ViewEditsTest {
    private val columns = listOf(QueryColumn("n", ColumnType.INT), QueryColumn("t", ColumnType.DATETIME), QueryColumn("channel", ColumnType.STRING), QueryColumn("signups", ColumnType.INT))
    private val usd = ValueFormat(FormatKind.CURRENCY, decimals = 0, currency = "USD")
    private val line = LineView(
        x = "t", y = listOf("signups"), stacked = true, smooth = true, legend = Legend(position = LegendPosition.TOP), colors = mapOf("New" to "orange"),
        labels = mapOf("signups" to "New"), xAxis = XAxis("Day"), yAxis = YAxis("Signups", min = 0.0, max = 10.0, format = usd),
    )

    @Test
    fun `line and bar keep everything but smooth`() {
        val bar = line.convertedTo(ViewType.BAR)
        assertEquals(BarView("t", listOf("signups"), null, true, line.legend, line.colors, line.labels, line.xAxis, line.yAxis), bar)
        assertEquals(line.copy(smooth = false), bar.convertedTo(ViewType.LINE))
        assertSame(line, line.convertedTo(ViewType.LINE))
    }

    @Test
    fun `line and bar keep the options per column and the right axis, and a table takes each column's axis format`() {
        val percent = ValueFormat(FormatKind.PERCENT)
        val mixed = line.copy(
            y = listOf("signups", "rate"), yOptions = mapOf("rate" to YOption(SeriesType.BAR, AxisSide.RIGHT)), y2Axis = YAxis("Rate", format = percent),
        )
        val bar = mixed.convertedTo(ViewType.BAR) as BarView
        assertEquals(mixed.yOptions to mixed.y2Axis, bar.yOptions to bar.y2Axis)
        assertEquals(
            TableView(listOf(TableColumn("t"), TableColumn("signups", "New", format = usd), TableColumn("rate", format = percent))),
            mixed.convertedTo(ViewType.TABLE),
        )
    }

    @Test
    fun `a chart becomes a table of its columns when it has labels or a format to keep, else a table of all columns`() {
        assertEquals(
            TableView(listOf(TableColumn("t"), TableColumn("signups", "New", format = usd))),
            line.convertedTo(ViewType.TABLE),
        )
        // Labels do not name series when a column does.
        assertEquals(
            TableView(listOf(TableColumn("t"), TableColumn("channel"), TableColumn("signups", format = usd))),
            line.copy(series = "channel").convertedTo(ViewType.TABLE),
        )
        assertEquals(TableView(), BarView("t", listOf("signups"), colors = mapOf("signups" to "red")).convertedTo(ViewType.TABLE))
        assertEquals(TableView(), NO_CHART.edit(yAxis = YAxis(format = usd)).convertedTo(ViewType.TABLE))
    }

    @Test
    fun `a table becomes a chart with proposed axes, among its own columns, and the label and format of y`() {
        assertEquals(LineView("t", listOf("n")), TableView(pageSize = 5).convertedTo(ViewType.LINE, columns))
        // A tree's level column is not shown, so it is not proposed either.
        assertEquals(LineView("t", listOf("signups")), TableView(tree = TableTree("n")).convertedTo(ViewType.LINE, columns))
        val table = TableView(listOf(TableColumn("channel", "Channel"), TableColumn("signups", "New", Align.RIGHT, usd)))
        assertEquals(
            BarView("channel", listOf("signups"), labels = mapOf("signups" to "New"), yAxis = YAxis(format = usd)),
            table.convertedTo(ViewType.BAR, columns),
        )
        // Without a result there is nothing to propose.
        assertEquals(BarView("", emptyList()), table.convertedTo(ViewType.BAR))
    }

    @Test
    fun `a chart and a donut trade the x column for the slices and the single y column for their size`() {
        val donut = line.convertedTo(ViewType.DONUT)
        assertEquals(DonutView("t", "signups", line.legend, line.colors, usd), donut)
        // Back to a chart: what a donut does not have (stacked, smooth, labels, the axes) starts again at its default.
        assertEquals(LineView("t", listOf("signups"), legend = line.legend, colors = line.colors, yAxis = YAxis(format = usd)), donut.convertedTo(ViewType.LINE))
        // A chart with more than one y column has no single value for the slices.
        assertEquals(DonutView("t", ""), LineView("t", listOf("a", "b")).convertedTo(ViewType.DONUT))
        assertSame(donut, donut.convertedTo(ViewType.DONUT))
    }

    @Test
    fun `a donut and a table trade the two columns of the donut and the format of its value`() {
        val table = TableView(listOf(TableColumn("channel", "Channel"), TableColumn("signups", "New", Align.RIGHT, usd)))
        assertEquals(DonutView("channel", "signups", format = usd), table.convertedTo(ViewType.DONUT, columns))
        assertEquals(TableView(listOf(TableColumn("channel"), TableColumn("signups", format = usd))), DonutView("channel", "signups", format = usd).convertedTo(ViewType.TABLE))
        // Nothing to keep: every column of the result, as a new table does.
        assertEquals(TableView(), DonutView("channel", "signups").convertedTo(ViewType.TABLE))
        // Without a result there is nothing to propose.
        assertEquals(NO_DONUT, table.convertedTo(ViewType.DONUT))
    }

    @Test
    fun `text starts empty, and what follows a text starts new`() {
        assertEquals(TextView(""), line.convertedTo(ViewType.TEXT))
        assertEquals(TableView(), TextView("Hello").convertedTo(ViewType.TABLE, columns))
        assertEquals(BarView("t", listOf("n")), TextView("Hello").convertedTo(ViewType.BAR, columns))
        assertEquals(DonutView("channel", "n"), TextView("Hello").convertedTo(ViewType.DONUT, columns))
    }

    @Test
    fun `axes are proposed only to a chart without any - time before text before the first column, and the first other number`() {
        assertEquals(LineView("t", listOf("n")), NO_CHART.withProposedAxes(columns))
        assertEquals(LineView("channel", listOf("signups")), NO_CHART.withProposedAxes(columns.drop(2)))
        assertEquals(LineView("n", emptyList()), NO_CHART.withProposedAxes(columns.take(1)))
        assertSame(line, line.withProposedAxes(columns))
        assertSame(NO_CHART, NO_CHART.withProposedAxes(emptyList()))
    }

    @Test
    fun `a sankey is proposed the text columns as its steps and the first number, and trades its first step with a donut's slices`() {
        val paths = listOf(QueryColumn("channel", ColumnType.STRING), QueryColumn("n", ColumnType.INT), QueryColumn("plan", ColumnType.STRING))
        assertEquals(SankeyView(listOf("channel", "plan"), "n"), NO_SANKEY.withProposedColumns(paths))
        assertEquals(SankeyView(listOf("channel", "plan"), "n"), line.convertedTo(ViewType.SANKEY, paths))
        val sankey = SankeyView(listOf("channel", "plan"), "n", colors = mapOf("Paid" to "red"), format = usd)
        assertEquals(DonutView("channel", "n", colors = sankey.colors, format = usd), sankey.convertedTo(ViewType.DONUT))
        assertEquals(SankeyView(listOf("channel"), "n", sankey.colors, usd), DonutView("channel", "n", colors = sankey.colors, format = usd).convertedTo(ViewType.SANKEY))
        assertEquals(TableView(listOf(TableColumn("channel"), TableColumn("plan"), TableColumn("n", format = usd))), sankey.convertedTo(ViewType.TABLE))
        assertEquals(BillboardView(listOf("n"), format = usd), sankey.convertedTo(ViewType.BILLBOARD, paths))
    }

    @Test
    fun `a donut is proposed a text column for its slices, else the first one, and the first other number`() {
        assertEquals(DonutView("channel", "n"), NO_DONUT.withProposedColumns(columns))
        // The slices are named by a text column wherever it is; a time column is not one.
        assertEquals(DonutView("channel", "signups"), NO_DONUT.withProposedColumns(columns.drop(2).reversed()))
        assertEquals(DonutView("n", ""), NO_DONUT.withProposedColumns(columns.take(2)))
        assertSame(NO_DONUT, NO_DONUT.withProposedColumns(emptyList()))
    }

    @Test
    fun `a billboard and a gauge take the numbers of any view, and give them back`() {
        val thresholds = Thresholds(warning = 10.0)
        assertEquals(BillboardView(listOf("signups"), labels = mapOf("signups" to "New"), format = usd), line.convertedTo(ViewType.BILLBOARD, columns))
        assertEquals(BillboardView(listOf("signups"), label = "channel", format = usd), DonutView("channel", "signups", format = usd).convertedTo(ViewType.BILLBOARD))
        assertEquals(BillboardView(listOf("n")), TextView("").convertedTo(ViewType.BILLBOARD, columns))
        assertEquals(
            BillboardView(listOf("signups"), labels = mapOf("signups" to "New"), format = usd),
            TableView(listOf(TableColumn("channel"), TableColumn("signups", "New", format = usd))).convertedTo(ViewType.BILLBOARD, columns),
        )
        // A gauge keeps its own scale into a gauge only; anything else gets the new gauge's.
        val billboard = BillboardView(listOf("signups"), label = "channel", format = usd, thresholds = thresholds)
        assertEquals(NO_GAUGE.copy(values = listOf("signups"), label = "channel", format = usd, thresholds = thresholds), billboard.convertedTo(ViewType.GAUGE))
        assertEquals(billboard, GaugeView(listOf("signups"), label = "channel", max = 5.0, format = usd, thresholds = thresholds).convertedTo(ViewType.BILLBOARD))

        assertEquals(LineView("t", listOf("signups"), yAxis = YAxis(format = usd)), billboard.convertedTo(ViewType.LINE, columns))
        assertEquals(DonutView("channel", "signups", format = usd), billboard.convertedTo(ViewType.DONUT, columns))
        assertEquals(DonutView("channel", "n"), BillboardView(listOf("n")).convertedTo(ViewType.DONUT, columns))
        assertEquals(TableView(listOf(TableColumn("channel"), TableColumn("signups", format = usd))), billboard.convertedTo(ViewType.TABLE))
        assertEquals(TableView(), BillboardView(listOf("signups")).convertedTo(ViewType.TABLE))
    }

    @Test
    fun `a billboard and a gauge are proposed the first number, and keep what they name`() {
        assertEquals(BillboardView(listOf("n")), NO_BILLBOARD.withProposedColumns(columns))
        assertEquals(NO_GAUGE.copy(values = listOf("signups")), NO_GAUGE.withProposedColumns(columns.drop(1)))
        val named = BillboardView(listOf("signups"))
        assertSame(named, named.withProposedColumns(columns))
    }

    @Test
    fun `an events view is proposed a time and a text column, and gives nothing to the view it becomes`() {
        assertEquals(EventsView(time = "t", lane = "channel"), line.convertedTo(ViewType.EVENTS, columns))
        assertEquals(EventsView(time = "", lane = "n"), TableView().convertedTo(ViewType.EVENTS, columns.take(1)))
        val events = EventsView(time = "t", lane = "channel", source = "app")
        assertSame(events, events.withProposedColumns(columns))
        assertEquals(TableView(), events.convertedTo(ViewType.TABLE, columns))
        assertEquals(NO_CHART.withProposedAxes(columns), events.convertedTo(ViewType.LINE, columns))
        assertEquals(NO_DONUT.withProposedColumns(columns), events.convertedTo(ViewType.DONUT, columns))
        assertEquals(BillboardView(listOf("n")), events.convertedTo(ViewType.BILLBOARD, columns))
    }
}
