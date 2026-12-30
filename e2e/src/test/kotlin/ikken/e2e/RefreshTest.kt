package ikken.e2e

import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import java.util.regex.Pattern
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Manual and automatic refresh (contract 03 §7, §8; ADR 0018). */
class RefreshTest : ControlsTest() {
    private val cached = Pattern.compile("\"cached\":true")

    @Test
    fun `the refresh button bypasses the result cache, a plain reload does not`() {
        setUpAdmin()
        val lab = createLab()
        val page = loggedIn(ADMIN_EMAIL)

        // `by_country` does not use the time range, so its cache entry lives for the whole TTL (10 s).
        val first = page.panelResponse("by_country") { page.openDashboard(lab) }
        assertFalse(cached.matcher(first.text()).find(), "the first run is not cached")
        val again = page.panelResponse("by_country") { page.reload() }
        assertTrue(cached.matcher(again.text()).find(), "a reload within the TTL is answered from the cache")
        assertFalse(again.request().postData().orEmpty().contains("\"refresh\":true"))

        val manual = page.panelResponse("by_country") { page.button("Refresh").click() }
        assertTrue(manual.request().postData().orEmpty().contains("\"refresh\":true"))
        assertFalse(cached.matcher(manual.text()).find(), "a manual refresh runs the query again")
    }

    @Test
    fun `auto-refresh fires at the chosen interval, pauses while the browser tab is hidden and catches up when it shows again`() {
        setUpAdmin()
        val lab = createLab(refresh = "30s")
        val page = loggedIn(ADMIN_EMAIL)
        page.clock().install()
        val requests = mutableListOf<String>()
        page.onRequest { request -> request.postData()?.takeIf { request.url().endsWith("/query") && "\"signups\"" in it }?.let(requests::add) }
        page.openDashboard(lab)
        assertThat(page.chip("Auto-refresh")).containsText("30s")
        assertThat(page.panel("Signups").locator("tbody tr").first()).isVisible()
        assertEquals(1, requests.size)

        page.clock().runFor(29_000)
        assertEquals(1, requests.size)
        page.panelResponse("signups") { page.clock().runFor(1_000) }
        assertEquals(2, requests.size)
        assertFalse(requests.last().contains("\"refresh\":true"), "auto-refresh uses the cache")

        // Hidden (Page Visibility API): ticks pass without requests.
        page.setVisibility("hidden")
        page.clock().runFor(65_000)
        assertEquals(2, requests.size)
        // Visible again after a missed tick: one refresh at once.
        page.panelResponse("signups") { page.setVisibility("visible") }
        assertEquals(3, requests.size)

        // Another interval, then off.
        page.chip("Auto-refresh").click()
        assertThat(page.option("Every 30 seconds")).hasAttribute("aria-selected", "true")
        page.option("Every minute").click()
        page.clock().runFor(59_000)
        assertEquals(3, requests.size)
        page.panelResponse("signups") { page.clock().runFor(1_000) }
        page.chip("Auto-refresh").click()
        page.option("Off").click()
        page.clock().runFor(3_600_000)
        assertEquals(4, requests.size)
    }

    /** Headless Chrome keeps every page "visible", so the state the API reports is overridden and the event fired. */
    private fun Page.setVisibility(state: String) {
        evaluate(
            """state => {
                Object.defineProperty(document, 'visibilityState', { value: state, configurable: true })
                document.dispatchEvent(new Event('visibilitychange'))
            }""",
            state,
        )
    }
}
