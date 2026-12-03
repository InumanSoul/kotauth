# ADR-29 — A workspace that requires email verification signs nobody in until it is confirmed

**Status:** Accepted. Amends ADR-28.

## Context

`emailVerificationRequired` sent a verification email at sign-up and blocked nothing: an
unconfirmed account signed in by any method, and the ID token said `email_verified: false`.
ADR-28 kept it that way when sign-up started signing people in, and rejected holding the
sign-in.

That makes the setting a promise the server doesn't keep. Applications that trust "this workspace
requires verification" to mean "every signed-in user owns their address" are wrong.

## Decision

**Sign-in waits for the email.** When a workspace requires verification and can send email,
`signInRedirectUrl` asks `EmailConfirmationService.holdFor` before it issues anything. An
unconfirmed user gets no session and no authorization code. A confirmation link goes out (one
per user per five minutes) and the browser lands on `/verify-email/pending`, "Check your email",
in the same shell as the application's sign-in. Every sign-in path ends in that step: password,
passkey, social and sign-up. The SSO session is not reused for an unconfirmed user either.

- **A code or link sent to the address confirms it.** Magic-link and email-code sign-ins
  (`amr=["otp"]`) prove the person reads that inbox, so they mark the email verified and carry
  on instead of holding.
- **Without SMTP nobody is held.** The link couldn't be sent, so the setting would lock everyone
  out.
- **Admin-created and invited users** are held only if their workspace requires verification and
  their email isn't verified. Accepting an invite or resetting a password already proves the
  address and verifies it.
- **Users who existed before** the workspace turned verification on are held at their next
  sign-in until they confirm.

**The confirmation link finishes the sign-in it held.** The pending page is backed by an
encrypted `KOTAUTH_CONFIRM_PENDING` cookie, valid for an hour on `/t/{slug}`. It holds the user,
the address, the factors already proved and the application's OAuth parameters. When
`/verify-email` is opened in that browser for that same user, it calls `finishSignIn` with those
factors: MFA, consent and the code still apply, and the person lands in the application. In any
other browser, or for anyone else, it says "Email confirmed" with a sign-in button.

## Consequences

- "Use another email" on the pending page drops the hold and returns to the sign-in or register
  page, keeping the application's flow.
- The API email-OTP endpoints are not gated. Like the hosted email code, they prove the address.

## Alternatives rejected

- **Sign in, and let the application read `email_verified`.** That was the old behaviour. Every
  application would have to implement the same check, and a single one that forgets would let
  unconfirmed users in.
- **Keep the OAuth flow in the auth-context cookie across the inbox trip.** That cookie lasts five
  minutes and is renewed by the sign-in pages. A separate, longer-lived cookie keeps the flow
  without stretching the window every other page relies on.
