# 0010 — Dashboard versioning: full history in the MVP

**Status:** accepted (2026-09-19)

## Context
LLMs are the primary editors, so mistakes must be cheap to undo.

## Decision
Every save (MCP or YAML editor) stores a new immutable version with author and timestamp. Any version can be viewed
and restored, from both the UI and MCP.

## Consequences
- The dashboard document is stored whole per version; schema in `contracts/01-domain-model.md`.
