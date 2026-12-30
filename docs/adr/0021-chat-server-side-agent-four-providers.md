# 0021 — Chat: a server-side agent over the MCP tools, provider chosen by the admin

**Status:** accepted (2026-09-20, owner answers of that day). Background: `docs/spikes/2.2-llm-providers.md`.

## Decision
- The chat is an agent loop in the server: it calls an LLM with tool definitions, runs the tools in-process as the
  logged-in user (same `core` services and `Authorizer` as `/api` and `/mcp`) and streams text and tool activity to
  the browser.
- An admin selects **one** provider for the instance: Anthropic, OpenAI, OpenRouter, or a custom OpenAI-compatible
  endpoint (base URL, key, model). Two hand-written clients on the Ktor HTTP client: Anthropic Messages and OpenAI
  Chat Completions (the latter serves the other three). No vendor SDKs.
- Dashboard edits made by the chat go to a **draft** that the page previews; the user saves it as one new version
  with a message, or discards it. Nothing changes for viewers before Save.
- **Domain knowledge**: admin-written markdown, one text for the instance and one per connection. Given to the chat
  and served to external MCP clients.
- Conversations are kept in the browser's local storage, with an expiry; the server stores none.

## Consequences
- Query results (rows of the owner's databases) and schema are sent to the selected provider: documented, and the
  chat is off until an admin configures it.
- The API key is a secret of the instance, encrypted with the master key like connection passwords.
- Tool-calling quality depends on the model; custom servers vary in protocol fidelity (spike §6).
