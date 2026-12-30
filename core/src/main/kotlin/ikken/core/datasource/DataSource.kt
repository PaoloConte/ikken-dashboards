package ikken.core.datasource

import ikken.core.auth.CoreError
import ikken.shared.ConnectionReport
import ikken.shared.ConnectionSettings
import ikken.shared.QueryKind
import ikken.shared.QueryLimit
import ikken.shared.QueryResult
import ikken.shared.SchemaInfo
import ikken.shared.TableDetails
import ikken.shared.TableInfo
import ikken.shared.VariableType
import io.paoloconte.itsok.Result
import java.time.LocalDate
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * One per datasource type, registered in `server` (contract 04 §1). Adding a type = a module implementing
 * [DataSourceFactory] and [DataSource].
 */
interface DataSourceFactory {
    /** Value of `Connection.type`, e.g. `clickhouse`, `postgres`. */
    val type: String

    fun settingsSchema(): ConnectionSettingsSchema

    /**
     * Creates the datasource of one connection. Must not do network I/O and must not throw when the server is
     * unreachable or the credentials are wrong: that is reported by the [DataSource] functions as
     * [ikken.core.auth.QueryError.ConnectionFailed].
     */
    fun open(settings: ConnectionSettings, secret: Secret): DataSource
}

/** What the admin form needs beyond the common fields of [ConnectionSettings] (contract 04 §2). */
data class ConnectionSettingsSchema(
    val defaultPort: Int,
    val defaultTlsPort: Int,
    /**
     * False for a type that reaches no host of the admin's (Render's API, ADR 0033): its form asks for the key only,
     * and host, port, database, username and TLS are neither asked for nor checked.
     */
    val usesEndpoint: Boolean = true,
)

/** A clear-text connection password. Never logged, serialized or returned. */
class Secret(val value: String) {
    override fun toString() = "Secret(***)"
}

/**
 * An open connection to one database: owns its pool / client, is used concurrently and lives until [close].
 *
 * Every function converts the failures of its driver into the [ikken.core.auth.QueryError] kinds `ConnectionFailed`,
 * `Timeout`, `ReadOnlyViolation` and `DatabaseError`; driver exceptions never escape. Introspection runs through the
 * same guarded path as [execute].
 */
interface DataSource : AutoCloseable {
    /** Lexical rules of this database's SQL, used by `core` to locate placeholders and to gate statements. */
    val syntax: SqlSyntax

    /** How SQL is written for this database, for the statements `core` generates itself (contract 04 §1a). */
    val writer: SqlWriter

    /** Connectivity, server version and the write-capability check of contract 04 §4. */
    suspend fun test(): Result<ConnectionReport, CoreError>

    /**
     * Runs [query] with all [guards] applied. Placeholders are rendered into the native parameter syntax and values
     * are bound through the driver, never concatenated into SQL. The result has `cached = false` and the measured
     * `durationMs`.
     */
    suspend fun execute(query: BoundQuery, guards: Guards): Result<QueryResult, CoreError>

    /**
     * [query] with every placeholder replaced by a literal of this database's SQL that has the bound value, for people
     * to read and to paste into a database client. Never executed here: [execute] binds values through the driver.
     *
     * [keep] names placeholders written back as `{{name}}` instead of a literal. It is for a statement handed to
     * somewhere that resolves those names itself — the logs page's search, opened in Explore with `from` and `to`
     * left standing, so the range stays a range and the time picker still drives it (contract 08 §3b).
     */
    fun inline(query: BoundQuery, keep: Set<String> = emptySet()): String

    /** ClickHouse databases / PostgreSQL schemas visible to the database user, system ones excluded. */
    suspend fun listSchemas(): Result<List<SchemaInfo>, CoreError>
    suspend fun listTables(schema: String): Result<List<TableInfo>, CoreError>

    /** `DatabaseError` when the table does not exist or is not visible. */
    suspend fun describeTable(schema: String, table: String): Result<TableDetails, CoreError>
}

/**
 * Lexical differences between SQL dialects that decide where literals, identifiers and comments end. Common to all:
 * `'…'` strings, `--` line comments and `/* … */` comments.
 */
data class SqlSyntax(
    /**
     * True when a backslash escapes the next character inside every `'…'`, `"…"` and `` `…` `` (ClickHouse). When
     * false only `E'…'` strings have backslash escapes (PostgreSQL with `standard_conforming_strings = on`).
     */
    val backslashEscapes: Boolean,
    /** `` `…` `` quotes an identifier. */
    val backtickIdentifiers: Boolean,
    /** `#!` and `# ` start a line comment. */
    val hashComments: Boolean,
    /** `//` starts a line comment. */
    val slashSlashComments: Boolean,
    /**
     * The rules of GoogleSQL (BigQuery) where the others agree on something else: `"…"` is a string and not an
     * identifier, `'''…'''` and `"""…"""` are strings, a doubled quote does not escape one, every `#` starts a line
     * comment, block comments do not nest and there is no dollar quoting.
     */
    val googleSql: Boolean = false,
)

/** `{{name}}` in [BoundQuery.sql]; [range] covers the braces. */
data class Placeholder(val name: String, val range: IntRange)

/**
 * A validated SQL template with its values (contract 03 §3).
 *
 * @property sql the author's text, unchanged; exactly one statement that passed the statement gate.
 * @property placeholders every occurrence in [sql], in text order; a name used twice appears twice.
 * @property bindings one typed value for each distinct placeholder name.
 */
data class BoundQuery(val sql: String, val placeholders: List<Placeholder>, val bindings: Map<String, QueryValue>) {
    /**
     * [sql] with each placeholder replaced by [parameter], called in text order: `{ _, _ -> "?" }` for positional
     * binding, or a named typed parameter such as `{name:Type}`. [text] rewrites the author's SQL between
     * placeholders, for drivers that need characters of it escaped; placeholders are always in code, so each piece
     * holds only whole literals, identifiers and comments.
     */
    fun render(
        text: (String) -> String = { it },
        parameter: (Placeholder, QueryValue) -> String,
    ): String = buildString {
        var position = 0
        for (placeholder in placeholders) {
            append(text(sql.substring(position, placeholder.range.first)))
            append(parameter(placeholder, bindings.getValue(placeholder.name)))
            position = placeholder.range.last + 1
        }
        append(text(sql.substring(position)))
    }
}

/** A typed value to bind. Instants are UTC; the datasource forces the session time zone to UTC (contract 03 §3). */
sealed interface QueryValue {
    val type: VariableType
}

sealed interface ScalarValue : QueryValue

data class StringValue(val value: String) : ScalarValue {
    override val type get() = VariableType.STRING
}

data class IntValue(val value: Long) : ScalarValue {
    override val type get() = VariableType.INT
}

data class FloatValue(val value: Double) : ScalarValue {
    override val type get() = VariableType.FLOAT
}

data class BoolValue(val value: Boolean) : ScalarValue {
    override val type get() = VariableType.BOOL
}

data class DateValue(val value: LocalDate) : ScalarValue {
    override val type get() = VariableType.DATE
}

data class DateTimeValue(val value: Instant) : ScalarValue {
    override val type get() = VariableType.DATETIME
}

/** SQL NULL of [type]: an optional variable without a value (contract 03 §3). */
data class NullValue(override val type: VariableType) : QueryValue

/**
 * A `column` variable (contract 02 §2, 03 §3): [value] names an identifier the viewer chose from the filter's fixed
 * options. Written into the statement by the datasource as a quoted identifier (`04` §1a) — never bound as a value, so
 * `render` special-cases it — which is injection-safe; an unexpected value can at most name a column that does not
 * exist.
 */
data class IdentifierValue(val value: String) : QueryValue {
    override val type get() = VariableType.COLUMN
}

/** Bound as one array parameter of element [type]; may be empty, which matches no rows. Every item has [type]. */
data class ListValue(override val type: VariableType, val items: List<ScalarValue>) : QueryValue

/**
 * Applied to every execution (contract 03 §5). Read-only is not a field because it is always on.
 *
 * @property timeout enforced by the database and by the client; exceeding it is `QueryError.Timeout`.
 * @property rowLimit at most this many rows are returned; when more exist the result has `truncated = true`.
 */
data class Guards(val timeout: Duration, val rowLimit: Int) {
    /** Instance defaults of contract 03 §5. */
    companion object {
        val PANEL = QueryKind.PANELS.guards(null)
        val FILTER_OPTIONS = QueryKind.FILTER_OPTIONS.guards(null)
        /** Ad-hoc queries of MCP: their rows go to a model. */
        val AD_HOC = QueryKind.MCP.guards(null)
        /** Ad-hoc queries of the Explore page: a person runs them by hand and waits for them. */
        val EXPLORE = QueryKind.EXPLORE.guards(null)

        /**
         * One page of the logs list (contract 08 §3). The page size is in the statement's own `LIMIT`; this only
         * backstops it, and sits above it so that `truncated` never fires on a full page. 60 s, as Explore has
         * (owner, 2026-09-23): one window of a selective search over a table not sorted by its instant reads it whole.
         */
        val LOG_SEARCH = Guards(60.seconds, 1_000)

        /** Buckets times severities. */
        val LOG_HISTOGRAM = Guards(30.seconds, 5_000)

        /**
         * The values of one facet column over the range (contract 08 §3c). The count is in the statement's own
         * `LIMIT`; a range of days grouped by one column takes as long as the histogram may.
         */
        val LOG_FACET = Guards(30.seconds, 1_000)

        /** One row, read by its key. */
        val LOG_ROW = Guards(10.seconds, 10)
    }
}

/** The guards of this kind under a connection's own [limit]: its built-in ones where [limit] sets nothing. */
fun QueryKind.guards(limit: QueryLimit?): Guards =
    Guards((limit?.timeoutSeconds ?: defaultTimeoutSeconds).seconds, limit?.rowLimit ?: defaultRowLimit)
