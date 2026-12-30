# M9 — YAML editor, version history, release packaging

**Reads:** `contracts/02-dashboard-schema.md`, `contracts/06-http-api.md` (dashboards rows: `validate`, `yaml`, `PUT`
with YAML, versions, restore; §5), `contracts/07-ui-foundations.md` (§2 dashboard `···` menu, §6), ADR 0010, 0017,
0018 §10, the Findings of M4 (YAML: snakeyaml-engine, error positions; versions API), M5 (dashboard page, view state),
M7 (`CodeEditor` API with `CodeLanguage.Yaml`, leave guard, `Workbench`) and the existing code.

## Goal
Editors can make quick edits to a dashboard as YAML and see, compare and restore its versions from the browser; the
product can be installed and run by someone else from the Docker image with clear documentation. This completes the MVP.

## Scope
### YAML editor (`/d/{id}/edit`, editor+; "Edit YAML" in the dashboard `···` menu becomes active)
- The `CodeEditor` in YAML mode with the current version's YAML (`GET …/yaml`), side by side with a live **preview**
  of the dashboard rendered from the unsaved document when it is valid (reuse the dashboard page's rendering with
  the M5 view state; panels run through a new or existing server path for **unsaved documents by editors** — the MCP
  `render` service of M8 already executes unsaved documents; expose it to the web API for editor+ following the
  conventions, never for viewers). Below 1024 px: editor and preview as two tabs.
- Validation as you type (debounced `POST /api/dashboards/validate` with the YAML text): errors listed with their
  path and message, YAML syntax errors with line / column, clicking an error moves the cursor to it when the position
  is known (decide from evidence whether paths can be mapped to YAML positions with snakeyaml-engine's node marks;
  if not cheaply, only syntax errors are positioned — record it). Warnings (e.g. missing connection) shown apart.
- Save with optional change message → `PUT` with `Content-Type: application/yaml` and `base_version`; on
  `409 conflict` show that a newer version exists with the choice to reload it (discarding local edits after
  confirmation) or to keep editing and overwrite explicitly by rebasing on the new version number; unsaved-changes
  leave guard (M7).
- New dashboard from YAML: "New dashboard" for editors on the home page opens the editor with a small valid starter
  document; M4 recorded that there is no YAML `POST` to create — add it consistently.

### Version history (`/d/{id}/history`, editor+; "Version history" in the `···` menu becomes active)
- List of versions: number, author display name, source (`mcp`, `yaml_editor`, `explore`, `restore`, `api`) as a badge,
  message, time in the user's timezone; the current one marked. M4 recorded that version entries carry `author_id`
  only — return the display name.
- Selecting a version shows its YAML read-only and a **diff against the previous version** (and optionally against the
  current one): line-based YAML diff, unified, additions / removals coloured with accessible contrast in both themes.
  Choose the diff approach by evidence: a small permissively licensed library (bundle size recorded) or the CodeMirror
  merge package if it fits the existing bundle better — record why.
- Restore (with confirmation) creates a new version and returns to the dashboard; "Open this version" shows the
  dashboard page rendered from that version read-only (the panel query endpoint already accepts `version`).
- Versions pruned by retention simply are not listed; say in the UI how many are kept.

### Release packaging and documentation
- **Docker image** (ADR 0018: the only distribution format): multi-stage `Dockerfile` that builds from source inside
  Docker (so a user needs only Docker) **and** stays usable by CI with a prebuilt jar if that is simpler to keep —
  decide and record; runs as a non-root user, data in a volume (`/data`), `IKKEN_DATA_DIR=/data`, healthcheck on
  `/api/info` (note: `/api/info` answers 503 while setup is required — choose an endpoint that reflects liveness
  correctly and record it), JVM flags for containers, `--enable-native-access` for sqlite-jdbc (M1 finding), sensible
  memory defaults. A `docker-compose.yml` example with `env_file`, volume, port, optional `IKKEN_PUBLIC_URL` /
  `IKKEN_TRUSTED_PROXIES` behind a reverse proxy. Verify by building the image and running the compose file
  (Docker needs the `DOCKER_CONFIG` workaround of `STATUS.md`), then the setup → connection → dashboard path with curl.
- **Version**: the project version becomes `0.1.0`; shown in About; image tagged accordingly.
- **Documentation** under `docs/user/` (Markdown, linked from `README.md`): install with Docker / compose; first-run
  setup; configuration reference (every `IKKEN_*` variable, generated or at least tested against `Config`); creating
  read-only database users for PostgreSQL and ClickHouse (incl. the ClickHouse `CHANGEABLE_IN_READONLY` constraints
  and why); connections and TLS; users and roles; **authoring dashboards with an LLM through MCP** (creating a token,
  connecting Claude Code / Cursor, a worked example conversation outline, what the tools do, limits); the dashboard
  YAML reference (generated from the schema + examples, every view option, variables, filters, dialect list syntax);
  Explore; backups (SQLite file + master key) and upgrades (Flyway); security notes (read-only enforcement model,
  what the guards do and do not protect against, reverse proxy, secrets); troubleshooting. Documentation must be
  accurate to the code: quote defaults from constants where a test can assert them; no invented features.
- `README.md`: short pitch, screenshot(s) generated from the real app (light + dark) stored under `docs/images/`,
  quick start with Docker, links to the docs, name origin, licence.

## e2e
YAML editor: open, edit title and a panel, live validation errors (structural + SQL placeholder), syntax error with
position, preview renders charts from the unsaved document, save with message, conflict flow (second editor saves in
between), leave guard, new dashboard from starter, viewer cannot reach the route or the unsaved-render API. History:
list with sources from real MCP / YAML / Explore / restore saves, diff content, open an old version, restore.
Screenshots in light / dark at 1440 and 390 px under the scratchpad `m9-shots/`, reviewed and fixed by the implementer.

## Out of scope
Visual (drag and drop) editor, chat editing, OAuth, Postgres internal store, per-dashboard permissions, CI workflow
(postponed until the repository is pushed), publishing the image to a registry.

## Findings

### Part 1 — YAML editor and version history (2026-09-19)
Legend: [T] asserted by an automated test (`core`, `server`, e2e `YamlEditorTest` / `VersionHistoryTest` on the real jar, Chrome,
PostgreSQL 17, ClickHouse 26.8), [S] read in the library's sources / type definitions, [M] measured, [L] looked at in the
screenshots (light / dark, 1440 / 390 px, scratchpad `m9-shots/`).

#### HTTP additions and changes (contract `06` to be updated by the owner)
1. `POST /api/dashboards` with `Content-Type: application/yaml`: the body is the document, `folder_id` and `message` are
   query parameters (as `base_version` / `message` of the YAML `PUT`); `201` + `DashboardDetails`, `source = yaml_editor` [T].
2. `POST /api/dashboards/validate` answers two more fields: `document` (the typed document, only when there are no
   errors — the browser has no YAML parser, so this is what the preview renders) and, for YAML input, `positions`
   `{ "<path>": { line, column } }` (1-based) for the paths of errors and warnings [T].
3. **Unsaved documents, editor+ only** [T: viewer `403` on both; nothing is stored]:
   `POST /api/dashboards/preview/query` `{ document, panel_ids, time_range, filter_values?, timezone, refresh? }` →
   `PanelQueryResponse`, and `POST /api/dashboards/preview/filter-options` `{ document, filter, time_range, filter_values?,
   timezone, refresh? }` → `FilterOptionsResponse`. `document` is the whole document as a JSON tree. **Shape decision**:
   the same requests and responses as the stored `…/{id}/query` and `…/{id}/filter-options`, with `document` in the place
   of `version`, so the page loads both through one interface (`viewer/PanelSource`: `Stored(dashboardId, version)` |
   `Unsaved(document)`) and everything else — one request per panel, view state, filter bar, panel states — is the same
   code (`viewer/DashboardView`, extracted from `DashboardPage`). They go through `PanelQueryService.render` (M8) and the
   new `unsavedFilterOptions`: authorised with `EDIT_DASHBOARDS`, the document passes save validation first (statement
   gate, placeholders), then the guarded `QueryService.run` with the cache; `render` gained `refresh`.
   `current_version` of both responses is now nullable: `null` for an unsaved document.
4. `VersionDto.author_name`: filled by `GET …/versions` and the MCP `list_versions` (users are never deleted, so the
   author always exists); `null` in the `version` of the other answers [T].
5. `GET /api/info` has `version_retention` (the history says how many versions are kept). It is an anonymous endpoint:
   the number is not sensitive, but the owner may prefer another place.
6. `invalid_yaml` params now also carry `problem` (the parser's words), so the translated text can show them.

#### Error positions: every path is mapped, cheaply
snakeyaml-engine's `Compose(settings).composeString` gives the node tree with `startMark` on every node [S: `javap` of 3.1.1;
T]. `DashboardYaml.positions` (~35 lines) walks a path over it: list index → item, mapping → the **key** node of the longest
key that continues the path (keys are free text and may contain `.` / `[`: `view.colors.Paid search`, `a.b[0]` [T]). A path that
names something the text lacks (a missing required field) resolves to its nearest ancestor [T]. The text is composed a
second time, only when there are errors or warnings. Clicking a problem moves the cursor (`CodeEditorHandle.goTo`) only
while the text is still the one that was checked. Panels written inline (`query: {connection: …, sql: '…'}`) get the
column of the key inside the line [T].

#### Diff: jsdiff `structuredPatch`, own rendering
Measured with esbuild (minified / gzip) [M]: `diff` 9.0.0 (BSD-3-Clause, no dependencies) importing only `structuredPatch`
= 4,804 / 2,104 bytes; `@codemirror/merge` 6.12.2 (MIT) `unifiedMergeView` with the CodeMirror packages external =
20,081 / 7,534. Chosen: jsdiff — four times smaller, line-based by construction (hunks with 3 context lines), and the
result is plain DOM: `<ins>` / `<del>`, `+` / `−` marks, old / new line numbers, tints of `--success` / `--danger` at 12 %
under text that keeps the full text colour (contrast unchanged in both themes; the mark carries the meaning, not the
colour). CodeMirror's merge view draws only the lines in view and its deleted chunks are widgets, harder to test and to
style with our tokens. Bundled like ECharts / CodeMirror: `resources/diff.mjs` + `@JsModule`, version in `libs.versions.toml`.
Production bundle `ikken-web.js` [M]: before 2,904,124 / 842,596 (gzip -9) · after 3,038,703 / 875,270 (**+134,579 /
+32,674**): almost all of it is the two pages, the components and their texts; the library share was not measured
separately in the webpack bundle (esbuild figure above).

#### Choices where the spec is silent — open points for the owner
1. **Routes**: `/d/{id}/edit`, `/d/{id}/history?v=<n>`, `/d/{id}/versions/{n}` ("Open this version"; the view state keeps
   using the query string there) and `/new`; all editor+, a viewer gets the not-found page [T]. A new dashboard is
   created in the root (no folder choice); after the first save the editor continues on `/d/{id}/edit`.
2. **After a save the editor stays open** on the text as typed (the stored YAML is the canonical form, comments are lost
   — ADR 0017 — and appear so at the next opening). Save asks for the optional message in a dialog.
3. **Conflict**: a banner, not a dialog: "Reload version N" (after confirmation) or "Save over version N" (rebases on N and
   saves at once, with the same message); doing neither is "keep editing" [T].
4. **Preview**: shows the last valid document while the text has errors; choices made in it (tab, range, filters) survive
   the next valid edit where they still apply (through the URL serialisation of the view state); earlier panel results
   stay on screen while the new ones load, so a panel whose view changed may show a result-shape message for a moment.
   Validation is asked 400 ms after the last change. Each panel request re-validates the whole document on the server.
5. **History**: 50 versions per page + "Show older versions"; the detail opens on "Changes" (against `n − 1`; version 1
   against nothing; a pruned `n − 1` is said so), then "Compared with current" and the read-only YAML. Restore answers a
   stale base with a text asking to reload. Opening the editor or the history loads `GET /api/dashboards/{id}`, which
   records a view (as Explore's dialog does).
6. A dashboard in the trash: "Edit YAML" is not offered and `/d/{id}/edit` says why; its history can be read, not restored.
7. Below 1024 px editor / preview are tabs: the editor stays mounted (text, cursor, undo history kept [T]), the preview is
   composed only while visible. The message `soon` and the disabled menu entries are gone; the old assertion of
   `DashboardPageTest` that the two entries are disabled now asserts that they are enabled.

#### New `ui` components (all in `/dev/components`, "Editor and history")
`SplitEditor(title, actions, notice, editorLabel, previewLabel, editor, problems, preview)`, `PreviewTitle(text)`,
`Problem(text, location, onOpen)`, `ProblemList(label, status, ok, busy, errors, warningsTitle, warnings)`,
`DiffView(label, before, after, beforeName, afterName, unchanged)` + `unifiedDiff(before, after)`, `ListDetail(title, actions,
listLabel, detailLabel, detailOpen, list, detail)`, `DetailHeader(title, backLabel, onBack, badges, actions, controls)`,
`DetailBody`, `VersionList(footer, rows)`, `VersionRow(name, current, source, author, time, message, selected, onSelect)`,
`CodeEditorHandle.goTo(line, column)`. The gallery section was compiled, not looked at (production e2e build).

#### Changed after looking at the screenshots [L]
Problem rows: the location (path · line:column) on its own line (it wrapped in the middle); problems area 168 → 200 px
(three findings did not fit); the diff got a legend naming its two sides ("− Version 2 + Version 3": the direction of
"Compared with current" was ambiguous) and narrower line-number columns below 768 px; at 390 px the way back to the
list became an icon button before the version title (three buttons wrapped over two rows). Found by the tests, not
the screenshots: a text typed before the first validation answer left the preview empty — a stored version is now
previewed at once.

#### Not done / not verified
- Contracts and `STATUS.md` not edited. Touch devices, Safari, Firefox not tried; back / forward inside the history not tested.
- The toggle row of the narrow editor sits on the 12 px gutter, the preview under it on the scaffold's 20 px.
- No Ctrl/Cmd+S; no folder choice for a new dashboard; retention above 50 relies on "Show older versions" (not e2e-tested).
- `ConnectionsAdminTest` "a user that can write is refused…" did not fail in the builds of this part.


### Part 2 — release packaging and documentation (2026-09-20)
Legend: [R] really run on the dev machine (Apple Silicon, Docker Desktop 28.5.1 with 4 CPUs / 8 GB, BuildKit, Compose
2.40; image `linux/arm64`), [T] asserted by an automated test, [C] read in the code. Docker was run with the empty
`DOCKER_CONFIG` of `STATUS.md`; `buildx` / `compose` are CLI plugins looked up in that directory, so they were linked
into the scratch config dir (`cli-plugins/` → Docker Desktop's binaries); `~/.docker` was not touched.

#### Image: one `Dockerfile`, two ways to get the jar, one runtime stage
- `docker build .` = multi-stage **build from source** (`eclipse-temurin:25-jdk`, `./gradlew --no-daemon
  :server:buildFatJar`, BuildKit cache mount on `/root/.gradle`); `--build-arg JAR=prebuilt` copies
  `server/build/libs/server-all.jar` instead. The choice is a stage alias (`FROM jar-${JAR} AS jar`), so BuildKit builds
  only the stages of the chosen path and the runtime stage exists once — no second Dockerfile. [R] both paths.
- Measured [R]: from source, cold (Gradle 9.4.1, all dependencies, Node and the npm packages downloaded inside
  Docker, fast network): **149 s** wall clock, of which Gradle 143 s (`BUILD SUCCESSFUL in 2m 22s`); after a source change
  with the warm cache mount: **94 s**; prebuilt path: **2.6 s**. The 25-minute time box was not needed; nothing beyond
  the JDK image is required in the build stage (Kotlin/JS fetched Node for linux-arm64 by itself).
- Size [R]: `docker images` 602 MB unpacked (base `eclipse-temurin:25-jre` 491 MB, jar 58 MB); `docker image inspect
  .Size` 168 MB (compressed content, containerd store; base 115 MB). Not tried: an Alpine / jlink runtime (ADR 0018 rules
  jlink out; Alpine would need sqlite-jdbc's musl library verified) — open point 1.
- `.dockerignore` went from "only the jar" to "the sources without build outputs, `.git`, `.env`, `data`, `docs`,
  `spikes`, `e2e/src`, the Docker files and READMEs" plus the jar as an exception; context 60 MB with a jar present.
- Runtime: uid:gid `1000:1000` (the stock `ubuntu` user of the base image, numeric as before), `/data` created and
  chowned in the image + `VOLUME /data`, `IKKEN_DATA_DIR=/data`, `IKKEN_PORT=8080`, OCI labels (title, description,
  version, licence; no `source` URL — the repository has none yet), `ENTRYPOINT ["sh","-c","exec java
  --enable-native-access=ALL-UNNAMED $JAVA_OPTS -jar /app/ikken.jar"]` with `JAVA_OPTS="-XX:MaxRAMPercentage=75
  -XX:+ExitOnOutOfMemoryError"` replaceable by the operator. [R] `java` is PID 1 (`/proc/1/cmdline`), `id` = 1000,
  `docker stop` returns in 0.15 s with exit code 143, idle memory after start 226 MiB.
- [R] **native-access warning**: without the flag the four `WARNING: … System::load … SQLiteJDBCLoader` lines appear,
  with it none (0 lines matching `warning|restricted` in the container log).
- [R] fresh **named volume**: takes the image's ownership of `/data`; `ikken.db` created by uid 1000. A volume that
  already has content owned by root: start fails with `[SQLITE_CANTOPEN] Unable to open the database file` (documented).
  (An *empty* root-owned named volume is re-owned by Docker at mount, so it works.) Bind mount on a Linux host: not tried.
- [R] hardened start `--read-only --tmpfs /tmp:exec --cap-drop ALL --security-opt no-new-privileges` works; without a
  writable **and executable** `/tmp` sqlite-jdbc cannot unpack / map its native library (documented in `security.md`).

#### Healthcheck: `GET /api/setup`, no endpoint added
[R] before setup `/api/setup` → 200 `{"required":true}`, `/api/info` → 503 `setup_required`, any other `/api` path
(tried `/api/health`) → 503; after setup `/api/setup` → 200 `{"required":false}`, `/api/info` → 200. [C] `GET /api/setup`
is the one route outside the setup gate, needs no session, and after setup answers from a cached flag without touching
the store — it is what the e2e harness already probes. So it reflects liveness in both states and **no `/api/health`
was added**. The base image has neither `curl` nor `wget` [R]; instead of installing a package the check is bash's
`/dev/tcp` (`GET /api/setup HTTP/1.0`, first line must contain ` 200 `), following `$IKKEN_PORT`. [R] default container
`healthy` with checks `0 0` after 45 s; with `IKKEN_PORT=9090` healthy; the same check pointed at `/api/info` before
setup → `unhealthy` (`1 1 1 1 1`), which also proves the check fails when it should. Observation: Docker showed
`unhealthy` for a container inspected right after `docker stop` (its last probe was killed); harmless.

#### `docker-compose.yml` and the real run [R]
`image: ikken:0.1.0` + `build: .`, `env_file: .env`, named volume `ikken-data:/data`, `8080:8080`, `restart:
unless-stopped`, commented `IKKEN_PUBLIC_URL` / `IKKEN_TRUSTED_PROXIES`. Run exactly as the README says (`.env` with a
fresh key, `docker compose up -d --build`), then with curl: setup without `X-Ikken-Request` 403 → setup 200 → second
setup 409 → `/api/info` `"version":"0.1.0"` → PostgreSQL 17 and ClickHouse 26.8 containers on the Compose network:
superuser / `admin` refused with `write_capable_user` + the SQL; **the SQL of `docs/user/database-users.md` run verbatim**
→ both connections saved; a `readonly = 1` ClickHouse user → `degraded_guards` + the `CHANGEABLE_IN_READONLY` statement
as documented → dashboard created from YAML (`POST /api/dashboards`, `application/yaml`) → panel query returns rows →
API token → `POST /mcp` `tools/list` 200 on `127.0.0.1`, **403 `Invalid Host`** with another `Host` (no
`IKKEN_PUBLIC_URL`), 401 without token. Restart (`down` + `up`, container recreated): session, connections, dashboard
and results still there. **Master key**: another key → server starts, panel answers `connection_failed` "The stored
password cannot be decrypted with the current master key"; original key back → works again; no key → `IKKEN_MASTER_KEY
must be set…` and a restart loop; malformed / 16-byte key → the two messages quoted in `configuration.md`.
With `IKKEN_PUBLIC_URL=https://dashboards.example.com`: `Set-Cookie … Secure`, login with another `Origin` 403,
`/mcp` accepts `Host: dashboards.example.com` (401 without token) and refuses `ikken:8080` — hence the nginx
`proxy_set_header Host $host` note. Backup (cold `tar` of the volume through the image) and restore into a new volume
(also under Compose, which warns that the volume is not its own and does not remove it on `down -v`) → same users,
session, dashboard.

#### Version
`allprojects.version = "0.1.0"`. Found on the way: `processResources` used `expand("version" …)` without declaring the
value as an input, so an incremental build kept `0.1.0-SNAPSHOT` in `ikken-version.txt` after the change; fixed with
`inputs.property("version", project.version)` in `server/build.gradle.kts`. `/api/info` of the image says `0.1.0` [R];
About reads it from there (existing e2e test asserts `Version \S+`). [T] the `ARG VERSION` of the `Dockerfile`, the
`image:` of the Compose file, the README and `install.md` carry the version of the build.

#### Documentation (`docs/user/`, 13 pages) and the tests that tie it to the code
- `server` `UserDocsTest` [T]: the settings table of `configuration.md` lists **exactly** the names `Config.fromEnv` +
  `AesGcmSecretCipher.fromEnv` ask the environment for (recorded while they run), with the defaults of `Config`; no page,
  nor the README / Compose file / Dockerfile, mentions an `IKKEN_*` name that is not read; release files carry the version.
- `mcp` `UserDocsTest` [T]: the tool tables of `mcp.md` = the registered tools, in order; its limits (rows / seconds per
  caller, per-token cap, `run_query` default and maximum rows, render sample rows, cache seconds) = the constants;
  `dashboard-yaml.md` quotes built-ins, presets, refresh values, variable types, palette and panel keywords from the code,
  `explore.md` the ad-hoc keywords; the **field reference of `dashboard-yaml.md` is generated** from the descriptors
  through the same `JsonSchema` as `document_schema` — on a mismatch the test writes the expected text to
  `mcp/build/generated-docs/document-fields.md`.
- `core` `UserDocsTest` [T]: every complete dashboard in `dashboard-yaml.md` passes the save validation (no errors, no
  warnings) with its connections present.
- Not tied by tests (quoted from the code by hand [C]): session lifetimes and throttling numbers (private constants),
  pool sizes, UI labels, error messages, the write-capability rules.
- Screenshots `docs/images/*.png` (1440 × 900, 78–152 KB): dashboard, YAML editor, Explore, each light and dark, taken
  by a temporary e2e class on the real jar with the `ChartsLab` fixture on PostgreSQL 17 (Testcontainers); the class is
  deleted. Observation [L]: in the editor preview the narrow "Signups by plan" bar chart draws hair-thin bars and a
  single `2026` tick on its time axis.

#### Choices where the spec is silent — open points for the owner
1. Base image stays `eclipse-temurin:25-jre` (Ubuntu, glibc): 602 MB unpacked. Alpine or a distroless base would be
   smaller but need their own verification (musl sqlite-jdbc; no shell → another healthcheck).
2. Healthcheck through bash instead of installing curl; interval 30 s, timeout 5 s, start period 30 s, 3 retries.
3. `MaxRAMPercentage=75` and `ExitOnOutOfMemoryError` are choices, not measurements; the docs give no sizing advice
   beyond the measured idle memory.
4. There is no repository URL yet: the docs say "from a checkout", the image has no `source` label, troubleshooting
   says "the project's repository".
5. `CLAUDE.md`: only the Docker line was updated. Contracts, ADRs and `STATUS.md` were not edited: `00` §5 still lists
   `IKKEN_DB_URL` ("later"), which the server does not read and the user docs therefore do not mention.
6. Documented as facts of 0.1.0 that the owner may not want to promise: permanent delete only through
   `DELETE /api/dashboards/{id}/purge`; no recovery when the only administrator forgets the password; upgrades described
   as designed (Flyway at start), not from experience; downgrades unsupported.
7. The session cookie carries Ktor's `$x-enc=URI_ENCODING` extension (seen in `Set-Cookie`); harmless, pre-existing.

#### Not done / not verified
- No real MCP client (Claude Code, Cursor) and no real reverse proxy were run; `mcp.md` and `install.md` say so. The
  Cursor file location and the nginx directive come from general knowledge, not from a test.
- Bind-mounted data directory on a Linux host; `linux/amd64` image; online SQLite backup; an actual upgrade.
- The documentation was not reviewed by a second person; UI labels were taken from `Messages.kt`, not re-read on screen
  except where the screenshots show them.

### Follow-up: smaller base image (2026-09-20, owner asked to check it)
Five candidates were run for real on arm64 (setup, MCP, real PostgreSQL 17 + ClickHouse 26.8 incl. TLS with a custom
CA, restart, hardened start): all passed. Adopted: **`eclipse-temurin:25-jre-alpine`** — same contract (shell,
`JAVA_OPTS`, backup commands), 415 MB unpacked / 126 MB compressed (was 602 / 165), idle memory ~145 MiB (was ~220).
sqlite-jdbc maps its own musl native library (sha256 equal to the jar's entry); lz4-java has no musl library and uses
its Java implementation (ClickHouse queries work; performance on large results not measured). uid 1000 is now created
in the image; the healthcheck uses BusyBox `wget`. Not adopted: a jlink runtime on Alpine (96 MB compressed) — ADR
0018 rules jlink out and reflection-only module needs would surface only at run time; distroless — no shell, so
`JAVA_OPTS`, the healthcheck and the documented backup commands would all change. Evidence and scripts were in the
session scratchpad (`base-image/`). Not verified: a real amd64 host (only QEMU), the build-from-source path on Alpine
is unchanged (build stages are the same), vulnerability scans.
Side finding (also true before): this Docker Desktop creates containers with `StopTimeout=1`; the JVM sometimes needs
~1.15 s to exit on SIGTERM, so a plain `docker stop` can report exit 137 — `docker stop -t 10` gives 143.
