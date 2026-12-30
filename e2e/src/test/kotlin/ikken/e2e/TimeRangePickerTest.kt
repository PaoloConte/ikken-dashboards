package ikken.e2e

import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The time range picker (contract 07 §4) on real data; the browser's zone is never the user's preference zone. */
class TimeRangePickerTest : ControlsTest() {
    private fun Page.endsWithQuery(query: String) = assertThat(this).hasURL(Pattern.compile(query.replace("?", "\\?").replace(".", "\\.") + "$"))

    private fun Page.applyCustom(start: String, end: String) {
        getByLabel("Start").fill(start)
        getByLabel("End").fill(end)
        button("Apply").click()
    }

    @Test
    fun `presets change the data, the chip and the URL, and Default goes back to the document's range`() {
        setUpAdmin()
        val lab = createLab()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(lab)

        // Seed: signups 36 hours, 48 hours and 5 days before the containers started; the default is the last 7 days, pro + ent.
        page.panel("Signups").expectFirstRow("Organic", "3")
        page.chip("Last 7 days").hover()
        assertThat(page.getByRole(AriaRole.TOOLTIP)).containsText(Pattern.compile("""\d{4}, \d+:\d\d:\d\d.* – .*\d{4}, \d+:\d\d:\d\d"""))

        page.chip("Last 7 days").click()
        val picker = page.popover("Time range")
        assertThat(picker.getByRole(AriaRole.OPTION)).hasText(
            arrayOf("Default", "5 minutes", "30 minutes", "60 minutes", "3 hours", "6 hours", "12 hours", "24 hours", "3 days", "7 days", "1 month", "3 months", "6 months", "Set custom"),
        )
        assertThat(page.option("Default")).hasAttribute("aria-selected", "true")
        page.option("3 days").click()
        assertThat(picker).hasCount(0)
        page.panel("Signups").expectFirstRow("Organic", "2")
        assertThat(page.chip("Last 3 days")).isVisible()
        page.endsWithQuery("?last=3d")

        page.chip("Last 3 days").click()
        page.option("24 hours").click()
        assertThat(page.panel("Signups")).containsText("No data")
        page.endsWithQuery("?last=24h")

        page.chip("Last 24 hours").click()
        page.option("Default").click()
        page.panel("Signups").expectFirstRow("Organic", "3")
        assertThat(page).hasURL(Pattern.compile("/d/[^?]+$"))
    }

    @Test
    fun `a custom range is read in the preference zone, not the browser's, and is kept under Recently used`() {
        setUpAdmin()
        val lab = createLab()
        setTimezone(ADMIN_EMAIL, "Asia/Tokyo")
        val page = loggedIn(ADMIN_EMAIL, timezoneId = "America/New_York")
        assertEquals("America/New_York", page.evaluate("Intl.DateTimeFormat().resolvedOptions().timeZone"))
        page.openDashboard(lab)

        page.chip("Last 7 days").click()
        page.option("Set custom").click()
        assertThat(page.getByText("The custom ranges you apply are kept here.")).isVisible()
        assertThat(page.popover("Time range")).containsText("(GMT+09:00) Asia/Tokyo")
        // The inputs start from the range on screen, on the Tokyo wall clock.
        assertThat(page.getByLabel("Start")).hasValue(Pattern.compile("""\d{4}-\d\d-\d\dT\d\d:\d\d"""))
        // `last_seen` is 2026-03-01 23:30 UTC + n hours: 09:00–12:00 in Tokyo is 00:00–03:00 UTC, accounts 1 to 3.
        page.applyCustom("2026-03-02T09:00", "2026-03-02T12:00")
        page.panel("Seen in range").expectNames("Account 01", "Account 02", "Account 03")
        page.endsWithQuery("?from=2026-03-02T00:00:00Z&to=2026-03-02T03:00:00Z")
        assertThat(page.chip("Mar 2")).containsText(Pattern.compile("9:00.*12:00"))

        // Start after end cannot be applied.
        page.chip("Mar 2").click()
        assertThat(page.getByLabel("Start")).hasValue("2026-03-02T09:00")
        page.getByLabel("End").fill("2026-03-02T08:00")
        assertThat(page.getByText("The start must be before the end.")).isVisible()
        assertThat(page.button("Apply")).isDisabled()
        page.applyCustom("2026-03-02T10:00", "2026-03-02T11:00")
        page.panel("Seen in range").expectNames("Account 02")

        // Recently used: latest first, kept in this browser across a reload, one click applies.
        page.reload()
        page.chip("Mar 2").click()
        val recent = page.getByRole(AriaRole.LISTBOX, Page.GetByRoleOptions().setName("Recently used")).getByRole(AriaRole.OPTION)
        assertThat(recent).hasCount(2)
        assertThat(recent.first()).hasAttribute("aria-selected", "true")
        assertThat(recent.nth(1)).containsText(Pattern.compile("9:00.*12:00"))
        recent.nth(1).click()
        page.panel("Seen in range").expectNames("Account 01", "Account 02", "Account 03")
        page.chip("Mar 2").click()
        assertThat(recent.first()).containsText(Pattern.compile("9:00.*12:00"))
        assertThat(recent).hasCount(2)

        page.popover("Time range").link("Change settings").click()
        assertThat(page.heading("Preferences")).isVisible()
    }

    @Test
    fun `daylight saving changes of the preference zone - skipped and repeated hours, and now as the end`() {
        setUpAdmin()
        val lab = createLab()
        setTimezone(ADMIN_EMAIL, "Europe/Rome")
        val page = loggedIn(ADMIN_EMAIL, timezoneId = "America/Los_Angeles")
        page.clock().setFixedTime("2026-07-01T10:15:30Z")
        page.openDashboard(lab)
        page.chip("Last 7 days").click()
        page.option("Set custom").click()
        assertThat(page.popover("Time range")).containsText("(GMT+02:00) Europe/Rome")

        // 2026-03-29: Rome jumps from 02:00 to 03:00. 01:30 is CET (+1), 03:30 is CEST (+2).
        page.applyCustom("2026-03-29T01:30", "2026-03-29T03:30")
        page.endsWithQuery("?from=2026-03-29T00:30:00Z&to=2026-03-29T01:30:00Z")
        // 02:30 does not exist that day: it is moved forward by the gap, to 03:30 CEST, and shown as such afterwards.
        page.chip("Mar 29").click()
        page.applyCustom("2026-03-29T02:30", "2026-03-29T04:00")
        page.endsWithQuery("?from=2026-03-29T01:30:00Z&to=2026-03-29T02:00:00Z")
        page.chip("Mar 29").click()
        assertThat(page.getByLabel("Start")).hasValue("2026-03-29T03:30")

        // 2026-10-25: 02:30 happens twice; the first one (CEST, +2) is taken. 03:00 is CET (+1).
        page.applyCustom("2026-10-25T02:30", "2026-10-25T03:00")
        page.endsWithQuery("?from=2026-10-25T00:30:00Z&to=2026-10-25T02:00:00Z")
        // The second 02:30 (01:30 UTC) can come from a link and is shown on the Rome clock.
        page.navigate(server.url + "/d/$lab?from=2026-10-25T01:30:00Z&to=2026-10-25T02:00:00Z")
        page.chip("Oct 25").click()
        assertThat(page.getByLabel("Start")).hasValue("2026-10-25T02:30")
        assertThat(page.getByLabel("End")).hasValue("2026-10-25T03:00")

        // "Now" is 10:15:30 UTC = 12:15 in Rome (and 03:15 in the browser's Los Angeles).
        page.button("Set end time to now").click()
        assertThat(page.getByLabel("End")).hasValue("2026-07-01T12:15")
        // October is after that "now".
        assertThat(page.button("Apply")).isDisabled()
    }

    @Test
    fun `the picker is operable with the keyboard alone and gives the focus back to the chip`() {
        setUpAdmin()
        val lab = createLab()
        val page = loggedIn(ADMIN_EMAIL)
        page.openDashboard(lab)
        val chip = page.chip("Last")

        chip.focus()
        page.keyboard().press("Enter")
        assertThat(page.option("Default")).isFocused()
        page.keyboard().press("ArrowDown")
        page.keyboard().press("ArrowDown")
        assertThat(page.option("30 minutes")).isFocused()
        page.keyboard().press("End")
        assertThat(page.option("Set custom")).isFocused()
        page.keyboard().press("Home")
        page.keyboard().press("ArrowUp")
        assertThat(page.option("Default")).isFocused()
        page.keyboard().press("Escape")
        assertThat(page.popover("Time range")).hasCount(0)
        assertThat(chip).isFocused()

        page.keyboard().press("Enter")
        assertThat(page.option("Default")).isFocused()
        repeat(3) { page.keyboard().press("ArrowDown") }
        page.keyboard().press("Enter")
        assertThat(page.chip("Last 60 minutes")).isFocused()
        assertThat(page).hasURL(Pattern.compile("""\?last=60m$"""))

        // The custom pane: Set custom, then Tab through start, end, the buttons; Enter in a field applies.
        page.keyboard().press("Enter")
        assertThat(page.option("60 minutes")).isFocused()
        page.keyboard().press("End")
        page.keyboard().press("Enter")
        page.getByLabel("Start").fill("2026-03-02T00:00")
        page.getByLabel("End").fill("2026-03-02T06:00")
        page.getByLabel("End").press("Enter")
        assertThat(page.popover("Time range")).hasCount(0)
        assertThat(page.chip("Mar 2")).isFocused()
    }

    @Test
    fun `below 768 px the picker is a full-screen sheet with the panes stacked, in Italian too`() {
        setUpAdmin()
        val lab = createLab()
        setTimezone(ADMIN_EMAIL, "Europe/Rome", language = "it")
        val page = page(width = 390)
        page.submit(ADMIN_EMAIL, PASSWORD)
        assertThat(page.heading("Dashboard")).isVisible()
        page.openDashboard(lab)

        page.chip("Ultimi 7 giorni").click()
        val sheet = page.locator("dialog[open]")
        assertThat(sheet.getByRole(AriaRole.HEADING, com.microsoft.playwright.Locator.GetByRoleOptions().setName("Intervallo di tempo"))).isVisible()
        val box = sheet.boundingBox()!!
        assertEquals(listOf(0.0, 0.0, 390.0, 800.0), listOf(box.x, box.y, box.width, box.height))
        assertThat(sheet.getByRole(AriaRole.OPTION).first()).hasText("Predefinito")
        assertThat(page.option("5 minuti")).isVisible()
        assertThat(page.option("Personalizzato")).hasCount(0)
        val list = sheet.getByRole(AriaRole.LISTBOX).first().boundingBox()!!
        val start = page.getByLabel("Inizio").boundingBox()!!
        val end = page.getByLabel("Fine").boundingBox()!!
        assertTrue(start.y > list.y + list.height && end.y > start.y, "panes and fields are stacked")
        assertThat(sheet).containsText(Pattern.compile("""\(GMT\+0[12]:00\) Europe/Rome"""))
        assertThat(sheet.getByRole(AriaRole.LINK)).hasText("Cambia impostazioni")

        page.option("3 giorni").click()
        assertThat(sheet).hasCount(0)
        assertThat(page.chip("Ultimi 3 giorni")).isVisible()

        page.chip("Ultimi 3 giorni").click()
        page.button("Chiudi").click()
        assertThat(sheet).hasCount(0)
        assertThat(page.chip("Ultimi 3 giorni")).isFocused()
        assertEquals(0, page.evaluate("document.documentElement.scrollWidth - document.documentElement.clientWidth"))
    }
}
