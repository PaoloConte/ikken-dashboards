package ikken.e2e

import org.testcontainers.clickhouse.ClickHouseContainer
import org.testcontainers.containers.Container
import org.testcontainers.postgresql.PostgreSQLContainer
import kotlin.test.assertEquals

/** A real database for the connection screens, as the connection form needs it. */
class Database(val type: String, val host: String, val port: Int, val database: String, private val runSql: (String) -> Container.ExecResult) {
    /** Runs [sql] as the administrator of the database, e.g. the SQL the UI suggests; returns what the client printed. */
    fun admin(sql: String): String {
        val result = runSql(sql)
        assertEquals(0, result.exitCode, result.stderr)
        return result.stdout.trim()
    }

    /** [extraSettings] are more members of `settings`, e.g. `"max_concurrent_queries":1`; [limits] is the JSON object of `limits`. */
    fun connectionJson(name: String, username: String, password: String = Databases.PASSWORD, extraSettings: String = "", limits: String? = null) =
        """{"name":"$name","type":"$type","password":"$password","settings":{"host":"$host","port":$port,"database":"$database","username":"$username"${extraSettings.takeIf { it.isNotEmpty() }?.let { ",$it" }.orEmpty()}}${limits?.let { ""","limits":$it""" }.orEmpty()}}"""
}

/** One PostgreSQL and one ClickHouse server per test JVM, started on first use and stopped by Testcontainers' Ryuk. */
object Databases {
    const val PASSWORD = "secret"

    /**
     * Superuser `admin`; `reader` can only read. Seed: `countries` (3 rows) and `accounts` — 30 rows `Account 01`…`30`
     * with `mrr` = n × 1234.5, `churn` = (n − 15) / 100, dates from 2026-01-02, a null `note` every fifth row. For the
     * schema browser: `"Order Items"` (2 rows), whose names need quoting (`"user"` is reserved, `"Qty"` has a capital),
     * with comments, and the schema `archive` with `old_accounts`.
     *
     * For the logs page: `app_log`, five rows between [LOG_FROM] and [LOG_TO] with `jsonb` attributes and no
     * severity column at all, three of them sharing one instant and one with no attributes at all.
     */
    val postgres: Database by lazy {
        val container = PostgreSQLContainer("postgres:17").withUsername(ADMIN).withPassword(PASSWORD).apply { start() }
        Database("postgres", container.host, container.firstMappedPort, container.databaseName) { sql ->
            container.execInContainer("psql", "-At", "-v", "ON_ERROR_STOP=1", "-U", ADMIN, "-d", container.databaseName, "-c", sql)
        }.apply {
            admin(
                """
                CREATE ROLE reader LOGIN PASSWORD '$PASSWORD';
                CREATE TABLE countries (code text, name text);
                INSERT INTO countries VALUES ('IT', 'Italy'), ('FR', 'France'), ('DE', 'Germany');
                CREATE TABLE accounts AS
                  SELECT 'Account ' || lpad(n::text, 2, '0') AS name,
                         (ARRAY['IT', 'FR', 'DE'])[n % 3 + 1] AS country,
                         (n * 1234.5)::numeric AS mrr,
                         ((n - 15) / 100.0)::float8 AS churn,
                         DATE '2026-01-01' + n AS signed_up,
                         TIMESTAMPTZ '2026-03-01 23:30:00+00' + n * INTERVAL '1 hour' AS last_seen,
                         CASE WHEN n % 5 = 0 THEN NULL ELSE 'note ' || n END AS note
                  FROM generate_series(1, 30) AS n;
                CREATE TABLE "Order Items" ("user" text, "Qty" int, price numeric);
                INSERT INTO "Order Items" VALUES ('ada', 2, 9.5), ('bob', 1, 20);
                COMMENT ON TABLE "Order Items" IS 'One row per ordered product';
                COMMENT ON COLUMN "Order Items"."Qty" IS 'Ordered quantity';
                CREATE TABLE app_log (at timestamptz NOT NULL, service text, message text, attrs jsonb);
                INSERT INTO app_log VALUES
                  ('2026-03-28 01:00:00+00', 'web', 'served', '{"host": "a1", "latency": 20}'),
                  ('2026-03-28 01:10:00+00', 'search', 'Timed OUT while reading', '{"host": "a1", "latency": 250}'),
                  ('2026-03-28 01:20:00+00', 'search', 'no route', '{"host": "b2", "latency": "slow"}'),
                  ('2026-03-28 01:20:00+00', 'booking', 'retrying', '{}'),
                  ('2026-03-28 01:20:00+00', 'booking', 'gave up', NULL);
                CREATE SCHEMA archive;
                CREATE TABLE archive.old_accounts (name text);
                GRANT USAGE ON SCHEMA archive TO reader;
                GRANT SELECT ON ALL TABLES IN SCHEMA public, archive TO reader;
                """.trimIndent(),
            )
        }
    }

    /**
     * `admin` can write, `sel` has only SELECT grants, the profile of `ro1` is a plain `readonly = 1`. Seed: `signups`,
     * six rows in the last seven days: Organic 4 (pro 2, ent 1, free 1), Paid search 2 (pro 1, ent 1); `Page Views`
     * (2 rows), whose names need quoting (`Path` keeps its capital unquoted, `all` does not read as a column).
     *
     * For the logs page: `logs`, 600 rows every six seconds from [LOG_FROM], keyed and partitioned as a log table
     * is, with a `Map` of attributes, three severities and three services. Row 100, at 01:10:00, is `web` / `warn`
     * with `host = a1` and `latency = 120`, and is the only one whose message is `Timed OUT while reading`; the
     * others are `line <n>`. Every level appears 200 times.
     *
     * The ages are relative to the start of the container and at least 12 hours away from every range the tests use
     * (24 hours, 3 days, 7 days), because a relative range ends at the request's "now" truncated to 10 s (contract 03
     * §4): a row of exactly 3 days would be inside `last=3d` only in the 10 s window in which it was written. Holds
     * while the container is younger than 24 hours.
     */
    val clickhouse: Database by lazy {
        val container = ClickHouseContainer("clickhouse/clickhouse-server:26.8")
            .withUsername(ADMIN)
            .withPassword(PASSWORD)
            .withEnv("CLICKHOUSE_DEFAULT_ACCESS_MANAGEMENT", "1")
            .apply { start() }
        Database("clickhouse", container.host, container.getMappedPort(8123), "default") { sql ->
            container.execInContainer("clickhouse-client", "--user", ADMIN, "--password", PASSWORD, "--query", sql)
        }.apply {
            admin(
                """
                CREATE USER sel IDENTIFIED BY '$PASSWORD';
                CREATE USER ro1 IDENTIFIED BY '$PASSWORD' SETTINGS readonly = 1;
                GRANT SELECT ON default.* TO sel, ro1;
                CREATE TABLE default.signups (ts DateTime, channel String, plan String) ENGINE = MergeTree ORDER BY ts;
                INSERT INTO default.signups VALUES
                  (now() - INTERVAL 36 HOUR, 'Organic', 'pro'), (now() - INTERVAL 36 HOUR, 'Organic', 'pro'),
                  (now() - INTERVAL 48 HOUR, 'Paid search', 'pro'), (now() - INTERVAL 48 HOUR, 'Paid search', 'ent'),
                  (now() - INTERVAL 5 DAY, 'Organic', 'ent'), (now() - INTERVAL 5 DAY, 'Organic', 'free');
                CREATE TABLE default.logs (
                  timestamp DateTime64(3, 'UTC'), day Date, app LowCardinality(String),
                  level LowCardinality(String), message String, attrs Map(String, String), payload String
                ) ENGINE = MergeTree PARTITION BY day PRIMARY KEY (timestamp, app) ORDER BY (timestamp, app);
                INSERT INTO default.logs
                  SELECT toDateTime64('$LOG_HOUR_START', 3, 'UTC') + INTERVAL (number * 6) SECOND AS timestamp,
                         toDate(timestamp) AS day,
                         ['web', 'search', 'booking'][intDiv(number, 3) % 3 + 1] AS app,
                         ['info', 'warn', 'error'][number % 3 + 1] AS level,
                         if(number = 100, 'Timed OUT while reading', concat('line ', toString(number))) AS message,
                         map('host', if(number % 2 = 0, 'a1', 'b2'), 'latency', toString(20 + number % 300)) AS attrs,
                         -- A plain text column holding a document: the row detail is expected to read it as a tree.
                         concat('{"fare":{"total":', toString(number), '},"currency":"USD"}') AS payload
                  FROM numbers(600);
                -- A native JSON column whose `pricing` is text holding JSON in one row, as a shipper writes an object
                -- with too many keys, and an object in the next: the list shows a key under it from either.
                CREATE TABLE default.json_logs (
                  timestamp DateTime64(3, 'UTC'), app LowCardinality(String), message String, attrs JSON(max_dynamic_paths=256)
                ) ENGINE = MergeTree ORDER BY timestamp;
                INSERT INTO default.json_logs VALUES
                  ('2026-03-28 01:00:00.000', 'billing', 'priced as text', '{"host":"a1","pricing":"{\\"unitPrice\\":246.59,\\"id\\":\\"p4RZ\\"}"}'),
                  ('2026-03-28 01:00:10.000', 'billing', 'priced as an object', '{"host":"b2","pricing":{"unitPrice":80.93,"id":"Hs6f"}}'),
                  ('2026-03-28 01:00:20.000', 'billing', 'not priced', '{"host":"a1"}');
                CREATE TABLE default.`Page Views` (Path String, `all` UInt32) ENGINE = MergeTree ORDER BY Path;
                INSERT INTO default.`Page Views` VALUES ('/home', 12), ('/pricing', 7);
                """.trimIndent(),
            )
        }
    }

    private const val ADMIN = "admin"

    /** The hour the log fixtures live in; a fixed range, so a test's answer does not depend on when it runs. */
    const val LOG_HOUR_START = "2026-03-28 01:00:00"
    const val LOG_FROM = "2026-03-28T01:00:00Z"
    const val LOG_TO = "2026-03-28T02:00:00Z"
}
