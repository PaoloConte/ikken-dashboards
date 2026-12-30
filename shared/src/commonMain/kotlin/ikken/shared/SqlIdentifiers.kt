package ikken.shared

/** The identifier rules of a dialect. One per registered `DataSourceFactory.type`. */
enum class SqlQuoting { POSTGRESQL, CLICKHOUSE, BIGQUERY }

/** The quoting rules of a connection type; the other types, PostgreSQL and Render, share theirs. */
fun sqlQuotingOf(connectionType: String): SqlQuoting = when (connectionType) {
    "clickhouse" -> SqlQuoting.CLICKHOUSE
    "bigquery" -> SqlQuoting.BIGQUERY
    else -> SqlQuoting.POSTGRESQL
}

/**
 * [name], taken from the catalog, as it must be written in a query (M7 Findings, verified on PostgreSQL 17 and
 * ClickHouse 26.8). PostgreSQL: the rule of its own `quote_ident()` — bare only for `[a-z_][a-z0-9_]*` (unquoted names
 * fold to lower case) that is not a reserved, type-or-function or column-name keyword; else `"…"` with `"` doubled.
 * ClickHouse: names are case-sensitive and keywords are not reserved, so bare for `[A-Za-z_][A-Za-z0-9_]*` except the
 * few words the parser reads as something else; else `` `…` `` with backslash escapes. BigQuery: always `` `…` ``, with
 * the backslash escapes of its strings.
 *
 * Shared because both the schema browser, which shows a name to paste, and the log statements `core` generates
 * (contract 03 §2a) must write it the same way.
 */
fun quoteIdentifier(quoting: SqlQuoting, name: String): String = when (quoting) {
    SqlQuoting.POSTGRESQL ->
        if (POSTGRESQL_BARE.matches(name) && name !in POSTGRESQL_KEYWORDS) name else "\"" + name.replace("\"", "\"\"") + "\""
    SqlQuoting.CLICKHOUSE ->
        if (CLICKHOUSE_BARE.matches(name) && name.lowercase() !in CLICKHOUSE_WORDS) name
        else backticked(name)
    SqlQuoting.BIGQUERY -> backticked(name)
}

private fun backticked(name: String) = "`" + name.replace("\\", "\\\\").replace("`", "\\`") + "`"

private val POSTGRESQL_BARE = Regex("[a-z_][a-z0-9_]*")
private val CLICKHOUSE_BARE = Regex("[A-Za-z_][A-Za-z0-9_]*")

/** PostgreSQL 17: `SELECT word FROM pg_get_keywords() WHERE catcode <> 'U'`. */
private val POSTGRESQL_KEYWORDS = (
    "all analyse analyze and any array as asc asymmetric authorization between bigint binary bit boolean both case cast " +
        "char character check coalesce collate collation column concurrently constraint create cross current_catalog " +
        "current_date current_role current_schema current_time current_timestamp current_user dec decimal default " +
        "deferrable desc distinct do else end except exists extract false fetch float for foreign freeze from full grant " +
        "greatest group grouping having ilike in initially inner inout int integer intersect interval into is isnull join " +
        "json json_array json_arrayagg json_exists json_object json_objectagg json_query json_scalar json_serialize " +
        "json_table json_value lateral leading least left like limit localtime localtimestamp merge_action national " +
        "natural nchar none normalize not notnull null nullif numeric offset on only or order out outer overlaps overlay " +
        "placing position precision primary real references returning right row select session_user setof similar " +
        "smallint some substring symmetric system_user table tablesample then time timestamp to trailing treat trim true " +
        "union unique user using values varchar variadic verbose when where window with xmlattributes xmlconcat " +
        "xmlelement xmlexists xmlforest xmlnamespaces xmlparse xmlpi xmlroot xmlserialize xmltable"
    ).split(' ').toSet()

/**
 * ClickHouse 26.8: of the 421 one-word entries of `system.keywords`, only `all`, `distinct`, `false`, `not`, `null`,
 * `top` and `true` did not read back a column of that name unquoted; `inf`, `infinity` and `nan` are literals.
 */
private val CLICKHOUSE_WORDS = setOf("all", "distinct", "false", "inf", "infinity", "nan", "not", "null", "top", "true")
