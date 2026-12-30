# 0001 — Distribution: self-hosted product

**Status:** accepted (2026-09-19) — amended by 0018: Docker image is the only supported distribution format

## Context
Ikken is meant to be downloaded and run by others, like Grafana or Redash, so ease of installation matters.

## Decision
Ikken is a self-hosted product, distributed as a Docker image and a fat jar.

## Consequences
- A JVM runtime is required outside Docker; memory footprint is higher than a native binary. Accepted (see 0002).
- A jlink-bundled runtime as an additional format is an open question owned by `contracts/00-architecture.md`.
