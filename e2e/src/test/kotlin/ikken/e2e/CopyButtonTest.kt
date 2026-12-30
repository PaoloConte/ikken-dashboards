package ikken.e2e

import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An install reached as `http://<lan address>` is not a secure context, so the browser has no `navigator.clipboard`
 * there. The tests run on 127.0.0.1, which is secure: the first test takes the clipboard API away to get the same
 * situation.
 */
class CopyButtonTest : BrowserTest() {
    private fun copiedFromTheTokensPage(withoutClipboardApi: Boolean): String {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.context().grantPermissions(listOf("clipboard-read", "clipboard-write"))
        if (withoutClipboardApi) page.addInitScript("Object.defineProperty(Navigator.prototype, 'clipboard', { get: () => undefined })")
        page.navigate(server.url + "/account/tokens")
        val endpoint = page.locator("code").first()
        assertThat(endpoint).containsText("/mcp")
        if (withoutClipboardApi) assertEquals(true, page.evaluate("navigator.clipboard === undefined"))

        page.button("Copy").first().click()
        assertThat(page.button("Copied").first()).isVisible()

        // Read back with the real API from a second page of the same browser context.
        val reader = page.context().newPage().also { it.navigate(server.url) }
        return reader.evaluate("navigator.clipboard.readText()") as String
    }

    @Test
    fun `copy works without the clipboard API, as on a plain http LAN address`() {
        assertTrue(copiedFromTheTokensPage(withoutClipboardApi = true).endsWith("/mcp"))
    }

    @Test
    fun `copy works with the clipboard API`() {
        assertTrue(copiedFromTheTokensPage(withoutClipboardApi = false).endsWith("/mcp"))
    }
}
