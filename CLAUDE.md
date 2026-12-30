# Ikken

Self-hosted, AI-first dashboards platform (Grafana/Redash/Superset class, Basedash-like UI). Dashboards are authored
primarily by LLMs through an embedded MCP server; humans mostly view them.

## Start here

1. Read `docs/STATUS.md` — current phase, what is done, what is next.
2. Load **only** the contract(s) in `docs/contracts/` and the milestone file in `docs/milestones/` that the current
   task references. Never read all docs.
3. The original product brief is `docs/REQUIREMENTS.md`. Decisions live in `docs/adr/`. Do not re-litigate an accepted ADR; supersede it with a new one if it must change.

## Working rules

- Nothing is assumed. Every contract has an **Open questions** section; a question is resolved with the user and moved
  into the contract text or an ADR before dependent code is written.
- Contract changes go in the same commit as the code that requires them.
- Each work session ends by updating `docs/STATUS.md`.
- A release ends at its tag: the `docs/STATUS.md` entry goes in the version commit, and no commit follows to record that
  the image was published. Only a failed publish is worth one.
- Research (library docs, UI reference study) is delegated to subagents that return conclusions only.
- Contracts stay ≤ ~300 lines each.

## Stack (see ADRs for rationale)

- Kotlin, Ktor backend, Compose HTML (Kotlin/JS) + Tailwind frontend.
- Backend error handling: `kotlin-itsok` `Result<T, E>`, not exceptions.
- Internal store: SQLite or PostgreSQL. Data sources: ClickHouse, PostgreSQL, Render metrics, BigQuery.

## Build / run

Requires JDK 25.

- Build + tests: `./gradlew build` (datasource tests need Docker; `e2e` browser tests need Google Chrome installed)
- Settings come from environment variables and from a `.env` file in the working directory (git-ignored; environment
  wins; loaded with `io.paoloconte:kotenv`). The master key must be the same on every run — keep it in `.env`; a new
  key makes stored connection passwords undecryptable.
- Fat jar (embeds the production web bundle): `./gradlew :server:buildFatJar` → `java -jar server/build/libs/server-all.jar`
  (`IKKEN_PORT`, default 8080; `IKKEN_MASTER_KEY` = base64 of 32 random bytes is required)
- Docker: `docker build -t ikken:0.3.66 .` compiles inside Docker; with a fat jar already built add `--build-arg JAR=prebuilt`.
  `docker compose up -d --build` runs it (needs `.env`). User documentation: `docs/user/`.
- Dev loop: run the server on 8080, then `./gradlew :web:jsBrowserDevelopmentRun --continuous` → http://localhost:8081
  (webpack dev server, proxies `/api` and `/mcp` to 8080, live-reloads on Kotlin and Tailwind class changes).
  **Stop it before building a jar or running `:e2e:test`**: two Gradle builds in the same build directory gave a
  blank page and 39 failed `e2e` cases from sources that are sound (2026-11-04).
- Tailwind class names must be literal strings in Kotlin sources; versions live in `gradle/libs.versions.toml`.
- A Kotlin/JS build that compiles is not one that runs: the production bundle has twice broken on code
  `compileKotlinJs` accepted (a defaulted parameter, a tenth parameter on a `@Composable`). `:e2e:test` builds the
  fat jar, so it is the check — run the classes a web change touches before calling it done.
- The same holds for dependencies: a new library can break the fat jar and nothing else. Libraries find their plugins
  and drivers through `META-INF/services` files, which the fat jar merges (`server/build.gradle.kts`); a new
  dependency is checked by starting the fat jar or the image, not only by the module tests.
