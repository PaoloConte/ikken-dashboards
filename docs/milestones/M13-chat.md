# M13 — Chat editing + domain knowledge (Phase 2, second item) — built 2026-09-20

ADR 0021, research `docs/spikes/2.2-llm-providers.md`. *Proposed* = awaits the owner. Contracts change with the code.

## Parts

**A. Settings and knowledge (admin).** Page "AI": provider (Anthropic / OpenAI / OpenRouter / Custom), base URL
(custom only), API key (write-only, encrypted with the master key), model (list from the provider's models endpoint
— OpenRouter filtered to models with tools — or free text), "Test" (one tiny request), on / off. Instance knowledge
(markdown). Per connection: a "Knowledge" field on the connection form. MCP: tool `get_domain_knowledge`
(instance text + the texts of the connections the caller may use), named in the server instructions and the
authoring guide — 29 tools.

**B. LLM clients** (new module `llm`): interface `LlmClient.stream(request): Flow<LlmEvent>` (text delta, tool call,
usage, stop reason, error) with the two implementations and the defences of the spike. Tests against a scripted fake
HTTP server for both protocols (fragmented tool arguments, whole-call deltas, missing ids, keep-alive comments,
mid-stream errors, 429 / 529 with and without `retry-after`). Retries: only before the first byte of a turn,
honouring `retry-after`, 2 attempts (*Proposed*).

**C. Agent + API.** `POST /api/chat/dashboard` (every role; the tools depend on the role, see *Owner decisions*) and `POST /api/chat/explore` (editor+), session only, body =
conversation + context (dashboard id and the current draft document, or the Explore state); response = a
`text/event-stream` read with `fetch`: `text`, `tool_started`, `tool_finished`, `draft` (the new draft document),
`query` (Explore: connection, SQL, variables), `usage`, `error`, `done`. The server keeps no conversation state.
Tools = the read tools of MCP (connections, schema, `run_query`, saved queries, outline / panel reads, guide,
knowledge) + draft tools that change the draft carried by the request instead of saving (`set_document`,
`add_panel`, `update_panel`, `remove_panel`, `add_tab`, `set_filters`, `validate`, `render` of the draft). No tool
saves, deletes, moves or restores. Limits (*Proposed*): 25 tool rounds per message, one running chat per user,
output 8 192 tokens per LLM call, the existing query guards and per-user concurrency cap. Audit: `chat_message`
(user, dashboard, provider, model, input / output tokens, tool calls). Anthropic: prompt caching on tools + system.

**D. Web.** Dashboard page (editor+, chat configured): "Edit with AI" opens a side panel; the page shows the draft
(the preview mechanism of the YAML editor), with Save (version message proposed by the AI, editable) / Discard and
"Open in the YAML editor". Explore: the same panel; the AI's `query` fills the editor and runs. Conversation in
`localStorage` per dashboard / for Explore, dropped after 7 days without use (*Proposed*) and capped in size; "New
conversation". Tool activity shown as compact lines. en + it.

**E. Docs.** `docs/user/ai.md` (what is sent to the provider, cost, models, custom servers), security page, contracts
01 (settings, knowledge), 05 (tool), 06 (chat API), 07 (panel).

## Build order
A → B → C (dashboard) → D (dashboard) → C + D for Explore → E. Each step ends with its tests green.

## Verification
Scripted fake provider in tests (both protocols) and a browser test of the whole loop against it. Real providers
need the owner's API keys, read from `.env` by an opt-in test and never printed.

## Owner decisions (2026-09-20)

Context and history (owner questions of 2026-09-20): the system prompt is **stable** within a conversation (role
text, authoring guide, domain knowledge) so that the providers' prefix caches hold; what changes travels in the
messages. Explore: every user message carries the editor snapshot of its moment (connection, SQL, variables, last
error — never result rows) and every assistant turn the queries it set, so the model sees every query change and does
not loop. Dashboard: the full draft only in the last user message; earlier assistant turns carry a short list of what
they changed. Limits end a turn with a typed error the page acts on: "start a new conversation with the current
query / draft", advice to reduce the query or its rows, "continue" after the tool-round limit, the retry time of a
rate limit. Work done before a limit stays.

Conversations expire after 7 days without use. Everyone may chat, **viewers too**, on the instance's key, no per-user
budget, usage in the audit log. Limits: 25 tool rounds per message, one running chat per user. The owner provides
keys for all providers in `.env` (`IKKEN_TEST_ANTHROPIC_KEY`, `IKKEN_TEST_OPENAI_KEY`, `IKKEN_TEST_OPENROUTER_KEY`)
for an opt-in test that never prints them.

Viewer chat (*Proposed* reading of "viewers can chat", to confirm): a viewer asks about the dashboards they can see —
tools: list / read dashboards and render their panels (the queries editors wrote), knowledge. No draft tools, no
`run_query`, no schema browsing, no Explore chat: ad-hoc SQL stays editor+ (ADR 0012).

## As built (2026-09-20)

Parts A–E. The agent lives in `mcp` (package `ikken.mcp.chat`): it needs the internal tool machinery, and the draft
tools are tools themselves. 29 MCP tools (`get_domain_knowledge`). Added beyond the plan: `POST /api/dashboards/yaml`
(the YAML of an unsaved document, for "Open in the YAML editor"); free-form JSON tool arguments written as strings
are read as what they hold (found with a real model behind OpenRouter; also protects external MCP clients).
"Load models" and "Test" work on what the form holds, saved or not (owner feedback); the stored key is used only for
the provider and base URL it was saved for. Versions saved from a draft have source `api`. The draft is not
kept across a reload (the browser warns); the conversation is. Provider error texts go to admins only.

Verified with real providers (opt-in tests, `IKKEN_TEST_REAL_PROVIDERS=1`, keys in `.env`): `RealProvidersTest` (both
wire protocols: models, test call, streamed tool call, tool result) and `RealChatTest` (the real agent, prompt and
tool schemas: a panel added to the draft) on Anthropic `claude-haiku-4-5`, OpenAI `gpt-5.4-mini`, OpenRouter
`anthropic/claude-haiku-4.5`. About 20 000 input tokens per model call (guide + schemas).

Not verified: custom servers (Ollama, vLLM, gateways); in a browser — Stop mid-stream, the storage cap and expiry,
the save conflict in draft mode, the error kinds other than `rate_limited`, the Italian texts; a conversation that
outgrows the model's window relies on the provider's error being classified. Known: after Stop the user's chat slot
is freed at the server's next write (≤ 15 s), so an immediate new message can be refused once. A weak model may
claim success after failed tool calls: the draft preview is the truth.

Tests: `llm` 33 (3 opt-in), `mcp` 40 (3 opt-in; 16 chat), `server` 60, `core` 151, `shared` 42, `store-sql` 25,
`e2e` `ChatTest` 6 (scripted fake OpenAI-compatible provider) — all green on 2026-09-20; also `YamlEditorTest`,
`ExploreTest`, `DashboardPageTest`, `ConnectionsAdminTest`. The full build was not re-run.

Owner feedback after the first real use (2026-09-20): a second message was refused with "an answer is still being
written" — a turn the person had left still held their slot (the server notices a vanished browser only when a write
fails). Now **the newest turn wins**: it ends the user's older one, which gets the `superseded` error
(`already_running` is gone). A broken connection is `connection_lost` in the page, no longer "server error"; errors
worth asking again (rate limit, provider unavailable / error, internal, connection lost) have a **Retry** button that
re-asks the same message. Not reproduced exactly: which abandoned turn held the slot in the owner's session.

Owner feedback (2026-09-20): asked for a line chart, Explore showed the table — `set_query` could not choose the
view. It now takes `view` (table, line, bar; the View of contract 02), the `query` event and the turn's actions carry
it, the page applies it, and each message tells the model which view is on screen. Verified with a real model
(`RealChatTest.anthropicChoosesAChartInExplore`) and in the browser (`ChatTest`: bars appear).
