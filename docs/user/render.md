# Render metrics

A **Render** connection lets dashboards, Explore, MCP clients and [alerts](alerts.md) read the metrics of your
services, PostgreSQL databases and Key Value instances on [Render](https://render.com), with the same SQL they use
for any other connection. Ikken calls Render's metrics API with `GET` requests only; it never changes anything on
Render.

## Adding the connection

**Admin → Connections → New connection**, type **Render**. The form asks for a name and the **API key** (created in
your Render account settings). It is stored encrypted with the master key and never shown again. There is no host,
port or TLS: Ikken always calls `api.render.com`. Saving checks the key. "Query limits" and "Queries at once" work as
for any [connection](connections.md#adding-a-connection).

Ikken only sends `GET` requests, but what the key itself is allowed to do is decided by Render, and Ikken cannot
narrow it (the key's scope has not been checked): create it for this purpose, and treat it as a secret of your Render
account.

## Tables

One schema, `render`, with one table for each metric. Every table has `time` (UTC), `value`, `unit`, `resource` (the id
Render gives: `srv-…` for a service, `dpg-…` PostgreSQL, `red-…` Key Value) and the labels of its metric:

| Table | What `value` is | Other columns |
|---|---|---|
| `cpu` | CPU used, in cores | `instance` |
| `memory` | Memory used, in bytes | `instance` |
| `disk_usage` | Disk used, in bytes | `instance` |
| `disk_capacity` | Disk size, in bytes | `instance` |
| `http_requests` | Requests in the point | `host`, `status_code` |
| `http_latency` | Latency in seconds at a quantile | `host`, `status_code`, `quantile` |
| `bandwidth` | Outbound traffic, in MB; one point an hour | |

Other Render metrics (connections, task runs…) are not offered yet.

## Writing a query

The statement **must filter `resource`** in its `WHERE`, written `resource = 'srv-…'` or `resource IN ('srv-…', …)`
(a `{{variable}}` works too). Render answers nothing without one, so a statement without it is refused before any
request. An `OR` or an expression around `resource` is not understood and is refused as well, and so is anything but a single
`SELECT` (a `UNION`, a subquery, a `WITH`): its own `WHERE` would not be read. An empty list (a multi-select with
nothing chosen) asks Render for nothing and gives no rows. `http_latency`
must also filter `quantile`, e.g. `AND quantile = 0.99`.

```sql
SELECT bucket(time, {{interval_seconds}}) AS t, max(value) AS cpu
FROM render.cpu
WHERE resource = 'srv-abc123' AND time >= {{from}} AND time < {{to}}
GROUP BY 1
ORDER BY 1
```

- The query runs in SQLite on the points Render returned, so everything else is plain SQLite SQL: `GROUP BY`,
  `sum`, `max`, `CASE`, joins between two metrics, …
- `bucket(time, seconds)` is the start of the bucket the point falls in, as a time: use it for the time axis of a chart
  and for an alert's bucket. Buckets start at multiples of the width since 1970, in UTC.
- `{{from}}`, `{{to}}` and `{{interval_seconds}}` become the range Render is asked for and its resolution (at least 30
  seconds). A statement that does not use `{{from}}` and `{{to}}` gets Render's default, the last hour.
- A minute without a point is a missing row, not a zero: a service that served no request in a minute has no
  `http_requests` row for it.
- Render keeps a limited history, 7 to 30 days by plan according to its documentation of the dashboard (the API cut a
  range at about 30 days on the account tried). A range reaching further back is cut by Render without an error.

## Limits

Render allows **30 metrics requests a minute for the whole account**, and the allowance is shared with every other tool
using the same key. Ikken makes at most 25 a minute for each Render connection (two connections with the same key
make up to 25 each), answers identical requests from a cache
for 30 seconds and makes one request for a series asked for by several panels at once. A page of many panels that
refresh often, or alerts on many metrics, can still wait for the allowance; a query that waits longer than its
timeout fails with a message that says so. A `429` from Render is waited out up to 3 times; after that the query fails
with "Render refused the call: too many requests (429)".
