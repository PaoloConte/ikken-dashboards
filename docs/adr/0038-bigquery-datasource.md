# 0038 — BigQuery as a datasource, over its REST API

**Status:** accepted (2026-12-02). The owner decided points 1 to 4; the rest is Claude's within those.
`BigQueryLiveTest` ran against a real project on 2026-12-02.

## Context
BigQuery differs from the other databases in three ways that the SPI (contract 04) has to answer: it is reached by an
HTTP API with Google credentials, it has no read-only mode for a query, and every query is billed by what it reads.
Read in Google's documentation on 2026-12-02: `jobs.query` accepts the `bigquery.readonly` scope but `jobs.cancel` does
not; whether that scope refuses DML is not stated; how a parameter carries a NULL or an empty array is not stated; the
encoding of result cells is not stated.

## Decision
1. **Credentials: a service account's JSON key** (owner), pasted in the connection and stored like any password. The
   key's project runs the queries and pays for them; other projects' tables are named in full. `token_uri` in the key
   is not used: the key is only ever sent to Google's own token endpoint.
2. **No cost limit in Ikken** (owner: "non è affar nostro"): `maximumBytesBilled` is not sent. Google's custom
   quotas are where a limit is set.
3. **Scope `…/auth/bigquery`**, not `bigquery.readonly` (owner), so an abandoned query is cancelled on BigQuery. What
   protects the data is the statement check below and the account's IAM roles.
4. **Verified on a real project** (owner) by `BigQueryLiveTest`, which runs when `BIGQUERY_KEY_FILE` names a key file.
5. **Read-only by dry run.** Each `execute` first dry-runs the statement (runs nothing, not billed) and runs it only
   when BigQuery says its type is `SELECT`; another type, or none, is `ReadOnlyViolation`. A dry run
   does answer `statementType`, which its documentation does not say (verified).
6. **No new dependency**: `java.net.http`, a JWT signed with the JDK. Google's client library is large and its gRPC
   and auth parts are exactly what breaks a merged fat jar (CLAUDE.md).
7. **Parameters are named and typed**, as `@p_<name>`: `from` is a reserved word. A NULL and an empty list are written
   in the statement as a fixed text of their type (`CAST(NULL AS T)`, `ARRAY<T>[]`), holding nothing of the value.
8. **Lexer.** `SqlSyntax.googleSql`: `"…"` is a string, triple-quoted strings, no doubled quotes, any `#` comments, no
   nesting of block comments, no dollar quoting. Without it the statement gate would read other statements than
   BigQuery does. Identifiers are always written in backticks (its reserved words were not listed).
9. **`DATETIME` has no zone** and is read as UTC. `{{from}}` and `{{to}}` are `TIMESTAMP`, which BigQuery does not
   compare with a `DATETIME`: the author writes `TIMESTAMP(col)`. A log source's time column must be a `TIMESTAMP`.
10. **`JSON` columns are ordinary columns**: the logs page does not read their keys in this first cut.
11. Guards: the client's timeout covers the whole execution and cancels the job; `jobTimeoutMs` (best effort) is a
    backstop 5 s later; the row limit is N+1 rows read in pages.

## Consequences
- A query costs one more HTTP call (the dry run).
- A query given up in the first second, before BigQuery has named its job, is not cancelled: `jobTimeoutMs` ends it.
- Refreshing panels and alerts cost money on BigQuery's on-demand pricing; the user documentation says so.

## Verified on a real project (2026-12-02)
The sign-in, a parameter of each type, NULL, lists and the empty list, the encoding of every cell type of `Results.kt`,
the row limit, the writer's bucket and text forms, a script refused before it runs, the catalog (a dataset of 2128
tables), and the cancellation: BigQuery reports "User requested cancellation" and ends the job about 6 s after it is
asked. **Not tried:** the pages of a result over 10 MB, a log source and an alert on BigQuery, a `429`.

## Open questions
1. **The write check** (contract 04 §4) is not made: `test()` reports `writeCapable = false`, which means unchecked.
   `tables.testIamPermissions` exists, for each table, and "may fail open" in Google's words.
2. `jobTimeoutMs` ending a job that was not cancelled: not seen.
