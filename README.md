# Ikken

Self-hosted dashboards for ClickHouse and PostgreSQL, built to be authored by AI. An assistant such as Claude Code
connects to Ikken's embedded [MCP](https://modelcontextprotocol.io) server with an API token, explores your schemas,
writes and tests the SQL, creates the dashboard and checks that every panel returns data. Dashboards can also be
written by hand as YAML, with a live preview. People open them and look.

![A dashboard in the light theme](docs/images/dashboard-light.png)
![The same dashboard in the dark theme](docs/images/dashboard-dark.png)

- **Read-only by construction**: every query runs in a read-only transaction or mode, with a time limit and a row
  limit; administrators are warned about connections whose database user can write, with the SQL of a read-only one.
- **One document per dashboard** (JSON / YAML): tabs, a 12-column grid, line / bar / donut / sankey / gauge / big-number /
  events / table / text panels, typed variables bound as SQL parameters, dashboard-wide filters, a time range picker,
  auto-refresh.
- **Version history** of every dashboard (the last 200 versions by default), with diff and restore — whoever, or
  whatever, made the change.
- **Explore**: ad-hoc SQL with a schema browser, variables and charts; saved queries, a history of the last runs,
  the result as CSV; "Add to dashboard".
- **Logs** search over a log table, **alerts** with email and Slack notifications, a built-in **AI chat**.
- **Sharing**: a panel shared by link unfurls in Slack as a picture; favorite dashboards first on the home page.
- Users with three roles (viewer, editor, administrator), sign-in with a password or through an OpenID Connect
  provider, light and dark themes, English and Italian.
- One Docker container; SQLite inside, nothing else to run.

More screenshots: [YAML editor](docs/images/yaml-editor-light.png) ([dark](docs/images/yaml-editor-dark.png)),
[Explore](docs/images/explore-light.png) ([dark](docs/images/explore-dark.png)).

## Quick start with Docker

Needs only Docker (Engine 23.0 or later, with the Compose plugin). From a checkout of this repository:

```bash
[ -f .env ] || { echo "IKKEN_MASTER_KEY=$(head -c 32 /dev/urandom | base64)" > .env; chmod 600 .env; }
docker compose up -d --build
```

The first build compiles Ikken inside Docker and takes a few minutes; the image is tagged `ikken:0.3.66`. Then open
<http://localhost:8080>, create the administrator, add a connection with a
[read-only database user](docs/user/database-users.md), and
[connect your assistant](docs/user/mcp.md).

Keep `.env`: the master key in it encrypts the passwords of the database connections and must stay the same for the
life of the installation ([details](docs/user/install.md#the-master-key)).

## Documentation

[User documentation](docs/user/index.md): [install](docs/user/install.md) ·
[configuration](docs/user/configuration.md) · [read-only database users](docs/user/database-users.md) ·
[connections and TLS](docs/user/connections.md) · [users and roles](docs/user/users-and-roles.md) ·
[authoring with an LLM through MCP](docs/user/mcp.md) · [dashboard YAML reference](docs/user/dashboard-yaml.md) ·
[working with dashboards](docs/user/dashboards.md) · [Explore](docs/user/explore.md) · [logs](docs/user/logs.md) ·
[alerts](docs/user/alerts.md) · [the AI chat](docs/user/ai.md) · [HTTP API](docs/user/http-api.md) ·
[Render metrics](docs/user/render.md) ·
[BigQuery](docs/user/bigquery.md) ·
[backups and upgrades](docs/user/backup-and-upgrade.md) · [security notes](docs/user/security.md) ·
[troubleshooting](docs/user/troubleshooting.md).

How it is built: progress in [`docs/STATUS.md`](docs/STATUS.md), decisions in [`docs/adr/`](docs/adr/), specifications
in [`docs/contracts/`](docs/contracts/). The project does not take outside contributions at the moment; security
problems are reported as [`SECURITY.md`](SECURITY.md) says.

## The name

Ikken (一見, "one look") comes from the Japanese proverb *hyakubun wa ikken ni shikazu* (百聞は一見に如かず):
"hearing it a hundred times doesn't beat seeing it once" — Japan's version of "a picture is worth a thousand words".

## Status

Version 0.3.66. Since 0.1.0: a visual dashboard editor, logs exploration, an AI chat on the dashboard, e-mail and
invitations, OAuth for hosted MCP clients (claude.ai, ChatGPT connectors — it needs a public `https` address),
connections named by a slug, PostgreSQL as the internal store, filter
groups, a save that can be undone and described afterwards, filters on the logs page, suggestions and a syntax help
in the logs query box, zooming a chart by dragging, time axes that stay in order across a change of the clocks,
alerts with email and Slack notifications, Render's
metrics and BigQuery as connection types, a per-connection query queue, panels shared by link to Slack, sign-in through an
OpenID Connect provider (not yet tried with a real provider), favorite dashboards, Explore's run history and CSV
export, an `events` panel that marks rows such as log lines on a timeline, a `sankey` view, and tables that open and
close as a tree. Not yet there: per-dashboard permissions ([full list](docs/user/index.md#what-ikken-does-not-have-yet)).

## Running from source

Requires JDK 25. Docker is needed for the database integration tests, Google Chrome for the browser tests.

```bash
./gradlew :server:buildFatJar
[ -f .env ] || echo "IKKEN_MASTER_KEY=$(head -c 32 /dev/urandom | base64)" > .env   # created once, then reused
java --enable-native-access=ALL-UNNAMED -jar server/build/libs/server-all.jar
```

Then open http://localhost:8080 and create the administrator. The data goes to `./data`.

Settings are read from environment variables and from a `.env` file in the working directory (environment variables
win): `IKKEN_MASTER_KEY`, `IKKEN_PORT`, `IKKEN_DATA_DIR`, `IKKEN_PUBLIC_URL`, `IKKEN_TRUSTED_PROXIES`,
`IKKEN_VERSION_RETENTION`, `IKKEN_SHARE_TTL_DAYS`, `IKKEN_DATABASE_URL` (PostgreSQL as the internal store),
`IKKEN_OIDC_ISSUER` (single sign-on) and others — see the [configuration reference](docs/user/configuration.md).

- Build with all tests: `./gradlew build`
- Docker image from the jar you built: `docker build -t ikken:0.3.66 --build-arg JAR=prebuilt .`
- Development loop for the web app: run the server on 8080, then
  `./gradlew :web:jsBrowserDevelopmentRun --continuous` and open http://localhost:8081.

## License

[MIT](LICENSE)
