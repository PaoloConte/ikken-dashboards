# M11 — A database user that can write is a warning, not a refusal (2026-09-20)

Owner decision of 2026-09-20, superseding the "hard-fail" of contract `03` §5.1 / `04` §4: a connection whose database
user can write **is saved and works**; administrators are warned, told why a read-only user is recommended and given
the copyable SQL that creates one. Unchanged: the datasources' detection rules and the SQL they generate, and the
per-query guards (PostgreSQL `READ ONLY` transaction always rolled back, ClickHouse `readonly` with every request).
`[T]` = verified by a test of this build. Contracts, ADRs and `STATUS.md` were not edited (owner's rule): see
*Contract drift*.

## One "connection warnings" mechanism

The degraded-guards warning (M3 part 2) and the new one are the same mechanism, not two copies:

- `shared`: interface `ConnectionWarnings { readOnlyUserSql; guardLimitsSql }` — each value is the SQL that removes
  the warning, null = nothing to warn about — plus `hasWarnings`. Implemented by `ConnectionReport` (a test) and
  `ConnectionDto` (the state found by the last save). The wire format stays flat: `ConnectionDto` gained
  `read_only_user_sql` next to `guard_limits_sql`; `ConnectionReport` is unchanged.
- `core`: `Connection` implements `ConnectionWarnings`; `ConnectionStore.update` takes `warnings: ConnectionWarnings`
  instead of `guardLimitsSql`. `ConnectionService.create` / `update` copy both values from the report of the test they
  run, so a save with a fixed user clears a warning. `CoreError.WriteCapableUser` is gone. Audit: event
  `connection_saved_with_write_capable_user` (`actor_id`, `connection_id`) after `connection_created` /
  `connection_updated`, at every such save.
- `store-sql`: migration `V8__connections_read_only_user_sql.sql` (`ALTER TABLE connections ADD COLUMN
  read_only_user_sql TEXT`, null = the user cannot write) + `ConnectionsTable.readOnlyUserSql`; one `setWarnings`
  for insert and update.
- `server`: `ErrorKind.WRITE_CAPABLE_USER`, its `422` mapping and `ApiErrorDetails.read_only_user_sql` are removed
  (nothing else used them; `mcp` only listed the error as unreachable). Editors still get `id`, `name`, `type` only.
- `web`: `ConnectionWarningBanners(warnings, connection?)` draws both warnings (tone WARNING, explanation,
  `CopyableCode`) for the test report, for the save result and for each row of the list; badges "Can write" /
  "Può scrivere" and "Limited guards". `FormState.readOnlyUserSql` and the DANGER banner are gone. The hint under
  User now says that a read-only user is recommended and that Ikken warns otherwise. Strings in `en` and `it`.

## Rule: the form after a save

A save whose result **has a warning stays on the form**: the form now edits the saved connection (title "Edit …",
"Save", type locked, password field emptied = keep the stored one), shows a success banner "Connection saved" and the
warning banners, and "Cancel" reads "Close". A save **without warnings returns to the list with the toast**, as
before. The rule lives in one place (`ConnectionsPage`, `Editing(saved).takeIf { saved.hasWarnings }`) and applies to
both warnings — before M11 a degraded-guards save returned to the list silently and only the list showed the warning.
The next "Test connection" or "Save" replaces the confirmation with its own outcome.

## Verified

- `[T]` `core` `ConnectionServiceTest`: a write-capable user is saved with its SQL and the audit event; the SQL is
  cleared by a save with a read-only user and set again by a later write-capable one; a failing test still saves
  nothing; editors get no details (the listed connection carries both warnings).
- `[T]` `store-sql` `SqlStoreTest`: both values round-trip through insert and update and are cleared; the
  Flyway ↔ Exposed sync test is green with V8.
- `[T]` `server` `QueryBackendTest`: `PUT` with the write-capable user → `200` with `read_only_user_sql`, listed for
  the admin, absent from the editor's list body, null again after a save with a read-only user. `ServerTest`: the
  `details` body no longer has `read_only_user_sql`.
- `[T]` `e2e` `ConnectionsAdminTest` on real PostgreSQL 17 and ClickHouse 26.8: a superuser / admin is tested
  (success + warning + SQL), saved (stays on the form, "Connection saved", title "Edit …", empty password), listed
  with badge and banner also after a reload; the SQL **copied from the page** is run as the database administrator and
  the connection saved with the user it creates (`ikken_readonly`): toast, no badge, no SQL left. ClickHouse does the
  re-save from the same form. The `readonly = 1` user follows the same stay-on-form rule. At 390 px the card shows
  "Can write", the banner its SQL, and the page has no horizontal scroll.
- `[T]` new in `datasource-postgres` `ReadOnlyTest` (as a superuser, because the user documentation states it): a
  `VOLATILE SECURITY DEFINER` function that inserts is a read-only violation; `dblink_exec` writes through a second
  connection and the row **survives** Ikken's rollback. This corrects the earlier wording "volatile or
  `SECURITY DEFINER` functions are limited only by grants": inside the transaction they are refused; what acts
  outside it is not.

## User documentation

`database-users.md` (recommendation, what the guards enforce, what they do not), `connections.md` (outcomes, the form
after a save, badges), `security.md` (layer 1 is a recommendation; side effects outside the transaction),
`troubleshooting.md`, `index.md`, `mcp.md` safety model, and `README.md`. Not claimed anywhere: behaviour of foreign
data wrappers in a read-only transaction (not tested).

## Contract drift (for the owner)

- `03` §5.1 and `04` §4 still say "hard-fail" / "cannot be saved"; `04` §4.1 describes the stored SQL for degraded
  guards only.
- `06` §3: admins also get the stored `read_only_user_sql`. (The kind `write_capable_user` was never listed in a
  contract, so nothing else drifts there.)
- `STATUS.md` names the old `ConnectionsAdminTest` "a user that can write is refused…" flake; that test was rewritten.
