# 0007 — MCP authentication: per-user API tokens

**Status:** accepted (2026-09-19)

## Context
Alternatives considered: the OAuth 2.1 flow from the MCP specification (better connector UX, much more work), or
tokens now with OAuth later.

## Decision
Users generate personal API tokens in the UI. MCP calls authenticate with a token and act with that user's role and
permissions.

## Consequences
- Tokens are stored hashed, can be revoked, and are tied to one user.
- OAuth is not planned for the MVP.

## Update (2026-09-19, after spike 0.2b)
Static per-user tokens work with developer-tool clients (Claude Code, Cursor) but not with hosted clients
(claude.ai / Claude Desktop / mobile connectors; ChatGPT reportedly), which require OAuth. Decision: the MVP ships with
tokens only and these clients are unsupported; **OAuth is the first Phase 2 item**, and `contracts/05` / `06` are
written so the auth layer can take it without rework.
