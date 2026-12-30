# 0023 — Email sending and user invitations

**Status:** accepted (2026-09-20, owner request and answers of that day).

## Decision
- Ikken can send email. The provider is chosen by an admin on **Admin → Email**: SMTP first; others (Mailjet, …)
  later behind the same port (`MailSender` in `core`, one implementation per provider). Settings of the instance,
  the password encrypted with the master key and never returned — as the AI key (ADR 0021).
- Admins **invite** users: email, display name, role, language. The invitation has a random token, stored hashed,
  valid **48 hours**. The link opens a page that asks for a password: setting it creates the account (the email is
  thereby verified) and logs the person in.
- The link is emailed when a mail server is configured, and is **always** shown to the admin once, to copy: invitations
  work without a mail server.
- Expired invitations stay visible to admins, who send a new invite (new token, new 48 hours) or delete them.
- Creating a user with a password, as before, stays.

## Consequences
- The link needs the address of the instance: `IKKEN_PUBLIC_URL` when set, else the origin the admin is using (an
  install without a public URL accepts any host already, contract 06 §1).
- Anyone who has the link within 48 hours becomes that user with that role: the token is high-entropy, single use,
  and an admin can delete a pending invitation.
- Not included: password reset by email, email notifications of any other kind.
