package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.Route
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import java.io.ByteArrayInputStream
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A panel shared by link (ADR 0034): the page takes the picture and uploads it. This server has no https public URL,
 * so it offers no sharing; the second case makes the page believe it does and catches the upload, to check the picture
 * the browser really took. The server side (the stored row, `/s/{token}`, the Slackbot tags) is tested in `server`.
 */
class ShareTest : ChartsLab() {
    private fun Page.openPanelMenu(title: String) {
        panel(title).hover()
        panel(title).getByRole(AriaRole.BUTTON, Locator.GetByRoleOptions().setName("Panel actions")).click()
    }

    private fun Page.shareEntry() = getByRole(AriaRole.MENUITEM, Page.GetByRoleOptions().setName(java.util.regex.Pattern.compile("^Share link")))

    @Test
    fun `without an https public URL the panel menu does not offer sharing`() {
        setUpAdmin()
        val page = loggedIn(createUser("viewer"))
        page.openDashboard(createChartsLab())
        assertThat(page.panel("Revenue by region").locator("canvas")).isVisible()

        page.openPanelMenu("Revenue by region")
        assertThat(page.getByRole(AriaRole.MENUITEM, Page.GetByRoleOptions().setName("View query"))).isVisible()
        assertThat(page.shareEntry()).hasCount(0)
    }

    @Test
    fun `a viewer copies the picture of a panel to the clipboard, with no https public URL`() {
        setUpAdmin()
        val page = loggedIn(createUser("viewer"))
        page.context().grantPermissions(listOf("clipboard-read", "clipboard-write"))
        page.openDashboard(createChartsLab())
        assertThat(page.panel("Revenue by region").locator("canvas")).isVisible()

        page.openPanelMenu("Revenue by region")
        page.getByRole(AriaRole.MENUITEM, Page.GetByRoleOptions().setName("Copy image")).click()
        assertThat(page.getByText("Picture of the panel copied")).isVisible()

        val base64 = page.evaluate(
            """async () => {
                const items = await navigator.clipboard.read();
                const blob = await items[0].getType('image/png');
                const bytes = new Uint8Array(await blob.arrayBuffer());
                let binary = '';
                for (const b of bytes) binary += String.fromCharCode(b);
                return btoa(binary);
            }""",
        ) as String
        val image = ImageIO.read(ByteArrayInputStream(Base64.getDecoder().decode(base64)))
        assertTrue(image.width in 1150..1250, "width ${image.width}")
        val shown = page.panel("Revenue by region").boundingBox()!!
        assertEquals(shown.height / shown.width, image.height.toDouble() / image.width, 0.02)
    }

    @Test
    fun `a viewer shares a panel - the page uploads a picture of it as it is on screen and shows the link`() {
        setUpAdmin()
        val page = loggedIn(createUser("viewer"))
        // What a server with an https public URL would answer: sharing on, and the link of the new share.
        page.route("**/api/info") { route ->
            val response = route.fetch()
            route.fulfill(Route.FulfillOptions().setResponse(response).setBody(response.text().replace("\"panel_sharing\":false", "\"panel_sharing\":true")))
        }
        val uploads = mutableListOf<String>()
        page.route("**/api/dashboards/*/panels/revenue/shares") { route ->
            uploads.add(route.request().postData().orEmpty())
            route.fulfill(
                Route.FulfillOptions().setStatus(201).setContentType("application/json")
                    .setBody("""{"url":"https://ikken.test/s/abc","expires_at":"2027-11-17T10:00:00Z"}"""),
            )
        }
        page.openDashboard(createChartsLab())
        assertThat(page.panel("Revenue by region").locator("canvas")).isVisible()

        page.openPanelMenu("Revenue by region")
        assertThat(page.shareEntry()).isEnabled()
        page.shareEntry().click()
        val dialog = page.getByRole(AriaRole.DIALOG, Page.GetByRoleOptions().setName("Share panel"))
        assertThat(dialog).containsText("https://ikken.test/s/abc")
        assertThat(dialog).containsText("Anyone with this link sees this picture of the panel")

        val body = uploads.single()
        assertTrue(body.contains("\"version\":1"), body)
        assertTrue(body.contains("\"time_range\":{\"last\":\"7d\"}"), body)
        val base64 = Regex(""""image":"([^"]+)"""").find(body)!!.groupValues[1]
        val png = Base64.getDecoder().decode(base64)
        assertEquals(listOf(0x89, 0x50, 0x4E, 0x47), png.take(4).map { it.toInt() and 0xFF })
        val image = ImageIO.read(ByteArrayInputStream(png))
        // Drawn about 1200 px wide whatever the panel's width on screen, as Slack shows a link's image.
        assertTrue(image.width in 1150..1250, "width ${image.width}")
        val shown = page.panel("Revenue by region").boundingBox()!!
        assertEquals(shown.height / shown.width, image.height.toDouble() / image.width, 0.02)
        // The lines are in the picture: the ECharts canvas was not left out, as html-to-image leaves it on Safari's first pass.
        val colors = buildSet {
            for (x in image.width / 10 until image.width * 9 / 10 step 4) for (y in image.height / 3 until image.height * 9 / 10 step 4) add(image.getRGB(x, y))
        }
        assertTrue(colors.size > 20, "only ${colors.size} colours in the plot area")
    }
}
