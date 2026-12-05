# ADR-34 — A passkey answers the MFA step after another first factor

**Status:** Accepted. Amends [ADR-16](ADR-16-passkeys-sibling-to-password.md).

## Context

ADR-16 made passkeys a first factor. A passkey sign-in with user verification is multi-factor on
its own, so it skips the MFA step. A passkey couldn't answer that step, though. A user with a
passkey and no authenticator app who signed in with a password, an email code, an email link or
an identity provider was sent to set up an authenticator app when the workspace required MFA, as
if they had no second factor at all. A workspace that wanted to move people onto passkeys had to
make them enroll an authenticator app too.

How others do it:

- **Auth0** offers WebAuthn as an MFA factor, with security keys and device biometrics, after the
  first factor. A user with more than one factor picks one on the challenge, and the result carries
  `amr: ["mfa"]`.
- **Keycloak** has a separate *WebAuthn* authenticator for two-factor flows, next to *WebAuthn
  Passwordless*, each with its own policy, including whether user verification is required.
- **Clerk** treats passkeys as a first factor. Its second factors are authenticator codes, SMS
  codes and backup codes. A passkey sign-in doesn't ask for one, and there is no passkey answer
  to the second-factor step.

## Decision

**A passkey counts as a second factor while the workspace has passkeys on.**
`MfaService.secondFactorFor(userId, tenant)` returns `AUTHENTICATOR`, `PASSKEY`, `BOTH` or `NONE`.
A verified, enabled authenticator app in the workspace counts. So does at least one passkey in
the workspace, but only while `Tenant.passkeysEnabled` is on. The method is pure domain code with
no HTTP, so other callers such as an MFA impact count can use it.

**A passkey satisfies the requirement; it doesn't create one.** The MFA gate asks
`secondFactorFor` and decides:

| User has | MFA required for this sign-in | Not required |
|---|---|---|
| Authenticator app (alone or with a passkey) | Challenge | Challenge, as before |
| Passkey only | Passkey step | Proceed, as before |
| Nothing | Set up an authenticator app | Proceed |

"Required" means policy `required`, policy `required_admins` for a user holding `admin`, or
`acr_values` asking for multi-factor (ADR-24). So under `optional` a passkey-only user's password
sign-in and silent SSO behave exactly as before. With passkeys off, a passkey-only user is
treated as having nothing, as before this ADR.

**The step is a second step, never a skip.** A password alone never completes a sign-in that owes
the second factor. The challenge page asks for whatever the user can answer with:

| Second factor | Challenge page |
|---|---|
| Authenticator app | The code form, as before |
| Passkey | *Confirm with your passkey* |
| Both | The code form, and *Use a passkey instead* |

**The assertion is the pending user's, with user verification.**
`POST /t/{slug}/mfa-challenge/passkey/start` builds WebAuthn request options with
`allowCredentials` set to the pending user's own credentials and `userVerification: required`. The
Yubico verifier enforces both: it refuses a credential outside the list and an assertion without
the UV flag. `WebAuthnService.finishSecondFactor` then checks again, in the domain, that the
credential belongs to that user in that workspace and that the assertion is user-verified. It
reuses the passkey sign-in's verification, sign-counter check and cloned-credential removal.

**The step is bound to the MFA-pending cookie.** Both endpoints need a valid, unexpired
`KOTAUTH_MFA_PENDING` for the workspace. The challenge lives in its own signed cookie,
`KOTAUTH_MFA_PASSKEY` (HttpOnly, `SameSite=Strict`, scoped to `/t/{slug}`). That cookie names the
pending user and has the pending cookie's 300-second lifetime. Finish refuses a challenge minted
for another pending user. Each finish clears the challenge, whatever the outcome, so a failed or
cancelled attempt starts again. A success clears the pending cookie too.

**A challenge can be answered once.** A stateless challenge cookie could be replayed with a
captured assertion. Synced passkeys usually report a sign counter of zero, so the counter doesn't
catch that. The finish therefore refuses a credential whose `lastUsedAt` is at or after the moment
the challenge was issued. A successful answer moves `lastUsedAt` forward, so the same challenge
can't succeed twice, without adding a server-side nonce store.

**`amr` names both factors.** On success the code carries the first factor's `amr` plus `swk`
(synced) or `hwk` (device-bound) and `mfa`, through `AuthMethods.withPasskeySecondFactor`. So
`isMultiFactor` holds, the `acr` is the PAPE multi-factor URI, and `acr_values` step-up requests
are satisfied (ADR-24). `auth_time` is when the second factor completed, as with the authenticator
code.

**Same rate limit as the code.** A finish counts against the challenge's `mfa:{ip}:{slug}`
limiter. The code form and the passkey share that budget.

**Same audit events.** A passkey answer records `MFA_CHALLENGE_SUCCESS` or `MFA_CHALLENGE_FAILED`
with `method: passkey` and, on failure, a reason. A sign counter that went backwards still records
`PASSKEY_REPLAY_REJECTED` and removes the credential.

## Alternatives considered

- **Let a passkey on file skip the step.** That would let a password alone complete the sign-in
  of anyone who once enrolled a passkey. Rejected.
- **Make the passkey sign-in itself the only way.** Users of other first factors would still be
  sent to set up an app. That's the problem this ADR solves.
- **Allow assertions without user verification, as Auth0's security-key factor can be set to.** The
  password already proves knowledge, so possession alone would make two factors. Kotauth's
  passkeys are enrolled as discoverable, user-verifying credentials for passwordless sign-in, and
  the step promises the same multi-factor `amr` the passkey sign-in earns. Requiring UV keeps one
  meaning for `swk`/`hwk` + `mfa`.

## Consequences

- Only sign-ins that already owed a second factor change: a passkey-only user is asked for their
  passkey where they used to be sent to set up an authenticator app. Under `optional`, nothing
  changes for them unless a client asks for multi-factor through `acr_values`. Enrolling a passkey
  never makes later sign-ins stricter, unlike enrolling an authenticator app.
- A user who loses every passkey has no recovery codes for this step. An administrator removes
  their passkeys (**Reset all** on the user's page, or `reset-admin-passkeys`), and their next
  sign-in follows the policy as for any user without a second factor. This bites only where a
  second factor is required.
- A passkey that cannot do user verification (an old U2F-only key) can't answer the step.
- The headless email-code API (`/auth/verify-otp`) can't run a WebAuthn ceremony. There, a
  passkey-only user is treated as having no second factor: `mfa_enrollment_required` when the
  workspace requires MFA, and a code for the email code alone when it doesn't, as before. Its MFA gate is built without the
  passkey step.
- The `lastUsedAt` check depends on the replicas' clocks agreeing to within the time between a
  challenge and its answer. Skew beyond that weakens only the replay check; allow-listing, UV,
  the pending cookie and the sign counter still apply.
