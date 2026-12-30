package ikken.mcp

/** The example of contract 02 (§1, §3, §4, §5) as JSON; `CONNECTION_ID` stands for the connection id. */
internal val CONTRACT_EXAMPLE = """
{
  "schema": 1,
  "title": "Revenue overview",
  "description": "Optional notes",
  "time": { "default": { "last": "7d" } },
  "refresh": "off",
  "filters": [
    { "name": "plan", "label": "Plan", "type": "string", "input": "select", "multi": true,
      "options": { "static": [ { "value": "pro", "label": "Pro" }, { "value": "ent", "label": "Enterprise" } ] },
      "default": ["pro", "ent"] },
    { "name": "country", "label": "Country", "type": "string", "input": "select",
      "options": { "query": { "connection": "CONNECTION_ID", "sql": "SELECT code AS value, name AS label FROM countries ORDER BY name" } } },
    { "name": "min_seats", "label": "Min seats", "type": "int", "input": "input", "default": 0 }
  ],
  "tabs": [
    { "id": "overview", "title": "Overview", "description": "The numbers everybody asks about",
      "panels": [
        { "id": "signups_by_channel", "title": "New signups by channel", "description": "Verified signups",
          "layout": { "x": 4, "y": 0, "w": 8, "h": 8 },
          "query": { "connection": "CONNECTION_ID",
            "sql": "SELECT t, channel, signups FROM signups WHERE ts >= {{from}} AND ts < {{to}} AND plan = ANY({{plan}})" },
          "view": { "type": "bar", "x": "t", "y": ["signups"], "series": "channel", "stacked": true,
            "legend": { "show": true, "position": "top" },
            "colors": { "Organic": "orange", "Paid search": "#4C6FFF" },
            "x_axis": { "label": "" },
            "y_axis": { "label": "Signups", "min": 0, "format": { "kind": "number", "decimals": 0 } } } },
        { "id": "accounts", "title": "Accounts", "layout": { "x": 0, "y": 8, "w": 12, "h": 6 },
          "query": { "connection": "CONNECTION_ID", "sql": "SELECT account, mrr, delta FROM accounts WHERE seats >= {{min_seats}} AND country = {{country}}" },
          "view": { "type": "table", "page_size": 25, "columns": [
            { "column": "account", "label": "Account" },
            { "column": "mrr", "label": "MRR", "align": "right", "format": { "kind": "currency", "currency": "USD", "decimals": 0 } },
            { "column": "delta", "label": "Δ 30d", "format": { "kind": "percent", "decimals": 0 } } ] } },
        { "id": "notes", "layout": { "x": 0, "y": 14, "w": 12, "h": 2 },
          "view": { "type": "text", "markdown": "## Acquisition\nSignups are counted at email verification." } }
      ] },
    { "id": "trends", "title": "Trends",
      "panels": [
        { "id": "signups_line", "title": "Signups", "layout": { "x": 0, "y": 0, "w": 12, "h": 8 },
          "query": { "connection": "CONNECTION_ID", "sql": "SELECT t, signups FROM signups WHERE ts >= {{from}} AND ts < {{to}}" },
          "view": { "type": "line", "x": "t", "y": ["signups"], "smooth": true, "labels": { "signups": "New signups" },
            "y_axis": { "format": { "kind": "number", "grouping": false } } } }
      ] }
  ]
}
""".trimIndent()

/** The smallest document that can be saved, with an absolute default range. */
internal val MINIMAL_EXAMPLE = """
{ "schema": 1, "title": "Empty", "time": { "default": { "from": "2026-09-01T00:00:00Z", "to": "2026-09-08T00:00:00Z" } },
  "refresh": "5m", "tabs": [ { "id": "main", "title": "Main" } ] }
""".trimIndent()
