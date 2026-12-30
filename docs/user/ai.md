# The built-in AI chat

Ikken can talk to a large language model for you: on a dashboard ("Edit with AI", or "Ask AI" for viewers) and in
Explore. The chat is **off** until an administrator configures it. It works with tools of the
[MCP server](mcp.md) — a subset of those it offers to external assistants, plus tools of its own that change the
draft or the Explore editor — inside Ikken, as the person who is logged in.

## What is sent to the provider

Read this before turning it on. With every message Ikken sends to the provider you selected:

- the conversation, and what the page shows: the dashboard document (its SQL included), or in Explore the connection
  id, the SQL in the editor, the values of its variables, the table or chart the result is shown as, and the error of
  your last run;
- the domain knowledge written by the administrators (below);
- whatever the model asks for with its tools: names and columns of schemas and tables, **rows returned by queries**
  (the sample rows of panels, the results of the queries it tries), dashboard titles and the display name of whoever
  last saved each dashboard, the names and SQL of your saved queries, and connection names and slugs.

Nothing else leaves the server: no passwords, no connection settings, no API tokens. Ikken stores no conversations;
they are kept in your browser (local storage) and dropped after 7 days without use. Each turn is written to the
server log as one line (who, which dashboard, provider, model, token counts, number of tool calls) — never its text.

The database guards are those of every query in Ikken: read-only, time limit, row limit ([Security notes](security.md)).

## Setting it up (administrators)

**Admin → AI**:

| Field | |
|---|---|
| Provider | Anthropic (Claude), OpenAI, OpenRouter, or *Custom*: any server that speaks the OpenAI Chat Completions protocol (Ollama, vLLM, LiteLLM, a company gateway) |
| Base URL | Custom only, e.g. `http://ollama.lan:11434/v1` |
| API key | Stored encrypted with the master key and never shown again. Leave empty to keep the stored one. Changing the provider or the base URL removes the stored key: a key is never sent to another server than the one it was entered for. Custom servers may need none. |
| Model | "Load models" (no need to save first) asks the provider for its list (OpenRouter: only models that can use tools). If the server has no list, type the model id. |
| Fallback model | Optional. When the provider refuses the main model because it is rate limited, the answer is asked of this model instead. |
| Test | One tiny request with what the form holds, saved or not; shows the provider's answer when it fails. |
| Chat turned on | Off = nobody sees the chat. |
| Knowledge | Free text (markdown, up to 32 768 characters) about your data as a whole. |

Each connection has its own **Knowledge** field (Admin → Connections): what the tables mean, business terms, the
preferred way to compute a metric, traps. The chat reads the instance text and, on a dashboard, the texts of the
connections its panels and filters query, in Explore those of every connection; external assistants get the instance
text and every connection's text from the MCP tool `get_domain_knowledge`.

Choosing a model: the chat needs a model that is good at calling tools. Verified on 2026-09-20 with Anthropic
(`claude-haiku-4-5`), OpenAI (`gpt-5.4-mini`) and OpenRouter (`anthropic/claude-haiku-4.5`); custom servers were not
tested, and small local models often fail at tool calling. Cost: every model call carries the tool descriptions, and
on a dashboard of an editor the authoring guide too (about 20 000 input tokens, cached by providers that cache
prompts), and a message may take several calls. Everybody chats on the instance's key; there are no per-user budgets.

## On a dashboard

- **Editors and administrators — Edit with AI.** Ask for a change ("add a weekly revenue chart next to the table").
  The assistant looks at the schema, tries queries and changes a **draft**: the page shows it under a "Draft — not
  saved" bar. Nothing changes for anyone else until you choose **Save**, which creates one new version (its
  note can be written afterwards, see [Editing a dashboard](dashboards.md#editing-a-dashboard)); **Discard** drops the draft, and the draft can be opened in the YAML editor. The assistant cannot save,
  delete, move or restore anything.
- **Viewers — Ask AI.** Questions about the dashboards you can see ("which region grew most this month?"). The
  assistant can read those dashboards and run their panels; it cannot run other SQL, browse the database or change
  anything.

## In Explore

Editors and administrators. The chat is closed when the page opens: **Ask AI** in the header opens it. The assistant sees the connection, the SQL in your editor, your variables, whether you
look at the table or a chart, and the error of your last run with each message — not the result rows; it runs queries itself when it needs data. When it has a
query for you it puts it in the editor and runs it, as a table or as the chart you asked for (line, bar, donut,
sankey, billboard or gauge); **Ctrl+Z** in the editor brings your previous SQL back.

## Limits and messages

A message may use at most 25 rounds of tools, and one step of an answer at most 8192 output tokens (a longer one is
cut: ask for smaller steps); one chat runs at a time per person — a new message ends an answer of
yours that is still being written, for instance in another tab; very large tool results are cut
with a note that tells the model to narrow its query. When a limit or the provider stops a turn, what was done so
far stays, and the chat says what to do: **retry** (the provider or the connection failed), **continue**, **start a new conversation with the current query / draft**
(when the conversation has become too long for the model), wait for the time the provider asks for when it limits
the rate, or ask an administrator (key, credits, configuration). The model may also decline a request, or the
provider's content filter block an answer; the chat then says so.
