# Ikken user documentation

Ikken is a self-hosted dashboards server for ClickHouse and PostgreSQL. Dashboards are written mainly by an AI
assistant connected through MCP, or by hand as YAML; people open them in the browser. This documentation describes
version 0.3.66.

## Operating Ikken

| Page | What it covers |
|---|---|
| [Install with Docker](install.md) | Building the image, Docker Compose, first-run setup, running behind a reverse proxy |
| [Configuration reference](configuration.md) | Every `IKKEN_*` setting, the `.env` file, JVM options of the image |
| [Render metrics](render.md) | Reading a Render account's CPU, memory, HTTP and bandwidth metrics with SQL, and Render's limit of 30 requests a minute |
| [BigQuery](bigquery.md) | Connecting a Google Cloud project with a service account key, and the SQL that differs there |
| [Read-only database users](database-users.md) | The SQL to create the PostgreSQL and ClickHouse users Ikken connects with, and why a user that cannot write is recommended |
| [Connections and TLS](connections.md) | Adding a database, the connection test, TLS modes, editing and deleting |
| [Users and roles](users-and-roles.md) | Viewer, editor, administrator; inviting users by email and the mail server; single sign-on through OpenID Connect; passwords, sessions, API tokens |
| [Backups and upgrades](backup-and-upgrade.md) | What to back up (the data volume **and** the master key), restoring, upgrading |
| [Security notes](security.md) | How read-only is enforced, what the guards do and do not protect against, secrets, reverse proxy |
| [Troubleshooting](troubleshooting.md) | Start-up failures, login problems, connection and query errors, MCP errors |

## Building dashboards

| Page | What it covers |
|---|---|
| [Authoring dashboards with an LLM through MCP](mcp.md) | Creating a token, connecting Claude Code and other clients, a worked session, the tools, limits and safety |
| [Dashboard YAML reference](dashboard-yaml.md) | The document format: tabs, grid, panels, views, variables, filters, list syntax per SQL dialect |
| [Working with dashboards](dashboards.md) | Viewing (time range, filters, refresh), favorites, sharing a panel on Slack, the YAML editor, version history, folders, trash |
| [The built-in AI chat](ai.md) | What is sent to the provider, setting up a provider and domain knowledge, editing a dashboard draft by chat, asking as a viewer, the Explore assistant, limits |
| [Explore](explore.md) | Ad-hoc SQL with variables, the schema browser, saved queries, the history of runs, the result as CSV, adding a query to a dashboard |
| [Logs](logs.md) | Searching a log table: the query language, the SQL condition, the histogram and the row detail; adding a source |
| [Alerts](alerts.md) | Destinations (email, Slack), policies, conditions with their query and preview, issues and closing them |
| [HTTP API with an API token](http-api.md) | Scripts: authentication, errors, the dashboard, query, connection and user endpoints, backup and Git examples |

## What Ikken does not have yet

Stated here so that nobody looks for it: no per-dashboard permissions (every user sees every
dashboard), no CSV export of a dashboard panel (only of Explore's table), no kiosk mode. The internal store is
SQLite or [PostgreSQL](install.md#postgresql-as-the-internal-database). The interface is available in English and Italian.

Built but not yet verified against the real thing: sign-in through an OpenID Connect provider, not yet tried with a real one
([single sign-on](users-and-roles.md#single-sign-on)); and dragging panels in the dashboard editor, which was only ever driven with a
mouse, not by touch.
