# M1 — Store + auth

**Reads:** `contracts/00-architecture.md`, `contracts/01-domain-model.md` (User, Session, ApiToken, §3, §4),
`contracts/06-http-api.md` (§1, §2, §3 users / me / tokens rows, §5), `contracts/07-ui-foundations.md` §7 (languages),
ADR 0003, 0005, 0007, 0012, 0015.

## Goal
A running server with a SQLite internal store where the first admin is created on the setup page, users log in and
out, roles are enforced through one `Authorizer`, and editors/admins can create API tokens that authenticate `/api`.

## Scope

### `shared`
DTOs for setup, login, `me` (user, role, preferences), users, tokens, preferences, and the error body of `06` §5.

### `core` (no Ktor / JDBC / Exposed — contract `00` §2)
- Models: `User`, `Role` (`admin`, `editor`, `viewer`), `Session`, `ApiToken`, `Preferences` (timezone, theme, language).
- Errors: sealed `ItsError` hierarchies; all service functions return `io.paoloconte.itsok.Result`
  (`io.paoloconte:kotlin-itsok:1.1.5`; tests may use `kotlin-itsok-kotest`). Never `kotlin.Result`.
- Ports: user / session / token stores (parts of `Store`), `PasswordHasher`, `Clock`, `SecretGenerator`, `AuditLog`.
- Services:
  - `SetupService`: `isRequired()`; `createFirstAdmin` succeeds only while no user exists, atomically with the insert.
  - `AuthService`: login by email (case-insensitive) + password; same error for unknown email and wrong password;
    throttling per email + client address with exponential back-off after 5 failures (in memory); sessions with
    14 days idle / 90 days absolute expiry (sliding `last_seen_at`); logout; resolve session; resolve bearer token
    (owner must be enabled and editor+; token not revoked / expired; updates `last_used_at`).
  - `UserService` (admin): list, create, update (name, role, disabled), reset password, list + revoke a user's
    tokens, log out everywhere. Rules: last enabled admin cannot be disabled, demoted or deleted; disabling a user
    ends their sessions; users are never hard-deleted in M1.
  - `AccountService`: change own password (requires current one), preferences, own tokens (create returns the clear
    token once; list; revoke).
  - `Authorizer.check(user, action, resource)` with the full action set of `01` §3 (role-based for now); every
    service call goes through it.
- Passwords: argon2id via BouncyCastle (`org.bouncycastle:bcprov-jdk18on:1.86`, pure Java, implemented in `server`
  or a small adapter — not in `core`), minimum length 10.
- Secrets: session id = 32 random bytes; API token = `ikk_` + 32 random bytes (URL-safe); both stored as SHA-256
  hashes; token `prefix` = first 8 characters after `ikk_`.
- Audit lines (`01` §4) through the `AuditLog` port for: login success / failure, logout, user changes, token
  creation / revocation.

### `store-sql`
- Exposed 1.5.0 DSL (`org.jetbrains.exposed.v1.*`, `suspendTransaction`) over `org.xerial:sqlite-jdbc:3.53.4.0`;
  blocking calls on an IO dispatcher.
- Flyway 13.7.0, scripts in a SQLite-specific location, run at startup. `V1` creates `users`, `sessions`, `api_tokens`.
- IDs: application-generated UUIDs stored as text. Email stored normalized (lower case) with a unique index.
- SQLite opened with WAL, `foreign_keys=ON`, `busy_timeout`; single writer.
- Test: after Flyway, `MigrationUtils.statementsRequiredForDatabaseMigration` is empty (ADR 0015).
- To verify and record under *Findings*: Exposed 1.5.0 works under Kotlin 2.4.10; how Exposed stores timestamps on
  SQLite (use `timestamp()` if the sync test stays clean, otherwise epoch-millis `BIGINT`).

### `server`
- Config: `IKKEN_DATA_DIR` (default `./data`, SQLite file inside), `IKKEN_PORT`, `IKKEN_PUBLIC_URL` (optional).
  `IKKEN_MASTER_KEY` is **not** required until M2 (first use).
- Routes of `06`: `/api/setup`, `/api/auth/login`, `/api/auth/logout`, `/api/me`, `/api/me/password`,
  `/api/me/preferences`, `/api/me/tokens`, `/api/users…` (incl. tokens + logout-everywhere). While setup is required
  every other `/api` route answers `503 setup_required`.
- Session cookie `ikken_session`: `HttpOnly`, `SameSite=Lax`, `Secure` when `IKKEN_PUBLIC_URL` is https.
- CSRF: state-changing cookie-authenticated requests need `X-Ikken-Request: 1`; `Origin` checked against
  `IKKEN_PUBLIC_URL` when both are present. Bearer requests skip CSRF.
- Error mapping of `06` §5; exception messages never returned.

### `web`
- Message catalog with `en` and `it` from the start; no string literals in components. Language = user preference,
  else browser, else `en`.
- Minimal client-side routing: `/setup`, `/login`, and a placeholder home showing the user's name and role with a
  log-out button. Redirects: setup required → `/setup`; not logged in → `/login`.
- API client sending `X-Ikken-Request`. No admin screens (M2), no design tokens yet (M5).

## Out of scope
Connections, master key, dashboards, MCP, admin UI, Postgres store.

## Verification
- `./gradlew build`: `core` unit tests with fakes (setup only once, throttling, expiry, last-admin rules, viewer token
  rejected, authorizer matrix); `store-sql` tests on a temporary SQLite file incl. the Flyway ↔ Exposed sync test;
  `server` end-to-end test (setup → login → me → create users → token → bearer → role checks → CSRF → 503 before
  setup).
- Manually in a browser against the fat jar: setup, log out, wrong password, log in, Italian with an `it` browser
  / preference; restart keeps data; `curl` with a bearer token.

## Findings
Recorded on 2026-09-19 at the end of the implementation.

### Verified facts
- **Exposed 1.5.0 works under Kotlin 2.4.10**: `exposed-core`, `exposed-jdbc`, `exposed-migration-core/-jdbc` compile
  and run (DSL, `suspendTransaction`, `MigrationUtils.statementsRequiredForDatabaseMigration`); all `store-sql` tests
  pass. Gradle resolves kotlin-stdlib 2.3.20 → 2.4.10 without conflicts.
- `suspendTransaction` takes no coroutine context (checked in the jar and in the Exposed docs): the store wraps it in
  `withContext(dispatcher)`.
- **Flyway ↔ Exposed sync test**: clean, no false positives on SQLite with text ids, `BOOLEAN`, `BIGINT`, unique and
  plain indices and named foreign keys. It was checked that it is not vacuous: removing an index and a column from
  `V1` makes it fail. Not checked: whether it detects a column *type* mismatch on SQLite.
- **SQLite pragmas** (set through `SQLiteConfig`, so they apply to every connection; asserted by a test):
  `journal_mode=WAL`, `foreign_keys=ON`, `busy_timeout=5000` ms. `synchronous` is left at the driver default.
  Single writer: all store work runs on `Dispatchers.IO.limitedParallelism(1)`; Exposed opens one connection per
  transaction (no pool).
- kotlin.time `Instant` / `Clock` need no opt-in under 2.4.10; kotlinx.serialization 1.11.0 serializes
  `kotlin.time.Instant` as an ISO string on JVM and JS.

### Deviations from the spec
- **Timestamps are epoch-millisecond `BIGINT`, not `timestamp()`**, although the sync test was clean with
  `timestamp()`. Reason (measured): Exposed's `timestamp()` on SQLite writes local date-time *text in the JVM default
  time zone* (`2026-09-19T10:15:30.123Z` was stored as `2026-09-19 12:15:30.123` under Europe/Rome). That is ambiguous
  in the DST fall-back hour — `2026-10-25T00:30Z` was read back as `01:30Z` — and breaks if the server's zone changes.
  Columns are `long(...).transform(Instant::fromEpochMilliseconds, …)`; `exposed-kotlin-datetime` is therefore not a
  dependency. Precision is milliseconds, so `server` uses a clock truncated to milliseconds.
- `Role`, `Theme`, `Language` and `Preferences` live in `shared` and are used directly by `core` (the spec lists `Role`
  and `Preferences` as `core` models): one definition instead of a copy plus mapping. Theme values `light|dark|system`
  come from `07` "Themes".
- One sealed hierarchy `CoreError` instead of several: an `ItsError<Self>` type such as `Forbidden` cannot belong to
  two hierarchies, and every service can return it.
- `Clock` port = `kotlin.time.Clock` (no own interface). Ids are generated in `core` with `java.util.UUID`.
- `DELETE /api/users/{id}` (listed in `06`) is **not implemented** because users are never hard-deleted in M1; disabling
  goes through `PUT /api/users/{id}` (body: `display_name`, `role`, `disabled`; email is immutable).
- `kotlin-itsok-kotest` is not used; tests use `kotlin.test`.

### Choices made where the spec / contracts are silent — open points for the owner
1. **JSON field names** are snake_case (`display_name`, `created_at`), following the examples of `06` §4, via explicit
   `@SerialName`.
2. **Error body**: validation errors are under `error.details.errors[{path,message}]` (`06` §5 does not say whether
   `errors` is inside `details`). Extra kinds not listed in `06` §5: `401 invalid_credentials` (login),
   `401 unauthorized`, `429 throttled` (with `Retry-After`), `500 internal`. Malformed / undecodable bodies answer
   `400 validation`. A wrong current password on `POST /api/me/password` is `400 validation` on `current_password`
   (not `401`, which the UI treats as "logged out").
3. **Throttling numbers**: the first 5 failures of an (email, client address) pair are free; from the 5th on the pair
   is refused for 1, 2, 4… minutes, capped at 1 hour; forgotten 1 hour after the last failure. Only "exponential
   back-off after 5 failures" was specified.
4. **Client address** is the TCP peer (`origin.remoteAddress`); `X-Forwarded-For` is not trusted because no proxy
   configuration exists yet. Behind a reverse proxy all clients share one address.
5. **`503 setup_required` is literal**: it also covers `/api/info` and unknown `/api` paths; only `GET/POST
   /api/setup` are exempt.
6. **CSRF**: the `X-Ikken-Request: 1` header is required on every non-GET/HEAD/OPTIONS request without a bearer
   token, including `/api/setup`, `/api/auth/login` and `/api/auth/logout`. `Content-Type: application/json` is
   enforced only where a body is decoded (bodiless POSTs such as logout carry none). A request with both a bearer
   token and a cookie is authenticated by the bearer token.
7. **Session cookie `Max-Age`** = 90 days (the absolute lifetime), so sessions survive a browser restart; the
   server-side expiry is authoritative. `last_seen_at` is written on every authenticated cookie request.
8. ~~Password change / admin reset do not end sessions~~ — changed in review: both now end **all** sessions of that
   user (after changing their own password the user logs in again). API tokens are unaffected; they are revoked
   individually.
9. **Last-admin rule** is enforced in `core` under a coroutine `Mutex` (check + write), which is correct for the
   one-process-per-store model of `00` §4 but not across processes (relevant for the Postgres store).
10. **Token list** (`GET …/tokens`) returns non-revoked tokens only (expired ones are still listed). A token may be
    created with an optional future `expires_at`.
11. **Authorizer**: added action `CHANGE_OWN_PREFERENCES` (viewer+), which the matrix of `01` §3 does not list. "Own"
    actions require `Resource.Account(actor id)`; disabled users are refused everything. Dashboard / folder resources
    will be added with their milestones. A bearer token whose owner is no longer editor+ answers `401`.
12. **argon2id parameters**: 19 MiB, 2 iterations, 1 lane, 16-byte salt, 32-byte hash (OWASP minimum), stored in PHC
    string format so they can be raised later. Unknown emails cost one hash, to keep login timing uniform.
13. **Unexpected store failures** (SQL exceptions) are not `Result`s: they propagate and become `500 internal` with
    the cause logged, never returned.
14. **Audit lines**: one JSON object per event on the logger `ikken.audit` (JSON so that user-supplied values such as
    the email of a failed login cannot forge lines). Events: `setup_completed`, `login_success`, `login_failure`,
    `login_throttled`, `logout`, `user_created`, `user_updated`, `password_changed`, `password_reset`,
    `token_created`, `token_revoked`, `logout_everywhere`.
15. On JDK 25 sqlite-jdbc prints "restricted method … `System::load`" warnings at startup. Harmless today; a future
    JDK will need `--enable-native-access=ALL-UNNAMED` (or the `Enable-Native-Access` manifest attribute).
16. `web`: `/api/me` failing for any reason shows the login page; the theme preference is stored but not applied
    (design tokens are M5).

### Verification done
`./gradlew build` green (core 24 tests, store-sql 9, server 4, shared 1 on jvm + js). Fat jar run on a free port with a temporary
`IKKEN_DATA_DIR` and checked with curl: 503 before setup → setup 200 → second setup 409 → logout 204 → wrong password
401 → login 200 → `/api/me` 200 → create editor + viewer 201 → editor creates token 201 → bearer `/api/me` 200 and
bearer write without CSRF header 200 → viewer token creation 403 → cookie write without `X-Ikken-Request` 403 →
restart: users, session, token and preferences still there. **Not verified:** the browser checks of the spec
(setup / login pages, Italian), left to the owner.

### Follow-up verification by the reviewer (2026-09-19)
- Italian UI verified in a browser with `navigator.language = it-IT`: setup page ("Benvenuto in Ikken … Crea
  amministratore") and login page ("Accedi a Ikken"), `<html lang="it">`. Redirects `/` → `/setup` → `/login` verified.
- Setup / login **forms** are covered by the automated browser tests of module `e2e` (Playwright driving Chrome
  against the fat jar): first-run setup → home, log out, wrong password shows the error, log in, session survives a
  reload; Italian browser gets the Italian UI. Both pass.
