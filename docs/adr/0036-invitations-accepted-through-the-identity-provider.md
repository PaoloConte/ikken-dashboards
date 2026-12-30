# 0036 — Invitations accepted through the identity provider

**Status:** accepted (2026-11-18, owner request of that day). Extends ADR 0023 and ADR 0035, whose point 2 said that
nobody is created at login.

## Context
An invited person had to choose a password even on an install where everyone signs in through the identity provider.

## Decision
1. **A pending, unexpired invitation counts as being registered.** When the provider vouches for an email (verified,
   and with the required claim of ADR 0035) that has one, the login creates the user and deletes the invitation in one
   transaction, with the invitation's name, role and language and without a password.
2. **The email decides, not the token.** The invitation's page offers the provider next to the password, and the login
   page works as well. This is what an administrator already accepts by registering an email without a password.
3. **A login started on the invitation's page belongs to that invitation.** The provider is asked which account to use
   (`prompt=select_account`). An account with another email, or one already linked to a user, opens no session: the
   person returns to the page, told why, and the invitation stays usable. The token stays in the browser, in a cookie of
   10 minutes, and is not stored on the server. An expired, renewed or deleted link lets nobody in.
4. The user is created only when the login is through: a login sent back for the provider's consent page leaves the
   invitation in place.
5. **The login window of a page whose session ended accepts no invitation:** that page belongs to the account that was
   using it.

## Consequences
- The password through the link stays, also on an install with a provider.
- Whoever holds the invited email at the provider can join without the link.
- Not verified against a real provider, like ADR 0035.
