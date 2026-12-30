package ikken.mcp

import ikken.core.dashboard.NEW_PANEL_ROWS
import ikken.core.datasource.Guards
import ikken.core.query.AD_HOC_KEYWORDS
import ikken.core.query.INTERVAL_LADDER_SECONDS
import ikken.core.query.PANEL_KEYWORDS
import ikken.core.query.TARGET_POINTS
import ikken.shared.ALERT_WINDOW_SECONDS
import ikken.shared.Align
import ikken.shared.DEFAULT_ALERT_DELAY_SECONDS
import ikken.shared.MAX_ALERT_DELAY_SECONDS
import ikken.shared.MAX_ALERT_DURATION_SECONDS
import ikken.shared.MAX_ALERT_GROUP_COLUMNS
import ikken.shared.MAX_ALERT_INTERVAL_SECONDS
import ikken.shared.MAX_ALERT_PREVIEW_DAYS
import ikken.shared.MAX_ALERT_PREVIEW_DAYS_MINUTE_WINDOW
import ikken.shared.MAX_ALERT_SIGNALS
import ikken.shared.MIN_ALERT_INTERVAL_SECONDS
import ikken.shared.BUILT_IN_VARIABLES
import ikken.shared.BarView
import ikken.shared.DashboardDocument
import ikken.shared.BillboardView
import ikken.shared.DonutView
import ikken.shared.EventsView
import ikken.shared.MAX_EVENT_LANES
import ikken.shared.GaugeShape
import ikken.shared.GaugeView
import ikken.shared.MAX_SANKEY_NODES
import ikken.shared.SankeyView
import ikken.shared.ThresholdDirection
import ikken.shared.Thresholds
import ikken.shared.FilterPosition
import ikken.shared.FormatKind
import ikken.shared.GRID_COLUMNS
import ikken.shared.LegendPosition
import ikken.shared.LineView
import ikken.shared.PALETTE_COLORS
import ikken.shared.RELATIVE_PRESETS
import ikken.shared.Refresh
import ikken.shared.TableView
import ikken.shared.ValueSize
import ikken.shared.VariableType
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.elementNames
import kotlin.time.Duration

/**
 * The guide of `get_authoring_guide`: the text of `authoring-guide.md` with every `@@FACT@@` it quotes filled in from
 * the constants and descriptors of the code, and from the settings of the instance ([cacheTtl]), so that the guide
 * cannot disagree with what the server does.
 */
internal object AuthoringGuideText {
    val example: String = resource("example-dashboard.json").trim()

    @OptIn(ExperimentalSerializationApi::class)
    private fun names(serializer: KSerializer<*>) = serializer.descriptor.elementNames.joinToString(", ") { "`$it`" }

    private fun Iterable<Any>.quoted() = joinToString(", ") { "`$it`" }

    fun facts(cacheTtl: Duration): Map<String, String> = mapOf(
        "BUILT_INS" to BUILT_IN_VARIABLES.quoted(),
        "LADDER" to INTERVAL_LADDER_SECONDS.joinToString(", "),
        "TARGET_POINTS" to "$TARGET_POINTS",
        "VARIABLE_TYPES" to names(VariableType.serializer()),
        "PRESETS" to RELATIVE_PRESETS.quoted(),
        "REFRESH" to names(Refresh.serializer()),
        "FILTER_POSITIONS" to names(FilterPosition.serializer()),
        "LINE_OPTIONS" to names(LineView.serializer()),
        "BAR_OPTIONS" to names(BarView.serializer()),
        "DONUT_OPTIONS" to names(DonutView.serializer()),
        "SANKEY_OPTIONS" to names(SankeyView.serializer()),
        "MAX_SANKEY_NODES" to "$MAX_SANKEY_NODES",
        "BILLBOARD_OPTIONS" to names(BillboardView.serializer()),
        "VALUE_SIZES" to names(ValueSize.serializer()),
        "GAUGE_OPTIONS" to names(GaugeView.serializer()),
        "GAUGE_SHAPES" to names(GaugeShape.serializer()),
        "EVENTS_OPTIONS" to names(EventsView.serializer()),
        "MAX_EVENT_LANES" to "$MAX_EVENT_LANES",
        "THRESHOLD_OPTIONS" to names(Thresholds.serializer()),
        "THRESHOLD_DIRECTIONS" to names(ThresholdDirection.serializer()),
        "TABLE_OPTIONS" to names(TableView.serializer()),
        "LEGEND_POSITIONS" to names(LegendPosition.serializer()),
        "ALIGN" to names(Align.serializer()),
        "FORMAT_KINDS" to names(FormatKind.serializer()),
        "PALETTE" to PALETTE_COLORS.quoted(),
        "GRID_COLUMNS" to "$GRID_COLUMNS",
        "GRID_MAX_X" to "${GRID_COLUMNS - 1}",
        "NEW_PANEL_ROWS" to "$NEW_PANEL_ROWS",
        "PANEL_KEYWORDS" to PANEL_KEYWORDS.joinToString(" / "),
        "AD_HOC_KEYWORDS" to AD_HOC_KEYWORDS.joinToString(" / "),
        "PANEL_ROW_LIMIT" to "${Guards.PANEL.rowLimit}",
        "PANEL_TIMEOUT_SECONDS" to "${Guards.PANEL.timeout.inWholeSeconds}",
        "OPTIONS_ROW_LIMIT" to "${Guards.FILTER_OPTIONS.rowLimit}",
        "OPTIONS_TIMEOUT_SECONDS" to "${Guards.FILTER_OPTIONS.timeout.inWholeSeconds}",
        "AD_HOC_ROW_LIMIT" to "${Guards.AD_HOC.rowLimit}",
        "AD_HOC_TIMEOUT_SECONDS" to "${Guards.AD_HOC.timeout.inWholeSeconds}",
        "CACHE_SECONDS" to "${cacheTtl.inWholeSeconds}",
        "MAX_CONCURRENT" to "$MAX_CONCURRENT_QUERIES",
        "ALERT_WINDOWS" to ALERT_WINDOW_SECONDS.joinToString(", "),
        "ALERT_MAX_SIGNALS" to "$MAX_ALERT_SIGNALS",
        "ALERT_MAX_GROUP_COLUMNS" to "$MAX_ALERT_GROUP_COLUMNS",
        "ALERT_MIN_INTERVAL" to "$MIN_ALERT_INTERVAL_SECONDS",
        "ALERT_MAX_INTERVAL" to "$MAX_ALERT_INTERVAL_SECONDS",
        "ALERT_MAX_DURATION" to "$MAX_ALERT_DURATION_SECONDS",
        "ALERT_MAX_DELAY" to "$MAX_ALERT_DELAY_SECONDS",
        "ALERT_PREVIEW_DAYS" to "$MAX_ALERT_PREVIEW_DAYS",
        "ALERT_PREVIEW_DAYS_MINUTE" to "$MAX_ALERT_PREVIEW_DAYS_MINUTE_WINDOW",
        "ALERT_DEFAULT_DELAY" to "$DEFAULT_ALERT_DELAY_SECONDS",
        "EXAMPLE" to example,
    )

    fun text(cacheTtl: Duration): String = facts(cacheTtl).let { facts ->
        FACT.replace(resource("authoring-guide.md")) { match -> facts.getValue(match.groupValues[1]) }
    }

    /** [cacheTtl]: the instance's, [ikken.core.query.QueryService.cacheTtl]. */
    fun guide(cacheTtl: Duration) = AuthoringGuide(text(cacheTtl), JsonSchema.of(DashboardDocument.serializer().descriptor).toJson())

    private fun resource(name: String) = checkNotNull(AuthoringGuideText::class.java.getResource(name)) { "Missing resource $name" }.readText()
}

private val FACT = Regex("@@([A-Z_]+)@@")
