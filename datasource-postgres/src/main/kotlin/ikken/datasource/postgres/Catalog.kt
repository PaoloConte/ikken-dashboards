package ikken.datasource.postgres

import ikken.shared.ColumnInfo
import java.sql.ResultSet

/** Catalog queries of contract 04 §3 and §4. Schemas whose name starts with `pg_` are reserved for the system. */
internal object Catalog {
    private const val USER_SCHEMA = "n.nspname !~ '^pg_' AND n.nspname <> 'information_schema'"
    private const val RELATIONS = "c.relkind IN ('r', 'p', 'v', 'm', 'f')"

    /** The visibility rule of `information_schema.tables`, which does not list materialized views. */
    private const val VISIBLE = """(
        pg_has_role(c.relowner, 'USAGE')
        OR has_table_privilege(c.oid, 'SELECT, INSERT, UPDATE, DELETE, TRUNCATE, REFERENCES, TRIGGER')
        OR has_any_column_privilege(c.oid, 'SELECT, INSERT, UPDATE, REFERENCES'))"""

    /**
     * Write-capable (contract 04 §4) = superuser, or a table-level or column-level write privilege on any relation
     * outside the system schemas, held directly, through a role or as owner. TEMP and CREATE are not looked at.
     */
    const val CONNECTION_REPORT = """
        SELECT current_setting('server_version') AS version,
               (SELECT rolsuper FROM pg_roles WHERE rolname = current_user) AS superuser,
               EXISTS (
                   SELECT 1 FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                   WHERE $RELATIONS AND $USER_SCHEMA
                     AND (has_any_column_privilege(c.oid, 'INSERT, UPDATE') OR has_table_privilege(c.oid, 'DELETE, TRUNCATE'))
               ) AS can_write"""

    const val SCHEMAS = """
        SELECT n.schema_name AS name FROM information_schema.schemata n
        WHERE n.schema_name !~ '^pg_' AND n.schema_name <> 'information_schema' ORDER BY 1"""

    const val TABLES = """
        SELECT c.relname AS name,
               CASE c.relkind WHEN 'r' THEN 'table' WHEN 'p' THEN 'partitioned table' WHEN 'v' THEN 'view'
                              WHEN 'm' THEN 'materialized view' ELSE 'foreign table' END AS kind,
               obj_description(c.oid, 'pg_class') AS comment,
               CASE WHEN c.relkind IN ('r', 'p', 'm') AND c.reltuples >= 0 THEN c.reltuples::bigint END AS approx_rows
        FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = ? AND $RELATIONS AND $VISIBLE
        ORDER BY 1"""

    const val COLUMNS = """
        SELECT obj_description(c.oid, 'pg_class') AS table_comment,
               a.attname AS name,
               format_type(a.atttypid, a.atttypmod) AS native_type,
               CASE WHEN t.typtype = 'd' THEN t.typbasetype ELSE t.oid END AS type_oid,
               NOT a.attnotnull AS nullable,
               col_description(c.oid, a.attnum) AS comment,
               EXISTS (SELECT 1 FROM pg_index i
                       WHERE i.indrelid = c.oid AND i.indisprimary AND a.attnum = ANY (i.indkey)) AS primary_key
        FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        LEFT JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped
        LEFT JOIN pg_type t ON t.oid = a.atttypid
        WHERE n.nspname = ? AND c.relname = ? AND $RELATIONS AND $VISIBLE
        ORDER BY a.attnum"""

    fun column(row: ResultSet) = ColumnInfo(
        name = row.getString("name"),
        nativeType = row.getString("native_type"),
        type = columnType(row.getInt("type_oid")),
        nullable = row.getBoolean("nullable"),
        comment = row.getString("comment"),
        keyHints = if (row.getBoolean("primary_key")) listOf("primary_key") else emptyList(),
    )

    /** Shown when the configured user can write. Least privilege: one grant block per schema to expose. */
    fun readOnlyUserSql(database: String): String {
        val quotedDatabase = "\"" + database.replace("\"", "\"\"") + "\""
        return """
            CREATE ROLE ikken_readonly LOGIN PASSWORD 'change-me';
            GRANT CONNECT ON DATABASE $quotedDatabase TO ikken_readonly;
            -- Repeat for every schema the dashboards may read:
            GRANT USAGE ON SCHEMA public TO ikken_readonly;
            GRANT SELECT ON ALL TABLES IN SCHEMA public TO ikken_readonly;
            -- Covers tables created later by the role that runs this statement:
            ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT ON TABLES TO ikken_readonly;
        """.trimIndent()
    }
}
