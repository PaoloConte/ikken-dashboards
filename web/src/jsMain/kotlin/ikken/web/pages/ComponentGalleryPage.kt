package ikken.web.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import ikken.shared.TimeRange
import ikken.web.timerange.TimeRangePicker
import ikken.web.ui.Breadcrumb
import ikken.web.ui.Chip
import ikken.web.ui.InlineInput
import ikken.web.ui.InputKind
import ikken.web.ui.ListOption
import ikken.web.ui.OptionList
import ikken.web.ui.OptionSearch
import ikken.web.ui.Popover
import ikken.web.ui.PopoverAlign
import ikken.web.ui.PopoverBody
import ikken.web.ui.PopoverFooter
import ikken.web.ui.TextLink
import ikken.web.ui.CardGrid
import ikken.web.ui.CellAlign
import ikken.web.ui.CollapsibleSection
import ikken.web.ui.DashboardGrid
import ikken.web.ui.DataGrid
import ikken.web.ui.GridColumn
import ikken.web.ui.GridPlacement
import ikken.web.ui.GridSort
import ikken.web.ui.InfoTip
import ikken.web.ui.LinkCard
import ikken.web.ui.LinkList
import ikken.web.ui.LinkRow
import ikken.web.ui.CodeEditor
import ikken.web.ui.CodeEditorHandle
import ikken.web.ui.CodeLanguage
import ikken.web.ui.SqlDialect
import ikken.web.ui.Markdown
import ikken.web.ui.Pagination
import ikken.web.ui.PanelFrame
import ikken.web.ui.PanelMessage
import ikken.web.ui.PanelNote
import ikken.web.ui.PanelSkeleton
import ikken.web.ui.PanelStatus
import ikken.web.ui.PillTabs
import ikken.web.ui.SearchInput
import ikken.web.ui.TabItem
import ikken.web.ui.Tooltip
import ikken.web.ui.Badge
import ikken.web.ui.Banner
import ikken.web.ui.Button
import ikken.web.ui.HeaderAction
import ikken.web.ui.ControlLine
import ikken.web.ui.TreeNote
import ikken.web.ui.TreeLeaf
import ikken.web.ui.TreeBranch
import ikken.web.ui.Tree
import ikken.web.ui.StatusLine
import ikken.web.ui.StatusKind
import ikken.web.ui.Sized
import ikken.web.ui.SidePane
import ikken.web.ui.SegmentedToggle
import ikken.web.ui.Segment
import ikken.web.ui.NamedRow
import ikken.web.ui.InputGroup
import ikken.web.ui.FieldGroup
import ikken.web.ui.Drawer
import ikken.web.ui.ButtonVariant
import ikken.web.ui.Checkbox
import ikken.web.ui.Column
import ikken.web.ui.ConfirmDialog
import ikken.web.ui.CopyableCode
import ikken.web.ui.DataTable
import ikken.web.ui.Dialog
import ikken.web.ui.DropdownMenu
import ikken.web.ui.EmptyState
import ikken.web.ui.Field
import ikken.web.ui.FormColumn
import ikken.web.ui.FormDialog
import ikken.web.ui.Glyph
import ikken.web.ui.Icon
import ikken.web.ui.IconButton
import ikken.web.ui.MenuItem
import ikken.web.ui.MenuPlacement
import ikken.web.ui.MenuSeparator
import ikken.web.ui.Page
import ikken.web.ui.VersionRow
import ikken.web.ui.VersionList
import ikken.web.ui.ProblemList
import ikken.web.ui.Problem
import ikken.web.ui.DiffView
import ikken.web.ui.PageHeader
import ikken.web.ui.Panel
import ikken.web.ui.Row
import ikken.web.ui.RowMenu
import ikken.web.ui.Select
import ikken.web.ui.SelectOption
import ikken.web.ui.Skeleton
import ikken.web.ui.Stack
import ikken.web.ui.Switch
import ikken.web.ui.Text
import ikken.web.ui.TextArea
import ikken.web.ui.TextInput
import ikken.web.ui.TextStyle
import ikken.web.ui.Toasts
import ikken.web.ui.Tone

private class SampleRow(val name: String, val type: String, val host: String, val tone: Tone, val status: String)

private val sampleRows = listOf(
    SampleRow("Production analytics", "ClickHouse", "ch.internal.example:8443", Tone.SUCCESS, "Healthy"),
    SampleRow("Billing replica", "PostgreSQL", "pg-replica.internal.example:5432", Tone.WARNING, "Degraded guards"),
    SampleRow("Legacy warehouse", "PostgreSQL", "10.0.4.17:5432", Tone.DANGER, "Unreachable"),
)

private val samplePlans = listOf("Free", "Starter", "Pro", "Enterprise", "Education", "Non-profit", "Partner", "Internal")

private val samplePanels = listOf("table", "loading", "empty", "error", "filter", "text")

private enum class OpenDialog { INFO, CONFIRM, FORM, DRAWER }

/**
 * Every component of the `ui` layer in one place, for visual review in both themes. A development page: it is not
 * linked from the navigation and its sample texts are not in the message catalog.
 */
@Composable
fun ComponentGalleryPage() {
    var text by remember { mutableStateOf("Production analytics") }
    var notes by remember { mutableStateOf("-----BEGIN CERTIFICATE-----\nMIIB…\n-----END CERTIFICATE-----") }
    var choice by remember { mutableStateOf("postgres") }
    var checked by remember { mutableStateOf(true) }
    var enabled by remember { mutableStateOf(true) }
    var dialog by remember { mutableStateOf<OpenDialog?>(null) }
    var tab by remember { mutableStateOf("overview") }
    var search by remember { mutableStateOf("") }
    var sectionOpen by remember { mutableStateOf(true) }
    var page by remember { mutableStateOf(1) }
    var range by remember { mutableStateOf<TimeRange>(TimeRange.Last("7d")) }
    var plans by remember { mutableStateOf(setOf("Pro", "Enterprise")) }
    var seats by remember { mutableStateOf("10") }
    var dialect by remember { mutableStateOf(SqlDialect.POSTGRESQL) }
    var sql by remember { mutableStateOf(GALLERY_SQL) }
    var yaml by remember { mutableStateOf(GALLERY_YAML) }
    var sqlReadOnly by remember { mutableStateOf(false) }
    var runs by remember { mutableStateOf(0) }
    var resultView by remember { mutableStateOf("table") }
    val sqlEditor = remember { CodeEditorHandle() }

    Page {
        PageHeader("Components", "The building blocks of every screen, in the current theme.") {
            Button("Secondary")
            Button("Primary", ButtonVariant.PRIMARY, Glyph.PLUS)
        }

        Panel("Buttons") {
            Stack {
                Row {
                    Button("Primary", ButtonVariant.PRIMARY)
                    Button("Secondary")
                    Button("Danger", ButtonVariant.DANGER)
                    Button("Ghost", ButtonVariant.GHOST)
                }
                Row {
                    Button("With icon", ButtonVariant.PRIMARY, Glyph.PLUS)
                    Button("Loading", ButtonVariant.PRIMARY, loading = true)
                    Button("Disabled", disabled = true)
                    IconButton(Glyph.COPY, "Copy") { }
                    DropdownMenu(MenuPlacement.BELOW_END, { Button("Menu", icon = Glyph.CHEVRON_DOWN, onClick = it.toggle) }) {
                        MenuItem("Edit", Glyph.PREFERENCES) { }
                        MenuItem("Reset password", Glyph.LOCK) { }
                        MenuItem("Version history", Glyph.HISTORY, unavailable = "Soon")
                        MenuSeparator()
                        MenuItem("Delete", Glyph.TRASH, danger = true) { }
                    }
                }
            }
        }

        Panel("Form controls", "Label, hint and error are bound to the control.") {
            FormColumn {
                Field("Name", hint = "Shown in the connection list.") { TextInput(it, text) { value -> text = value } }
                Field("Port", error = "must be between 1 and 65535") { TextInput(it, "70000") { } }
                Field("Type") {
                    Select(it, choice, listOf(SelectOption("clickhouse", "ClickHouse"), SelectOption("postgres", "PostgreSQL"))) { value ->
                        choice = value
                    }
                }
                Field("CA certificate", hint = "PEM format.") { TextArea(it, notes, rows = 3, mono = true) { value -> notes = value } }
                Checkbox("Verify the server certificate", checked) { checked = it }
                Switch("Enabled", enabled) { enabled = it }
            }
        }

        Panel("Badges and banners") {
            Stack {
                Row {
                    Badge("Neutral")
                    Badge("Active", Tone.SUCCESS)
                    Badge("Insecure", Tone.WARNING)
                    Badge("Disabled", Tone.DANGER)
                }
                Banner(Tone.NEUTRAL, "Changing your password logs you out on every device.")
                Banner(Tone.SUCCESS, "PostgreSQL 17.2 answered in 12 ms.", title = "Connection works")
                Banner(Tone.WARNING, "Per-query limits cannot be applied with this user's profile.", title = "Degraded guards") {
                    CopyableCode("ALTER USER ikken SETTINGS max_execution_time = 30 CHANGEABLE_IN_READONLY;")
                }
                Banner(Tone.DANGER, "The database refused the connection.")
            }
        }

        Panel("Table", "Becomes stacked cards below 768 px.") {
            DataTable(
                columns = listOf(
                    Column("Name") { Text(it.name) },
                    Column("Type") { Text(it.type, TextStyle.SECONDARY) },
                    Column("Host") { Text(it.host, TextStyle.MONO) },
                    Column("Status") { Badge(it.status, it.tone) },
                ),
                rows = sampleRows,
                rowKey = { it.name },
            ) {
                RowMenu("Actions") {
                    MenuItem("Edit", Glyph.EDIT) { }
                    MenuSeparator()
                    MenuItem("Delete", Glyph.TRASH, danger = true) { }
                }
            }
        }

        Panel("Navigation", "Breadcrumb, pill tabs, search, collapsible sections, link lists and cards, pagination.") {
            Stack {
                Row {
                    Breadcrumb("Breadcrumb", listOf("Sales"), "Revenue overview", menu = {
                        MenuItem("Revenue overview", Glyph.CHECK) { }
                        MenuItem("Churn", Glyph.DASHBOARDS) { }
                    })
                    InfoTip("Description", "MRR, signups and churn for the sales team.")
                }
                PillTabs("Tabs", listOf(TabItem("overview", "Overview"), TabItem("details", "Details"), TabItem("notes", "Notes")), tab) { tab = it }
                SearchInput("Search dashboards", search) { search = it }
                CollapsibleSection("Sales", 2, sectionOpen, { sectionOpen = !sectionOpen }, Glyph.FOLDER, actions = {
                    RowMenu("Actions") { MenuItem("Rename", Glyph.EDIT) { } }
                }) {
                    LinkList {
                        LinkRow("Revenue overview", "#", Glyph.DASHBOARDS, onNavigate = { })
                        LinkRow("Churn", "#", Glyph.DASHBOARDS, detail = "Sales", onNavigate = { })
                    }
                }
                CardGrid {
                    LinkCard("Revenue overview", "#", "Sales") { }
                    LinkCard("Infrastructure", "#", "No folder") { }
                }
                Pagination("26–50 of 120", "Previous page", "Next page", page = page, pageCount = 5) { page = it }
            }
        }

        Panel("Dashboard panels", "Frame and states of contract 07 §3 on the 12-column grid (one column below 768 px).") {
            DashboardGrid(
                samplePanels,
                placement = { GridPlacement(x = samplePanels.indexOf(it) % 2 * 6, y = samplePanels.indexOf(it) / 2 * 6, w = 6, h = 6) },
                itemKey = { it },
            ) { kind, _ ->
                PanelFrame(
                    kind.replaceFirstChar { it.uppercase() }.takeIf { kind != "text" }, "What the panel shows.", "Description", busy = kind == "table",
                    status = PanelStatus(end = { if (kind == "table") Tooltip("Only the first 1,000 rows are shown.", focusable = true) { Badge("Truncated", Tone.WARNING) } }),
                ) {
                    when (kind) {
                        "table" -> DataGrid(
                            listOf(GridColumn("Account", CellAlign.START, numeric = false), GridColumn("MRR", CellAlign.END, numeric = true)),
                            listOf(listOf("Acme", "$12,400"), listOf("Globex", "$9,150"), listOf("Initech", "$3,020")),
                            GridSort(1, descending = true), onSort = { },
                        ) { Pagination("1–3 of 12", "Previous page", "Next page", page = 0, pageCount = 4) { } }
                        "loading" -> PanelSkeleton()
                        "empty" -> PanelMessage(Glyph.INBOX, "No data", "The query returned no rows.")
                        "error" -> PanelMessage(Glyph.ERROR, "The database reported an error.", detail = "relation \"accounts\" does not exist", tone = Tone.DANGER)
                        "filter" -> PanelMessage(Glyph.FILTER, "Select Country", "This panel needs a value for that filter.")
                        else -> {
                            Markdown("## Notes\nSignups are counted at **email verification**. See the [handbook](https://example.com).")
                            PanelNote("A note under the content.")
                        }
                    }
                }
            }
        }

        Panel("Dashboard controls", "Chips open popovers (full-screen sheets below 768 px); inline inputs apply on Enter or blur.") {
            Stack {
                Row {
                    TimeRangePicker(range, TimeRange.Last("7d"), "Europe/Rome", resolved = null) { range = it }
                    IconButton(Glyph.REFRESH, "Refresh", variant = ButtonVariant.SECONDARY) { }
                    Popover("Plan", PopoverAlign.START, trigger = { Chip(plans.joinToString().ifEmpty { "None" }, it, prefix = "Plan") }) {
                        OptionList("Plan", listOf(samplePlans.map { ListOption(it, it) }), plans, multi = true, search = OptionSearch("Search", "No matches")) {
                            plans = if (it in plans) plans - it else plans + it
                        }
                        PopoverFooter("${plans.size} selected") { Button("Clear", ButtonVariant.GHOST) { plans = emptySet() } }
                    }
                    Popover("Country", PopoverAlign.START, trigger = { Chip("Select…", it, prefix = "Country", muted = true) }) {
                        PopoverBody { Text("No options", TextStyle.MUTED) }
                    }
                    InlineInput("Min seats", seats) { seats = it }
                    InlineInput("Since", "2026-09-01", InputKind.DATE) { }
                    InlineInput("Invalid", "abc", invalid = true) { }
                }
                Row {
                    Text("Footer link:", TextStyle.MUTED)
                    TextLink("Change settings", "/account/preferences") { }
                }
            }
        }

        Panel("Code editor", "CodeMirror 6: SQL per dialect and YAML, {{variable}} placeholders, Ctrl/Cmd+Enter runs, Tab moves the focus.") {
            Stack {
                Row {
                    Field("Dialect") { field ->
                        Select(field, dialect.name, SqlDialect.entries.map { SelectOption(it.name, it.name) }) { dialect = SqlDialect.valueOf(it) }
                    }
                    Switch("Read only", sqlReadOnly) { sqlReadOnly = it }
                    Button("Insert \"signups\"") { sqlEditor.insert("\"signups\"") }
                    Text("Runs: $runs · ${sql.length} characters", TextStyle.MUTED)
                }
                CodeEditor(sql, { sql = it }, CodeLanguage.Sql(dialect), "SQL query", sqlReadOnly, onRun = { runs++ }, handle = sqlEditor)
                CodeEditor(yaml, { yaml = it }, CodeLanguage.Yaml, "Dashboard YAML")
            }
        }

        Panel("Query workbench", "The parts of the Explore page; the Workbench layout itself is the page.") {
            Stack {
                Row {
                    SegmentedToggle("Show the result as", listOf(Segment("table", "Table", Glyph.TABLE), Segment("chart", "Chart", Glyph.CHART)), resultView) { resultView = it }
                    Button("Open drawer", icon = Glyph.DATABASE) { dialog = OpenDialog.DRAWER }
                    HeaderAction("Save (icon only below 768 px)", Glyph.SAVE) { }
                }
                StatusLine(StatusKind.IDLE, "Not run yet")
                StatusLine(StatusKind.BUSY, "Running…")
                StatusLine(StatusKind.SUCCESS, "Done", listOf("1,000 rows", "182 ms")) { Badge("Truncated", Tone.WARNING) }
                StatusLine(StatusKind.DANGER, "Failed")
                InputGroup("Variables") {
                    NamedRow("region") {
                        Sized(116) { Field("Type: region", labelHidden = true) { Select(it, "string", listOf(SelectOption("string", "string"), SelectOption("int", "int"))) { } } }
                        ControlLine { Checkbox("List", checked) { checked = it } }
                        Sized(200, grow = true) { Field("Value of region", hint = "Separate the values with commas.", labelHidden = true) { TextInput(it, text) { value -> text = value } } }
                    }
                }
                FieldGroup("Y axis") { Stack { listOf("signups", "revenue").forEach { Checkbox(it, checked) { value -> checked = value } } } }
                Sized(240) { GalleryTree(sectionOpen) { sectionOpen = !sectionOpen } }
            }
        }

        Panel("Editor and history", "The parts of the YAML editor and the version history; SplitEditor and ListDetail are the pages themselves.") {
            Stack {
                ProblemList(
                    "Problems", "2 errors · 1 warning", ok = false, busy = false,
                    errors = listOf(
                        Problem("Must not be blank", "title · 2:1") { Toasts.show("Cursor moved to 2:1") },
                        Problem("Only one SELECT or WITH statement is allowed", "tabs[0].panels[1].query.sql", onOpen = null),
                    ),
                    warningsTitle = "Warnings — they do not prevent saving",
                    warnings = listOf(Problem("This connection does not exist", "tabs[0].panels[0].query.connection · 9:9") { }),
                )
                ProblemList("Problems", "No problems", ok = true, busy = false, errors = emptyList(), warningsTitle = "", warnings = emptyList())
                Sized(520) {
                    DiffView(
                        "Changes",
                        before = "schema: 1\ntitle: Revenue\ntime:\n  default:\n    last: 7d\nrefresh: off\n",
                        after = "schema: 1\ntitle: Revenue overview\ntime:\n  default:\n    last: 30d\n",
                        beforeName = "Version 2", afterName = "Version 3", unchanged = "No differences.",
                    )
                }
                Sized(340) {
                    VersionList(footer = { Text("The latest 200 versions are kept.", TextStyle.MUTED) }) {
                        VersionRow("Version 3", "Current", "YAML editor", "Ada Admin", "19 Sep 2026, 10:16", "Rename the dashboard", selected = true) { }
                        VersionRow("Version 2", null, "MCP", "Editor", "18 Sep 2026, 18:02", null, selected = false) { }
                    }
                }
            }
        }

        Panel("Dialogs and toasts") {
            Row {
                Button("Information dialog") { dialog = OpenDialog.INFO }
                Button("Confirm dialog") { dialog = OpenDialog.CONFIRM }
                Button("Form dialog") { dialog = OpenDialog.FORM }
                Button("Success toast") { Toasts.show("Preferences saved") }
                Button("Error toast") { Toasts.show("Something went wrong. Try again.", Tone.DANGER) }
            }
        }

        Panel("Empty and loading states") {
            Stack {
                EmptyState(Glyph.DATABASE, "No connections", "Add a connection to start querying your data.") {
                    Button("New connection", ButtonVariant.PRIMARY, Glyph.PLUS)
                }
                Skeleton(widthPercent = 40)
                Skeleton()
                Skeleton(widthPercent = 70)
            }
        }

        Panel("Icons and text") {
            Stack {
                Row { Glyph.entries.filter { it != Glyph.SPINNER }.forEach { Icon(it) } }
                Row {
                    Text("Body")
                    Text("Secondary", TextStyle.SECONDARY)
                    Text("Muted", TextStyle.MUTED)
                    Text("ik_3f9a…", TextStyle.MONO)
                }
            }
        }
    }

    val close = { dialog = null }
    when (dialog) {
        OpenDialog.INFO -> Dialog("Token created", "Done", close) {
            Banner(Tone.WARNING, "Copy the token now. It cannot be shown again.")
            CopyableCode("ik_3f9a2c7d41b8e05f6a9d2c4b7e1f8a3d5c6b9e0f")
        }
        OpenDialog.CONFIRM -> ConfirmDialog(
            "Delete \"Legacy warehouse\"?", "Dashboards that use this connection stop working.", "Delete",
            danger = true, onConfirm = close, onDismiss = close,
        )
        OpenDialog.FORM -> FormDialog("New user", "Create user", submitting = false, onSubmit = close, onDismiss = close) {
            Field("Email") { TextInput(it, "") { } }
            Field("Role") { Select(it, "viewer", listOf(SelectOption("viewer", "Viewer"), SelectOption("editor", "Editor"))) { } }
        }
        OpenDialog.DRAWER -> Drawer("Schema", close) { SidePane(header = { SearchInput("Filter tables", search) { search = it } }) { GalleryTree(sectionOpen) { sectionOpen = !sectionOpen } } }
        null -> {}
    }
}

@Composable
private fun GalleryTree(open: Boolean, onToggle: () -> Unit) {
    Tree("Schema") {
        TreeBranch("public", Glyph.DATABASE, open, "Expand public", onToggle, "Insert the name into the query", onAction = { }) {
            TreeBranch("accounts", Glyph.TABLE, true, "Expand accounts", { }, "Insert the name into the query", onAction = { }, tooltip = "table\nOne row per customer account") {
                TreeLeaf("name", "string", "Insert the name into the query", { }, tooltip = "text")
                TreeLeaf("signed_up", "date", "Insert the name into the query", { }, tooltip = "date\nDay of the first payment")
            }
            TreeNote("Loading…")
        }
    }
}

private val GALLERY_SQL = """
    -- Signups per day
    SELECT date_trunc('day', ts) AS day, count(*) AS signups, 'it''s' AS note
    FROM "signups" WHERE ts >= {{from}} AND ts < {{ to }} AND plan = ANY({{plan}}) # a ClickHouse comment
    GROUP BY 1 ORDER BY 1 LIMIT 100
""".trimIndent()

private val GALLERY_YAML = """
    schema: 1
    title: Revenue overview   # a comment
    time:
      default: { last: 7d }
    tabs:
      - id: overview
        panels:
          - id: signups
            layout: { x: 0, y: 0, w: 12, h: 8 }
            query:
              sql: |
                SELECT count(*) FROM signups WHERE ts >= {{from}}
""".trimIndent()
