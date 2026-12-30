package ikken.datasource.postgres

import ikken.shared.ConnectionReport
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Contract 04 §4. */
class WriteCapabilityTest {
    init {
        Postgres.admin(
            "CREATE SCHEMA IF NOT EXISTS app",
            "CREATE TABLE IF NOT EXISTS app.orders (id int, note text)",
            "CREATE TABLE IF NOT EXISTS app.other (id int)",
            // Since PostgreSQL 15 PUBLIC no longer has CREATE on schema public; older servers grant it by default.
            "GRANT CREATE ON SCHEMA public TO PUBLIC",
            "GRANT USAGE ON SCHEMA app TO PUBLIC",
        )
    }

    private fun report(role: String, vararg grants: String): ConnectionReport {
        Postgres.admin("DROP OWNED BY $role".takeIf { roleExists(role) } ?: "SELECT 1", "DROP ROLE IF EXISTS $role", "CREATE ROLE $role LOGIN PASSWORD 'pw'", *grants)
        return Postgres.open(role, "pw").use { runBlocking { it.test() }.ok() }
    }

    private fun roleExists(role: String) =
        Postgres.adminValue("SELECT count(*) FROM pg_roles WHERE rolname = '$role'") { it.getInt(1) } == 1

    @Test
    fun `a superuser is write-capable and gets the SQL of a read-only role`() {
        val report = runBlocking { Postgres.superuser.test() }.ok()
        assertTrue(report.writeCapable)
        assertTrue(Regex("""^\d+\.""").containsMatchIn(report.serverVersion), report.serverVersion)
        assertNotNull(report.readOnlyUserSql)
    }

    @Test
    fun `any write privilege on one user table makes the role write-capable`() {
        val grants = mapOf(
            "w_insert" to "GRANT INSERT ON app.orders TO w_insert",
            "w_update" to "GRANT UPDATE ON app.orders TO w_update",
            "w_delete" to "GRANT DELETE ON app.orders TO w_delete",
            "w_truncate" to "GRANT TRUNCATE ON app.orders TO w_truncate",
            "w_column" to "GRANT UPDATE (note) ON app.orders TO w_column",
            "w_owner" to "ALTER TABLE app.other OWNER TO w_owner",
            "w_all_data" to "GRANT pg_write_all_data TO w_all_data",
            "w_superuser" to "ALTER ROLE w_superuser SUPERUSER",
        )
        for ((role, grant) in grants) assertTrue(report(role, grant).writeCapable, role)
    }

    @Test
    fun `a write privilege inherited from a group role counts`() {
        Postgres.admin("DROP OWNED BY writers".takeIf { roleExists("writers") } ?: "SELECT 1", "DROP ROLE IF EXISTS w_member", "DROP ROLE IF EXISTS writers", "CREATE ROLE writers", "GRANT INSERT ON app.orders TO writers")
        assertTrue(report("w_member", "GRANT writers TO w_member").writeCapable)
    }

    @Test
    fun `a role with only what PUBLIC has - TEMP and schema CREATE - is not write-capable`() {
        val report = report("plain")
        assertEquals(false, report.writeCapable)
        assertNull(report.readOnlyUserSql)
        val privileges = Postgres.adminValue(
            "SELECT has_database_privilege('plain', current_database(), 'TEMP'), has_schema_privilege('plain', 'public', 'CREATE')",
        ) { it.getBoolean(1) to it.getBoolean(2) }
        assertEquals(true to true, privileges)
    }

    @Test
    fun `a role that can only read is not write-capable`() {
        assertEquals(false, report("r_select", "GRANT SELECT ON ALL TABLES IN SCHEMA app TO r_select").writeCapable)
        assertEquals(false, report("r_all_data", "GRANT pg_read_all_data TO r_all_data").writeCapable)
    }

    @Test
    fun `the suggested SQL creates a role that passes the check and can read`() {
        val sql = assertNotNull(runBlocking { Postgres.superuser.test() }.ok().readOnlyUserSql)
        Postgres.admin(
            "DROP OWNED BY ikken_readonly".takeIf { roleExists("ikken_readonly") } ?: "SELECT 1", "DROP ROLE IF EXISTS ikken_readonly",
            "CREATE TABLE IF NOT EXISTS public.readable (id int)", sql, "CREATE TABLE IF NOT EXISTS public.created_later (id int)",
        )
        Postgres.open("ikken_readonly", "change-me").use { readOnly ->
            assertEquals(false, runBlocking { readOnly.test() }.ok().writeCapable)
            assertEquals(listOf("0", "0"), readOnly.run("SELECT (SELECT count(*) FROM readable), (SELECT count(*) FROM created_later)").ok().singleRow())
        }
    }
}
