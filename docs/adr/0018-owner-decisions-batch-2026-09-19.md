# 0018 — Owner decisions on the open points after M2 (batch)

**Status:** accepted (2026-09-19)

Small decisions taken together; each is reflected in the contract that owns it.

1. **Name:** "Ikken" is treated as final: package / Gradle group `ikken`, env prefix `IKKEN_`. Logo treatment still
   open (`07`). Origin, to be shown in the README and the app's About: Ikken (一見, "one look"), from the proverb
   *hyakubun wa ikken ni shikazu* — "hearing it a hundred times doesn't beat seeing it once". Five letters, easy to say
   in any language; the owner found nothing in software beyond a few zero-star personal repositories.
2. **Minimum database versions:** not decided now. Tested: PostgreSQL 14, 16, 17, 18; ClickHouse 26.8.
3. **Reverse proxies:** new setting `IKKEN_TRUSTED_PROXIES` (addresses / CIDRs). `X-Forwarded-For` is honoured only
   when the TCP peer is listed; otherwise the peer address is the client address (login throttling, audit lines).
4. **Version retention:** default cap 200 versions per dashboard; configured by environment variable until an admin
   settings page exists.
5. **Month presets** (`1M`, `3M`, `6M`) are calendar months in the **viewer's timezone**, not UTC.
6. **Manual refresh bypasses the result cache** (for every role); auto-refresh uses it.
7. **Server-side downsampling:** postponed; `{{interval_seconds}}` + row limits only.
8. **MCP:** saved Explore queries are readable (not writable) through MCP; a small fixed cap on concurrent queries
   per token.
9. **Markdown text panels:** links allowed (open in a new tab, `rel="noopener noreferrer"`); images not allowed.
10. **Distribution is the Docker image** (amends 0001: the fat jar is a build artifact, not a supported distribution
    format; no jlink runtime). CI: GitHub Actions.

The *Proposed* defaults listed to the owner on 2026-09-19 (limits, cache TTL, session lifetimes, password rules,
throttling, grid row unit, palette names, CodeMirror 6, store conventions, stateless MCP, no key rotation in the MVP,
token expiry at end of day) stand unless the owner objects.
