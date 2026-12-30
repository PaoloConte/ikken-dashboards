package ikken.e2e

import com.microsoft.playwright.Locator
import com.microsoft.playwright.Page
import com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat
import com.microsoft.playwright.options.AriaRole
import kotlin.test.Test
import kotlin.test.assertTrue

/** Dashboards home, folder management, trash, About and the connection-in-use confirmation. */
class HomeTest : ViewerTest() {
    private fun Page.listItem(text: String) = getByRole(AriaRole.LISTITEM).filter(Locator.FilterOptions().setHasText(text))
    private fun Page.main() = getByRole(AriaRole.MAIN)
    private fun Page.sidebar() = getByRole(AriaRole.NAVIGATION, Page.GetByRoleOptions().setName("Main navigation"))

    @Test
    fun `without dashboards viewers are told to wait and editors how dashboards are made`() {
        setUpAdmin()
        val viewer = loggedIn(createUser("viewer"))
        assertThat(viewer.getByText("Dashboards will appear here as soon as an editor creates them.")).isVisible()
        assertThat(viewer.button("Folder")).hasCount(0)
        assertThat(viewer.button("Trash")).hasCount(0)

        val editor = loggedIn(createUser("editor"))
        assertThat(editor.getByText("created by an AI assistant connected through MCP")).isVisible()
        assertThat(editor.button("Folder")).isVisible()
    }

    @Test
    fun `a viewer finds dashboards by folder, by search and among the recently viewed, without editing affordances`() {
        setUpAdmin()
        val sales = createFolder("Sales")
        createNote("Revenue", sales)
        createNote("Churn", sales)
        createFolder("Ops")
        createNote("Infrastructure")
        val page = loggedIn(createUser("viewer"))

        // Folders start closed.
        assertThat(page.main().button("Sales 2")).hasAttribute("aria-expanded", "false")
        assertThat(page.main().link("Revenue")).hasCount(0)
        page.main().button("Ops 0").click()
        assertThat(page.getByText("No dashboards in this folder.")).isVisible()
        assertThat(page.main().link("Infrastructure")).isVisible()
        assertThat(page.getByText("Recently viewed")).hasCount(0)
        // A viewer's row menu only stars the dashboard.
        page.main().button("Actions").first().click()
        assertThat(page.getByRole(AriaRole.MENUITEM)).hasText(arrayOf("Add to favorites"))
        page.keyboard().press("Escape")

        // Folders fold.
        page.main().button("Sales 2").click()
        assertThat(page.main().link("Revenue")).isVisible()
        page.main().button("Sales 2").click()
        assertThat(page.main().link("Revenue")).hasCount(0)
        page.main().button("Sales 2").click()

        // Opening dashboards records them: the latest first.
        page.main().link("Revenue").click()
        assertThat(page.heading("Revenue")).isVisible()
        assertThat(page.getByText("Sales", Page.GetByTextOptions().setExact(true)).first()).isVisible()
        assertThat(page.button("Dashboard actions")).hasCount(0)
        // The navigation lists no dashboards (favorites are a list apart): its Dashboards entry leads to the page that does.
        assertThat(page.sidebar().link("Revenue")).hasCount(0)
        page.sidebar().link("Dashboards").click()
        page.main().link("Infrastructure").click()
        assertThat(page.heading("Infrastructure")).isVisible()
        assertThat(page.getByText("Hello")).isVisible()
        page.sidebar().link("Dashboards").click()

        assertThat(page.getByText("Recently viewed")).isVisible()
        val recent = page.locator("[role=list]").first().getByRole(AriaRole.LISTITEM)
        assertThat(recent).hasText(arrayOf("InfrastructureNo folder", "RevenueSales"))
    }

    @Test
    fun `a viewer stars dashboards from a row menu, a card and the dashboard's header, and finds them first`() {
        setUpAdmin()
        val sales = createFolder("Sales")
        createNote("Revenue", sales)
        createNote("Churn", sales)
        val page = loggedIn(createUser("viewer"))
        assertThat(page.main().getByText("Favorites", Locator.GetByTextOptions().setExact(true))).hasCount(0)
        page.main().button("Sales 2").click()

        // From the row's menu: the Favorites section comes first, and the row keeps its place with a star.
        page.listItem("Revenue").button("Actions").click()
        page.menuItem("Add to favorites").click()
        assertThat(page.main().getByText("Favorites", Locator.GetByTextOptions().setExact(true))).isVisible()
        val first = page.locator("[role=list]").first().getByRole(AriaRole.LISTITEM)
        assertThat(first).hasText(arrayOf("RevenueSales"))
        assertThat(page.main().getByRole(AriaRole.IMG, Locator.GetByRoleOptions().setName("Favorite"))).hasCount(1)
        page.listItem("Revenue").button("Actions").first().click()
        assertThat(page.menuItem("Remove from favorites")).isVisible()
        page.keyboard().press("Escape")

        // From the dashboard's header; kept by the server, so a reload finds both, by title.
        page.main().link("Churn").click()
        assertThat(page.heading("Churn")).isVisible()
        page.button("Add to favorites").click()
        assertThat(page.button("Remove from favorites")).isVisible()
        page.reload()
        assertThat(page.button("Remove from favorites")).isVisible()
        page.sidebar().link("Dashboards").click()
        assertThat(first).hasText(arrayOf("ChurnSales", "RevenueSales"))

        // The card's star takes it away; the recently viewed card has one too.
        first.filter(Locator.FilterOptions().setHasText("Revenue")).button("Remove from favorites").click()
        assertThat(first).hasText(arrayOf("ChurnSales"))
        val recentCard = page.locator("[role=list]").nth(1).getByRole(AriaRole.LISTITEM)
        assertThat(recentCard).hasText(arrayOf("ChurnSales"))
        recentCard.button("Remove from favorites").click()
        assertThat(page.main().getByText("Favorites", Locator.GetByTextOptions().setExact(true))).hasCount(0)
        page.reload()
        assertThat(page.getByText("Recently viewed")).isVisible()
        assertThat(page.main().getByText("Favorites", Locator.GetByTextOptions().setExact(true))).hasCount(0)
    }

    @Test
    fun `the sidebar lists the favorites under the navigation, scrolling with it, and in the drawer on a phone`() {
        setUpAdmin()
        val viewer = createUser("viewer")
        val session = sessionOf(viewer)
        (1..40).map { createNote("Note ${it.toString().padStart(2, '0')}") }
            .forEach { send("PUT", "/api/dashboards/$it/favorite", null, 204, session) }
        createNote("Not a favorite")
        val page = loggedIn(viewer)
        val favorites = page.getByRole(AriaRole.NAVIGATION, Page.GetByRoleOptions().setName("Favorites"))
        val userMenu = page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Viewer"))
        assertThat(favorites.link("Note 01")).isVisible()
        assertThat(favorites.link("Not a favorite")).hasCount(0)

        // Longer than the window: the navigation and the list scroll together, the user menu stays where it is.
        assertThat(favorites.link("Note 40")).not().isInViewport()
        assertThat(userMenu).isInViewport()
        favorites.link("Note 40").scrollIntoViewIfNeeded()
        assertThat(favorites.link("Note 40")).isInViewport()
        assertThat(page.sidebar().link("Dashboards")).not().isInViewport()
        assertThat(userMenu).isInViewport()
        assertTrue(page.evaluate("document.documentElement.scrollHeight <= innerHeight") as Boolean)
        favorites.link("Note 40").click()
        assertThat(page.heading("Note 40")).isVisible()
        assertThat(favorites.link("Note 40")).hasAttribute("aria-current", "page")

        // On a short window too: one scroll, the user menu still in view.
        page.setViewportSize(1280, 360)
        assertThat(userMenu).isInViewport()

        // Icons only: no list.
        page.setViewportSize(900, 800)
        assertThat(favorites).hasCount(0)

        // On a phone, in the drawer; a favorite closes it.
        page.setViewportSize(390, 700)
        page.button("Open navigation").click()
        assertThat(favorites.link("Note 02")).isVisible()
        assertThat(userMenu).isInViewport()
        favorites.link("Note 02").click()
        assertThat(page.heading("Note 02")).isVisible()
        assertThat(favorites).hasCount(0)
    }

    @Test
    fun `the sidebar's search and the keyboard shortcut find a dashboard by title or tab, the recently viewed shown first`() {
        setUpAdmin()
        val sales = createFolder("Sales")
        createNote("Revenue", sales)
        createNote("Net revenue")
        createNote("Churn")
        fun tab(id: String, title: String) =
            """{ "id": "$id", "title": "$title", "panels": [ { "id": "n_$id", "layout": { "x": 0, "y": 0, "w": 12, "h": 4 }, "view": { "type": "text", "markdown": "Text of $title" } } ] }"""
        createDashboard("""{ "schema": 1, "title": "Operations", "time": { "default": { "last": "7d" } }, "tabs": [ ${tab("overview", "Overview")}, ${tab("by_region", "Revenue by region")} ] }""")
        val page = loggedIn(createUser("viewer"))
        val dialog = page.getByRole(AriaRole.DIALOG, Page.GetByRoleOptions().setName("Search dashboards"))
        val field = dialog.getByRole(AriaRole.COMBOBOX)
        val options = dialog.getByRole(AriaRole.OPTION)
        val openButton = page.getByRole(AriaRole.BUTTON, Page.GetByRoleOptions().setName("Search dashboards"))

        // Nothing viewed yet: an empty list until something is typed.
        openButton.click()
        assertThat(field).isFocused()
        assertThat(options).hasCount(0)
        // Case ignored; titles first, those starting with the text first, the folder beside the title; then the tabs of
        // dashboards with more than one, as "Dashboard › Tab".
        field.fill("rev")
        assertThat(options).hasText(arrayOf("RevenueSales", "Net revenue", "Operations › Revenue by region"))
        assertThat(options.first()).hasAttribute("aria-selected", "true")
        field.press("ArrowDown")
        assertThat(options.nth(1)).hasAttribute("aria-selected", "true")
        field.press("Enter")
        assertThat(page.heading("Net revenue")).isVisible()
        assertThat(dialog).hasCount(0)

        // ⌘K (Ctrl+K off Apple devices) from anywhere: the recently viewed first, Enter opens the first.
        page.keyboard().press("ControlOrMeta+k")
        assertThat(dialog.getByText("Recently viewed")).isVisible()
        assertThat(options).hasText(arrayOf("Net revenue"))
        field.fill("zzz")
        assertThat(dialog.getByText("No dashboard or tab title contains \"zzz\".")).isVisible()
        // The only tab of a dashboard, not shown on its page, is not searched.
        field.fill("main")
        assertThat(options).hasCount(0)
        // A tab opens the dashboard on it.
        field.fill("region")
        assertThat(options).hasText(arrayOf("Operations › Revenue by region"))
        field.press("Enter")
        assertThat(page.heading("Operations")).isVisible()
        assertThat(page.getByRole(AriaRole.TAB, Page.GetByRoleOptions().setName("Revenue by region"))).hasAttribute("aria-selected", "true")
        assertThat(page.getByText("Text of Revenue by region")).isVisible()
        // On the dashboard being read, only the tab changes: the time range stays.
        page.navigate(page.url().substringBefore("?") + "?last=30d")
        assertThat(page.getByText("Text of Overview")).isVisible()
        page.keyboard().press("ControlOrMeta+k")
        field.fill("region")
        field.press("Enter")
        assertThat(page.getByText("Text of Revenue by region")).isVisible()
        assertTrue(page.url().contains("last=30d") && page.url().contains("tab=by_region"), page.url())
        page.keyboard().press("ControlOrMeta+k")
        field.press("Escape")
        assertThat(dialog).hasCount(0)

        // A click opens one too.
        page.keyboard().press("ControlOrMeta+k")
        field.fill("CHU")
        options.filter(Locator.FilterOptions().setHasText("Churn")).click()
        assertThat(page.heading("Churn")).isVisible()

        // Icons only: a magnifier opens it.
        page.setViewportSize(900, 800)
        openButton.click()
        assertThat(field).isFocused()
        field.press("Escape")

        // On a phone, from the drawer; a pick closes both.
        page.setViewportSize(390, 700)
        page.button("Open navigation").click()
        openButton.click()
        field.fill("revenue")
        field.press("Enter")
        assertThat(page.heading("Revenue")).isVisible()
        assertThat(dialog).hasCount(0)
        assertThat(page.button("Open navigation")).isVisible()
        assertThat(page.getByRole(AriaRole.DIALOG)).hasCount(0)
    }

    @Test
    fun `a dashboard just viewed is among the recently viewed on the way back, without waiting for the server`() {
        setUpAdmin()
        createNote("Revenue")
        val page = loggedIn(createUser("viewer"))
        assertThat(page.main().link("Revenue")).isVisible()
        // The list the server keeps never comes: the home page has what it needs already.
        page.route("**/api/dashboards/recent") { }
        page.main().link("Revenue").click()
        assertThat(page.heading("Revenue")).isVisible()
        page.sidebar().link("Dashboards").click()
        assertThat(page.getByText("Recently viewed")).isVisible()
        assertThat(page.locator("[role=list]").first().getByRole(AriaRole.LISTITEM)).hasText(arrayOf("RevenueNo folder"))
    }

    @Test
    fun `a session that ends inside the app comes back to the same page after the login, a logout does not`() {
        setUpAdmin()
        val panel = """{ "id": "numbers", "title": "Numbers", "layout": { "x": 0, "y": 0, "w": 12, "h": 4 },
            "query": { "connection": "missing", "sql": "SELECT 1" }, "view": { "type": "table" } }"""
        val id = createDashboard("""{ "schema": 1, "title": "Revenue", "time": { "default": { "last": "7d" } }, "tabs": [ { "id": "main", "title": "Main", "panels": [ $panel ] } ] }""")
        val page = loggedIn(createUser("viewer"))
        page.navigate(server.url + "/d/$id?last=60m")
        assertThat(page.panel("Numbers")).containsText("Connection not found")

        // The session is gone; the next call of the page finds out.
        page.context().clearCookies()
        page.button("Refresh").click()
        assertThat(page).hasURL(server.url + "/login")
        page.submit("viewer@example.test", PASSWORD)
        assertThat(page).hasURL(server.url + "/d/$id?last=60m")
        assertThat(page.heading("Revenue")).isVisible()

        // Someone else logs in after the session ended on a page they may not see: they start at home.
        val admin = loggedIn(ADMIN_EMAIL)
        admin.navigate(server.url + "/admin/users")
        assertThat(admin.locator("tbody tr").first()).isVisible()
        admin.context().clearCookies()
        admin.button("New user").click()
        admin.dialog().getByLabel("Email").fill("new@example.test")
        admin.dialog().getByLabel("Name").fill("New")
        admin.dialog().getByLabel("Password").fill(PASSWORD)
        admin.dialog().button("Create user").click()
        assertThat(admin).hasURL(server.url + "/login")
        admin.submit("viewer@example.test", PASSWORD)
        assertThat(admin.heading("Dashboards")).isVisible()
        assertThat(admin).hasURL(server.url + "/")

        // An explicit logout forgets the page.
        page.openUserMenu("Viewer")
        page.userMenuItem("Log out").click()
        assertThat(page).hasURL(server.url + "/login")
        page.submit("viewer@example.test", PASSWORD)
        assertThat(page.heading("Dashboards")).isVisible()
        assertThat(page).hasURL(server.url + "/")
    }

    @Test
    fun `an admin deletes a dashboard in the trash permanently, with its history`() {
        setUpAdmin()
        val id = createNote("Revenue")
        createNote("Churn")
        for (dashboard in listOf(id, createNote("Old numbers"))) send("DELETE", "/api/dashboards/$dashboard", null, 204)
        val page = loggedIn(ADMIN_EMAIL)
        page.button("Trash").click()

        val row = page.locator("tbody tr").filter(Locator.FilterOptions().setHasText("Revenue"))
        row.button("Delete permanently").click()
        assertThat(page.dialog()).containsText("Delete \"Revenue\" permanently?")
        assertThat(page.dialog()).containsText("its whole version history")
        page.dialog().button("Cancel").click()
        assertThat(row).isVisible()

        row.button("Delete permanently").click()
        page.dialog().button("Delete permanently").click()
        assertThat(page.getByText("Dashboard deleted permanently")).isVisible()
        assertThat(row).hasCount(0)
        assertThat(page.locator("tbody tr")).hasText(arrayOf(Regex("Old numbers").toPattern()))
        send("GET", "/api/dashboards/$id/versions", null, 404)
        page.button("Back to dashboards").click()
        assertThat(page.main().link("Churn")).isVisible()
    }

    @Test
    fun `an editor manages folders, moves and deletes dashboards, and restores them from the trash`() {
        setUpAdmin()
        createNote("Revenue")
        val page = loggedIn(createUser("editor"))

        page.button("Folder").click()
        page.dialog().getByLabel("Name").fill("Sales")
        page.dialog().button("Create folder").click()
        assertThat(page.getByText("Folder created")).isVisible()
        page.button("Folder").click()
        page.dialog().getByLabel("Name").fill("Sales")
        page.dialog().button("Create folder").click()
        assertThat(page.dialog().getByText("Another folder already has this name.")).isVisible()
        page.dialog().button("Cancel").click()

        page.main().getByRole(AriaRole.LISTITEM).button("Actions").click()
        page.menuItem("Move to folder").click()
        page.dialog().getByLabel("Folder").selectOption("Sales")
        page.dialog().button("Move").click()
        assertThat(page.getByText("Dashboard moved")).isVisible()
        assertThat(page.main().button("Sales 1")).isVisible()
        page.main().button("Sales 1").click()

        // Rename; a folder with dashboards is not deleted, and the message says why.
        page.main().button("Actions").first().click()
        page.menuItem("Rename").click()
        page.dialog().getByLabel("Name").fill("Revenue team")
        page.dialog().button("Rename").click()
        assertThat(page.main().button("Revenue team 1")).isVisible()
        page.main().button("Actions").first().click()
        page.menuItem("Delete").click()
        page.dialog().button("Delete").click()
        assertThat(page.getByText("The folder still contains dashboards")).isVisible()

        // Soft delete, trash, restore.
        page.main().getByRole(AriaRole.LISTITEM).button("Actions").click()
        page.menuItem("Delete").click()
        assertThat(page.dialog()).containsText("Delete \"Revenue\"?")
        page.dialog().button("Delete").click()
        assertThat(page.getByText("Dashboard moved to the trash")).isVisible()
        assertThat(page.main().link("Revenue")).hasCount(0)
        page.button("Trash").click()
        assertThat(page.heading("Trash")).isVisible()
        // Deleting for good is for admins.
        assertThat(page.button("Delete permanently")).hasCount(0)
        page.locator("tbody tr").filter(Locator.FilterOptions().setHasText("Revenue")).button("Restore").click()
        assertThat(page.getByText("Dashboard restored")).isVisible()
        assertThat(page.getByText("The trash is empty")).isVisible()
        page.button("Back to dashboards").click()
        page.main().button("Revenue team 1").click()
        assertThat(page.main().link("Revenue")).isVisible()

        // Once empty, the folder goes.
        page.main().getByRole(AriaRole.LISTITEM).button("Actions").click()
        page.menuItem("Move to folder").click()
        page.dialog().getByLabel("Folder").selectOption("No folder")
        page.dialog().button("Move").click()
        assertThat(page.main().button("Revenue team 0")).isVisible()
        page.main().button("Actions").first().click()
        page.menuItem("Delete").click()
        page.dialog().button("Delete").click()
        assertThat(page.getByText("Folder deleted")).isVisible()
        assertThat(page.main().button("Revenue team 0")).hasCount(0)
    }

    @Test
    fun `a dashboard is renamed from the home page and from its own menu, as a new version`() {
        setUpAdmin()
        val id = createNote("Reveue")
        val page = loggedIn(createUser("editor"))

        // From the list, where the wrong name is read: no YAML, no edit mode (owner, 2026-09-21).
        page.main().getByRole(AriaRole.LISTITEM).button("Actions").click()
        page.menuItem("Rename").click()
        page.dialog().getByLabel("Name").fill("Revenue")
        page.dialog().button("Rename").click()
        assertThat(page.getByText("Dashboard renamed")).isVisible()
        assertThat(page.main().link("Revenue")).isVisible()

        // And from the dashboard itself, where it is noticed just as often.
        page.openDashboard(id)
        assertThat(page.locator("h1")).hasText("Revenue")
        page.button("Dashboard actions").click()
        page.menuItem("Rename").click()
        page.dialog().getByLabel("Name").fill("Revenue overview")
        page.dialog().button("Rename").click()
        assertThat(page.locator("h1")).hasText("Revenue overview")

        // The title is part of the document, so each rename is a version of its own and the history says so.
        val versions = send("GET", "/api/dashboards/$id/versions", null, 200)
        assertTrue(""""version":3""" in versions, versions)
        assertTrue(""""message":"Renamed to \"Revenue overview\""""" in versions, versions)
    }

    @Test
    fun `a dialog with fields ignores a click outside it, where one that only informs closes`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)

        // What is typed is only kept by the submit button, so the backdrop may not throw it away (owner).
        page.button("Folder").click()
        page.dialog().getByLabel("Name").fill("Sales")
        page.mouse().click(4.0, 4.0)
        assertThat(page.dialog()).isVisible()
        assertThat(page.dialog().getByLabel("Name")).hasValue("Sales")
        // Escape and Cancel still close it, as they always did.
        page.keyboard().press("Escape")
        assertThat(page.dialog()).isHidden()

        // Nothing is lost in a dialog that only informs, so a click outside it closes it.
        page.openUserMenu(ADMIN_NAME)
        page.userMenuItem("About").click()
        assertThat(page.dialog()).isVisible()
        page.mouse().click(4.0, 4.0)
        assertThat(page.dialog()).isHidden()
    }

    @Test
    fun `About shows the version and the origin of the name, in both languages`() {
        setUpAdmin()
        val page = loggedIn(ADMIN_EMAIL)
        page.openUserMenu(ADMIN_NAME)
        page.userMenuItem("About").click()
        assertThat(page.dialog()).containsText("About Ikken")
        assertThat(page.dialog().getByText(java.util.regex.Pattern.compile("^Version \\S+$"))).isVisible()
        assertThat(page.dialog()).containsText("百聞は一見に如かず")
        assertThat(page.dialog()).containsText("hearing it a hundred times doesn't beat seeing it once")
        page.dialog().button("Close").last().click()

        send("PUT", "/api/me/preferences", """{"language":"it"}""", 200, sessionOf(ADMIN_EMAIL))
        page.reload()
        page.openUserMenu(ADMIN_NAME)
        page.userMenuItem("Informazioni").click()
        assertThat(page.dialog()).containsText("sentirlo cento volte non vale vederlo una volta")
        assertThat(page.dialog().getByText(java.util.regex.Pattern.compile("^Versione \\S+$"))).isVisible()
    }

    @Test
    fun `deleting a connection in use lists its dashboards and asks again`() {
        setUpAdmin()
        val example = createExample()
        val page = loggedIn(ADMIN_EMAIL)
        page.navigate(server.url + "/admin/connections")

        page.rowAction("Legacy", "Delete")
        page.dialog().button("Delete").click()
        assertThat(page.dialog()).containsText("These dashboards and saved queries use the connection.")
        assertThat(page.dialog().link("Revenue overview")).isVisible()
        assertThat(page.locator("tbody tr")).hasCount(3)
        page.dialog().button("Delete anyway").click()
        assertThat(page.getByText("Connection deleted")).isVisible()
        assertThat(page.locator("tbody tr")).hasCount(2)

        // A connection nothing uses is deleted by the first confirmation.
        send("DELETE", "/api/dashboards/${example.id}", null, 204)
        send("DELETE", "/api/dashboards/${example.id}/purge", null, 204)
        page.rowAction("Events", "Delete")
        page.dialog().button("Delete").click()
        assertThat(page.getByText("Connection deleted").last()).isVisible()
        assertThat(page.locator("tbody tr")).hasCount(1)
    }
}
