# M15 — Email and user invitations — built 2026-09-20

ADR 0023. Contracts 01 / 06 / 07 and the user docs change with the code.

## Email
- `core`: port `MailSender.send(message): Result<Unit, CoreError>` (to, subject, text body, HTML body) and
  `MailSettings` of the instance: `provider` (`smtp`; an enum, so that others are added later), `host`, `port`,
  `security` (`none` | `starttls` | `tls`), `username?`, `password?` (encrypted, write-only; kept when omitted, dropped
  when host or username change without a new one), `from_address`, `from_name?`, `enabled`. New migration.
- SMTP implementation with Jakarta Mail (Eclipse Angus), timeouts on connect / read / write, errors returned with the
  server's words for admins. Tests against an in-process SMTP test server (GreenMail), incl. STARTTLS and auth failure.
- API (admin): `GET/PUT /api/admin/email`, `POST /api/admin/email/test` (body = the form, saved or not, + recipient —
  default the admin's own address; same stored-password rule as the AI test). Audit `mail_settings_updated`.
- Web: **Admin → Email** page like the AI page, with "Send test email".

## Invitations
- `Invitation`: `id`, `email` (unique among pending; not an existing user's), `display_name`, `role`, `language`,
  `token_hash`, `invited_by`, `created_at`, `expires_at` (+48 h), `sent` (whether an email went out).
- API (admin): `GET /api/invitations` (pending and expired), `POST /api/invitations` → the invitation + `link` (clear,
  once) + `email_sent` / `email_error?`; `POST /api/invitations/{id}/renew` → new token, new 48 h, same answer;
  `DELETE /api/invitations/{id}`. Anonymous, throttled like login: `GET /api/invitations/accept/{token}` →
  `{ email, display_name, language }` or `404` / `410 expired`; `POST …/accept/{token} { password }` → creates the user
  (password rules of contract 06), deletes the invitation, starts a session. Audit `user_invited`,
  `invitation_renewed`, `invitation_deleted`, `invitation_accepted`.
- Email: subject and body in the invitation's language (en / it), text + simple HTML, with the instance name, who
  invited, the role, the link and its expiry. The link is `<base>/invite/<token>`; base = `IKKEN_PUBLIC_URL`, else
  the origin of the admin's request.
- Web: Users page — **Invite user** (email, display name, role, language); after creating: "email sent to …" or the
  reason it was not, and the link to copy (shown once). Invitations list above the users: email, role, invited by,
  expires / **Expired** badge, actions New invite / Delete. Page `/invite/<token>` (no login): shows the email and
  name, asks for the password twice, then opens the app; expired or unknown → a clear message.

## Build order
core + store (settings, invitations, services, tests) → SMTP sender + tests → server routes + tests → web pages →
browser tests (invite with link, accept, expired + renew, delete; email path with a fake SMTP server in the test JVM)
→ docs.

## Owner decisions (2026-09-20)
Settings on an admin page; the link is always available to copy; the language is chosen in the dialog (preset: the
admin's); the **admin** sets the display name.

## As built (2026-09-20)

New module `mail-smtp` (Jakarta Mail API 2.1.5, Angus Mail 2.0.5; tests with GreenMail 2.1.14). The port is
`MailSender.send(server, message)` so that the test endpoint can send with unsaved form values. Migration V11. The
accept page is decided before login in the web app (also with another session active: it names it and offers to log
out and continue). Creating a user with a password withdraws their pending invitation. Re-inviting a pending email
renews it. The throttle of the accept endpoints counts unknown tokens only, per client address. Link base without
`IKKEN_PUBLIC_URL`: the request's `Origin`, else the request's scheme, host and port.

Verified: sending from the packaged fat jar (browser tests against a fake SMTP server: test email from the unsaved
form, invitation email in the chosen language, accept through the emailed link). Not verified: a real mail server; a
successful STARTTLS session (the test server has no STARTTLS; refusal when the server lacks it is tested; implicit
TLS is tested); in the browser the `410 expired` page and the Expired badge (the fat jar's clock cannot be moved —
server tests cover them), `409` on accept; narrow screens and dark theme of the new pages.

Tests (2026-09-20): `core` 170, `store-sql` 27, `mail-smtp` 10, `server` `InvitationsTest` 8 / `MailSettingsTest`;
browser `InvitationsTest` 9 (run by the main session too), `UsersAdminTest` 7, `SetupAndLoginTest` 5,
`AppShellAndAccountTest` 5 (reported by the building agent). The full build was not re-run.
