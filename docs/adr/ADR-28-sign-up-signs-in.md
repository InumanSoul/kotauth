# ADR-28 — Signing up inside an application's sign-in signs the person in

**Status:** Accepted. Amended by ADR-29: in a workspace that requires email verification, sign-up
shows "Check your email" and the sign-in finishes when the link is opened.

## Context

The hosted register page could be reached in the middle of an application's OAuth flow, from the
login page's "Create one" link and, since `prompt=create`, as the first page the application sends
the browser to. After the account was created the browser went back to `/authorize`, which showed
the login form again, so the person typed the password they had just chosen straight back in.

Sign-in does not check email verification in Kotauth: an unverified account can sign in, and the
ID token carries `email_verified: false`. A workspace that "requires" verification sends the email.

## Decision

`POST /register`, when the auth-context cookie holds an open flow and the workspace signs in with
passwords, hands the new user to `finishSignIn` with `amr=["pwd"]`, the same step every other
sign-in ends in. It decides what the session still owes: MFA enrollment when the workspace requires
it, the consent screen when the application asks for it, and otherwise an authorization code for
the flow's redirect URI. `LOGIN_SUCCESS` is recorded with `method=register` next to
`REGISTER_SUCCESS`.

- **Outside a flow** the browser still goes to the account portal's login. There is no application
  to return to, and the portal starts its own flow from there.
- **On a passwordless workspace** the magic link is still sent; it is how that account signs in.
- **If the code cannot be issued**, the account is kept and the browser goes to the flow's login
  page, as it did before.
- **Email verification is unchanged.** The email goes out and the token says
  `email_verified: false` until it is clicked, as it would after a password sign-in.

Because the form now creates a session, it carries the per-browser token ADR-27 gave the invite
form: a signed, `SameSite=Strict` nonce cookie set by `GET /register` and matched against a hidden
field. Without it, a page on another site could submit the form during a visitor's open flow and
sign them in to an account the attacker created (login CSRF).

## Alternatives rejected

- **Hold the sign-in until the email is verified.** It would make verification block sign-in for
  the first time, and only on this path. The flow would also have to survive a trip through the
  inbox, possibly on another device, well past the auth-context cookie's five minutes.
- **Keep the login page after sign-up.** It asks for a password the person chose seconds ago and
  proves nothing more than the form already did.

## Prior art

Auth0's Universal Login signs the user in after sign-up and returns to the application, with
`email_verified: false` until the email is confirmed. Clerk creates the session when sign-up
completes, after its verification step.
