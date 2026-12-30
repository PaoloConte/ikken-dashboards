# 0020 — MCP OAuth: Ikken is its own authorization server, clients register by CIMD

**Status:** accepted (2026-09-20). Extends ADR 0007 (API tokens stay). Background: `docs/spikes/2.1-mcp-oauth.md`.

## Context
Hosted MCP clients (claude.ai, Claude Desktop, mobile, ChatGPT) only connect with the OAuth flow of the MCP
authorization specification. They connect from the vendor's cloud and refuse private addresses, so this concerns
installs with a public HTTPS URL. Neither the MCP Kotlin SDK (0.15.0) nor Ktor has authorization-server code.

## Decision
- Ikken is the resource server **and** the authorization server for `/mcp`: no external identity provider. The user
  logs in with the Ikken login and approves the client on a consent page.
- Client registration: **Client ID Metadata Documents only** (owner decision 2026-09-20). No Dynamic Client
  Registration (deprecated by the 2026-07-28 specification), no pre-registered clients.
- OAuth exists only when `IKKEN_PUBLIC_URL` is an `https` URL (the specification requires HTTPS for every
  authorization-server endpoint). Without it nothing changes: API tokens only.
- API tokens keep working everywhere (Claude Code, Cursor, scripts, LAN installs).
- An OAuth access token acts exactly like an API token: as its user, with the user's current role, editor+ only.
  Tools do not know how the user was authenticated (contract `05` §1).

## Consequences
- We write and maintain security-sensitive code: authorization code + PKCE S256, resource indicator / audience,
  rotating refresh tokens, fetching client metadata from URLs chosen by the client (SSRF protection).
- A client without CIMD cannot use OAuth; it needs a static bearer header (API token) or is unsupported.
- Verification against real hosted clients needs an Ikken reachable on the public internet.
