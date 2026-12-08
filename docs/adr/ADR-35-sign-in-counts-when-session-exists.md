# ADR-35 — A sign-in counts when its session exists

**Status:** Accepted.

## Context

The workspace Overview shows how many people signed in over the last 24 hours. The audit log had
no event that meant that. `LOGIN_SUCCESS` is written when a password or identity provider sign-in
passes its first step, before any second factor: a user who then fails or abandons the second
factor has a `LOGIN_SUCCESS` and no sign-in. Passkey, email code and email link sign-ins never
write it at all.
Counting it would both overcount and undercount.

Every hosted sign-in, whatever its factors, ends the same way: the application exchanges the
authorization code and the server creates the user's session.

## Decision

**`LOGIN_SUCCESS` stays a first-factor event.** Its meaning, and the `login.success` webhook that
fires from it, are unchanged. Integrations that react to an accepted password keep working.

**`SESSION_CREATED` is the completed sign-in.** `OAuthService.exchangeAuthorizationCode` records
it when it saves the session, after every factor has been answered, with the sign-in's methods
under `amr` (space-separated RFC 8176 values, not secret). The Overview counts it, and the Logs
page labels it **Signed in** and `LOGIN_SUCCESS` **First step passed**.

**SSO, the account portal and the admin console count.** Each is a code exchange, so each
completed sign-in there records one. Opening another application with an existing SSO sign-in is
also a code exchange and counts as a sign-in to that application. **Impersonation doesn't
count:** it creates its session directly, not through a code exchange, and is recorded as
`ADMIN_IMPERSONATION_STARTED`.

## Consequences

- The REST audit API and exports carry one more row per sign-in.
- The webhook and the audit log diverge: `login.success` fires on the password, before any second
  factor, while the Overview counts `SESSION_CREATED`. There is no webhook for a completed
  sign-in yet.
- The event's IP address and user agent are the token caller's. For a public client that is the
  user's browser. For a confidential client it is the application's server, so the browser's
  address isn't recorded on this event; the sign-in's earlier events, such as `LOGIN_SUCCESS`,
  have it.
