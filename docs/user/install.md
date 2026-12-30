# Install with Docker

The Docker image is the supported way to run Ikken. There is no public image: you build it from a checkout of the
source, which needs nothing but Docker (Docker Engine 23.0 or later, because the build uses BuildKit features, and
the Compose plugin for the Compose path). The image builds and runs on `linux/amd64` and `linux/arm64` (Docker on Apple
silicon, for one); Docker builds the one of the machine it runs on.

Ikken is one container. It keeps its own data (users, connections, dashboards and their history) in a SQLite file in
the volume `/data`, or in a PostgreSQL database of yours ([below](#postgresql-as-the-internal-database)). The
databases you chart are never written to.

## Quick start with Docker Compose

From the root of the source checkout:

```bash
# 1. The master key: created once, kept for ever (see "The master key" below)
[ -f .env ] || { echo "IKKEN_MASTER_KEY=$(head -c 32 /dev/urandom | base64)" > .env; chmod 600 .env; }

# 2. Build the image and start
docker compose up -d --build

# 3. Wait until the container is healthy
docker compose ps
```

Then open <http://localhost:8080> and continue with [First-run setup](#first-run-setup).

What to expect:

- The first build downloads Gradle, the Kotlin and JavaScript dependencies and Node.js inside Docker. On the
  development machine (4 CPUs and 8 GB for Docker, fast network) a cold build took about 2.5 minutes and a rebuild
  after a source change about 1.5 minutes; the downloads are kept in a BuildKit cache between builds.
- The image is tagged `ikken:0.3.66` (about 415 MB unpacked, of which 300 MB are the `eclipse-temurin:25-jre-alpine` base).
- `docker compose ps` shows `healthy` a few seconds after the start. `docker compose logs ikken` shows the database
  migrations and ends with `Responding at http://0.0.0.0:8080`.
- Right after the start the process used about 145 MiB of memory. No sizing guidance beyond this has been measured.

The Compose file, [`docker-compose.yml`](../../docker-compose.yml), reads the settings from `.env`, publishes port
8080, stores the data in the named volume `ikken-data` and restarts the container unless you stopped it.

## Without Compose

```bash
docker build -t ikken:0.3.66 .
docker volume create ikken-data
docker run -d --name ikken --restart unless-stopped \
  --env-file .env -p 8080:8080 -v ikken-data:/data ikken:0.3.66
```

## Building the image from a jar you built yourself

If you have JDK 25 and build the jar outside Docker (this is also how the project's own release pipeline builds the
image), the same `Dockerfile` packages it without compiling anything:

```bash
./gradlew :server:buildFatJar
docker build -t ikken:0.3.66 --build-arg JAR=prebuilt .
```

Both ways produce the same runtime image.

## First-run setup

A new installation has no users. Until the administrator exists, every page redirects to the setup page and the API
answers `503 setup_required`.

1. Open the server's address. The page "Welcome to Ikken" asks for the email, name and password (at least 10
   characters) of the first administrator.
2. "Create administrator" creates the account and logs you in.

**Do this right after the first start**: until it is done, anyone who can reach the server can create the
administrator. Setup can be done only once; afterwards further users are created by an administrator
([Users and roles](users-and-roles.md)).

The same from a terminal:

```bash
curl -X POST http://localhost:8080/api/setup \
  -H 'Content-Type: application/json' -H 'X-Ikken-Request: 1' \
  -d '{"email":"admin@example.com","display_name":"Admin","password":"a-long-password"}'
```

It answers `200` with the new user; a second call answers `409`. (`X-Ikken-Request: 1` is the header the API requires
on every changing request that does not carry an API token; without it the answer is `403`.)

Next: [create a read-only database user](database-users.md), [add a connection](connections.md), then
[let an assistant build the first dashboard](mcp.md) or [write one as YAML](dashboard-yaml.md).

## The master key

`IKKEN_MASTER_KEY` is the base64 text of 32 random bytes. Ikken encrypts the secrets it stores with it (AES-256-GCM):
the passwords of the database connections, the mail server password, the AI provider's API key, the Slack tokens of
alert destinations and the refresh tokens of the identity provider.

- The server does not start without it: the log says `IKKEN_MASTER_KEY must be set` and, with the restart policy of
  the Compose file, the container keeps restarting.
- It must stay the same. With a different key the server starts, users and dashboards are there, but every panel
  answers "The stored password cannot be decrypted with the current master key" until the old key is put back or the
  password of each connection is entered again. The same holds for the other secrets: email, the AI chat and Slack
  notifications fail until the mail server password, the AI provider's API key and the Slack tokens are entered
  again, and access through the identity provider lasts at most 24 hours, until the person logs in through it again.
- There is no key rotation in this version.
- Keep a copy of the key somewhere else than the data volume: a backup of the volume is useless for the connection
  passwords without it, and — the reason for keeping them apart — a stolen copy of the volume alone does not reveal
  the passwords.

## The data volume and the container user

- The process runs as uid/gid `1000` (not root). A **named volume** mounted on `/data` gets the right ownership
  automatically the first time it is used.
- If you mount a **host directory** instead (`-v /srv/ikken:/data`), it must be writable by uid 1000:
  `sudo chown 1000:1000 /srv/ikken`. Otherwise the server fails at start with `[SQLITE_CANTOPEN] Unable to open the
  database file` (verified with a volume owned by root; a bind mount on a Linux host was not tried for this release).
- Only one Ikken process may use a data directory: never start two containers on the same volume.

## PostgreSQL as the internal database

SQLite in the data volume needs nothing and is the default. To keep Ikken's own data in PostgreSQL instead, give it an
empty database and a user that may create tables in it:

```sql
CREATE USER ikken PASSWORD 'choose-one';
CREATE DATABASE ikken OWNER ikken;
```

and add to `.env`:

```
IKKEN_DATABASE_URL=postgresql://db.example.com:5432/ikken
IKKEN_DATABASE_USER=ikken
IKKEN_DATABASE_PASSWORD=choose-one
```

At start Ikken creates its tables (the log shows `Internal store: PostgreSQL, postgresql://db.example.com:5432/ikken
as ikken` and the migration), and from then on the data volume is not used. The settings are described in the
[Configuration reference](configuration.md). As with SQLite, **only one Ikken process may use the database**.

Lists sorted by name (connections, folders, dashboards) follow the collation of the PostgreSQL database, where SQLite
compares bytes: on SQLite `Zeta` comes before `alpha`, on a database created with a language collation it does not.

### Moving an existing installation to PostgreSQL

The `import-sqlite` command copies everything in `ikken.db` into the empty PostgreSQL database: users and their
sessions, API tokens, connections, dashboards with all their versions, saved queries, log sources, settings and the
rest of what [Backups](backup-and-upgrade.md#backup) lists.

1. **Back up** the data volume ([Backups](backup-and-upgrade.md#backup)) and stop Ikken: `docker compose stop ikken`.
2. Add the three settings above (`IKKEN_DATABASE_URL`, `IKKEN_DATABASE_USER`, `IKKEN_DATABASE_PASSWORD`) to `.env`. **Keep the same `IKKEN_MASTER_KEY`**: the connection
   passwords are copied encrypted with it.
3. Copy:

   ```bash
   docker compose run --rm ikken import-sqlite
   ```

   It reads `/data/ikken.db` (another file can be named after the command) and prints the rows copied per table. The
   copy is one transaction: if it fails, no row is left in PostgreSQL and it can be run again. It refuses a database
   that already holds Ikken data (`The target store is not empty (table … has rows)`). The file is first brought to
   this version's schema, as starting this version on it would.
4. `docker compose up -d`. People stay logged in and tokens keep working.

The data volume is left as it was; remove `IKKEN_DATABASE_URL` and its user and password to go back to it (without what was changed
in the meantime). Without Docker: `java -jar server-all.jar import-sqlite [file]`.

## Health check

The image declares a health check: every 30 seconds it requests `GET /api/setup` inside the container and expects
`200`. That endpoint answers `200` both before and after the first-run setup, so a fresh installation is `healthy`
too. For an external monitor use the same URL; `GET /api/info` is **not** suitable before setup (it answers `503`
until the administrator exists). The check follows `IKKEN_PORT` if you change it.

## Behind a reverse proxy

Terminate TLS in a reverse proxy (Caddy, nginx, Traefik…) and tell Ikken its public address. In the Compose file,
uncomment and adapt:

```yaml
    environment:
      IKKEN_PUBLIC_URL: https://dashboards.example.com
      IKKEN_TRUSTED_PROXIES: 172.16.0.0/12
```

- `IKKEN_PUBLIC_URL` is the address people type. With an `https` address the session cookie is marked `Secure`;
  browsers must send this exact origin on changing requests (others get `403 Cross-site request refused`); the MCP
  endpoint accepts this host name; and the dashboard links returned to MCP clients start with it.
- `IKKEN_TRUSTED_PROXIES` lists the addresses or CIDR ranges of your proxy **as Ikken sees them** (with Docker, the
  proxy container's address on the shared network). Only then is `X-Forwarded-For` believed, so that login throttling
  and the audit log see the real client address instead of the proxy's. `docker network inspect <network>` shows the
  subnet to use; do not list ranges that clients can connect from directly.
- The proxy must pass the original `Host` header to Ikken. Caddy does; nginx needs `proxy_set_header Host $host;`.
  Otherwise `/mcp` answers `403 Invalid Host`.
- Do not publish port 8080 to the outside as well: bind it to the proxy's network only (remove `ports:` when the proxy
  runs in the same Compose project, or use `"127.0.0.1:8080:8080"`).

No particular proxy configuration was tested for this release; the behaviour of Ikken described above was verified
by sending the corresponding headers to the container.

## Stopping, starting, removing

```bash
docker compose stop        # stop; the data stays in the volume
docker compose up -d       # start again
docker compose down        # remove the container; the volume stays
docker compose down -v     # remove the container AND the data — irreversible
```
