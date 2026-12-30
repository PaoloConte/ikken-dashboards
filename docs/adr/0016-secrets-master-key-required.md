# 0016 — Connection secrets: operator-supplied master key, required

**Status:** accepted (2026-09-19)

## Decision
Datasource credentials are stored encrypted (AES-GCM) with a master key supplied by the operator through an
environment variable, which may also come from a `.env` file in the working directory (2026-09-19: `.env` support
replaces the earlier `IKKEN_MASTER_KEY_FILE` variant). The server refuses to start without it. No auto-generated key.

## Consequences
- Secrets are never returned by the HTTP API or MCP (write-only fields).
- Losing the key means re-entering all connection passwords. Key rotation is not in the MVP.
