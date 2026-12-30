# 0002 — Stack: Kotlin, Ktor, Compose HTML, Tailwind

**Status:** accepted (2026-09-19)

## Context
Candidates considered: Go + TypeScript SPA (single static binary, direct use of JS chart libraries) and
Kotlin/Ktor + Compose HTML (the author's usual stack, shared models between backend and frontend).
Ruled out upfront: JS or Python backends, Rust, htmx.

## Decision
Kotlin with a Ktor backend and a Compose HTML (Kotlin/JS) + Tailwind frontend. Go was explicitly rejected after
consideration.

## Consequences
- API DTOs and the dashboard document model can be shared via a Kotlin Multiplatform module.
- JS chart and grid libraries need Kotlin/JS external declarations, maintained by us.
- Viability risks (Compose HTML status, wrappers, Tailwind pipeline) are checked in spike 0.2a before contracts
  depend on them.
