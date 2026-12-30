package ikken.web.explore

import ikken.shared.SqlQuoting
import ikken.shared.quoteIdentifier
import ikken.shared.sqlQuotingOf
import ikken.web.ui.SqlDialect

/** The editor dialect of a connection type (`DataSourceFactory.type`). */
fun sqlDialectOf(connectionType: String): SqlDialect = when (sqlQuotingOf(connectionType)) {
    SqlQuoting.CLICKHOUSE -> SqlDialect.CLICKHOUSE
    SqlQuoting.BIGQUERY -> SqlDialect.BIGQUERY
    SqlQuoting.POSTGRESQL -> SqlDialect.POSTGRESQL
}

/** [name] as it must be written in a query of this dialect; the rules live in `shared` (`quoteIdentifier`). */
fun quoteIdentifier(dialect: SqlDialect, name: String): String = quoteIdentifier(dialect.quoting, name)

private val SqlDialect.quoting: SqlQuoting
    get() = when (this) {
        SqlDialect.CLICKHOUSE -> SqlQuoting.CLICKHOUSE
        SqlDialect.BIGQUERY -> SqlQuoting.BIGQUERY
        SqlDialect.POSTGRESQL -> SqlQuoting.POSTGRESQL
    }
