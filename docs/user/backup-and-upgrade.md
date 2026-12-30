# Backups and upgrades

## What to back up

Two things, kept in **different places**:

1. **The data volume** (`/data` in the container). It holds `ikken.db`, a SQLite database with everything Ikken
   stores: users (password hashes), sessions, API token hashes, connections (passwords encrypted), folders,
   dashboards with their versions, favorites, panels shared by link (with their pictures), saved queries, log sources,
   alerts (destinations, policies, conditions, issues), AI and email settings, invitations, the links to accounts of
   the identity provider and the apps connected through OAuth. While the server runs there may also be `ikken.db-wal` and
   `ikken.db-shm` next to it; they belong to the database.
   With [PostgreSQL as the internal database](install.md#postgresql-as-the-internal-database) that database holds
   all of it instead, and is backed up with PostgreSQL's own tools (for example `pg_dump -Fc ikken > ikken.dump`,
   restored with `pg_restore`; not tried for this release). The data volume then holds nothing Ikken needs.
2. **The master key** (`IKKEN_MASTER_KEY`, usually your `.env` file). Without it the secrets in a backup cannot be
   decrypted: the connection passwords, the mail server password, the AI provider's API key, the Slack tokens of alert
   destinations and the refresh tokens of the identity provider. Everything else in the backup still works; the
   secrets can be entered again, and a refresh token comes back with the next login through the provider.

Your ClickHouse and PostgreSQL databases are not Ikken's business: it only reads them.

Not stored, so not in any backup: the result cache, the login- and invitation-throttling counters and the retry
times of alert notifications (memory only); Explore's history of runs (the page's memory); your browser's chat
conversations and recently used time ranges.

## Backup

The simple and safe way is a cold copy: stop the container, archive the volume, start again. With the Compose setup
of [Install](install.md) the volume is `<project directory>_ikken-data`, `ikken-dashboards_ikken-data` for a default
checkout (check with `docker volume ls`):

```bash
docker compose stop
docker run --rm --user "$(id -u):$(id -g)" \
  -v ikken-dashboards_ikken-data:/data:ro -v "$PWD":/backup \
  --entrypoint tar ikken:0.3.66 czf /backup/ikken-data-$(date +%F).tgz -C /data .
docker compose up -d
```

The archive is written to the current directory, owned by you. The downtime is a few seconds. This procedure, and the
restore below, were run for this release.

Copying `ikken.db` alone **while the server runs** can produce an inconsistent copy, because recent changes may still
be in `ikken.db-wal`. If you cannot stop the server, use SQLite's own online backup from a machine that has the
`sqlite3` tool and access to the files (`sqlite3 ikken.db ".backup 'copy.db'"`); this was not tried for this release.

## Restore

Into a new, empty volume, then start Ikken on it with the **same master key**:

```bash
docker compose down                            # the container must not run
docker volume rm ikken-dashboards_ikken-data   # only if you are replacing existing data!
docker volume create ikken-dashboards_ikken-data
docker run --rm --user 0 \
  -v ikken-dashboards_ikken-data:/data -v "$PWD":/backup:ro \
  --entrypoint sh ikken:0.3.66 -c 'tar xzf /backup/ikken-data-2026-09-20.tgz -C /data && chown -R 1000:1000 /data'
docker compose up -d
```

(Compose warns that the volume "already exists but was not created by Docker Compose" and uses it all the same; such
a volume is not removed by `docker compose down -v`. The `chown` matters: the server runs as uid 1000.) Sessions and API tokens are part of the data, so people stay logged in and tokens keep working.

## Upgrades

How an upgrade works:

1. **Back up first** (above). There are no downgrade migrations: the way back from a failed upgrade is the backup
   together with the previous image.
2. Get the new source, build the new image (`docker compose build`, or `docker build -t ikken:<version> .`) and
   update the `image:` tag in your Compose file.
3. `docker compose up -d`. At start the server migrates `ikken.db` (or the PostgreSQL database) to the new schema automatically (Flyway; with
   SQLite the log shows `Migrating schema "main" to version …` or that the schema is up to date) and then begins to answer. Never
   run two versions on the same data volume at the same time.

Keep the previous image tag until you are satisfied (`docker image ls ikken`).

Browser tabs left open on the old version notice the new one at their next request and offer **Reload** ("Ikken has
been updated"). They do not reload by themselves, so nobody loses unsaved changes.

Dashboards documents carry `schema: 1`. A future incompatible document format would use a new number; this version
refuses documents with another number.
