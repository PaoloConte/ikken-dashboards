# 0035 — Sign-in through an OpenID Connect provider

**Status:** accepted (2026-11-18, plan approved by the owner the same day). Extends ADR 0005 (local passwords stay). Point 2 is
extended by ADR 0036: an invitation counts as being registered.

## Context
People of a company should reach Ikken with the account they already have. Ikken is a generic product, so nothing in it
may be specific to one provider or one company. The first install signs in with Google Workspace; the company's
back office was considered as the source of permissions and left out: it is no OpenID Connect provider and is not
changed for this.

## Decision
1. **Standard OpenID Connect, one provider per install**, configured through `IKKEN_OIDC_*`: authorization code with
   PKCE S256, `state` bound to a cookie, `nonce`, discovery, and an ID token verified here (public-key signature,
   issuer, audience, authorized party, expiry, nonce). What one provider needs beyond the standard is configuration:
   `IKKEN_OIDC_AUTH_PARAMS` (Google: `access_type=offline`) and `IKKEN_OIDC_REQUIRED_CLAIM` (Google: `hd=<domain>`).
2. **Only registered people come in** (owner). An administrator creates the user; nobody is created at login, and
   there is no default role.
3. **Roles stay in Ikken** (owner), under Admin → Users. No claim maps to a role.
4. **Identity is issuer + subject.** The first login finds the user by an email the provider verified and links the
   account; later logins ignore the email. An account already linked is not taken over by a matching email.
5. **Passwords and the provider live side by side** (owner). A user keeps a password they have and may log in either
   way, so any administrator with a password can get in while the provider is down. A user registered without a
   password signs in through the provider only, until an administrator sets one.
6. **The provider is asked again** at most every 5 minutes, with the refresh token of the identity, whenever a session
   opened through it is used, and whenever an API token or an MCP grant of a user **without a password** is used.
   - It refuses (`invalid_grant`): those sessions end; those tokens and grants are not accepted until the next login.
   - It cannot be reached: access goes on for at most 15 minutes.
   - It gave no refresh token: access lasts 24 hours from the login.
   Sessions opened with a password, and the tokens of someone who has a password, do not depend on the provider: leaving
   the company means disabling that user in Ikken, as before.
7. **The refresh token belongs to the identity**, encrypted with the master key: Google hands one out only at the first
   exchange. A login that brings none, when offline access was asked for, is repeated once with `prompt=consent`.
8. **A session that ends in the browser** does not leave the page: a dialog opens the login in its own window, and the
   page, unsaved changes included, stays.

## Consequences
- `users.password_hash` stays `NOT NULL` and holds the empty text for "no password": on SQLite the column can only lose
  the constraint by rebuilding a table eleven others refer to, with foreign keys enforced.
- New dependency `nimbus-jose-jwt` (signature and key handling), in `server` only.
- **Not verified against a real provider.** The tests stand up a fake one. Above all, Google's documentation does not say
  that suspending a Workspace account stops its refresh token: until that is observed, disabling the user in Ikken is
  the only exit known to work.
