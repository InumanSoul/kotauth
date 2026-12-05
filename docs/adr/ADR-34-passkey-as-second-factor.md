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
`KOTAUTH_MFA_PENDING` for the workspace. A success clears it.

**The server holds each challenge until its one answer.** A challenge kept only in a cookie can
be replayed with a captured assertion, and synced passkeys usually report a sign counter of zero,
so the counter doesn't catch that. As Keycloak keeps the challenge in its authentication session,
`WebAuthnService` stores every assertion challenge it issues through `WebAuthnChallengeRepository`
(table `webauthn_challenges`):

- The key is the SHA-256 of the challenge, never the challenge. The row holds the workspace, the
  purpose (`SIGN_IN` or `SECOND_FACTOR`), the request options, and an expiry 300 seconds out,
  the ceremony's timeout. Times come from the domain `Clock`.
- A second-factor challenge is bound to the pending user and to the pending sign-in: the
  pending cookie's issue time. It answers that one pending sign-in only.
- The finish reads the challenge the authenticator signed from `clientDataJSON` and consumes it
  before verification with one conditional `DELETE ... RETURNING` that matches the hash, the
  workspace, the purpose, the user, the binding and an unexpired expiry. Of any number of
  concurrent finishes, exactly one gets the row; every other, and every later one, is refused
  with `InvalidChallenge`. A failed or cancelled attempt spends its challenge too, so it starts
  again.
- The hourly cleanup that purges expired sessions and email codes deletes expired challenges.
- Starting a challenge is limited, so a caller can't write rows without a bound. Both limits are
  enforced by `WebAuthnService` before it stores anything, through the usual limiter (Redis when
  configured, failing closed), and a limited start answers `429` and stores nothing.
  - The passkey sign-in start is anonymous, so it is limited per IP:
    `PASSKEY_START_LIMIT_PER_MINUTE` (30) starts per minute (`passkey_start:{ip}`). The limit is
    generous because the sign-in page's autofill calls start on every load; a limited autofill
    stays quiet and the password form works as usual.
  - The second-factor start needs a pending sign-in, but one pending sign-in lasts 300 seconds and
    could start any number of challenges. It has its own limit keyed by the pending user and
    workspace: `PASSKEY_SECOND_FACTOR_START_LIMIT` (10) starts per 5 minutes
    (`passkey_2fa_start:{slug}:{userId}`). Keeping it out of the per-IP bucket means autofill on a
    shared IP can't use up a signed-in user's second step.

The same store backs the passkey sign-in (ADR-16). Its `KOTAUTH_PASSKEY_AUTH` cookie still ties
the ceremony to the browser that started it, and the finish removes the answered challenge from
it, but the server's record decides whether the challenge can be answered.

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
- A passkey that is the user's first second factor (their only passkey, and no verified
  authenticator app) issues 8 recovery codes, shown once, whatever the MFA policy, as Auth0 and
  GitHub issue codes with the first second factor. They replace any codes left from before. The
  decision is taken after the passkey is saved, so of two concurrent registrations at most one
  issues codes, and the replacement deletes and inserts in one transaction under the user's row
  lock.
- An impersonating administrator can't change the user's factors. In the account portal, adding
  or revoking a passkey and setting up, confirming or removing an authenticator app answer `403`,
  as changing the password and deleting the account do, and their buttons show disabled.
- Removing a passkey or the authenticator app deletes the recovery codes; generate a new set from
  the account portal. This holds whether or not another factor remains, and for every path: a
  passkey revoked by the user, an administrator or the API, **Reset all**, `reset-admin-passkeys`,
  a passkey removed as cloned, the authenticator app removed by the user or an administrator, or
  `reset-admin-mfa`. Someone who added a factor through a stolen portal session could get a code
  set with it, by registering a first passkey or by enrolling an app and generating codes, and
  those codes would otherwise outlive the factor once the owner removed it. Removal needs no fresh
  proof, so no new set is shown then. After a revoke in the portal, a user who still has a second
  factor sees a notice linking to **Generate new codes**, which asks for fresh proof. The passkey
  revoke, reset and cloned-key events carry `recoveryCodesRevoked`, a count. A removal that removes
  nothing, such as another user's or another workspace's credential, deletes no codes.
- A user with codes from an authenticator app keeps them when adding a passkey. Starting an
  authenticator app in the portal keeps a passkey user's unused codes and shows none; a passkey
  user with no unused codes, such as one whose passkey predates this decision, gets a new set,
  shown once. The authenticator
  setup inside a sign-in replaces them once it is verified, and shows the new set once. A
  passkey-only challenge offers **Use a recovery code instead**; the code form already took one.
- The account portal shows how many codes are left. A new set needs fresh proof of the user's own
  factor in the same request: an authenticator code, through the usual replay and lockout checks,
  or a passkey assertion to a `SECOND_FACTOR` challenge bound to `portal:{portalSessionId}`, so a
  challenge started in one portal session answers nothing in another. Answers share the
  `mfa:{ip}:{slug}` budget and count against a per-user `mfa-regen:{slug}:{userId}` budget, so a
  new IP buys no more guesses. Without proof nothing changes. The proof's
  `MFA_CHALLENGE_SUCCESS` carries `purpose: recovery_codes`, and `MFA_RECOVERY_CODES_REGENERATED`
  records how many codes there are, never a code. An impersonating administrator gets `403` and
  sees no card.
- A user who loses every passkey and every recovery code still depends on an administrator, who
  removes their passkeys (**Reset all** on the user's page, or `reset-admin-passkeys`); their next
  sign-in then follows the policy as for any user without a second factor.
- A recovery code left from an abandoned authenticator-app enrollment is still accepted on the
  challenge. It is the user's own secret, so this is not a bypass.
- A passkey that cannot do user verification (an old U2F-only key) can't answer the step.
- The headless email-code API offers the same step. Its MFA gate is built with the passkey step,
  so `mfa_required` lists `passkey` in `mfaRequirements` for a user who can answer with one, and a
  passkey-only user on a workspace that requires MFA gets `mfa_required` instead of
  `mfa_enrollment_required`. `POST /auth/mfa/passkey/start` and `/finish` take the `mfaToken`
  instead of the pending cookie, with scope `auth:verify-otp`. The challenge is bound to
  `api:{challengeId}`, the email challenge the token names, so it answers that one sign-in only.
  The finish runs `finishSecondFactor` with the same checks and audit events. A token for another
  workspace is refused with `401` before any challenge is read, and one for another user can't
  consume this user's challenge, whose record names the user. The code's `amr` is `otp` plus
  `swk` or `hwk` and `mfa`. Finishes share the per-user `mfa:api:{tenantId}:{userId}` budget with
  `/auth/verify-mfa`; starts are limited by `passkey_2fa_start`, as on the hosted page. The
  exchange deletes the verified email challenge, so an `mfaToken` yields one code, whichever
  factor answered. Every step first checks that the sign-in can still be exchanged, so a spent
  token gets `401` and an expired one `410` before any code, recovery code or challenge is spent;
  the conditional delete still decides between concurrent exchanges. `recovery-code` is listed for a passkey-only user only while they hold unused
  codes; an authenticator user is offered `otp` and `recovery-code` as before.
- Every passkey ceremony writes one row and deletes it. All replicas share it through Postgres,
  so a challenge started on one replica can be answered on another, and only once.
- A passkey sign-in started before the upgrade has no server record and must be started again.
