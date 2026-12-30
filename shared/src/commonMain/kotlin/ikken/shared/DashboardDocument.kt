package ikken.shared

import kotlin.time.Instant
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder

// The dashboard document of contract 02. Canonical storage is the JSON written by [DocumentJson].

const val DASHBOARD_SCHEMA = 1
const val GRID_COLUMNS = 12

/** Reserved names of contract 02 §2. */
val BUILT_IN_VARIABLES = setOf("from", "to", "interval_seconds", "timezone")

/** Accepted values of `time.default.last` (contract 02 §1). */
val RELATIVE_PRESETS = listOf("5m", "30m", "60m", "3h", "6h", "12h", "24h", "3d", "7d", "1M", "3M", "6M")

/** Data palette of contract 07. */
val PALETTE_COLORS = listOf("blue", "orange", "green", "pink", "purple", "yellow", "red", "teal")

/** Canonical form: defaults and nulls are left out; unknown fields are refused. */
val DocumentJson = Json {
    encodeDefaults = false
    explicitNulls = false
}

/**
 * Writes a document the way [DocumentJson] does whatever settings the surrounding `Json` has, so a document read over
 * the HTTP API has the same words as the stored one and as the one MCP returns. Reading is the ordinary one.
 */
object CanonicalDocument : KSerializer<DashboardDocument> {
    private val delegate = DashboardDocument.serializer()

    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun deserialize(decoder: Decoder): DashboardDocument = delegate.deserialize(decoder)

    override fun serialize(encoder: Encoder, value: DashboardDocument) = when (encoder) {
        is JsonEncoder -> encoder.encodeJsonElement(DocumentJson.encodeToJsonElement(delegate, value))
        else -> delegate.serialize(encoder, value)
    }
}

@Serializable
@Description("A dashboard document. Unknown fields are refused everywhere; leave optional fields out instead of sending null.")
data class DashboardDocument(
    @Description("Document schema version: always $DASHBOARD_SCHEMA.") val schema: Int,
    val title: String,
    @Description("Notes for people opening the dashboard.") val description: String? = null,
    val time: TimeSettings,
    @Description("Auto-refresh the viewer starts with. Default off.") val refresh: Refresh = Refresh.OFF,
    @Description("Dashboard-wide filters, shared by all tabs. Each defines the SQL variable {{name}}. Order matters: an options query may only use filters declared before it.")
    val filters: List<Filter> = emptyList(),
    @Description("Where the filter bar sits: top (default) above the panels; left or right in a column beside them. A column needs a screen at least 1024 px wide; narrower, the filters go back above the panels.")
    @SerialName("filters_position") val filtersPosition: FilterPosition = FilterPosition.TOP,
    @Description("Boxes the filter bar draws around filters that belong together, each with a header and a colored border. A filter joins one with its `group`; the filters of a group must follow one another in `filters`. A group without filters is not drawn.")
    @SerialName("filter_groups") val filterGroups: List<FilterGroup> = emptyList(),
    @Description("Whether each panel shows, after its title, a chip with the value of every filter its query uses and that has a value. Default true; turn it off when the filters are intrinsic to the whole dashboard.")
    @SerialName("panel_filter_chips") val panelFilterChips: Boolean = true,
    @Description("At least one. With exactly one tab the tab bar is hidden.") val tabs: List<Tab>,
) {
    val panels: List<Panel> get() = tabs.flatMap { it.panels }

    /** How the document names every connection it queries: a slug or an id (ADR 0024). */
    val connectionIds: Set<String>
        get() = (panels.mapNotNull { it.query } + filters.mapNotNull { it.options?.query }).mapTo(LinkedHashSet()) { it.connection }
}

@Serializable
data class TimeSettings(@Description("Time range the viewer starts with; it feeds {{from}}, {{to}} and {{interval_seconds}}.") val default: TimeDefault)

/** Either [last] (one of [RELATIVE_PRESETS]) or both [from] and [to]. */
@Serializable
@Description("Exactly one form: {\"last\": \"7d\"} or {\"from\": …, \"to\": …}.")
data class TimeDefault(
    @Description("Relative range ending now. One of: 5m, 30m, 60m, 3h, 6h, 12h, 24h, 3d, 7d, 1M, 3M, 6M (M = calendar months).") val last: String? = null,
    @Description("Start, inclusive. ISO-8601 instant, e.g. 2026-09-01T00:00:00Z.") val from: Instant? = null,
    @Description("End, exclusive. ISO-8601 instant, after from.") val to: Instant? = null,
)

@Serializable
enum class Refresh {
    @SerialName("off") OFF,
    @SerialName("30s") EVERY_30_SECONDS,
    @SerialName("1m") EVERY_MINUTE,
    @SerialName("5m") EVERY_5_MINUTES,
    @SerialName("15m") EVERY_15_MINUTES,
    @SerialName("1h") EVERY_HOUR,
}

/** Where the filter bar of a dashboard sits (contract 02 §1, 07 §3). */
@Serializable
enum class FilterPosition {
    @SerialName("top") TOP,
    @SerialName("left") LEFT,
    @SerialName("right") RIGHT,
}

@Serializable
enum class FilterInput {
    @SerialName("select") SELECT,
    @SerialName("input") INPUT,
}

/**
 * Defines the variable `{{name}}`: a list of [type] when [multi]. [default] has the wire form of
 * [VariableValue.value]; without it a single-value filter starts unset.
 */
@Serializable
data class Filter(
    @Description("Variable name used in SQL as {{name}}. Pattern [a-z][a-z0-9_]*, unique, not one of the built-ins from, to, interval_seconds, timezone.")
    val name: String,
    @Description("Caption shown in the filter bar.") val label: String,
    @Description("Type the value is bound with in SQL. `column` is special: its values are column names, not text — the chosen one is written into the query as that column, a quoted identifier (so `SELECT {{name}} FROM t`), never bound as a string; it must be a single select with a static option list of real columns. To filter rows by a text the viewer picks, use `string`.") val type: VariableType,
    @Description("select = a dropdown and requires options; input = a typed free input and allows neither options nor multi.") val input: FilterInput,
    @Description("select only. true makes {{name}} a list of type: use it as `x IN {{name}}` on ClickHouse and `x = ANY({{name}})` on PostgreSQL. An empty selection matches no rows. Default false.")
    val multi: Boolean = false,
    val options: FilterOptions? = null,
    @Description("Initial value: string → JSON string, int → integer, float → number, bool → boolean, date → \"YYYY-MM-DD\", datetime → ISO-8601 instant string; a JSON array of those when multi. Without a default a single-value filter starts unset, and panels that use it do not run until the viewer picks a value.")
    val default: JsonElement? = null,
    @Description("true = the filter may be left without a value, which means \"do not filter\": {{name}} is then bound as SQL NULL and the panels still run, so write `({{name}} IS NULL OR column = {{name}})`. The viewer sees \"All\" in a select and an empty input. Not allowed with multi. Default false.")
    val optional: Boolean = false,
    @Description("id of the entry of filter_groups this filter is drawn in. Left out, the filter stands by itself. The filters of one group must follow one another in `filters`.")
    val group: String? = null,
)

/** A box of the filter bar around the filters whose [Filter.group] is [id] (contract 02 §3). */
@Serializable
data class FilterGroup(
    @Description("Pattern [a-z][a-z0-9_]*, unique among the groups.") val id: String,
    @Description("Header of the box.") val label: String,
    @Description("Color of the border and header, a palette name: blue, orange, green, pink, purple, yellow, red, teal.") val color: String,
)

/** One entry of the filter bar in the order it is drawn: a filter by itself, or a group with its filters. */
sealed interface FilterItem {
    class Single(val filter: Filter) : FilterItem
    class Group(val group: FilterGroup, val filters: List<Filter>) : FilterItem
}

/**
 * The filter bar's entries (contract 02 §3): [DashboardDocument.filters] in order, a group taking the place of its
 * first filter; groups with no filter come after, as the editor shows them. What validation refuses is still drawn:
 * a split group where its first filter is, a filter naming an undeclared group by itself.
 */
fun DashboardDocument.filterItems(): List<FilterItem> {
    val groups = filterGroups.associateBy { it.id }
    val items = mutableListOf<FilterItem>()
    val placed = mutableSetOf<String>()
    for (filter in filters) {
        val group = filter.group?.let { groups[it] }
        when {
            group == null -> items += FilterItem.Single(filter)
            placed.add(group.id) -> items += FilterItem.Group(group, filters.filter { it.group == group.id })
        }
    }
    filterGroups.filter { it.id !in placed }.forEach { items += FilterItem.Group(it, emptyList()) }
    return items
}

/** Exactly one of [static] and [query]. The query returns a `value` column and optionally a `label` column. */
@Serializable
@Description("Exactly one of static and query.")
data class FilterOptions(
    @Description("Fixed choices; not empty.") val static: List<StaticOption>? = null,
    @Description("Query returning a `value` column and optionally a `label` column. It may use the built-in variables and filters declared before this one.")
    val query: PanelQuery? = null,
)

@Serializable
data class StaticOption(
    @Description("A value of the filter's type, in the same JSON form as default.") val value: JsonElement,
    @Description("Shown instead of the value.") val label: String? = null,
    @Description(
        "type column only: how the values of that column read — money, a ratio, a plain number. A view field that " +
            "names this filter with {{name}} takes it over the format of its own (a table column's, the y axis's, " +
            "a donut's, a billboard's or gauge's), so one choice can be a currency and the next a percentage. Left out, the view keeps its own.",
    )
    val format: ValueFormat? = null,
)

@Serializable
data class Tab(
    @Description("Pattern [a-z][a-z0-9_]*, unique among tabs.") val id: String,
    val title: String,
    val description: String? = null,
    @Description("Panels of one tab must not overlap on the grid.") val panels: List<Panel> = emptyList(),
)

/** [query] is absent exactly for a [TextView]; [title] is optional only there. */
@Serializable
data class Panel(
    @Description("Pattern [a-z][a-z0-9_]*, unique in the whole document (not only in its tab).") val id: String,
    @Description("Required unless the view is text.") val title: String? = null,
    @Description("Shown as a hint next to the title.") val description: String? = null,
    val layout: Layout,
    @Description("Required for every view but text, where it is not allowed.") val query: PanelQuery? = null,
    val view: View,
)

/** Grid cells: [x] 0–11, [w] 1–12, `x + w ≤ 12`, [y] ≥ 0, [h] ≥ 1 rows. */
@Serializable
@Description("Place on the $GRID_COLUMNS-column grid of the tab, in cells. x + w must not exceed $GRID_COLUMNS.")
data class Layout(
    @Description("Left column, 0–${GRID_COLUMNS - 1}.") val x: Int,
    @Description("Top row, 0 or more.") val y: Int,
    @Description("Width in columns, 1–$GRID_COLUMNS.") val w: Int,
    @Description("Height in rows, 1 or more. A chart or table reads well from 6 rows up.") val h: Int,
)

/** [sql] is written in the dialect of [connection] (a connection slug or id, ADR 0024). */
@Serializable
data class PanelQuery(
    @Description("Connection slug (preferred) or id, from list_connections.") val connection: String,
    @Description("One SELECT or WITH statement in the dialect of the connection. Variables are written {{name}} and bound as typed parameters: never inside quotes, never for identifiers or SQL fragments.")
    val sql: String,
    val interval: QueryInterval? = null,
    @SerialName("time_range") val timeRange: PanelTimeRange? = null,
)

/** A panel's own time range: it replaces the dashboard's for [PanelQuery] alone (contract 02 §4). */
@Serializable
@Description("This panel's own time range, in place of the dashboard's: it feeds {{from}}, {{to}} and {{interval_seconds}} of this query, and the viewer's time range picker does not change it. Without it the panel follows the dashboard.")
data class PanelTimeRange(
    @Description("Relative range ending now. One of: 5m, 30m, 60m, 3h, 6h, 12h, 24h, 3d, 7d, 1M, 3M, 6M (M = calendar months).") val last: String,
)

/** Bounds of [QueryInterval]: bucket sizes in seconds (up to 30 days) and the number of buckets. */
const val MAX_INTERVAL_SECONDS = 2_592_000
const val MIN_INTERVAL_POINTS = 10
const val MAX_INTERVAL_POINTS = 1000

@Serializable
@Description("Overrides how {{interval_seconds}} is chosen for this query. Without it the viewer asks for as many buckets as the panel can show at its width on screen: about one per 2 px for a line chart, one per 10 px for a bar chart, 300 when nobody says.")
data class QueryInterval(
    @Description("Exactly this bucket size in seconds, e.g. 600 for ten-minute buckets whatever the time range. Not allowed together with the other two.")
    @SerialName("fixed_seconds") val fixedSeconds: Int? = null,
    @Description("Never finer than this, in seconds: e.g. 60 for a table that holds one row per minute.")
    @SerialName("min_seconds") val minSeconds: Int? = null,
    @Description("At most this many buckets over the time range (10–1000), instead of what fits the width of the panel: e.g. 24 for a bar chart with few, wide bars.")
    @SerialName("max_points") val maxPoints: Int? = null,
)

@Serializable
@Description("How the query result is shown; `type` selects the kind.")
sealed interface View

/**
 * The views that draw a query result as a chart: `line`, `bar`, `donut`, `sankey`, `billboard` and `gauge`. Explore switches
 * between them and a saved query keeps the one it was left with (contract 01 §2).
 */
@Serializable
sealed interface ResultChart : View

/** Options common to `line` and `bar` (contract 02 §5.1). */
@Serializable
sealed interface ChartView : ResultChart {
    val x: String
    val y: List<String>
    val series: String?
    val stacked: Boolean
    val legend: Legend
    val colors: Map<String, String>
    val labels: Map<String, String>
    val xAxis: XAxis
    val yAxis: YAxis
    val yOptions: Map<String, YOption>
    val y2Axis: YAxis
}

private const val X_TEXT = "Result column of the x axis. A date or datetime column gives a time axis, anything else a category axis in query order."
private const val Y_TEXT = "Numeric result columns, at least one; each is a series unless `series` is set, which then splits each of them into a series per value."
private const val SERIES_TEXT = "Result column whose distinct values become the series (long form: one row per x and series value)."
private const val PALETTE_TEXT = "a palette name (blue, orange, green, pink, purple, yellow, red, teal; they adapt to light and dark) or #RRGGBB"
private const val COLORS_TEXT = "Series name → color: $PALETTE_TEXT. Unmapped series get palette colors."
private const val LABELS_TEXT = "y column name → series name shown in the legend and tooltip; with `series` and several y columns, the name of the column in the tooltip under each series value."
private const val Y_OPTIONS_TEXT = "y column name → how that column's series is drawn: `type` (line or bar; default the view's), `axis` (left or right; default left) and `stacked` (default the view's `stacked`: a column's series stacks with the other stacked ones of its type and axis). With `series`, each of its values is drawn per y column as that column says, in the value's color: e.g. bars of orders stacked by supplier on the right axis beside a line of margin per supplier on the left. Every key must be an entry of `y`. Put a column on the right axis when its unit differs from the others', e.g. orders beside revenue: with the same unit, two axes make unrelated lines look related."
private const val Y2_AXIS_TEXT = "The right axis, as `y_axis`: it is drawn only while a series of `y_options` with `axis: right` is."

@Serializable
@SerialName("line")
data class LineView(
    @Description(X_TEXT) override val x: String,
    @Description(Y_TEXT) override val y: List<String>,
    @Description(SERIES_TEXT) override val series: String? = null,
    @Description("Stacked areas instead of lines. Default false.") override val stacked: Boolean = false,
    /** Curved instead of straight segments between points; the curve never overshoots the data (monotone in x). */
    @Description("Curved segments between points. Default false.") val smooth: Boolean = false,
    override val legend: Legend = Legend(),
    @Description(COLORS_TEXT) override val colors: Map<String, String> = emptyMap(),
    @Description(LABELS_TEXT) override val labels: Map<String, String> = emptyMap(),
    @SerialName("x_axis") override val xAxis: XAxis = XAxis(),
    @SerialName("y_axis") override val yAxis: YAxis = YAxis(),
    @Description(Y_OPTIONS_TEXT) @SerialName("y_options") override val yOptions: Map<String, YOption> = emptyMap(),
    @Description(Y2_AXIS_TEXT) @SerialName("y2_axis") override val y2Axis: YAxis = YAxis(),
) : ChartView

@Serializable
@SerialName("bar")
data class BarView(
    @Description(X_TEXT) override val x: String,
    @Description(Y_TEXT) override val y: List<String>,
    @Description(SERIES_TEXT) override val series: String? = null,
    @Description("Stacked instead of side-by-side bars. Default false.") override val stacked: Boolean = false,
    override val legend: Legend = Legend(),
    @Description(COLORS_TEXT) override val colors: Map<String, String> = emptyMap(),
    @Description(LABELS_TEXT) override val labels: Map<String, String> = emptyMap(),
    @SerialName("x_axis") override val xAxis: XAxis = XAxis(),
    @SerialName("y_axis") override val yAxis: YAxis = YAxis(),
    @Description(Y_OPTIONS_TEXT) @SerialName("y_options") override val yOptions: Map<String, YOption> = emptyMap(),
    @Description(Y2_AXIS_TEXT) @SerialName("y2_axis") override val y2Axis: YAxis = YAxis(),
) : ChartView

/**
 * A ring of slices, one per distinct `label` value (contract 02 §5.2). It has no axes: the slices are the
 * categories and [value] their size.
 */
@Serializable
@SerialName("donut")
data class DonutView(
    @Description("Result column whose values name the slices. Rows with the same name are added up; the ring follows query order.")
    val label: String,
    @Description("Numeric result column with the size of each slice. A row whose label or value is null is left out, and so is a slice whose rows add up to a negative number — a ring cannot show it.")
    val value: String,
    val legend: Legend = Legend(),
    @Description("Slice name → color: $PALETTE_TEXT. Unmapped slices get palette colors.")
    val colors: Map<String, String> = emptyMap(),
    @Description("How the slice values and the total in the middle of the ring are written.") val format: ValueFormat? = null,
) : ResultChart

/**
 * Flows from left to right (contract 02 §5.2d): each row of the result is a path through the [steps] columns, one
 * column of nodes per step, and [value] its size. A node is a value of one step, so the same name at two steps is
 * two nodes and the flows cannot loop.
 */
@Serializable
@SerialName("sankey")
data class SankeyView(
    @Description("Result columns, at least two, in order from left to right: each is one column of nodes, its values the nodes. A row is a path through them; a null ends the path at the step before.")
    val steps: List<String>,
    @Description("Numeric result column with the size of each row's path. Rows with the same path are added up; a row whose value is null, zero or negative is left out.")
    val value: String,
    @Description("Node name → color: $PALETTE_TEXT. A name has the same color at every step; unmapped names get palette colors. A flow takes the color of the node it leaves.")
    val colors: Map<String, String> = emptyMap(),
    @Description("How the values in the tooltip are written.") val format: ValueFormat? = null,
) : ResultChart

/**
 * Big numbers, one tile per value (contract 02 §5.2a): each of [values] is a tile, and with [label] each row of the
 * result is one tile per value, named by that row's label. Thresholds colour a tile that crosses them.
 */
@Serializable
@SerialName("billboard")
data class BillboardView(
    @Description("Numeric result columns, at least one: each is shown as one big number.")
    val values: List<String>,
    @Description("Result column whose values name the tiles: every row is shown, one tile per value column. Left out, only the first row is shown.")
    val label: String? = null,
    @Description("Value column name → the caption under its number. Default: the column name.")
    val labels: Map<String, String> = emptyMap(),
    @Description("How the numbers are written. Left out, they are compact: 26.5K, 4.4M.") val format: ValueFormat? = null,
    @Description("Colours a number that crosses them: warning, then critical.") val thresholds: Thresholds? = null,
    @Description("How big the numbers are: small, medium (default) or large. Each size still grows and shrinks with its tile.")
    val size: ValueSize = ValueSize.MEDIUM,
) : ResultChart

/** The size of a billboard's numbers (contract 02 §5.2a): a scale on the size that fits the tile. */
@Serializable
enum class ValueSize {
    @SerialName("small") SMALL,
    @SerialName("medium") MEDIUM,
    @SerialName("large") LARGE,
}

/**
 * Values against a scale from [min] to a maximum, one gauge per value (contract 02 §5.2b): the tiles of a billboard,
 * each drawn as an [shape] filled up to its value. The maximum is [max], or the [maxColumn] of the same row.
 */
@Serializable
@SerialName("gauge")
data class GaugeView(
    @Description("Numeric result columns, at least one: each is shown as one gauge.")
    val values: List<String>,
    @Description("Result column whose values name the gauges: every row is shown, one gauge per value column. Left out, only the first row is shown.")
    val label: String? = null,
    @Description("Value column name → the caption under its number. Default: the column name.")
    val labels: Map<String, String> = emptyMap(),
    @Description("arc (default): three quarters of a circle, open at the bottom; circle: a whole ring from the top; bar: a horizontal bar.")
    val shape: GaugeShape = GaugeShape.ARC,
    @Description("Where the scale starts. Default 0.") val min: Double = 0.0,
    @Description("Where the scale ends, a number greater than min. Exactly one of max and max_column.") val max: Double? = null,
    @Description("Numeric result column holding where the scale ends, read from the same row as the value (a target, a quota). Exactly one of max and max_column.")
    @SerialName("max_column") val maxColumn: String? = null,
    @Description("Colour of the fill: $PALETTE_TEXT. Default the first palette colour; a crossed threshold replaces it.")
    val color: String? = null,
    @Description("How the numbers are written. Left out, they are compact: 26.5K, 4.4M.") val format: ValueFormat? = null,
    @Description("Colours a gauge whose value crosses them: warning, then critical.") val thresholds: Thresholds? = null,
) : ResultChart

@Serializable
enum class GaugeShape {
    @SerialName("arc") ARC,
    @SerialName("circle") CIRCLE,
    @SerialName("bar") BAR,
}

@Serializable
data class Thresholds(
    @Description("A number at or past this is a warning.") val warning: Double? = null,
    @Description("A number at or past this is critical.") val critical: Double? = null,
    @Description("above (default): high numbers are bad, so critical must be at least warning; below: low numbers are bad, so critical must be at most warning.")
    val direction: ThresholdDirection = ThresholdDirection.ABOVE,
)

@Serializable
enum class ThresholdDirection {
    @SerialName("above") ABOVE,
    @SerialName("below") BELOW,
}

/**
 * Events on a time axis, one lane per distinct [lane] value and a mark where each row's [time] falls (contract 02
 * §5.2c). The query gives one row per event; no row is merged with another. Not a [ResultChart]: Explore and saved
 * queries do not show it.
 */
@Serializable
@SerialName("events")
data class EventsView(
    @Description("Result column with the moment of each event: a date or datetime column. A row without one is left out.")
    val time: String,
    @Description("Result column whose distinct values become the lanes, one under the other in the order the rows first name them: ORDER BY what orders the lanes, then the time. A row without one is left out.")
    val lane: String,
    @Description("Lane name → color: $PALETTE_TEXT. Unmapped lanes get palette colors.")
    val colors: Map<String, String> = emptyMap(),
    @Description("Slug (preferred) or id of a log source whose table the rows come from. With it, and with every column that identifies a row of that table in the SELECT, opening an event reads the whole row; without it the event shows the columns of the query.")
    val source: String? = null,
) : View

/** Null [columns] = every result column in query order, but the [tree]'s level column. */
@Serializable
@SerialName("table")
data class TableView(
    @Description("Columns to show, in order. Left out = every result column in query order, but the tree's level column.") val columns: List<TableColumn>? = null,
    @Description("Rows per page, 1 or more. Default 25. With a tree, the rows shown count, not the closed ones.") @SerialName("page_size") val pageSize: Int = 25,
    @Description("Makes the rows a tree that opens and closes, like a pivot: the query gives each row its level and returns every parent just before its children.")
    val tree: TableTree? = null,
) : View

/**
 * The rows of a table as a tree (contract 02 §5.3): a row's children are the rows after it with a higher [level], up
 * to the next one at its level or lower. The query orders them, parents first; the table only shows and hides them.
 */
@Serializable
data class TableTree(
    @Description("Integer result column with each row's level: 0 is the top. A row without one is at level 0. Not shown unless named in columns.")
    val level: String,
    @Description("Levels open when the panel loads: 0 (default) shows only the level-0 rows, 1 also their children, and so on.")
    val expanded: Int = 0,
)

@Serializable
@SerialName("text")
data class TextView(@Description("Markdown. Links are allowed; raw HTML and images are not rendered.") val markdown: String) : View

@Serializable
data class Legend(
    @Description("Default true, for a chart with one series too.") val show: Boolean = true,
    @Description("Default bottom.") val position: LegendPosition = LegendPosition.BOTTOM,
)

@Serializable
enum class LegendPosition {
    @SerialName("top") TOP,
    @SerialName("bottom") BOTTOM,
    @SerialName("left") LEFT,
    @SerialName("right") RIGHT,
}

/** Angles, in degrees, the x axis's tick labels may be turned by (contract 02 §5.1). */
val X_LABEL_ROTATIONS = listOf(0, 45, 90)

@Serializable
data class XAxis(
    @Description("Axis caption.") val label: String? = null,
    /** Degrees the tick labels are turned by; on a category axis a turned axis shows every label (contract 02 §5.1). */
    @Description(
        "Degrees the tick labels are turned by: 0, 45 or 90. Default 0, level, where a category axis leaves out the " +
            "labels that would overlap; turned, a category axis shows every label.",
    )
    val rotate: Int = 0,
)

/** How one y column of a `line` or `bar` view is drawn (contract 02 §5.1): a null [type] or [stacked] is the view's own. */
@Serializable
data class YOption(
    @Description("line or bar; left out = the type of the view.") val type: SeriesType? = null,
    @Description("left (y_axis) or right (y2_axis). Default left.") val axis: AxisSide = AxisSide.LEFT,
    @Description("true stacks this series on the other stacked ones of its type and axis; left out = the view's `stacked`.") val stacked: Boolean? = null,
)

@Serializable
enum class SeriesType {
    @SerialName("line") LINE,
    @SerialName("bar") BAR,
}

@Serializable
enum class AxisSide {
    @SerialName("left") LEFT,
    @SerialName("right") RIGHT,
}

@Serializable
data class YAxis(
    @Description("Axis caption, e.g. the unit.") val label: String? = null,
    @Description("Fixed lower bound; left out = automatic, including zero.") val min: Double? = null,
    @Description("Fixed upper bound; left out = automatic.") val max: Double? = null,
    @Description("How axis ticks and tooltip values are written.") val format: ValueFormat? = null,
)

@Serializable
data class TableColumn(
    @Description("Result column name.") val column: String,
    @Description("Header text; default = the column name.") val label: String? = null,
    val align: Align? = null,
    val format: ValueFormat? = null,
)

@Serializable
enum class Align {
    @SerialName("left") LEFT,
    @SerialName("center") CENTER,
    @SerialName("right") RIGHT,
}

/**
 * [currency] (ISO 4217) is present exactly when [kind] is `currency`. [grouping] (thousands separators) can be
 * switched off for `number` only: years and ids read wrong with them.
 */
@Serializable
data class ValueFormat(
    @Description("number; percent (0.23 is shown as 23%); currency.") val kind: FormatKind,
    @Description("Fraction digits, 0–20.") val decimals: Int? = null,
    @Description("ISO 4217 code such as USD; required for kind currency, not allowed otherwise.") val currency: String? = null,
    @Description("Thousands separators. Default true; set false (kind number only) for years and ids, so 2026 is not shown as 2,026.") val grouping: Boolean = true,
)

@Serializable
enum class FormatKind {
    @SerialName("number") NUMBER,
    @SerialName("percent") PERCENT,
    @SerialName("currency") CURRENCY,
}
