# 0034 — Panel snapshots shared by link

**Status:** accepted for the first cut (2026-11-17; plan approved by the owner the same day). The owner decided: a
link that lasts one year, configurable for the whole install with `IKKEN_SHARE_TTL_DAYS` (default 365); anyone who can
see the panel may share it, viewers included; **no revocation** for now, only a periodic cleanup of expired rows; the
panel title and the dashboard name may appear in the link's meta tags; MCP does not share for now. The install is
public HTTPS (`IKKEN_PUBLIC_URL`). Everything else below is Claude's within those, and is marked *Proposed* where it is
not verified.

## Context
A person wants a link to a panel that, pasted in Slack, unfurls with a picture of the chart: a photo of the moment,
not live data. Whoever opens the link lands on the panel, which asks for the login as today.

Nothing in Ikken was reachable without a login, and nothing produced an image: `render_dashboard` returns data only,
and the runtime image (`eclipse-temurin:25-jre-alpine`) has neither a browser nor fonts.

What Slack does (research, 2026-11-17; the points marked \* are not confirmed by Slack's own documentation):
- the classic unfurl reads the Open Graph and Twitter Card tags with the user agent
  `Slackbot-LinkExpanding 1.0 (+https://api.slack.com/robots)`; Slackbot **does not run JavaScript**\*;
- images: PNG, JPG or GIF, **not SVG**\*; 1200×630 recommended\*; at most about 5 MB\*; fetched through
  `Slack-ImgProxy`; the image URL should answer the image itself, not a redirect\*;
- an unfurl is cached about 30 minutes; when the image URL stops answering, the preview eventually disappears from
  messages already sent\*, so **expiry removes the picture from old messages too**.

Rejected (the plan of 2026-11-17 has the full table):
- **Exporting only the ECharts canvas** — loses the legend and axis captions Ikken draws in the DOM, and does not cover
  tables, billboards and text.
- **Drawing on the server** (ECharts SSR in GraalJS, or a headless Chromium) — a second drawing engine or +263 MB and
  fonts in the image; worth it only when MCP must share, which it does not yet.
- **A stateless signed URL** that re-runs the query — not a snapshot (the data would be live), and it cannot be
  forgotten before it expires.

## Decision
1. **The browser captures the panel as a PNG and uploads it**; the server stores it and serves it. The capture
   library is **modern-screenshot 4.7.0**, chosen by a proof of concept in Chrome and Safari and approved by the owner
   (2026-11-17). html-to-image drew an empty chart on its first pass in Safari for line, bar and donut (the ECharts
   canvas); modern-screenshot got all 7 view types right on the first try in both browsers. Both need
   `scrollbar-width: none` during the capture, or billboards and gauges come out with scrollbars. Captures at 2× measured
   30–110 KB.
2. **One row per share, in the internal store** (`panel_shares`, V25): the PNG itself (`BLOB` / `bytea`), the
   dashboard, panel and version, the view state (tab, time range, filter values, time zone), the panel title and the
   dashboard title **as they were** at the time, who made it, when, and when it expires. A row is a whole snapshot:
   serving it reads no dashboard. *Proposed*: the two titles are columns of their own, so that a renamed dashboard or
   a pruned version (ADR 0018 keeps 200) does not change or lose what the link says.
3. **Anonymous access through an unguessable token.** 256 random bits (`SecretGenerator`, base64url, 43 characters);
   the store keeps only its SHA-256, like API tokens and sessions. The token is the only secret: whoever has the link
   sees the picture and the meta tags, and nothing else — `/s/…` never runs a query and never reveals the dashboard's
   document. The dashboard itself still needs a login.
4. **Who may share**: whoever may view the dashboard, through the `Authorizer` (ADR 0006, action `VIEW_DASHBOARDS`
   on the dashboard): when per-dashboard grants come, sharing follows them. A deleted dashboard cannot be shared.
5. **Expiry and cleanup.** `expires_at = created_at + IKKEN_SHARE_TTL_DAYS`, fixed at creation; an expired token
   answers `404` at once, and a job deletes expired rows every hour (*Proposed* period). Purging a dashboard deletes
   its shares with its versions; a soft-deleted dashboard's shares keep answering until they expire or the
   dashboard is purged (a snapshot does not depend on the dashboard).
6. **No revocation** (owner, 2026-11-17): no `DELETE` route and no `revoked_at` column. A leaked link is stopped only
   by purging its dashboard or deleting the row by hand.
7. **Sharing needs an https `IKKEN_PUBLIC_URL`**: the link and `og:image` must be absolute and reachable by Slack.
   Without it the server refuses to share, and `/api/info` says so (`panel_sharing`) so the page can disable the menu
   item.
8. **The image is checked, not trusted**: the PNG signature and the `IHDR` header are read; *Proposed* limits: each
   side 1–4096 px and at most 720 KiB. 720 KiB is what fits, base64 in a JSON body, under the API's 1 MiB request
   limit (contract 06 §5) — well under Slack's ~5 MB, and a 1200×630 chart is far below it.
9. **MCP does not share** (owner). The row is open to a server-side renderer later: it would fill the same columns
   for a share made without a browser, with no change to the links or the routes.
10. **The link's page carries the picture alone** (owner, 2026-11-17, on a real workspace): no title, description,
   site name or `<title>`. With the panel and dashboard titles in the tags (as the owner allowed), Slack drew the
   picture as a small thumbnail beside them — and still did with the Twitter Card tags first (0.3.28), on a 1.91:1
   canvas, or with `og:type` `article`; four ways compared side by side (0.3.29) showed only the picture alone drawn
   large. The panel's title is in the picture itself; the time range and the snapshot's time are not shown in Slack.
   Slack documents none of this: a later change on its side could change the outcome again.
11. **The same picture can be copied instead** (owner, 2026-11-19): the panel's menu offers **Copy image** beside
   Share link, which puts the PNG on the clipboard and stores nothing. It needs no public URL, only a browser that
   writes images to the clipboard, so it is offered wherever that is so, also where Share link is not.

## Consequences
- The first content Ikken serves without a login. `/s/{token}` and `/s/{token}.png` sit outside `/api`, before the
  single-page application, and answer the same `404` for an unknown and an expired token.
- The store grows by the images: at ≤ 720 KiB a share, a year of shares is bounded by how often people share.
- The link opens the dashboard on the shared tab, time range and filters; the panel is not scrolled to or
  highlighted (the page has no such address yet).

## Open questions
1. Whether 720 KiB and 4096 px are the right limits once real captures are measured; raising the size means a
   request-body limit of its own for this route, or a binary upload.
2. Whether Slackbot or `Slack-ImgProxy` ever sends `HEAD` is not known; the server answers `GET` only (no automatic
   `HEAD` today). To check with a real Slack workspace.
