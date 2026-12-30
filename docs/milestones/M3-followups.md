# M3 follow-ups — owner decisions (ADR 0018) and review

Implemented 2026-09-19, after M3 part 2. Source list: `STATUS.md` "Code follow-ups".

## What changed

1. **Translatable field errors.** `FieldError` (`shared`) = `path`, `code`, `params` (string → JSON primitive),
   `message` (English, for API / MCP clients). Codes are constants in `shared` `FieldErrorCode`. `core`
   `FieldErrors` defines each rule once (code + params + message); every former `FieldError(...)` call site uses it
   (auth validation, account, connections, time range, timezone, variable binding). `web`: `Messages.fieldError(code,
   params)` in both catalogs; `FormState.fieldError` shows the catalog text and falls back to the server `message`
   for an unknown code.
2. **`IKKEN_TRUSTED_PROXIES`.** `server` `TrustedProxies` (addresses and CIDR ranges, IPv4 / IPv6) in `Config`;
   the login route passes `clientAddress(peer, X-Forwarded-For)` to `AuthService.login` (throttle key and audit
   lines). An invalid value throws at startup: `IKKEN_TRUSTED_PROXIES: '<value>' is not an IP address or a CIDR range`.
3. **Month presets** are calendar months back from `to` in the request's `timezone`
   (`resolveTimeRange(range, now, zone)`).
4. **Deep link across login.** `Main.kt` remembers the path the app was opened on without a session and returns
   to it after login when `Route.resolve(path, role)` knows it; otherwise `/`. Setup always ends on `/`.
5. **Component gallery** is resolved only when `isDevelopmentBuild()` (`process.env.NODE_ENV != "production"`).
6. **ClickHouse clamping.** `system.settings.max` is read with the setting states; a numeric limit above it is sent
   as the constraint. When `max_result_rows` was lowered this way, a result with more rows than the constraint is
   reported `truncated` (the server's `break` mode cuts silently, at block granularity).
7. **PostgreSQL `infinity`** in `date`, `timestamp`, `timestamptz` result columns → JSON `null`.

## Verified facts

- Wire shape (server test): Ktor's `DefaultJson` encodes defaults, so an error without params carries `"params":{}`
  and `details` carries `"read_only_user_sql":null`.
- Ktor `XForwardedHeaders` cannot be restricted to trusted peers: read in the plugin source
  (`ktor-server-forwarded-header` **3.3.3** sources from the Gradle cache — the 3.5.1 sources were not available
  locally): every strategy, including `skipKnownProxies`, only looks at the header, compares host strings (no CIDR)
  and never at the TCP peer; it also rewrites scheme / host. Hence the own resolver; the plugin is not a dependency.
- The Ktor test host reports the peer as `localhost` (test-host 3.3.3 source), so the server test runs over real
  TCP (Netty on `127.0.0.1`, port 0).
- `InetAddress.ofLiteral` (JDK 22+) never resolves names; host names in the setting or the header are refused
  (unit tests). IPv4 ranges do not match IPv6 peers and vice versa (unit test).
- `ZonedDateTime.minusMonths` keeps the wall time and clamps the day to the month's end (tests: March 31 → February
  28; across both 2025/2026 Rome DST changes; Rome vs UTC give different instants).
- webpack `mode` defines `process.env.NODE_ENV` through DefinePlugin (webpack docs, context7 `/websites/webpack_js`,
  pages `configuration/mode` and `optimization.nodeEnv`). The Kotlin Gradle plugin 2.4.10 writes
  `mode: 'production'` for `jsBrowserDistribution` and `mode: 'development'` for `jsBrowserDevelopmentWebpack` (read in
  the generated `build/js/packages/ikken-web/webpack.config.js`; the dev-server task was not started, it uses the same
  development configuration). In the development bundle the check compiles to `"development" != 'production'`; in
  the production bundle the expression is gone and the gallery page's texts are absent (its sample rows, a top-level
  property initialiser, remain as unreachable data).
- ClickHouse 26.8 (Testcontainers): for a user created with `SETTINGS max_execution_time = 5 MAX 10`,
  `system.settings.max` is `Nullable(String)` = `'10'`, null without a constraint; a higher value is refused, the
  constraint itself is accepted. Read under the `readonly = 1` the datasource sends with queries, `max` comes back
  null — the datasource reads the states without request settings, as before. With `max_result_rows = 500` and
  `break` the server returned 65 409 rows of 100 000 (whole block).
- pgjdbc 42.7.13 returns `LocalDate.MAX/MIN`, `LocalDateTime.MAX/MIN`, `OffsetDateTime.MAX/MIN` for ±`infinity`
  (seen in the bytecode of `TimestampUtils` — no sources jar locally — and in the failing test before the fix:
  `+999999999-12-31`, `+1000000000-01-01T17:59:59.999999999Z`, …). Whether the 12 repetitions of the test reach
  pgjdbc's binary decoding path was **not** verified.

## Open points for the owner

1. `X-Forwarded-For` entries with a port (`1.2.3.4:5678`, `[::1]:80`, sent by some proxies) count as malformed → the
   peer (proxy) address is used, so all clients behind that proxy share the throttle. Conservative; say if ports
   should be parsed.
2. A chain made only of trusted addresses gives its leftmost entry (the origin inside the trusted network); an
   empty / missing header gives the peer.
3. Only a page opened without a session is restored. After an explicit logout, a password change or an expired
   session the next login lands on `/`, as before (the existing e2e test of the password change expects it).
4. ClickHouse: a `max` constraint of `0` on `max_execution_time` / `max_result_rows` means "only unlimited is
   allowed": `0` is sent and only the client-side guards apply. `min` constraints are not handled. For a constrained
   user the schema browser's internal queries are capped by the same `max_result_rows` (lists may be cut silently
   above it).
5. Texts of `required_when` / `not_before` interpolate API field paths (`settings.tls.verify`), not labels.
6. Contracts to update by the owner's process (not edited here): `06` §5 (`errors[{path,code,params,message}]`),
   `03` §5 (clamping + truncation rule), `04` / `03` §9 (infinity → null), `00` §5 (`IKKEN_TRUSTED_PROXIES`),
   `STATUS.md`.
