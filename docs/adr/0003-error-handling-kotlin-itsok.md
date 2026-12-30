# 0003 — Error handling: kotlin-itsok Result types

**Status:** accepted (2026-09-19)

## Decision
Backend modules use the `kotlin-itsok` `Result<T, E>` library for expected failures instead of exceptions.

## Consequences
- Each module defines its own error types; boundaries (HTTP, MCP) map errors to responses.
- Exceptions from third-party code are caught at the edge of the module that calls it and converted to `Result`.
