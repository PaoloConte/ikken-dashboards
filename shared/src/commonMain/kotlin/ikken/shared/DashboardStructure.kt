package ikken.shared

private val ID = Regex("[a-z][a-z0-9_]*")
private val HEX_COLOR = Regex("#[0-9a-fA-F]{6}")
private val CURRENCY = Regex("[A-Z]{3}")
private const val MAX_DECIMALS = 20

/** A flow needs a step to leave and one to reach (contract 02 §5.2d). */
private const val MIN_SANKEY_STEPS = 2

/** The `type` a view is written with. */
val View.typeName: String
    get() = when (this) {
        is LineView -> "line"
        is BarView -> "bar"
        is DonutView -> "donut"
        is SankeyView -> "sankey"
        is BillboardView -> "billboard"
        is GaugeView -> "gauge"
        is EventsView -> "events"
        is TableView -> "table"
        is TextView -> "text"
    }

/**
 * Every broken structural rule of contract 02 §6.1 that needs no database and no SQL knowledge: ids, uniqueness,
 * reserved names, grid bounds and overlaps, and the combinations of fields each filter and view allows.
 */
fun structuralErrors(document: DashboardDocument): List<FieldError> = StructureChecker().apply { check(document) }.errors

private class StructureChecker {
    val errors = mutableListOf<FieldError>()

    /** Names of the `column` filters: a `{{name}}` view field may reference one of these (contract 02 §5). */
    private var columnFilters: Set<String> = emptySet()

    fun check(document: DashboardDocument) {
        if (document.schema != DASHBOARD_SCHEMA) errors += FieldErrors.unsupportedSchema("schema", DASHBOARD_SCHEMA)
        notBlank("title", document.title)
        checkTimeDefault(document.time.default)

        columnFilters = document.filters.filter { it.type == VariableType.COLUMN }.mapTo(HashSet()) { it.name }
        document.filters.forEachIndexed { index, filter -> checkFilter("filters[$index]", filter) }
        duplicates(document.filters.mapIndexed { index, filter -> "filters[$index].name" to filter.name }) { path, _ -> FieldErrors.duplicateVariable(path) }
        checkFilterGroups(document)

        if (document.tabs.isEmpty()) errors += FieldErrors.empty("tabs")
        document.tabs.forEachIndexed { index, tab -> checkTab("tabs[$index]", tab) }
        duplicates(document.tabs.mapIndexed { index, tab -> "tabs[$index].id" to tab.id }) { path, first -> FieldErrors.duplicateId(path, first) }
        val panelIds = document.tabs.flatMapIndexed { tabIndex, tab ->
            tab.panels.mapIndexed { index, panel -> "tabs[$tabIndex].panels[$index].id" to panel.id }
        }
        duplicates(panelIds) { path, first -> FieldErrors.duplicateId(path, first) }
    }

    private fun checkTimeDefault(default: TimeDefault) {
        val path = "time.default"
        val absolute = default.from != null || default.to != null
        when {
            (default.last != null) == absolute -> errors += FieldErrors.exactlyOneOf(path, listOf("last", "from + to"))
            default.last != null ->
                if (default.last !in RELATIVE_PRESETS) errors += FieldErrors.invalidValue("$path.last", RELATIVE_PRESETS)
            default.from == null -> errors += FieldErrors.required("$path.from")
            default.to == null -> errors += FieldErrors.required("$path.to")
            default.from >= default.to -> errors += FieldErrors.notBefore("$path.from", "$path.to")
        }
    }

    private fun checkFilter(path: String, filter: Filter) {
        when {
            !ID.matches(filter.name) -> errors += FieldErrors.invalidVariableName("$path.name", ID.pattern)
            filter.name in BUILT_IN_VARIABLES -> errors += FieldErrors.builtInVariable("$path.name")
        }
        notBlank("$path.label", filter.label)
        if (filter.optional && filter.multi) errors += FieldErrors.notAllowedWhen("$path.optional", "multi", "true")
        // A column is a single identifier chosen from a static list: never multi, optional or query-driven (02 §2/§3).
        if (filter.type == VariableType.COLUMN) {
            if (filter.multi) errors += FieldErrors.notAllowedWhen("$path.multi", "type", "column")
            if (filter.optional) errors += FieldErrors.notAllowedWhen("$path.optional", "type", "column")
            if (filter.input != FilterInput.SELECT || filter.options?.query != null) {
                errors += FieldErrors.requiredWhen("$path.options.static", "type", "column")
            }
        }
        val options = filter.options
        when (filter.input) {
            FilterInput.SELECT -> when {
                options == null -> errors += FieldErrors.requiredWhen("$path.options", "input", "select")
                (options.static == null) == (options.query == null) ->
                    errors += FieldErrors.exactlyOneOf("$path.options", listOf("static", "query"))
                options.static?.isEmpty() == true -> errors += FieldErrors.empty("$path.options.static")
                else -> {
                    options.query?.let { checkQuery("$path.options.query", it) }
                    options.static?.forEachIndexed { index, option ->
                        val optionPath = "$path.options.static[$index]"
                        // How a value reads belongs to a column, so it is a column filter's to say (contract 02 §2).
                        if (option.format != null && filter.type != VariableType.COLUMN) {
                            errors += FieldErrors.notAllowedWhen("$optionPath.format", "type", filter.type.name.lowercase())
                        }
                        option.format?.let { checkFormat("$optionPath.format", it) }
                    }
                }
            }
            FilterInput.INPUT -> {
                if (filter.multi) errors += FieldErrors.notAllowedWhen("$path.multi", "input", "input")
                if (options != null) errors += FieldErrors.notAllowedWhen("$path.options", "input", "input")
            }
        }
    }

    /** Ids and colors of the groups; every filter's group declared; the filters of a group one after the other (02 §3). */
    private fun checkFilterGroups(document: DashboardDocument) {
        document.filterGroups.forEachIndexed { index, group ->
            val path = "filter_groups[$index]"
            if (!ID.matches(group.id)) errors += FieldErrors.invalidId("$path.id", ID.pattern)
            notBlank("$path.label", group.label)
            if (group.color !in PALETTE_COLORS) errors += FieldErrors.invalidValue("$path.color", PALETTE_COLORS)
        }
        duplicates(document.filterGroups.mapIndexed { index, group -> "filter_groups[$index].id" to group.id }) { path, first -> FieldErrors.duplicateId(path, first) }
        val declared = document.filterGroups.mapTo(HashSet()) { it.id }
        val ended = mutableSetOf<String>()
        document.filters.forEachIndexed { index, filter ->
            val group = filter.group
            val previous = document.filters.getOrNull(index - 1)?.group
            if (previous != null && previous != group) ended += previous
            when {
                group == null -> {}
                group !in declared -> errors += FieldErrors.unknownGroup("filters[$index].group")
                group in ended -> errors += FieldErrors.groupNotContiguous("filters[$index].group", group)
            }
        }
    }

    private fun checkTab(path: String, tab: Tab) {
        if (!ID.matches(tab.id)) errors += FieldErrors.invalidId("$path.id", ID.pattern)
        notBlank("$path.title", tab.title)
        tab.panels.forEachIndexed { index, panel -> checkPanel("$path.panels[$index]", panel) }

        val placed = tab.panels.withIndex().filter { it.value.layout.isInsideGrid() }
        for ((position, later) in placed.withIndex()) {
            placed.take(position).firstOrNull { it.value.layout overlaps later.value.layout }?.let { earlier ->
                errors += FieldErrors.overlap("$path.panels[${later.index}].layout", earlier.value.id)
            }
        }
    }

    private fun checkPanel(path: String, panel: Panel) {
        if (!ID.matches(panel.id)) errors += FieldErrors.invalidId("$path.id", ID.pattern)
        checkLayout("$path.layout", panel.layout)
        val view = panel.view
        if (view is TextView) {
            if (panel.query != null) errors += FieldErrors.notAllowedWhen("$path.query", "view.type", "text")
        } else {
            if (panel.title.isNullOrBlank()) errors += FieldErrors.requiredWhen("$path.title", "view.type", view.typeName)
            if (panel.query == null) errors += FieldErrors.requiredWhen("$path.query", "view.type", view.typeName)
        }
        panel.query?.let { checkQuery("$path.query", it) }
        when (view) {
            is ChartView -> checkChart("$path.view", view)
            is DonutView -> checkDonut("$path.view", view)
            is SankeyView -> checkSankey("$path.view", view)
            is BillboardView -> checkValues("$path.view", view.values, view.label, view.format, view.thresholds)
            is GaugeView -> checkGauge("$path.view", view)
            is EventsView -> checkEvents("$path.view", view)
            is TableView -> checkTable("$path.view", view)
            is TextView -> {}
        }
    }

    private fun checkLayout(path: String, layout: Layout) {
        if (layout.x !in 0..<GRID_COLUMNS) errors += FieldErrors.outOfRange("$path.x", 0, GRID_COLUMNS - 1)
        if (layout.w !in 1..GRID_COLUMNS) errors += FieldErrors.outOfRange("$path.w", 1, GRID_COLUMNS)
        if (layout.y < 0) errors += FieldErrors.tooSmall("$path.y", 0)
        if (layout.h < 1) errors += FieldErrors.tooSmall("$path.h", 1)
        if (layout.x in 0..<GRID_COLUMNS && layout.w in 1..GRID_COLUMNS && layout.x + layout.w > GRID_COLUMNS) {
            errors += FieldErrors.gridOverflow(path, GRID_COLUMNS)
        }
    }

    private fun Layout.isInsideGrid() = x >= 0 && w >= 1 && x + w <= GRID_COLUMNS && y >= 0 && h >= 1

    private infix fun Layout.overlaps(other: Layout) =
        x < other.x + other.w && other.x < x + w && y < other.y + other.h && other.y < y + h

    private fun checkQuery(path: String, query: PanelQuery) {
        notBlank("$path.connection", query.connection)
        notBlank("$path.sql", query.sql)
        query.timeRange?.let { if (it.last !in RELATIVE_PRESETS) errors += FieldErrors.invalidValue("$path.time_range.last", RELATIVE_PRESETS) }
        query.interval?.let { interval ->
            fun seconds(field: String, value: Int?) {
                if (value != null && value !in 1..MAX_INTERVAL_SECONDS) errors += FieldErrors.outOfRange("$path.interval.$field", 1, MAX_INTERVAL_SECONDS)
            }
            seconds("fixed_seconds", interval.fixedSeconds)
            seconds("min_seconds", interval.minSeconds)
            if (interval.maxPoints != null && interval.maxPoints !in MIN_INTERVAL_POINTS..MAX_INTERVAL_POINTS) {
                errors += FieldErrors.outOfRange("$path.interval.max_points", MIN_INTERVAL_POINTS, MAX_INTERVAL_POINTS)
            }
            if (interval.fixedSeconds != null) {
                if (interval.minSeconds != null) errors += FieldErrors.notAllowedWhen("$path.interval.min_seconds", "fixed_seconds", "set")
                if (interval.maxPoints != null) errors += FieldErrors.notAllowedWhen("$path.interval.max_points", "fixed_seconds", "set")
            }
        }
    }

    private fun checkChart(path: String, view: ChartView) {
        notBlank("$path.x", view.x)
        columnRef("$path.x", view.x)
        if (view.y.isEmpty()) errors += FieldErrors.empty("$path.y")
        view.y.forEachIndexed { index, column -> notBlank("$path.y[$index]", column); columnRef("$path.y[$index]", column) }
        view.series?.let { notBlank("$path.series", it); columnRef("$path.series", it) }
        checkColors("$path.colors", view.colors)
        if (view.xAxis.rotate !in X_LABEL_ROTATIONS) errors += FieldErrors.invalidValue("$path.x_axis.rotate", X_LABEL_ROTATIONS.map(Int::toString))
        view.yAxis.format?.let { checkFormat("$path.y_axis.format", it) }
        view.y2Axis.format?.let { checkFormat("$path.y2_axis.format", it) }
        // Per column (contract 02 §5.1), with a series column too: then each of its values is drawn once per y column.
        view.yOptions.keys.filter { it !in view.y }.forEach { errors += FieldErrors.invalidValue("$path.y_options.$it", view.y) }
    }

    private fun checkDonut(path: String, view: DonutView) {
        notBlank("$path.label", view.label)
        columnRef("$path.label", view.label)
        notBlank("$path.value", view.value)
        columnRef("$path.value", view.value)
        checkColors("$path.colors", view.colors)
        view.format?.let { checkFormat("$path.format", it) }
    }

    private fun checkSankey(path: String, view: SankeyView) {
        if (view.steps.size < MIN_SANKEY_STEPS) errors += FieldErrors.tooFew("$path.steps", MIN_SANKEY_STEPS)
        view.steps.forEachIndexed { index, column -> notBlank("$path.steps[$index]", column); columnRef("$path.steps[$index]", column) }
        notBlank("$path.value", view.value)
        columnRef("$path.value", view.value)
        checkColors("$path.colors", view.colors)
        view.format?.let { checkFormat("$path.format", it) }
    }

    /** What a billboard and a gauge have in common: the value columns, the label column, the format, the thresholds. */
    private fun checkValues(path: String, values: List<String>, label: String?, format: ValueFormat?, thresholds: Thresholds?) {
        if (values.isEmpty()) errors += FieldErrors.empty("$path.values")
        values.forEachIndexed { index, column -> notBlank("$path.values[$index]", column); columnRef("$path.values[$index]", column) }
        label?.let { notBlank("$path.label", it); columnRef("$path.label", it) }
        format?.let { checkFormat("$path.format", it) }
        val warning = thresholds?.warning
        val critical = thresholds?.critical
        if (warning != null && critical != null) {
            val above = thresholds.direction == ThresholdDirection.ABOVE
            if (if (above) critical < warning else critical > warning) {
                errors += FieldErrors.thresholdOrder("$path.thresholds.critical", if (above) "above" else "below")
            }
        }
    }

    private fun checkGauge(path: String, view: GaugeView) {
        checkValues(path, view.values, view.label, view.format, view.thresholds)
        when {
            (view.max == null) == (view.maxColumn == null) -> errors += FieldErrors.exactlyOneOf("$path.max", listOf("max", "max_column"))
            view.max != null && view.max <= view.min -> errors += FieldErrors.notGreater("$path.max", "min")
        }
        view.maxColumn?.let { notBlank("$path.max_column", it); columnRef("$path.max_column", it) }
        view.color?.let { color ->
            if (color !in PALETTE_COLORS && !HEX_COLOR.matches(color)) errors += FieldErrors.invalidColor("$path.color", PALETTE_COLORS)
        }
    }

    private fun checkEvents(path: String, view: EventsView) {
        notBlank("$path.time", view.time)
        columnRef("$path.time", view.time)
        notBlank("$path.lane", view.lane)
        columnRef("$path.lane", view.lane)
        checkColors("$path.colors", view.colors)
        view.source?.let { notBlank("$path.source", it) }
    }

    /** A view field may name a column with `{{colvar}}` (contract 02 §5); the variable must be a `column` filter. */
    private fun columnRef(path: String, field: String) {
        val name = columnRefName(field) ?: return
        if (name !in columnFilters) errors += FieldErrors.notAColumnVariable(path, name)
    }

    /** Series of a chart, slices of a donut, nodes of a sankey: a palette name or a hex value (contract 02 §5.1). */
    private fun checkColors(path: String, colors: Map<String, String>) {
        for ((name, color) in colors) {
            if (color !in PALETTE_COLORS && !HEX_COLOR.matches(color)) errors += FieldErrors.invalidColor(childPath(path, name), PALETTE_COLORS)
        }
    }

    private fun checkTable(path: String, view: TableView) {
        if (view.columns?.isEmpty() == true) errors += FieldErrors.empty("$path.columns")
        view.columns?.forEachIndexed { index, column ->
            notBlank("$path.columns[$index].column", column.column)
            columnRef("$path.columns[$index].column", column.column)
            column.format?.let { checkFormat("$path.columns[$index].format", it) }
        }
        if (view.pageSize < 1) errors += FieldErrors.tooSmall("$path.page_size", 1)
        view.tree?.let { tree ->
            notBlank("$path.tree.level", tree.level)
            if (tree.expanded < 0) errors += FieldErrors.tooSmall("$path.tree.expanded", 0)
        }
    }

    private fun checkFormat(path: String, format: ValueFormat) {
        if (format.decimals != null && format.decimals !in 0..MAX_DECIMALS) {
            errors += FieldErrors.outOfRange("$path.decimals", 0, MAX_DECIMALS)
        }
        if (!format.grouping && format.kind != FormatKind.NUMBER) {
            errors += FieldErrors.notAllowedWhen("$path.grouping", "kind", format.kind.name.lowercase())
        }
        val currency = format.currency
        when {
            format.kind != FormatKind.CURRENCY ->
                if (currency != null) errors += FieldErrors.notAllowedWhen("$path.currency", "kind", format.kind.name.lowercase())
            currency == null -> errors += FieldErrors.requiredWhen("$path.currency", "kind", "currency")
            !CURRENCY.matches(currency) -> errors += FieldErrors.invalidCurrency("$path.currency")
        }
    }

    private fun notBlank(path: String, value: String) {
        if (value.isBlank()) errors += FieldErrors.blank(path)
    }

    /** Reports every value already used earlier in [values] (path to value), naming the path of its first use. */
    private fun duplicates(values: List<Pair<String, String>>, error: (path: String, first: String) -> FieldError) {
        val firstUse = HashMap<String, String>()
        for ((path, value) in values) {
            val first = firstUse[value]
            if (first == null) firstUse[value] = path else errors += error(path, first)
        }
    }
}
