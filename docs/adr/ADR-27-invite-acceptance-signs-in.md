# ADR-27 — Accepting an invite signs the user in, and the application finishes the flow

**Status:** Accepted

## Context

An invite is usually sent on behalf of an application: a customer's back office creates the
user and wants them back in that application. Until 1.35.0 the accept page ended with a link to
the account portal's login, so the user set a password, signed in to the portal, and then had
to find their way to the application on their own.

Sign-in normally completes in `signInRedirectUrl`, which needs a pending OAuth request (client,
redirect URI, PKCE) from the auth-context cookie. An invite opened from an email has none: no
application started an `/authorize` before the user clicked the link.

## Decision

An invite may name an application (`password_reset_tokens.application_id`, V76). Accepting it:

- **writes the workspace's SSO session** (`KOTAUTH_SSO`, `amr=["pwd"]`, `auth_time` = now), the
  same witness a password sign-in leaves, and records `LOGIN_SUCCESS` with `method=invite`;
- **links to the application's launcher URL** ("Continue to {application}"), or to the account
  portal when there is no application, it is disabled, or its launcher URL isn't http(s).

The application's own `/authorize` then completes the sign-in. That request goes through the MFA
gate like any other: `MfaGate.stepFor` reads the session's `amr`, so a workspace that requires a
second factor, or an application that asks for one with `acr_values`, sends the user to enroll
or to the challenge before a code is issued. The invite proves the email address, as a magic
link does. It does not stand in for a second factor.

Disabled and locked accounts are refused before the password is set, and the token is left
unused.

Because accepting now creates a session without any prior state, the POST is guarded on its own:

- **A per-browser token.** `GET /accept-invite` sets a signed, `SameSite=Strict` nonce cookie and
  puts the nonce in the form; the POST is refused (`403`) unless both match. Without it, a page
  on another site could submit an invite the attacker holds for their own account and sign the
  visitor's browser in as the attacker (login CSRF).
- **The workspace in the URL.** An invite token is refused at any workspace but its own, so the
  session cookie, scoped to `/t/{slug}`, always names the workspace it is written under.

## Alternatives rejected

- **A free-form `redirect_uri` on the invite.** It would need its own allow-list, and redirecting
  to an application's callback without an authorization code gives the application nothing to
  exchange. The launcher URL is already registered, and its origin is already checked against
  the application's redirect URIs.
- **Building a synthetic OAuth request and calling `finishSignIn`.** It would need a PKCE
  verifier that only the application holds.
- **A link without a session.** The user would set a password and then type it straight back
  into the login form.

## Prior art

Auth0 organization invitations send the user to the application's login URI, and the
application starts `/authorize` with a session already in place. Clerk accepts a `redirect_url`
on the invitation and checks it against allowed origins.
