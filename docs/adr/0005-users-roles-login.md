# 0005 — Users, roles and login

**Status:** accepted (2026-09-19) — roles amended by 0012 (adds `editor`)

## Decision
- Multi-user. No registration flow: the admin user is set at first run; all other users are created by an admin.
- Roles: `admin`, `viewer`.
- MVP login is local passwords only. The auth layer is kept pluggable so OIDC can be added later.

## Additions (2026-09-19)
- Users log in with **email** + password. Email is unique; a display name is shown in the UI and in version history.
  The MVP sends no email (no SMTP); password resets are done by an admin.
- Password hashing: argon2id. Sessions are server-side.
- First run: while no user exists, the app shows a one-time **setup page** (email, name, password) that creates the
  admin; it is closed once a user exists. No setup token.

## Consequences
- Password hashing algorithm and session mechanism are specified in `contracts/01-domain-model.md` /
  `contracts/06-http-api.md`.
