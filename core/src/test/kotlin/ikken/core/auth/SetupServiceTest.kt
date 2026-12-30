package ikken.core.auth

import ikken.shared.Role
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SetupServiceTest {
    private val fixture = Fixture()

    @Test
    fun createsTheFirstAdminOnlyOnce() = test {
        assertTrue(fixture.setup.isRequired())

        val admin = fixture.setup.createFirstAdmin(" Admin@Example.com ", "Admin", Fixture.PASSWORD).orFail()
        assertEquals("admin@example.com", admin.email)
        assertEquals(Role.ADMIN, admin.role)
        assertFalse(fixture.setup.isRequired())

        fixture.setup.createFirstAdmin("other@example.com", "Other", Fixture.PASSWORD)
            .assertError(CoreError.Conflict(CoreError.Conflict.Reason.SETUP_COMPLETED))
        assertEquals(1, fixture.store.users.list().size)
    }

    @Test
    fun rejectsInvalidInput() = test {
        val error = fixture.setup.createFirstAdmin("not-an-email", " ", "short")
        assertEquals(
            listOf("email", "display_name", "password"),
            assertIs<CoreError.Invalid>(error).errors.map { it.path },
        )
        assertTrue(fixture.setup.isRequired())
    }
}
