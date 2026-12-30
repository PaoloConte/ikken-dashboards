# BigQuery

A **BigQuery** connection lets dashboards, Explore, MCP clients, [logs](logs.md) and [alerts](alerts.md) query the
datasets of a Google Cloud project, in GoogleSQL.

## Adding the connection

1. In Google Cloud, create a service account for Ikken. Give it **BigQuery Job User** (`roles/bigquery.jobUser`) on the
   project and **BigQuery Data Viewer** (`roles/bigquery.dataViewer`) on the datasets dashboards may read, nothing
   more.
2. Create a **JSON key** for it.
3. **Admin → Connections → New connection**, type **BigQuery**: paste the whole key file. It is stored encrypted with
   the master key and never shown again. There is no host, port, user or TLS.

Queries run in, and are billed to, the project of the key. "Query limits" and "Queries at once" work as for any other
connection.

BigQuery has no read-only mode for a query. Ikken asks BigQuery what each statement is (a dry run, which runs nothing
and is not billed) and runs it only when it is a `SELECT`. Ikken does **not** check whether the service account can
write, so no warning is shown if it can: its roles are the real boundary.

## Cost

On-demand pricing bills every query by the bytes it reads, at least 10 MiB, and panels that refresh and alerts run
queries all day. Ikken sets no limit: use BigQuery's custom quotas on the project or on the user, filter on the
partitioning column, and select only the columns a panel needs.

## Writing queries

- `{{from}}` and `{{to}}` are `TIMESTAMP`. A `DATETIME` column has no time zone: write `TIMESTAMP(col)` to compare it.
  In results it is read as UTC. The time column of a log source must be a `TIMESTAMP`.
- A list variable: `col IN UNNEST({{v}})`.
- A chart over time:

```sql
SELECT TIMESTAMP_SECONDS(CAST(FLOOR(UNIX_SECONDS(ts) / {{interval_seconds}}) AS INT64) * {{interval_seconds}}) AS t, COUNT(*) AS n
FROM `my_dataset`.`events`
WHERE ts >= {{from}} AND ts < {{to}}
GROUP BY t ORDER BY t
```

- A table of another project: `` `project.dataset.table` ``, if the service account may read it.
- `EXPLAIN`, `SHOW` and `DESCRIBE` do not work.
- The logs page does not read the keys of `JSON` columns.
