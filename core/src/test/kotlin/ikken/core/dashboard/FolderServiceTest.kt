package ikken.core.dashboard

import ikken.core.auth.CoreError
import ikken.core.auth.CoreError.Conflict.Reason
import ikken.core.auth.assertError
import ikken.core.auth.orFail
import ikken.core.auth.test
import ikken.shared.FieldErrors
import ikken.shared.VersionSource
import kotlin.test.Test
import kotlin.test.assertEquals

class FolderServiceTest {
    private val fixture = DashboardFixture()
    private val service = fixture.folders

    @Test
    fun foldersHaveUniqueNamesAndAreDeletedOnlyWhenEmpty() = test {
        val admin = fixture.base.admin()
        val sales = service.create(admin, " Sales ").orFail()
        assertEquals("Sales", sales.name)
        service.create(admin, "Sales").assertError(CoreError.Conflict(Reason.FOLDER_NAME_TAKEN))
        service.create(admin, " ").assertError(CoreError.Invalid(listOf(FieldErrors.blank("name"))))
        val ops = service.create(admin, "Ops").orFail()
        assertEquals(listOf("Ops", "Sales"), service.list(admin).orFail().map { it.name })

        service.rename(admin, ops.id, "Sales").assertError(CoreError.Conflict(Reason.FOLDER_NAME_TAKEN))
        service.rename(admin, ops.id, "").assertError(CoreError.Invalid(listOf(FieldErrors.blank("name"))))
        service.rename(admin, "missing", "X").assertError(CoreError.NotFound)
        assertEquals(ops.copy(name = "Operations"), service.rename(admin, ops.id, "Operations").orFail())
        assertEquals(sales, service.rename(admin, sales.id, "Sales").orFail())

        // A soft-deleted dashboard still occupies its folder: it can be restored into it.
        val dashboard = fixture.dashboards.create(admin, DocumentInput.Yaml(EXAMPLE_YAML), sales.id, null, VersionSource.API).orFail().dashboard
        fixture.dashboards.delete(admin, dashboard.id).orFail()
        service.delete(admin, sales.id).assertError(CoreError.Conflict(Reason.FOLDER_NOT_EMPTY))
        fixture.dashboards.purge(admin, dashboard.id).orFail()
        service.delete(admin, sales.id).orFail()
        service.delete(admin, sales.id).assertError(CoreError.NotFound)
        assertEquals(listOf("Operations"), service.list(admin).orFail().map { it.name })
    }
}
