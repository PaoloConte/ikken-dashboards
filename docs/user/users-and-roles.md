# Users and roles

Ikken has its own users. Administrators manage them under **Admin → Users**. People log in with email and password
or, when it is configured, through [an identity provider](#single-sign-on). There is no self-registration and no
password recovery by email in this version: an administrator creates users and resets passwords.

## Roles

| | Viewer | Editor | Administrator |
|---|:-:|:-:|:-:|
| Open dashboards, use time range, filters and refresh | yes | yes | yes |
| Change own password and preferences (theme, language, time zone) | yes | yes | yes |
| Use the AI chat | yes | yes | yes |
| Search logs, the SQL condition included | yes | yes | yes |
| View alert policies, conditions and issues; close an issue | yes | yes | yes |
| Create and edit dashboards (YAML editor, MCP), version history, restore | | yes | yes |
| Share a panel by link | | yes | yes |
| Folders, move dashboards, delete to trash and restore from it | | yes | yes |
| Explore (ad-hoc SQL on every connection), saved queries | | yes | yes |
| API tokens and MCP | | yes | yes |
| See the SQL error text of a failing panel | | yes | yes |
| Create, edit and delete alert policies and conditions | | yes | yes |
| Manage connections | | | yes |
| Manage log sources | | | yes |
| Manage alert destinations | | | yes |
| AI settings and email settings | | | yes |
| Manage users and invitations, reset passwords, revoke other users' tokens | | | yes |
| Delete a dashboard permanently, from the trash | | | yes |

Things to know before choosing a role:

- **Every user sees every dashboard.** There are no per-dashboard or per-folder permissions in this version.
- **An editor can read everything the database users of the connections can read**, through Explore and MCP. Limit
  what is readable with the grants of the database user, not with Ikken roles. Viewers submit SQL in one place only:
  the condition of a log search, a `WHERE` on a table an administrator added as a log source.
- A user without a password (one who logs in through the identity provider only) cannot change their password; an
  administrator sets the first one with "Reset password".
- Viewers see "The query failed; ask an editor of this dashboard for the details" instead of database error texts.

## Managing users

- "New user": email, name, password (at least 10 characters), role. Give the password to the person; they can change
  it under their name → "Change password".
- Edit: name, role, "Account enabled". The email cannot be changed. A disabled user is logged out at once, cannot log
  in, and their API tokens stop working. Users are never deleted, because dashboard versions name their author.
- The only active administrator cannot be disabled or given another role.
- "Reset password" sets a new password and ends all sessions of the user. "Log out everywhere" ends the sessions and
  revokes the user's connected apps (OAuth, [MCP](mcp.md)). Neither touches API tokens: revoke those under the user's
  "API tokens".

## Single sign-on

Ikken can let people log in through any OpenID Connect provider, with the settings that start at `IKKEN_OIDC_ISSUER` in
the [configuration reference](configuration.md#settings). The login page then shows "Log in with …".

**Only people an administrator registered or invited can come in.** Create the user under "New user" with the email of
their account; with a provider configured the password can stay empty. Or [invite them](#inviting-users-by-email): they
log in through the provider with the invited email, from the invitation's page or the login page, and need no password.
The role is the one you give them in Ikken: the provider does not decide it. At the first login Ikken links the account,
if the provider has verified that email; the users list then marks them "SSO".

With Google Workspace:

1. In Google Cloud, create an OAuth client of type *Web application*, with the consent screen set to *Internal*, and
   add `{IKKEN_PUBLIC_URL}/api/auth/oidc/callback` as an authorized redirect URI.
2. Set the settings below, then restart Ikken:

```
IKKEN_OIDC_ISSUER=https://accounts.google.com
IKKEN_OIDC_CLIENT_ID=…
IKKEN_OIDC_CLIENT_SECRET=…
IKKEN_OIDC_DISPLAY_NAME=Google
IKKEN_OIDC_REQUIRED_CLAIM=hd=example.com
IKKEN_OIDC_AUTH_PARAMS=access_type=offline
```

What happens afterwards:

- Whoever has a password keeps it and can log in either way. Keep at least one administrator with a password: it is the
  way in when the provider is down.
- While someone uses a session opened through the provider, Ikken asks the provider about them at most every 5 minutes.
  If the provider refuses, all their sessions opened through it end; the page shows a dialog to log in again and keeps
  what is on it. If the provider cannot be reached, access goes on for 15 minutes.
- Ikken asks with the refresh token the provider gave at the login. Without one, access through the provider lasts
  24 hours from the login. When the login asked for offline access (`access_type=offline` above, or the
  `offline_access` scope) and brought no refresh token, Ikken repeats it once with the provider's consent page.
- API tokens and MCP connections of someone **without a password** follow the same check: they stop working when the
  provider refuses, until the person logs in again.
- **When someone leaves, disable them in Ikken.** Sessions opened with a password and the tokens of someone who has a
  password do not depend on the provider, and whether a provider refuses a suspended account depends on the provider.

## Inviting users by email

Instead of choosing a password for someone, an administrator can **invite** them: *Users → Invite user* asks for the
email, the display name, the role and the language of the invitation (English or Italian; the account starts with
it). The invitation has a link that is valid for **48 hours** and works once: the page behind it shows the name and
email and asks for a password; setting it creates the account and signs the person in. With
[an identity provider](#single-sign-on) the page also offers to log in through it, with the invited email and no
password. The provider asks which account to use; with another account the person comes back to the page, told why, and
the invitation stays valid.

- The link is **always shown to you once**, to copy and send by any means — invitations work without a mail server.
  With one configured (below) it is also emailed, and the result says whether that worked and, if not, why.
- Pending and expired invitations are listed above the users. **New invite** makes a new link (the old one stops
  working) with a new 48 hours and emails it again; **Delete** withdraws the invitation. Expired invitations stay
  listed until you do one or the other.
- An email that already belongs to a user, disabled ones included, cannot be invited. Inviting an email that has a
  pending invitation renews it with the new name, role and language: a new link (the old one stops working) and a new
  48 hours. Creating a user for an invited email, with or without a password, withdraws the invitation.
- Whoever has the link within its 48 hours becomes that user with that role: send it to the person only. Guessing
  links is throttled like guessing passwords. On an install without `IKKEN_PUBLIC_URL` the link starts with the
  address you are using at that moment, which the invited person must be able to reach.

### The mail server (Admin → Email)

| Field | |
|---|---|
| Provider | SMTP. Other ways of sending (mail APIs) are planned behind the same settings page. |
| Host, port, security | *STARTTLS* (usually port 587; refused if the server does not offer it), *TLS* (usually 465) or *None* (25, only for a relay you trust on your own network). Certificates are always verified. |
| Username, password | Leave both empty for a relay without login. The password is stored encrypted with the master key and never shown again; leave it empty to keep it. Changing the host or the username removes the stored password. |
| From address, From name | What recipients see. Your mail server must allow this sender. |
| Send email | Off = nothing is emailed; invitations still give you their link. |
| Send test email | Sends a short message with what the form holds, saved or not, to the address you give (yours by default), and shows the mail server's answer when it fails. |

The same mail server sends the notifications of [alert](alerts.md) destinations of type email; those are queued and
retried when sending fails. An invitation email is sent with one attempt, without queue or retry. Ikken sends nothing
else by email: there is no password reset by email — an administrator sets a new password.

## Passwords and sessions

- Passwords: at least 10 characters, no other rule. They are stored as argon2id hashes.
- A session ends after 14 days without use and at the latest 90 days after the login. Changing the own password ends
  all own sessions (you log in again).
- Login throttling: after 5 consecutive failures for the same email from the same client address, further attempts
  are refused for 1 minute, doubling with each further failure up to 1 hour (`429`, with `Retry-After`). It is
  forgotten 1 hour after the last failure or at the next successful login, and is kept in memory (a restart clears
  it). Behind a reverse proxy set `IKKEN_TRUSTED_PROXIES`, otherwise all users share the proxy's address.

## API tokens

Editors and administrators create tokens under their name (bottom of the sidebar) → **API tokens** → "New token":
a name and an optional expiry date (the token works until the end of that day in your browser's time zone).

- The token (it starts with `ikk_`) is shown **once**, right after creation. Only a hash is stored.
- A token acts as its owner, with the owner's role. It is sent as `Authorization: Bearer <token>` to `/mcp`
  ([MCP](mcp.md)) or to the HTTP API under `/api` ([HTTP API](http-api.md)).
- "Revoke" stops a token immediately. Tokens also stop working when their owner is disabled or becomes a viewer.
- The list shows when each token was last used.
