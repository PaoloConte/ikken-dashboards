# 0011 — Specifications: in-repo Markdown, contracts first, milestones just-in-time

**Status:** accepted (2026-09-19)

## Decision
- Specs live in `docs/` and are versioned with the code.
- Only cross-cutting contracts (`docs/contracts/00`–`07`) are written before coding.
- Each milestone gets its detailed spec in `docs/milestones/` just before implementation, in its own session.
- `docs/STATUS.md` is the single source of progress.

## Consequences
- A session needs only `CLAUDE.md`, `STATUS.md` and the files its task references.
