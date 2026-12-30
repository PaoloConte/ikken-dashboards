package ikken.e2e

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import com.microsoft.playwright.options.ColorScheme
import com.microsoft.playwright.options.KeyboardModifier
import com.microsoft.playwright.options.ReducedMotion
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Charts (M6) on real PostgreSQL data. What is painted on the canvas is read through the ECharts instance, which the
 * chart layer leaves on the chart's element (`element.chart`); everything else through the DOM.
 */
class ChartsTest : ChartsLab() {
    private fun Page.chart(title: String): Locator = panel(title).getByRole(AriaRole.IMG)

    /** Waits for the chart of [title] to be drawn and evaluates [expression] with `chart` = its ECharts instance. */
    private fun Page.inChart(title: String, expression: String): Any? {
        chart(title).locator("canvas").waitFor()
        return chart(title).evaluate("element => { const chart = element.chart; return $expression }")
    }

    @Suppress("UNCHECKED_CAST")
    private fun Page.list(title: String, expression: String) = inChart(title, expression) as List<Any?>

    private fun Page.axisLabels(title: String, axis: String) =
        list(title, "chart.getModel().getComponent('$axis').axis.getViewLabels().map(label => label.formattedLabel)").map { it.toString().plain() }

    /** Ticks of a higher level (a day among hours) carry the rich-text style `{primary|…}` of ECharts. */
    private fun String.plain() = removePrefix("{primary|").removeSuffix("}")

    private fun Page.seriesOption(title: String, field: String) = list(title, "chart.getOption().series.filter(s => s.name).map(s => $field)")

    /**
     * Shows the tooltip card of the chart of [title] at the x position [index] and reads it with [read], then hides it.
     * The card is on the page's body, outside the panel, so it is found as the one chart card shown.
     */
    private fun <T> Page.withTooltip(title: String, index: Int, read: (Locator) -> T): T {
        inChart(title, "chart.dispatchAction({ type: 'showTip', seriesIndex: 0, dataIndex: $index })")
        val card = locator("[data-chart-tooltip]:visible")
        assertThat(card).hasCount(1)
        return read(card).also { inChart(title, "chart.dispatchAction({ type: 'hideTip' })") }
    }

    /** The rows of the tooltip card at the x position [index]: its title, then `name value` per series. */
    private fun Page.tooltipAt(title: String, index: Int): List<String> = withTooltip(title, index) { card ->
        card.locator("> div:not([data-hint])").allInnerTexts().map { it.replace(Regex("\\s+"), " ") }
    }

    /** What the tooltip card at the x position [index] says about dragging, if anything. */
    private fun Page.tooltipHintAt(title: String, index: Int): List<String> = withTooltip(title, index) { card ->
        card.locator("> [data-hint]").allInnerTexts()
    }

    /** The names on the legend's entries, without the hint of the one hovered. */
    private fun Page.legend(title: String): List<String> = panel(title).getByRole(AriaRole.LISTITEM).getByRole(AriaRole.BUTTON).allInnerTexts()

    private fun token(page: Page, name: String) = page.evaluate("getComputedStyle(document.documentElement).getPropertyValue('$name').trim()") as String

    @Test
    fun `time series - long form pivoted by series, colors, gaps, stacks, legend sides, formats and the accessible description`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createChartsLab())

        // Long form: one series per region in name order; mapped palette name and hex, the free palette color for the rest.
        assertEquals(listOf("line", "line", "line"), page.seriesOption("Revenue by region", "s.type"))
        assertEquals(listOf("Americas", "Asia", "Europe"), page.seriesOption("Revenue by region", "s.name"))
        assertEquals(listOf(token(page, "--data-blue"), "#4C6FFF", token(page, "--data-orange")), page.seriesOption("Revenue by region", "s.itemStyle.color"))
        assertEquals(listOf("Americas", "Asia", "Europe"), page.legend("Revenue by region"))
        assertEquals(listOf(72, 72, 72), page.seriesOption("Revenue by region", "s.data.length"))
        // Nulls stay gaps: hours 30–36, 39 and 41 of Asia; the lone point at hour 40 gets a mark of its own.
        assertEquals(listOf<Any?>(0, 9, 0), page.seriesOption("Revenue by region", "s.data.filter(point => point[1] === null).length"))
        assertEquals(listOf<Any?>(1, 40), page.list("Revenue by region", "(data => [data.filter(p => p[1] !== null).length, data.findIndex(p => p[1] !== null)])(chart.getOption().series.find(s => !s.name).data)"))
        assertEquals(1.5, (page.seriesOption("Revenue by region", "s.lineStyle.width")[0] as Number).toDouble())
        assertEquals(listOf(null, null, null), page.seriesOption("Revenue by region", "s.areaStyle || null"))

        // Axis captions, legend on top (before the plot), compact currency ticks, the full format in the tooltip, highest value first.
        val revenue = page.panel("Revenue by region")
        assertThat(revenue.getByText("Revenue per hour")).isVisible()
        assertThat(revenue.getByText("Hour", Locator.GetByTextOptions().setExact(true))).isVisible()
        assertTrue(revenue.getByRole(AriaRole.LIST).boundingBox()!!.y < page.chart("Revenue by region").boundingBox()!!.y)
        assertEquals(listOf("$0", "$500", "$1K", "$1.5K", "$2K", "$2.5K", "$3K"), page.axisLabels("Revenue by region", "yAxis"))
        assertEquals(listOf("Asia $2,181.90", "Europe $1,853.42", "Americas $1,200.00"), page.tooltipAt("Revenue by region", 0).drop(1))
        assertEquals("Asia –", page.tooltipAt("Revenue by region", 30).last())

        // For assistive technology: an image named after the panel, described by its description, series and range.
        assertThat(page.chart("Revenue by region")).hasAccessibleName("Line chart: Revenue by region")
        assertThat(page.chart("Revenue by region")).hasAccessibleDescription(Pattern.compile("^Hourly revenue of the three sales regions\\. Series: Americas, Asia, Europe\\. X axis from Mar 1, 2026, .* to Mar 4, 2026, .*\\.$"))

        // Stacked bars on a date axis, legend on the right; the card lists the stack from the top.
        assertEquals(listOf("bar", "bar", "bar"), page.seriesOption("Signups by plan", "s.type"))
        assertEquals(listOf("bar_left", "bar_left", "bar_left"), page.seriesOption("Signups by plan", "s.stack"))
        assertEquals(listOf("--data-blue", "--data-orange", "--data-green").map { token(page, it) }, page.seriesOption("Signups by plan", "s.itemStyle.color"))
        assertEquals(listOf("Jan 1, 2026", "Pro 29", "Free 10", "Enterprise 31"), page.tooltipAt("Signups by plan", 0))
        val signups = page.panel("Signups by plan")
        assertTrue(signups.getByRole(AriaRole.LIST).boundingBox()!!.x > page.chart("Signups by plan").boundingBox()!!.x)
        assertThat(page.chart("Signups by plan")).hasAccessibleName("Bar chart: Signups by plan")

        // Wide form: one series per y column, named by `labels`; stacked lines are areas. Legend below / on the left.
        assertEquals(listOf("Organic", "Paid search"), page.seriesOption("Traffic", "s.name"))
        assertEquals(listOf(token(page, "--data-blue"), token(page, "--data-teal")), page.seriesOption("Traffic", "s.itemStyle.color"))
        assertEquals(listOf(true, true), page.seriesOption("Traffic", "s.stack === 'line_left' && s.areaStyle.opacity < 0.3"))
        assertTrue(page.panel("Traffic").getByRole(AriaRole.LIST).boundingBox()!!.y > page.chart("Traffic").boundingBox()!!.y)
        assertEquals(listOf("organic", "paid"), page.legend("Traffic, not stacked"))
        // `smooth` is a per-panel setting, off by default.
        assertEquals(listOf<Any?>(true, true), page.seriesOption("Traffic, not stacked", "s.smooth"))
        assertEquals(listOf<Any?>(false, false), page.seriesOption("Traffic", "s.smooth"))
        assertTrue(page.panel("Traffic, not stacked").getByRole(AriaRole.LIST).boundingBox()!!.x < page.chart("Traffic, not stacked").boundingBox()!!.x)
        assertEquals(listOf("0", "50K", "100K", "150K", "200K", "250K"), page.axisLabels("Traffic, not stacked", "yAxis"))
        // Six months: one tick per month between the two ends of the axis, which ECharts does not label.
        assertEquals(listOf("Feb", "Mar", "Apr", "May", "Jun"), page.axisLabels("Traffic", "xAxis").drop(1).dropLast(1))
    }

    @Test
    fun `legend - the first click shows a series alone, an Alt-click hides one alone, more clicks add or remove, none selected shows all, and the axis, the stack and the tooltip follow`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createChartsLab())
        fun Page.awaitSeries(title: String, vararg names: String) = waitForCondition { seriesOption(title, "s.name") == names.toList() }
        fun Page.yMax(title: String) = (inChart(title, "chart.getModel().getComponent('yAxis').axis.scale.getExtent()[1]") as Number).toDouble()
        fun Locator.entry(name: String) = getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName(name))

        // Lines: Europe alone, then with Americas; without Asia, the highest series, the y axis ends lower.
        val revenue = page.panel("Revenue by region")
        val asia = revenue.entry("Asia")
        val withAsia = page.yMax("Revenue by region")
        assertThat(asia).hasAttribute("aria-pressed", "true")
        // Hovering an entry says what a click on it does.
        fun hint() = revenue.getByRole(AriaRole.TOOLTIP)
        asia.hover()
        assertThat(hint()).hasText(Pattern.compile("Click: show only this\\s*(Alt|Option)-click: hide only this"))
        assertThat(asia).hasAccessibleDescription(Pattern.compile("Click: show only this"))
        revenue.entry("Europe").click()
        page.awaitSeries("Revenue by region", "Europe")
        assertThat(hint()).hasText("Click: show all again")
        asia.hover()
        assertThat(hint()).hasText("Click: show this too")
        revenue.entry("Americas").click()
        assertThat(asia).hasAttribute("aria-pressed", "false")
        assertThat(asia).hasCSS("opacity", "0.4")
        page.awaitSeries("Revenue by region", "Americas", "Europe")
        assertThat(hint()).hasText("Click: hide this")
        assertEquals(listOf("Americas", "Asia", "Europe"), page.legend("Revenue by region"))
        assertTrue(page.yMax("Revenue by region") < withAsia, "the y axis rescales")
        assertEquals(listOf("Europe $1,853.42", "Americas $1,200.00"), page.tooltipAt("Revenue by region", 0).drop(1))
        assertThat(page.chart("Revenue by region")).hasAccessibleDescription(Pattern.compile("Series: Americas, Europe\\."))
        // Colors stay with their series.
        assertEquals(listOf(token(page, "--data-blue"), token(page, "--data-orange")), page.seriesOption("Revenue by region", "s.itemStyle.color"))

        // The entries are buttons: Space and Enter toggle the focused one. The other panels are untouched.
        asia.focus()
        page.keyboard().press("Space")
        assertThat(asia).hasAttribute("aria-pressed", "true")
        page.awaitSeries("Revenue by region", "Americas", "Asia", "Europe")
        assertEquals(withAsia, page.yMax("Revenue by region"))
        page.keyboard().press("Enter")
        page.awaitSeries("Revenue by region", "Asia")
        assertEquals(3, page.seriesOption("Signups by plan", "s.name").size)

        // Stacked bars: the stack is that of the series shown, and so is the card.
        val stacked = page.yMax("Signups by plan")
        for (name in listOf("Pro", "Free")) page.panel("Signups by plan").entry(name).click()
        page.waitForCondition { page.seriesOption("Signups by plan", "s.name").size == 2 }
        assertEquals(listOf("Jan 1, 2026", "Pro 29", "Free 10"), page.tooltipAt("Signups by plan", 0))
        assertTrue(page.yMax("Signups by plan") < stacked)
        // Stacked areas in wide form: one alone, and removing the last selected one brings all back.
        val traffic = page.panel("Traffic")
        traffic.entry("Organic").click()
        page.awaitSeries("Traffic", "Organic")
        traffic.entry("Organic").click()
        page.awaitSeries("Traffic", "Organic", "Paid search")
        assertThat(traffic.entry("Paid search")).hasAttribute("aria-pressed", "true")
        traffic.entry("Paid search").click()
        page.awaitSeries("Traffic", "Paid search")

        // Not in the URL, and gone with a reload.
        assertThat(page).hasURL(Pattern.compile("/d/[^?]+$"))
        page.reload()
        page.awaitSeries("Revenue by region", "Americas", "Asia", "Europe")
        assertThat(asia).hasAttribute("aria-pressed", "true")

        // Alt-click hides one alone; Alt from the keyboard too; then clicks add or remove as before.
        asia.click(Locator.ClickOptions().setModifiers(listOf(KeyboardModifier.ALT)))
        page.awaitSeries("Revenue by region", "Americas", "Europe")
        assertThat(asia).hasAttribute("aria-pressed", "false")
        revenue.entry("Europe").focus()
        page.keyboard().press("Alt+Enter")
        page.awaitSeries("Revenue by region", "Americas")
        page.keyboard().press("Alt+Space")
        page.awaitSeries("Revenue by region", "Americas", "Europe")
        page.keyboard().press("Alt+Space")
        page.awaitSeries("Revenue by region", "Americas")
        asia.click()
        page.awaitSeries("Revenue by region", "Americas", "Asia")
        for (name in listOf("Asia", "Americas")) revenue.entry(name).click()
        page.awaitSeries("Revenue by region", "Americas", "Asia", "Europe")
    }

    @Test
    fun `categories - bars, axis bounds, hidden legend, currency and percent in English and Italian, numbers without grouping`() {
        setUpAdmin()
        val lab = createChartsLab()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(lab)
        page.tab("Categories").click()

        assertEquals(listOf("France", "Germany", "Italy"), page.list("Accounts by country", "chart.getOption().xAxis[0].data"))
        assertEquals(listOf<Any?>("category", 0, 20), page.list("Accounts by country", "[chart.getOption().xAxis[0].type, chart.getOption().yAxis[0].min, chart.getOption().yAxis[0].max]"))
        assertEquals("20", page.axisLabels("Accounts by country", "yAxis").last())
        assertEquals(listOf<Any?>(10, 10, 10), page.list("Accounts by country", "chart.getOption().series[0].data"))
        assertThat(page.panel("Accounts by country").getByRole(AriaRole.LIST)).hasCount(0)
        // One series has its legend too, unless it is turned off; side-by-side bars are not stacked.
        assertThat(page.panel("MRR by country").getByRole(AriaRole.LIST)).hasCount(1)
        assertEquals(listOf("MRR"), page.legend("MRR by country"))
        assertEquals(listOf(null, null, null), page.seriesOption("Signups, side by side", "s.stack || null"))

        // Level labels leave out those that would overlap; turned ones are all shown (contract 02 §5.1).
        assertEquals(listOf<Any?>(0, true), page.list("Accounts by country", "(l => [l.rotate, l.hideOverlap])(chart.getOption().xAxis[0].axisLabel)"))
        assertEquals(listOf<Any?>(45, 0, false), page.list("MRR by country", "(l => [l.rotate, l.interval, l.hideOverlap])(chart.getOption().xAxis[0].axisLabel)"))
        assertEquals(listOf("France", "Germany", "Italy"), page.axisLabels("MRR by country", "xAxis"))
        assertEquals("€60M", page.axisLabels("MRR by country", "yAxis").last())
        assertEquals(listOf("France", "MRR €44,750,625"), page.tooltipAt("MRR by country", 0))
        assertEquals("25%", page.axisLabels("Churn by country", "yAxis").last())
        assertEquals(listOf("Germany", "churn 20.5%"), page.tooltipAt("Churn by country", 1))
        assertThat(page.panel("Churn by country").getByText("Churn", Locator.GetByTextOptions().setExact(true))).isVisible()
        assertEquals(listOf("2024", "2,013"), page.panel("Accounts by year").cells(0))

        send("PUT", "/api/me/preferences", """{"language":"it"}""", 200, sessionOf(ADMIN_EMAIL))
        page.reload()
        page.tab("Categories").click()
        assertTrue(Pattern.matches("60.Mln.€", page.axisLabels("MRR by country", "yAxis").last()), page.axisLabels("MRR by country", "yAxis").last())
        assertTrue(Pattern.matches("MRR 44\\.750\\.625.€", page.tooltipAt("MRR by country", 0)[1]))
        assertEquals(listOf("Germany", "churn 20,5%"), page.tooltipAt("Churn by country", 1))
        assertThat(page.chart("MRR by country")).hasAccessibleName("Grafico a barre: MRR by country")
        page.tab("Main").click()
        assertEquals(listOf("1 gen 2026", "Pro 29", "Free 10", "Enterprise 31"), page.tooltipAt("Signups by plan", 0))
        assertTrue("2 mar" in page.axisLabels("Revenue by region", "xAxis"), page.axisLabels("Revenue by region", "xAxis").toString())
    }

    @Test
    fun `two axes - bars under a line on its own right axis, marked in the legend and the tooltip, gone with its series, and stacks per type`() {
        setUpAdmin()
        val lab = createChartsLab()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(lab)
        page.tab("Two axes").click()

        val title = "MRR and accounts"
        // Bars first, so the line is drawn over them; each on the axis of its side.
        assertEquals(listOf("bar", "line"), page.seriesOption(title, "s.type"))
        assertEquals(listOf<Any?>(0, 1), page.seriesOption(title, "s.yAxisIndex"))
        assertEquals(
            listOf<Any?>("left", "right", true, false, true, 0),
            page.list(title, "(a => [a[0].position, a[1].position, a[0].splitLine.show !== false, a[1].splitLine.show, a[1].alignTicks, a[1].min])(chart.getOption().yAxis)"),
        )
        assertEquals("€60M", page.axisLabels(title, "yAxis").last())
        // The line on the right is marked, for the eye and for a screen reader.
        assertThat(page.panel(title).getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("accounts on the right axis").setExact(true))).isVisible()
        assertThat(page.panel(title).getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("MRR").setExact(true))).isVisible()
        assertThat(page.panel(title).locator("[data-right-axis]")).hasCount(1)
        // The captions of both axes; each measures one series, whose colour is a dot before it.
        val captions = page.panel(title).locator("p:has(> span.truncate)")
        assertThat(captions).hasText(arrayOf("Revenue", "Accounts"))
        assertThat(captions.locator("span.rounded-full")).hasCount(2)
        // The tooltip: the left axis first, each value in its own axis's format.
        assertEquals(listOf("France", "MRR €44,750,625", "accounts → on the right axis 10"), page.tooltipAt(title, 0))

        // Showing the bars alone takes the right axis and its caption away.
        page.panel(title).getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("MRR").setExact(true)).click()
        page.waitForCondition { page.list(title, "chart.getOption().yAxis").size == 1 }
        assertThat(captions).hasText(arrayOf("Revenue"))
        page.panel(title).getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("MRR").setExact(true)).click()
        page.waitForCondition { page.list(title, "chart.getOption().yAxis").size == 2 }

        // A stack holds one type on one axis: the bars and the areas are two stacks; one axis, nothing marked.
        assertEquals(listOf("bar", "line"), page.seriesOption("Traffic, mixed", "s.type"))
        assertEquals(listOf("bar_left", "line_left"), page.seriesOption("Traffic, mixed", "s.stack"))
        assertEquals(1, page.list("Traffic, mixed", "chart.getOption().yAxis").size)
        assertThat(page.panel("Traffic, mixed").locator("[data-right-axis]")).hasCount(0)

        // Stacked per column: the two bars in a stack, the two lines on their own, not added up.
        assertEquals(listOf<Any?>("bar:bar_left", "bar:bar_left", "line:", "line:"), page.seriesOption("Traffic, bars stacked", "s.type + ':' + (s.stack || '')"))
        assertEquals(listOf<Any?>(null, null, null, null), page.seriesOption("Traffic, bars stacked", "s.areaStyle || null"))
    }

    @Test
    fun `two axes with a series column - a trace per column and value, colours and the legend per value, the tooltip grouped by value`() {
        setUpAdmin()
        val lab = createChartsLab()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(lab)
        page.tab("Two axes").click()

        val title = "Orders and Margin by supplier"
        // Bars first and stacked on the right axis, the lines over them on the left, not stacked.
        assertEquals(listOf<Any?>("bar:bar_right:1", "bar:bar_right:1", "line::0", "line::0"), page.seriesOption(title, "s.type + ':' + (s.stack || '') + ':' + s.yAxisIndex"))
        assertEquals(listOf<Any?>("Alpha", "Sigma", "Alpha", "Sigma"), page.seriesOption(title, "s.name"))
        // A value's colour is the same for its bar and its line.
        val colors = page.seriesOption(title, "s.itemStyle.color")
        assertEquals(colors[0], colors[2])
        assertEquals(colors[1], colors[3])
        // One legend entry per value, on neither axis alone.
        assertEquals(listOf("Alpha", "Sigma"), page.legend(title))
        assertThat(page.panel(title).locator("[data-right-axis]")).hasCount(0)
        // The tooltip: each value, then its columns in the order of y, each in its axis's format.
        assertEquals(
            listOf("W1", "Alpha", "Orders sold → on the right axis 120", "margin €1,540", "Sigma", "Orders sold → on the right axis 80", "margin €910"),
            page.tooltipAt(title, 0),
        )

        // A value's entry shows and hides its bar and its line together.
        page.panel(title).getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Alpha").setExact(true)).click()
        page.waitForCondition { page.seriesOption(title, "s.name") == listOf<Any?>("Alpha", "Alpha") }
        assertEquals(listOf<Any?>("bar", "line"), page.seriesOption(title, "s.type"))

        // One value: each axis measures one series, both in the value's colour, so the captions have no dot.
        val one = page.panel("Orders and Margin of one supplier")
        assertThat(one.locator("p:has(> span.truncate)")).hasText(arrayOf("Margin", "Orders"))
        assertThat(one.locator("p:has(> span.truncate) span.rounded-full")).hasCount(0)
    }

    @Test
    fun `result-shape problems name their columns, and an empty result is the empty state`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createChartsLab())
        page.tab("Problems").click()

        val missing = page.panel("Missing columns")
        assertThat(missing).containsText("The chart cannot be drawn")
        assertThat(missing).containsText("x: The query result has no column \"nation\".")
        assertThat(missing).containsText("y[1]: The query result has no column \"profit\".")
        assertThat(page.panel("Text as y")).containsText("y[0]: The column \"country\" is string, not a number.")
        assertThat(page.panel("Nothing to draw")).containsText("No data")
        assertThat(page.panel("Text as time")).containsText("time: The column \"service\" is string, not a date or a time.")
        assertThat(page.getByRole(AriaRole.IMG)).hasCount(0)
    }

    @Test
    fun `the time axis and the tooltip follow the preference time zone, not the browser's`() {
        setUpAdmin()
        val lab = createChartsLab()
        send("PUT", "/api/me/preferences", """{"timezone":"Asia/Tokyo"}""", 200, sessionOf(ADMIN_EMAIL))
        val page = loggedIn(ADMIN_EMAIL, timezoneId = "America/New_York")
        page.openDashboard(lab)

        // 2026-03-01 00:00 UTC is 09:00 in Tokyo (and 19:00 of the day before in New York).
        assertTrue(Pattern.matches("Mar 1, 2026, 9:00.AM", page.tooltipAt("Revenue by region", 0)[0]))
        // Ticks fall on Tokyo's clock: days at its midnights, which are 15:00 UTC.
        val ticks = page.list("Revenue by region", "chart.getModel().getComponent('xAxis').axis.getViewLabels().map(label => [label.formattedLabel, label.tick.value])")
            .map { it as List<*> }.associate { it[0].toString().plain() to (it[1] as Number).toLong() }
        assertEquals(setOf("Mar 2", "Mar 3", "Mar 4"), ticks.keys.filter { it.startsWith("Mar") }.toSet())
        // The axis holds Tokyo's wall clock written as UTC; hour 15 of the data is that midnight.
        val midnight = java.time.LocalDate.of(2026, 3, 2).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(midnight, ticks.getValue("Mar 2"))
        assertEquals(midnight, (page.inChart("Revenue by region", "chart.getOption().series[0].data[15][0]") as Number).toLong())
        assertTrue(ticks.keys.any { Pattern.matches("12:00.PM", it) }, ticks.keys.toString())
        // Calendar dates have no zone: they are not moved.
        assertEquals("Jan 1, 2026", page.tooltipAt("Signups by plan", 0)[0])
    }

    @Test
    fun `charts follow the theme live, the size of their panel and the pixel ratio, and respect reduced motion`() {
        setUpAdmin()
        val lab = createChartsLab()
        val page = loggedIn(ADMIN_EMAIL, width = 1440, deviceScaleFactor = 2.0)
        page.openDashboard(lab)

        val lightBlue = token(page, "--data-blue")
        assertEquals(lightBlue, page.seriesOption("Traffic", "s.itemStyle.color")[0])
        assertEquals(true, page.inChart("Traffic", "chart.getOption().animation"))
        page.emulateMedia(Page.EmulateMediaOptions().setColorScheme(ColorScheme.DARK))
        assertThat(page.locator("html")).hasAttribute("data-theme", "dark")
        val darkBlue = token(page, "--data-blue")
        assertTrue(lightBlue != darkBlue)
        page.waitForFunction("color => document.querySelector('[data-chart]').chart.getOption().series[0].itemStyle.color === color", darkBlue)
        assertEquals(token(page, "--chart-grid"), page.inChart("Traffic", "chart.getOption().yAxis[0].splitLine.lineStyle.color"))

        // The canvas has the size of its element, at two device pixels per CSS pixel; collapsing the sidebar widens both.
        fun widths() = page.list("Traffic", "[element.clientWidth, chart.getWidth(), element.querySelector('canvas').width]").map { (it as Number).toInt() }
        val before = widths()
        assertEquals(listOf(before[0], before[0], before[0] * 2), before)
        page.button("Collapse sidebar").click()
        page.waitForFunction("width => document.querySelector('[data-chart]').chart.getWidth() > width", before[0])
        val after = widths()
        assertEquals(listOf(after[0], after[0], after[0] * 2), after)

        val calm = loggedIn(ADMIN_EMAIL)
        calm.emulateMedia(Page.EmulateMediaOptions().setReducedMotion(ReducedMotion.REDUCE))
        calm.openDashboard(lab)
        assertEquals(false, calm.inChart("Traffic", "chart.getOption().animation"))
    }

    @Test
    fun `at 390 px charts fit their panel, legends move below the plot and time ticks thin out`() {
        setUpAdmin()
        val lab = createChartsLab()
        val page = loggedIn(ADMIN_EMAIL, width = 390)
        page.openDashboard(lab)

        for (title in listOf("Revenue by region", "Signups by plan", "Traffic", "Traffic, not stacked")) {
            val panel = page.panel(title).boundingBox()!!
            val chart = page.chart(title).boundingBox()!!
            assertTrue(chart.x >= panel.x && chart.x + chart.width <= panel.x + panel.width, title)
            assertEquals(chart.width.toInt(), (page.inChart(title, "chart.getWidth()") as Number).toInt(), title)
            // Every axis label lies inside the canvas.
            assertEquals(true, page.inChart(title, "chart.getZr().storage.getDisplayList().filter(shape => shape.type === 'text' || shape.type === 'tspan').every(text => { const box = text.getBoundingRect().clone(); box.applyTransform(text.getComputedTransform()); return box.x >= 0 && box.x + box.width <= chart.getWidth() + 0.5 })"), title)
        }
        assertTrue(page.panel("Signups by plan").getByRole(AriaRole.LIST).boundingBox()!!.y > page.chart("Signups by plan").boundingBox()!!.y)
        // The first tick is the start of the axis, which ECharts does not label.
        assertEquals(listOf("Mar 2", "Mar 3", "Mar 4"), page.axisLabels("Revenue by region", "xAxis").drop(1))
        assertEquals(0, page.evaluate("document.documentElement.scrollWidth - document.documentElement.clientWidth"))
    }

    @Test
    fun `a tooltip card taller than its panel is shown whole, past the panel and inside the window`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createChartsLab())
        page.tab("Many series").click()

        val panel = page.panel("Twenty regions").boundingBox()!!
        val window = page.viewportSize()!!
        val (rows, card) = page.withTooltip("Twenty regions", 12) { it.locator("> div:not([data-hint])").count() to it.boundingBox()!! }
        assertEquals(21, rows)
        assertTrue(card.height > panel.height, "the card is taller than the panel")
        assertTrue(card.y >= 0 && card.y + card.height <= window.height, "the card is inside the window")
        assertTrue(card.x >= 0 && card.x + card.width <= window.width, "the card is inside the window")
    }

    @Test
    fun `a legend beside the plot taller than its panel starts at its first entry and scrolls to its last`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL, width = 1440)
        page.openDashboard(createChartsLab())
        page.tab("Many series").click()

        val list = page.panel("Twenty regions").getByRole(AriaRole.LIST)
        val entries = list.getByRole(AriaRole.BUTTON)
        assertThat(entries).hasCount(20)
        assertTrue(list.evaluate("list => list.scrollHeight > list.clientHeight") as Boolean, "the legend overflows")
        assertTrue(entries.first().boundingBox()!!.y >= list.boundingBox()!!.y, "the first entry is not above the list")
        list.evaluate("list => list.scrollTop = list.scrollHeight")
        val last = entries.last().boundingBox()!!
        val box = list.boundingBox()!!
        assertTrue(last.y + last.height <= box.y + box.height + 0.5, "the last entry is reached by scrolling")
    }

    @Test
    fun `switching tabs disposes the charts that leave and creates the ones that arrive`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createChartsLab())
        page.chart("Traffic").locator("canvas").waitFor()
        assertThat(page.locator("[_echarts_instance_]")).hasCount(4)
        page.evaluate("() => { window.leftCharts = [...document.querySelectorAll('[data-chart]')].map(element => element.chart) }")

        page.tab("Categories").click()
        page.chart("Churn by country").locator("canvas").waitFor()
        assertThat(page.locator("[_echarts_instance_]")).hasCount(4)
        assertEquals(listOf(true, true, true, true), page.evaluate("window.leftCharts.map(chart => chart.isDisposed())"))

        repeat(3) {
            page.tab("Main").click()
            page.chart("Traffic").locator("canvas").waitFor()
            page.tab("Categories").click()
            page.chart("Churn by country").locator("canvas").waitFor()
        }
        assertThat(page.locator("[_echarts_instance_]")).hasCount(4)
        assertThat(page.locator("canvas")).hasCount(4)
    }

    @Test
    fun `on a touch screen a finger held still shows the tooltip, moves it along the axis and closes it when lifted, and a tap or a scroll shows none`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL, width = 390, touch = true)
        page.openDashboard(createChartsLab())
        val title = "Revenue by region"
        page.chart(title).locator("canvas").waitFor()
        val box = page.chart(title).boundingBox()!!
        val y = box.y + box.height / 2
        val card = page.locator("[data-chart-tooltip]:visible")
        val browser = page.context().newCDPSession(page)
        fun finger(type: String, x: Double? = null, y: Double? = null) {
            val points = JsonArray().apply { if (x != null && y != null) add(JsonObject().apply { addProperty("x", x); addProperty("y", y) }) }
            browser.send("Input.dispatchTouchEvent", JsonObject().apply { addProperty("type", type); add("touchPoints", points) })
        }

        // A tap: nothing, then or later.
        finger("touchStart", box.x + box.width * 0.3, y)
        finger("touchEnd")
        page.waitForTimeout(700.0)
        assertThat(card).hasCount(0)

        // Held still: the card of the position under the finger, which follows the finger and goes with it.
        finger("touchStart", box.x + box.width * 0.3, y)
        page.waitForTimeout(200.0)
        assertThat(card).hasCount(0)
        assertThat(card).hasCount(1)
        val first = card.locator("> div").first().innerText()
        finger("touchMove", box.x + box.width * 0.5, y)
        finger("touchMove", box.x + box.width * 0.7, y)
        page.waitForCondition { card.count() == 1 && card.locator("> div").first().innerText() != first }
        assertEquals(box.y, page.chart(title).boundingBox()!!.y)
        finger("touchEnd")
        assertThat(card).hasCount(0)

        // A finger that scrolls the page from the chart: the page moves and no card comes up.
        finger("touchStart", box.x + box.width * 0.3, y)
        for (step in 1..8) finger("touchMove", box.x + box.width * 0.3, y - step * 20)
        page.waitForTimeout(700.0)
        assertTrue(page.chart(title).boundingBox()!!.y < box.y - 50, "the page scrolled")
        assertThat(card).hasCount(0)
        finger("touchEnd")
    }

    /** Where the x value [value] of the chart of [title] is on the page, halfway down its plot. */
    private fun Page.pointAt(title: String, value: Long): Pair<Double, Double> {
        val box = chart(title).boundingBox()!!
        val x = (inChart(title, "chart.convertToPixel({ xAxisIndex: 0 }, $value)") as Number).toDouble()
        return box.x + x to box.y + box.height / 2
    }

    private fun Page.drag(from: Pair<Double, Double>, to: Pair<Double, Double>, beforeUp: () -> Unit = {}) {
        mouse().move(from.first, from.second)
        mouse().down()
        mouse().move((from.first + to.first) / 2, to.second)
        mouse().move(to.first, to.second)
        beforeUp()
        mouse().up()
    }

    private fun wallClock(year: Int, month: Int, day: Int, hour: Int) =
        java.time.LocalDateTime.of(year, month, day, hour, 0).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()

    @Test
    fun `dragging across a time axis sets the dashboard range, back undoes it, and a category axis cannot be dragged`() {
        setUpAdmin()
        val lab = createChartsLab()
        send("PUT", "/api/me/preferences", """{"timezone":"Asia/Tokyo"}""", 200, sessionOf(ADMIN_EMAIL))
        val page = loggedIn(ADMIN_EMAIL, timezoneId = "Asia/Tokyo")
        page.openDashboard(lab)
        val opened = page.url()
        assertEquals(listOf("Drag across the chart to narrow the range."), page.tooltipHintAt("Revenue by region", 0))

        // Calendar dates: the band while dragging, then whole days from Tokyo's midnight — the 3rd to the end of the 6th.
        val band = page.chart("Signups by plan").locator("[data-zoom-band]")
        page.drag(page.pointAt("Signups by plan", wallClock(2026, 1, 3, 12)), page.pointAt("Signups by plan", wallClock(2026, 1, 6, 12))) {
            assertThat(band).isVisible()
        }
        assertThat(band).hasCount(0)
        page.waitForURL(Pattern.compile(".*[?&]from=2026-01-02T15:00:00Z&to=2026-01-06T15:00:00Z$"))
        assertThat(page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(Pattern.compile("^Last 7 days")))).hasCount(0)

        // A zoom is a history entry of its own.
        page.goBack()
        page.waitForURL(opened)
        assertThat(page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName(Pattern.compile("^Last 7 days")))).isVisible()

        // Escape cancels, and so does a drag of a few pixels.
        page.drag(page.pointAt("Signups by plan", wallClock(2026, 1, 3, 12)), page.pointAt("Signups by plan", wallClock(2026, 1, 9, 12))) {
            page.keyboard().press("Escape")
            assertThat(band).hasCount(0)
        }
        val start = page.pointAt("Signups by plan", wallClock(2026, 1, 3, 12))
        page.drag(start, start.first + 4 to start.second)
        assertEquals(opened, page.url())

        // A time of day: where the pointer was, to the second, and no further than the last point however far the drag goes.
        val beyond = page.chart("Revenue by region").boundingBox()!!.let { it.x + it.width - 1 }
        val from = page.pointAt("Revenue by region", wallClock(2026, 3, 2, 0))
        page.drag(from, beyond to from.second)
        page.waitForURL(Pattern.compile(".*[?&]from=.*"))
        val query = java.net.URI(page.url()).query.split("&").associate { it.substringBefore("=") to it.substringAfter("=") }
        // Tokyo's midnight of the 2nd is 15:00 UTC of the 1st; the last point is 71 hours after the first.
        val zoomedFrom = java.time.Instant.parse(query.getValue("from"))
        assertTrue(kotlin.math.abs(zoomedFrom.epochSecond - java.time.Instant.parse("2026-03-01T15:00:00Z").epochSecond) <= 60, zoomedFrom.toString())
        assertEquals(0, zoomedFrom.nano)
        assertEquals("2026-03-03T23:00:00Z", query["to"])

        // Categories have no range to set: no hint, no drag.
        page.goBack()
        page.waitForURL(opened)
        page.tab("Categories").click()
        assertEquals(emptyList(), page.tooltipHintAt("Accounts by country", 0))
        val categories = page.url()
        val box = page.chart("Accounts by country").boundingBox()!!
        page.drag(box.x + box.width * 0.2 to box.y + box.height / 2, box.x + box.width * 0.8 to box.y + box.height / 2)
        assertThat(page.chart("Accounts by country").locator("[data-zoom-band]")).hasCount(0)
        assertEquals(categories, page.url())
    }

    @Test
    fun `the time the pointer is on in one chart is marked on the other time-axis charts that span it`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        // Tall enough for both rows of charts: a pointer only hovers what is on screen.
        page.setViewportSize(1280, 1100)
        page.openDashboard(createChartsLab())
        fun line(title: String) = page.chart(title).locator("[data-cursor-line]")
        listOf("Revenue by region", "Signups by plan", "Traffic, not stacked").forEach { page.chart(it).locator("canvas").waitFor() }

        // Traffic, daily from January 1st: the pointer on January 3rd.
        val (x, y) = page.pointAt("Traffic", wallClock(2026, 1, 3, 0))
        page.mouse().move(x, y)
        // The same day on the calendar axis of the bars, and on the other traffic chart, over their plot areas.
        assertThat(line("Signups by plan")).hasCount(1)
        val bars = page.chart("Signups by plan").boundingBox()!!
        val marked = line("Signups by plan").boundingBox()!!
        assertTrue(kotlin.math.abs(marked.x - page.pointAt("Signups by plan", wallClock(2026, 1, 3, 0)).first) <= 2, "${marked.x}")
        assertTrue(marked.height > 0 && marked.y >= bars.y && marked.y + marked.height <= bars.y + bars.height)
        assertThat(line("Traffic, not stacked")).hasCount(1)
        // Drawn over the canvas, not under it.
        assertEquals(true, page.chart("Signups by plan").evaluate(
            "e => !!(e.querySelector('canvas').compareDocumentPosition(e.querySelector('[data-cursor-line]')) & Node.DOCUMENT_POSITION_FOLLOWING)",
        ))
        // March is not on the revenue chart's axis, and the hovered chart draws its own pointer.
        assertThat(line("Revenue by region")).hasCount(0)
        assertThat(line("Traffic")).hasCount(0)

        // Leaving the chart takes the lines away, and only them: every chart keeps its canvas, however often it happens.
        page.mouse().move(1.0, 1.0)
        assertThat(page.locator("[data-cursor-line]")).hasCount(0)
        repeat(2) {
            page.mouse().move(x, y)
            assertThat(line("Signups by plan")).hasCount(1)
            page.mouse().move(1.0, 1.0)
            assertThat(line("Signups by plan")).hasCount(0)
        }
        listOf("Revenue by region", "Signups by plan", "Traffic", "Traffic, not stacked").forEach {
            assertThat(page.chart(it).locator("canvas")).hasCount(1)
        }
    }

    @Test
    fun `a panel with its own time range runs with it whatever the picker says, shows a chip and cannot be dragged`() {
        setUpAdmin()
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        // Two points, at {{from}} and at {{to}}: the axis spans the range the query ran with.
        val sql = "SELECT {{from}} AS t, 1::float8 AS v UNION ALL SELECT {{to}}, 2::float8"
        fun panel(id: String, title: String, x: Int, timeRange: String) =
            """{ "id": "$id", "title": "$title", "layout": { "x": $x, "y": 0, "w": 6, "h": 7 },
                 "query": { "connection": "$warehouse", "sql": "$sql"$timeRange }, "view": { "type": "line", "x": "t", "y": ["v"] } }"""
        val id = createDashboard(
            """{ "schema": 1, "title": "Own ranges", "time": { "default": { "last": "7d" } }, "tabs": [ { "id": "main", "title": "Main", "panels": [
                 ${panel("follows", "Follows", 0, "")}, ${panel("own", "Own", 6, """, "time_range": { "last": "24h" }""")} ] } ] }""",
        )
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(id)
        fun hours(title: String) = (inChartSpan(page, title) / 3_600_000.0).let { kotlin.math.round(it).toInt() }

        val chip = page.panel("Own").getByText("24 hours", Locator.GetByTextOptions().setExact(true))
        assertThat(chip).isVisible()
        // Right after the title, not at the far end of the row with the buttons that show on hover.
        val title = page.panel("Own").getByRole(AriaRole.HEADING).boundingBox()!!
        assertTrue(chip.boundingBox()!!.x - (title.x + title.width) < 16, "${chip.boundingBox()!!.x} after ${title.x + title.width}")
        assertThat(page.panel("Follows").getByText("24 hours")).hasCount(0)
        page.waitForCondition { hours("Own") == 24 && hours("Follows") == 7 * 24 }
        chip.hover()
        assertThat(page.getByRole(AriaRole.TOOLTIP).filter(Locator.FilterOptions().setHasText("This panel has its own time range"))).isVisible()

        // The picker moves the other panel only.
        page.navigate(page.url() + "?last=3d")
        assertThat(chip).isVisible()
        page.waitForCondition { hours("Own") == 24 && hours("Follows") == 3 * 24 }

        // No drag: the dashboard's range does not reach this panel.
        assertEquals(emptyList(), page.tooltipHintAt("Own", 0))
        val opened = page.url()
        val box = page.chart("Own").boundingBox()!!
        page.drag(box.x + box.width * 0.3 to box.y + box.height / 2, box.x + box.width * 0.7 to box.y + box.height / 2)
        assertThat(page.chart("Own").locator("[data-zoom-band]")).hasCount(0)
        assertEquals(opened, page.url())
    }

    @Test
    fun `a time axis spans the range its query ran with, widened to the points outside it, when the query names it`() {
        setUpAdmin()
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        fun panel(id: String, title: String, x: Int, y: Int, type: String, sql: String) =
            """{ "id": "$id", "title": "$title", "layout": { "x": $x, "y": $y, "w": 4, "h": 7 },
                 "query": { "connection": "$warehouse", "sql": "$sql" }, "view": { "type": "$type", "x": "t", "y": ["v"] } }"""
        val twoBars = "SELECT t, v FROM (VALUES ({{to}}::timestamptz - interval '40 minutes', 1::float8), " +
            "({{to}}::timestamptz - interval '20 minutes', 2::float8)) AS p(t, v) WHERE t >= {{from}}"
        val id = createDashboard(
            """{ "schema": 1, "title": "Few points", "time": { "default": { "last": "6h" } }, "tabs": [ { "id": "main", "title": "Main", "panels": [
                 ${panel("bars", "Two bars", 0, 0, "bar", twoBars)},
                 ${panel("one", "One point", 4, 0, "line", "SELECT {{to}}::timestamptz - interval '1 hour' AS t, 1::float8 AS v WHERE {{from}}::timestamptz < {{to}}")},
                 ${panel("before", "A day before", 8, 0, "line", "SELECT {{from}}::timestamptz - interval '1 day' AS t, 1::float8 AS v UNION ALL SELECT {{to}}, 2::float8")},
                 ${panel("fixed", "Fixed days", 0, 7, "bar", "SELECT TIMESTAMPTZ '2026-03-01 00:00:00+00' + d * INTERVAL '1 day' AS t, d::float8 AS v FROM generate_series(0, 2) AS d")}
               ] } ] }""",
        )
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(id)
        fun axisHours(title: String) =
            (page.inChart(title, "chart.getOption().xAxis[0].max - chart.getOption().xAxis[0].min") as Number).toDouble() / 3_600_000.0

        // Not the 20 minutes between the bars, nor ECharts' guess around a lone point: the six hours of the dashboard.
        assertEquals(6.0, axisHours("Two bars"))
        assertEquals(6.0, axisHours("One point"))
        // A point outside the range widens the axis rather than being left out.
        assertEquals(30.0, axisHours("A day before"))
        // A query that does not name the range is not of it: its axis is its own points, half a bar wider each side.
        assertEquals(3 * 24.0, axisHours("Fixed days"))
        // A lone point has an axis now, so it takes a drag like the others.
        assertEquals(listOf("Drag across the chart to narrow the range."), page.tooltipHintAt("One point", 0))
    }

    @Test
    fun `a time axis across a change of the clocks keeps its points in order and says where the clocks moved`() {
        setUpAdmin()
        val warehouse = post("/api/connections", Databases.postgres.connectionJson("Warehouse", "reader"), 201).id()
        // A point every 10 minutes over six hours in which Rome's clocks went back, at 01:00 UTC on October 25th.
        val sql = "SELECT t, 1::float8 AS v FROM generate_series({{from}}::timestamptz, {{to}}::timestamptz - interval '10 minutes', interval '10 minutes') AS t"
        val id = createDashboard(
            """{ "schema": 1, "title": "Clock change", "time": { "default": { "last": "6h" } }, "tabs": [ { "id": "main", "title": "Main", "panels": [
                 { "id": "every", "title": "Every ten minutes", "layout": { "x": 0, "y": 0, "w": 12, "h": 8 },
                   "query": { "connection": "$warehouse", "sql": "$sql" }, "view": { "type": "line", "x": "t", "y": ["v"] } } ] } ] }""",
        )
        val page = loggedIn(ADMIN_EMAIL, timezoneId = "Europe/Rome")
        page.navigate(server.url + "/d/$id?from=2026-10-24T22:00:00Z&to=2026-10-25T04:00:00Z")
        val title = "Every ten minutes"
        page.chart(title).locator("canvas").waitFor()
        page.waitForCondition { (page.inChart(title, "chart.getOption().series[0].data.length") as Number).toInt() == 36 }

        // In order and ten minutes apart, through the hour the wall clock shows twice.
        val steps = page.list(title, "(() => { const d = chart.getOption().series[0].data; return d.slice(1).map((p, i) => p[0] - d[i][0]) })()")
        assertEquals(List(35) { 600_000.0 }, steps.map { (it as Number).toDouble() })
        assertEquals(6.0, (page.inChart(title, "chart.getOption().xAxis[0].max - chart.getOption().xAxis[0].min") as Number).toDouble() / 3_600_000.0)

        // A line where the clocks moved, which says so; the labels and the card past it name the zone.
        val changes = page.list(title, "chart.getOption().series[0].markLine.data.map(d => d.name)")
        assertEquals(listOf("Clocks went back 1 hour (GMT+2 → GMT+1)"), changes)
        // Before the change a label is as anywhere else; past it, it carries the zone's name.
        val labels = page.axisLabels(title, "xAxis")
        assertTrue("GMT" !in labels.first() && labels.last().endsWith(" GMT+1"), "$labels")
        assertTrue(page.tooltipAt(title, 0).first().let { "GMT" !in it }, "the first point is before the change")
        assertEquals("Oct 25, 2026, 4:50 AM GMT+1", page.tooltipAt(title, 35).first())
    }

    /** Milliseconds between the first and the last x value drawn by the chart of [title]. */
    private fun inChartSpan(page: Page, title: String): Double =
        (page.inChart(title, "(() => { const d = chart.getOption().series[0].data; return d[d.length - 1][0] - d[0][0] })()") as Number).toDouble()

    @Test
    fun `billboards and gauges -big compact numbers, a tile per row, thresholds named and coloured, and the three shapes on their scale`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createChartsLab())
        page.tab("Numbers").click()
        fun tiles(title: String) = page.panel(title).locator("[data-value-tile]")

        // One number, compact, captioned by its label; the full value is in its tooltip.
        assertThat(tiles("Searches today")).hasCount(1)
        assertThat(tiles("Searches today")).hasAttribute("aria-label", "Searches: 26.5K")
        assertThat(tiles("Searches today")).hasAttribute("title", "26,512")
        assertThat(tiles("Searches today")).containsText("26.5K")
        // A large billboard draws the same number bigger, in a tile of the same size.
        fun numberSize(title: String) = (tiles(title).locator("span").first().evaluate("e => parseFloat(getComputedStyle(e).fontSize)") as Number).toDouble()
        assertTrue(numberSize("Searches today, large") > numberSize("Searches today"))
        // A panel two rows high shows every number and caption whole, at every size.
        for (title in listOf("Funnel, short and small", "Funnel, short")) {
            page.panel(title).scrollIntoViewIfNeeded()
            val panel = page.panel(title).boundingBox()!!
            assertThat(tiles(title)).hasCount(3)
            for (part in tiles(title).locator(":scope > span").all()) {
                val box = part.boundingBox()!!
                assertTrue(box.y >= panel.y && box.y + box.height <= panel.y + panel.height, "$title: ${part.textContent()} is cut")
            }
        }

        // Numbers too long for their tile are made smaller, never cut with an ellipsis.
        page.panel("Spend, in full").scrollIntoViewIfNeeded()
        assertThat(tiles("Spend, in full")).hasCount(3)
        assertEquals(listOf("€13,941,233", "€207,672", "€1,045,321"), tiles("Spend, in full").all().map { it.locator(":scope > span").first().textContent() })
        for (number in tiles("Spend, in full").all().map { it.locator(":scope > span").first() }) {
            page.waitForCondition { number.evaluate("e => e.scrollWidth <= e.clientWidth") as Boolean }
        }
        val fit = page.panel("Spend, in full").locator("[data-value-grid]").evaluate("e => parseFloat(e.style.getPropertyValue('--fit'))") as Number
        assertTrue(fit.toDouble() < 1.0, "the longest number is made smaller: $fit")
        // All of a panel's numbers keep one size, the one at which the longest fits.
        val sizes = tiles("Spend, in full").all().map { (it.locator(":scope > span").first().evaluate("e => parseFloat(getComputedStyle(e).fontSize)") as Number).toDouble() }
        assertEquals(1, sizes.distinct().size, "one size for every number: $sizes")

        // A tile per row, named by it; a crossed threshold is said in words and coloured.
        assertThat(tiles("Accounts by plan")).hasCount(3)
        assertEquals(listOf("Free: 120", "Pro: 950, Warning", "Enterprise: 1.8K, Critical"), tiles("Accounts by plan").all().map { it.getAttribute("aria-label") })
        assertThat(tiles("Accounts by plan").nth(1).locator(".text-warning").first()).containsText("950")
        assertThat(tiles("Accounts by plan").nth(2).locator(".text-danger").first()).containsText("1.8K")

        // Gauges: how far along the scale, the scale written out, the ends from a number or from the row.
        for (title in listOf("Searches, arc", "Searches, circle", "Searches, bar")) {
            assertThat(tiles(title)).hasAttribute("data-fraction", "0.854")
        }
        assertThat(tiles("Searches, arc")).hasAttribute("aria-label", "Searches: 854K, on a scale from 0 to 1M")
        assertThat(tiles("Searches, circle")).hasAttribute("aria-label", "searches: 854K, on a scale from 0 to 1M, Warning")
        assertThat(tiles("Searches, bar")).hasAttribute("aria-label", "searches: 854K, on a scale from 0 to 1M")
        // The arc and the ring are two circles each, the track and the fill; the bar writes its ends under it.
        assertThat(tiles("Searches, arc").locator("circle")).hasCount(2)
        assertThat(tiles("Searches, bar")).containsText("1M")
        assertEquals(0, page.evaluate("document.documentElement.scrollWidth - document.documentElement.clientWidth"))
    }

    @Test
    fun `sankey - a column of nodes per step, flows added up per path, a null ending a path, and the tooltip of a node and of a flow`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(createChartsLab())
        page.tab("Flows").click()
        val title = "Signups by path"

        assertThat(page.chart(title)).hasAccessibleName("Sankey diagram: $title")
        // Six nodes in three columns; a row of value 0 adds nothing, and the path with a null outcome stops at Free.
        assertEquals(listOf<Any?>(0, 0, 1, 1, 2, 2), page.list(title, "chart.getOption().series[0].data.map(n => n.depth)"))
        // Flows in the order the rows first name them: Pro → Kept from both channels, added up.
        assertEquals(listOf(40, 70, 30, 20, 20, 10), page.list(title, "chart.getOption().series[0].links.map(l => l.value)").map { (it as Number).toInt() })
        // The colour of the document for Paid, the same on the flows leaving it.
        assertEquals(token(page, "--data-red"), page.inChart(title, "chart.getOption().series[0].data[0].itemStyle.color"))

        fun nodeTooltip(index: Int): List<String> {
            page.inChart(title, "chart.dispatchAction({ type: 'showTip', seriesIndex: 0, dataIndex: $index })")
            val card = page.locator("[data-chart-tooltip]:visible")
            assertThat(card).hasCount(1)
            return card.locator("> div").allInnerTexts().map { it.replace(Regex("\\s+"), " ") }.also { page.inChart(title, "chart.dispatchAction({ type: 'hideTip' })") }
        }
        // Node 2 is Pro: 40 from Paid and 30 from Organic.
        assertEquals(listOf("Pro", "plan 70"), nodeTooltip(2))
        // Flow 0 is Paid → Pro, 40 of the 60 that leave Paid. `showTip` reaches only nodes: the pointer goes to the
        // middle of the flow's band, as a viewer's would; the band is drawn in the series' own coordinates.
        val box = page.chart(title).boundingBox()!!
        val middle = page.list(title, "(el => el.transformCoordToGlobal((el.shape.x1 + el.shape.x2) / 2, (el.shape.y1 + el.shape.y2) / 2 + el.shape.extent / 2))(chart.getModel().getSeriesByIndex(0).getData('edge').getItemGraphicEl(0))")
        // Until its entry animation ends, ECharts clips the flows and they do not answer to the pointer.
        page.waitForCondition { page.inChart(title, "!!chart.getZr().handler.findHover(${middle[0]}, ${middle[1]}).target") == true }
        page.mouse().move(box.x + (middle[0] as Number).toDouble(), box.y + (middle[1] as Number).toDouble())
        val card = page.locator("[data-chart-tooltip]:visible")
        // The card follows the pointer a frame later.
        assertThat(card.locator("> div").first()).hasText("Paid → Pro")
        assertEquals(listOf("Paid → Pro", "66.7% of Paid 40"), card.locator("> div").allInnerTexts().map { it.replace(Regex("\\s+"), " ") })
    }

    /** Where the event [index] of the lane [lane] of the events chart of [title] is on the page. */
    private fun Page.eventAt(title: String, lane: Int, index: Int): Pair<Double, Double> {
        val box = chart(title).boundingBox()!!
        val point = list(title, "chart.convertToPixel({ xAxisIndex: 0, yAxisIndex: 0 }, [chart.getOption().series[$lane].data[$index][0], $lane])")
        return box.x + (point[0] as Number).toDouble() to box.y + (point[1] as Number).toDouble()
    }

    private fun Page.eventPanel(): Locator = getByRole(AriaRole.COMPLEMENTARY, Page.GetByRoleOptions().setName("Event"))
    private fun Page.eventField(name: String): Locator = eventPanel().locator("[data-log-field='$name']")

    @Test
    fun `events - a lane per value and a mark per row, and a click opens the row, whole where the panel names its source`() {
        setUpAdmin()
        val lab = createChartsLab()
        // A viewer: whoever may search the source may open its rows from a dashboard.
        val page = loggedIn(createUser("viewer"))
        page.setViewportSize(1280, 1100)
        page.openDashboard(lab)
        page.tab("Events").click()

        // The lanes in the order the query's ORDER BY gives them, top to bottom, and every row a mark: the two bookings of one instant are two.
        assertEquals(listOf("booking", "search", "web"), page.list("Log lines", "chart.getOption().yAxis[0].data"))
        assertEquals(true, page.inChart("Log lines", "chart.getOption().yAxis[0].inverse"))
        assertEquals(listOf("scatter", "scatter", "scatter"), page.seriesOption("Log lines", "s.type"))
        assertEquals(listOf(2, 2, 1), page.seriesOption("Log lines", "s.data.length"))
        assertThat(page.chart("Log lines")).hasAccessibleName("Events timeline: Log lines")
        assertThat(page.chart("Log lines")).hasAccessibleDescription("Lanes: booking, search, web. Events: 5.")

        // One event under the pointer: its row at once, then the whole line of the source, which the SELECT did not ask for.
        val (webX, webY) = page.eventAt("Log lines", 2, 0)
        page.mouse().move(webX, webY)
        assertThat(page.locator("[data-chart-tooltip]:visible")).containsText("web")
        assertThat(page.locator("[data-chart-tooltip]:visible")).containsText("Click to open it.")
        page.waitForResponse({ it.url().endsWith("/api/logs/row") }) { page.mouse().click(webX, webY) }
        assertThat(page.eventPanel()).isVisible()
        assertThat(page.eventField("message")).containsText("served")
        assertThat(page.eventField("attrs")).isVisible()
        page.keyboard().press("Escape")
        assertThat(page.eventPanel()).hasCount(0)

        // Two events on one mark: a list to choose from, in time order, and the one chosen is opened.
        val (bookingX, bookingY) = page.eventAt("Log lines", 0, 0)
        page.mouse().move(bookingX, bookingY)
        assertThat(page.locator("[data-chart-tooltip]:visible")).containsText("2 events here.")
        page.mouse().click(bookingX, bookingY)
        val choice = page.getByRole(AriaRole.MENU, Page.GetByRoleOptions().setName("Events at this point"))
        assertThat(choice.getByRole(AriaRole.MENUITEM)).hasCount(2)
        assertThat(page.eventPanel()).hasCount(0)
        page.waitForResponse({ it.url().endsWith("/api/logs/row") }) { choice.getByRole(AriaRole.MENUITEM).first().click() }
        assertThat(choice).hasCount(0)
        assertThat(page.eventField("service")).containsText("booking")
        page.keyboard().press("Escape")
        assertThat(page.eventPanel()).hasCount(0)

        // A click beside every mark opens nothing.
        page.mouse().click(webX + 40, webY)
        assertThat(page.eventPanel()).hasCount(0)
        assertThat(choice).hasCount(0)

        // The SELECT lacks the instant that identifies a row: the line is not read, and the panel says what to select.
        var read = false
        page.onResponse { if (it.url().endsWith("/api/logs/row")) read = true }
        val (hourX, hourY) = page.eventAt("Log lines by hour", 2, 0)
        page.waitForResponse({ it.url().endsWith("/api/logs/row-keys") }) { page.mouse().click(hourX, hourY) }
        assertThat(page.eventPanel().getByRole(AriaRole.STATUS)).containsText("at")
        assertThat(page.eventPanel().getByRole(AriaRole.STATUS)).containsText("public.app_log")
        assertThat(page.eventField("hour")).isVisible()
        assertThat(page.eventField("message")).hasCount(0)
        page.keyboard().press("Escape")
        // Gone before the next click: the panel lies over the end of the page, where the next chart is.
        assertThat(page.eventPanel()).hasCount(0)

        // No source: the columns of the query, and nothing asked of the server.
        var asked = false
        page.onResponse { if (it.url().endsWith("/api/logs/row-keys")) asked = true }
        val (aloneX, aloneY) = page.eventAt("Log lines, no source", 2, 0)
        page.mouse().click(aloneX, aloneY)
        assertThat(page.eventField("message")).containsText("served")
        assertThat(page.eventField("attrs")).hasCount(0)
        assertEquals(false, read)
        assertEquals(false, asked)
    }
}
