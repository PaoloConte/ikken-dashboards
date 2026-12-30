# Status

**Current phase:** 0.3.66 released (2026-12-28, tag `v0.3.66`).

This file says where the project stands and what is open. It used to be a dated log of every change; that log was
cut on 2026-12-30, before the repository was made public, and is in the git history. What was decided is in
`docs/adr/`, what is specified in `docs/contracts/`, how each milestone was built in `docs/milestones/`.

## What is built

Milestones M0–M20 (`docs/milestones/`): the store and sign-in, the query backend (ClickHouse, PostgreSQL, Render
metrics, BigQuery), the viewer and its charts, Explore, the MCP server with OAuth for hosted clients, the YAML and
visual editors, version history, the AI chat, e-mail and invitations, connections named by a slug, logs exploration,
PostgreSQL as the internal store, alerts with e-mail and Slack notifications, the `events` view, panels shared by
link, sign-in through OpenID Connect, tables shown as a tree. The README's *Status* section lists them for users.

## Next

- Per-dashboard permissions: modelled in the store, not enforced.
- Contracts `02-dashboard-schema.md` and `08-logs.md` are past the length limit: to split.

## Built but never tried against the real thing

- Sign-in through a real OpenID Connect provider.
- Touch devices (dragging panels in the editor), Safari, Firefox; a real reverse proxy.

The user documentation says the same in `docs/user/index.md`, "What Ikken does not have yet".

## Production bundle pitfalls

Code comments point here by date.

- **2026-09-22 — a tenth parameter on a `@Composable` broke the production bundle.** Everything compiled, and the
  page died with `TypeError: … is not a function`. Bisected to the parameter *count*: a tenth parameter on
  `PanelCell` alone reproduces it, a dummy one included (the Compose compiler packs three bits per parameter into one
  `$changed` int, which holds ten). `PanelCell`, `DashboardView` and `ChartFrame` keep their counts; what would be
  one more parameter travels in a composition local (`LocalPanelSharing`, `LocalPanelMaximizing`, `LocalChartZoom`)
  or in a value that groups several (`PanelEditEntries`). First seen in 0.2.7.
- **0.2.4 — a defaulted parameter blanked the production bundle.** `ExploreHandoff.open(…, timeRange: TimeRange? =
  null)` made the production Kotlin/JS bundle die in the first composition while the development bundle was fine.
  The default was dropped and `null` is passed at the call site.
- Neither shows in `compileKotlinJs` or in the dev loop: `:e2e:test` builds the fat jar, so it is the check.
- A `jsBrowserDevelopmentRun --continuous` left running overwrites `build/js/packages/ikken-web/kotlin` with
  development output: stop it before building a jar or running `:e2e:test`.

## Known issues

- A clean build needs the larger daemon heaps of `gradle.properties` (the Kotlin daemon ran out of memory without
  them).
- Relative time ranges are truncated to the 10 s cache step: tests asserting a cache hit must tolerate two calls on
  either side of a step boundary.
- The e2e harness uses `127.0.0.1`, not `localhost`, which can resolve to `::1` where another process holds the same
  port number. Its server start timeout is 120 s and its assertions wait 20 s: shorter ones were flaky while the
  container tests run in parallel.
- Run the suites module by module rather than through `./gradlew build` while another Gradle build is running: two
  builds in one build directory break each other.
- Where the Docker CLI hangs on the `docker-credential-desktop` helper, run it and Testcontainers with an empty
  config directory: `DOCKER_CONFIG=<empty dir> DOCKER_HOST=unix://$HOME/.docker/run/docker.sock docker …`.
