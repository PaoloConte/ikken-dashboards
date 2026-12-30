# M12 — MCP OAuth (Phase 2, first item) — built 2026-09-20, not verified with hosted clients

ADR 0020, research `docs/spikes/2.1-mcp-oauth.md`. *Proposed* = awaits the owner. Contracts `01`, `05`, `06` and the
user docs change in the same commit as the code.

## Behaviour

Active only when `IKKEN_PUBLIC_URL` is `https`. `ISSUER` = its origin; `RESOURCE` = `ISSUER/mcp`.

| Endpoint (root, not under `/api`: clients are reported to ignore path prefixes) | |
|---|---|
| `GET /.well-known/oauth-protected-resource` and `…/oauth-protected-resource/mcp` | RFC 9728: `resource`, `authorization_servers: [ISSUER]`, `scopes_supported: ["mcp"]`, `bearer_methods_supported: ["header"]` |
| `GET /.well-known/oauth-authorization-server` | RFC 8414: `issuer`, endpoints, `response_types_supported: ["code"]`, `grant_types_supported: ["authorization_code","refresh_token"]`, `code_challenge_methods_supported: ["S256"]`, `token_endpoint_auth_methods_supported: ["none"]`, `client_id_metadata_document_supported: true`, `authorization_response_iss_parameter_supported: true`, `scopes_supported: ["mcp","offline_access"]` |
| `GET /authorize` | validates the request, stores it (10 min), redirects to the consent page of the web app |
| `POST /token` | form-urlencoded; grants `authorization_code` (+ `code_verifier`, `redirect_uri`, `resource`) and `refresh_token` |
| `/mcp` without a valid token | `401` + `WWW-Authenticate: Bearer resource_metadata="…", scope="mcp"` |

- `/authorize` checks before anything is shown: `response_type=code`, `code_challenge_method=S256`, `resource` =
  `RESOURCE`, `client_id` is an `https` URL whose document names itself as `client_id` and lists the `redirect_uri`
  (exact match; for `http://localhost` / `127.0.0.1` the port is ignored — Claude Code uses an ephemeral port). A bad
  client or redirect URI is an error page, never a redirect; other errors redirect with `error`, `state`, `iss`.
- Client metadata fetch: `https` only, every resolved address public (no private, loopback, link-local, CGNAT), no
  redirects, 5 s, 64 KiB, cached per `Cache-Control` up to 24 h.
- Consent page (web app, needs the login; the deep link across login exists): client name, client id host,
  **redirect host**, a warning when the redirect is loopback, the user it will act as, Allow / Deny. Viewers cannot
  allow (`access_denied`). Approval goes through `/api` (session + CSRF), which answers the redirect URL with
  `code`, `state`, `iss`.
- Codes: single use, 60 s, bound to client, redirect URI, PKCE challenge and resource. Tokens are opaque random
  values stored hashed like API tokens. Access token 1 h; refresh token rotated at every use, 30 days idle,
  no absolute limit (owner, 2026-09-20); a reused refresh token revokes the whole grant; expired / revoked → `invalid_grant`.
- The per-token concurrency cap of `run_query` / `render_dashboard` applies per grant.
- "Connected apps" on the API tokens page: client name and host, created, last used, Revoke. Admins see and revoke a
  user's grants next to their tokens; "log out everywhere" revokes them too (owner, 2026-09-20). Demotion to viewer and a
  disabled user stop the tokens, as for API tokens.
- Audit: `oauth_grant_created`, `oauth_grant_revoked`, `oauth_refresh_token_reused`.

## Build order

1. `core` + `store-sql`: `OAuthGrant`, authorization requests, codes, tokens (migration), service with the rules
   above, clock-driven tests (expiry, rotation, reuse, PKCE, audience).
2. `server`: metadata, `/authorize`, `/token`, `401` header, bearer authentication accepting both kinds of token;
   client metadata fetcher behind an interface (tests use a fake; the address rules are tested on their own).
3. `web`: consent page, connected apps (en + it). e2e: a scripted client runs the whole flow in the browser and then
   calls `/mcp`.
4. Docs: contracts, `docs/user/mcp.md` (public URL, reverse proxy must pass `/.well-known/*`, `/authorize`, `/token`
   and the `WWW-Authenticate` header).

## Not verifiable here

claude.ai, Claude Desktop and ChatGPT need an Ikken on a public HTTPS URL: the owner's LAN instance cannot be used.
Until the owner provides one (or a tunnel), the flow is verified with our scripted client and, if it accepts an
`https` test host, Claude Code only.

## Owner decisions (2026-09-20)

Refresh tokens: 30 days idle, no absolute limit. "Log out everywhere" revokes connected apps. No switch to turn OAuth
off: no https public URL = no OAuth. Verification with the hosted clients is postponed (no public install yet): this
milestone is a best-effort implementation against the specification and the vendors' documentation.

## As built (2026-09-20)

Differences and additions to the plan: `redirect_uri` at `/token` is checked when sent, not required (OAuth 2.1
clients may omit it; PKCE binds the code). A code is consumed by its first exchange attempt and a replay revokes the
grant it created. Approve / deny refuse API tokens: only the session of the web app answers. Tokens are marked
`ikka_` (access) / `ikkr_` (refresh). Redirect URIs: `https`, or `http://localhost` / `127.0.0.1` with any port;
custom schemes are refused. A client document that asks for a token endpoint authentication other than `none` is
refused (ChatGPT's `private_key_jwt` variant would be — unverified which one it publishes). `/authorize` errors about
the client or the redirect URI are plain-text `400`.

Known limits: the client metadata fetcher validates every resolved address but the JDK HTTP client resolves again when
it connects (the JVM's DNS cache, 30 s by default, normally gives the same answer — not a guarantee; pinning needs
another HTTP client: TODO in `server/ClientMetadata.kt`). No rate limit on `/authorize` (an anonymous caller can make
the server fetch public `https` URLs; the cache holds 256 documents). A refresh retried after a lost response counts
as reuse and revokes the grant. No CORS headers (browser-based clients such as MCP Inspector: unverified need).

Tests: `core` `OAuthServiceTest` (16), `server` `OAuthTest` (5, the whole flow with a scripted client and a fake
fetcher, incl. `/mcp` with the access token) and `ClientMetadataTest` (5, address rules), `store-sql` round trip,
`e2e` `OAuthPagesTest` (3, consent page and connected apps against a scripted `/api`: the e2e server has no `https`
public URL). The real fetcher read Claude Code's document once by hand. Not run: the full build; any real client.
