# Passkeys (WebAuthn) in Kotauth

Kotauth v1.20.0 adds passkeys as a passwordless-primary sign-in method.

## What's a passkey?

A cryptographic credential bound to your device (Face ID, Touch ID, Windows Hello, Android biometrics) or a hardware key (YubiKey, Feitian, etc.). Passkeys replace passwords for daily sign-in and are phishing-resistant by design.

Kotauth's implementation uses the [Yubico WebAuthn server-side library](https://developers.yubico.com/java-webauthn-server/) and supports:

- Platform authenticators (Face ID, Touch ID, Windows Hello, Android biometrics)
- Roaming authenticators (YubiKey, hardware security keys)
- Cross-device flows via QR code (hybrid transport)

## Enabling passkeys per tenant

**Authentication → Sign-in methods** (`/admin/workspaces/<slug>/authentication/sign-in-methods`) controls the authentication methods in one place. Each row of its Methods card is a method (Password, Passkey, Email code, Email link) with an enable/disable switch; Google, GitHub and other identity providers are listed below it, each with its own switch. A method that needs SMTP shows a locked row with a link to set it up while SMTP is missing.

**Authentication → MFA and passkeys** (`/admin/workspaces/<slug>/authentication/mfa`) shows which users have a passkey and the enrollment link to share with them.

To make a tenant passwordless-only, disable the **Password** row. The backend enforces the SMTP hard-gate: the save is refused, and the page says why, if SMTP is not configured (see [ADR-17](../adr/ADR-17-smtp-hard-gate-passwordless-tenants.md)).

### SMTP is required to disable password sign-in

Without SMTP, users who lose all their passkeys cannot recover. The admin console refuses to save the change while SMTP is not configured and says why on the page. See [ADR-17](../adr/ADR-17-smtp-hard-gate-passwordless-tenants.md).

## User enrollment

Users enroll passkeys via the portal at **Security → Passkeys** (`/t/<slug>/account/passkeys`). Each device is a separate credential — enrolling on a phone does not cover the laptop; enroll multiple.

## Recovery when a user loses all passkeys

**When password sign-in is enabled** (default):
- Users sign in with password (and TOTP if configured).

**When password sign-in is disabled** (passwordless tenant):
- Users click "Get a magic link" on the login page.
- Verify the email → land on the post-magic-link enrollment page.
- Enroll a new passkey on the next device.

## Cross-origin note

Passkeys are bound to the RP ID derived from `KAUTH_BASE_URL`. Users who enrolled under `staging.example.com` cannot use those passkeys on `prod.example.com`. Communicate origin changes clearly to users.

## Sign-in UX

The hosted login page renders two signals when `passkeysEnabled` is on:

1. `autocomplete="username webauthn"` on the username field → browsers surface enrolled passkeys via conditional-mediation autofill (Chrome, Safari, Firefox).
2. An explicit "Sign in with a passkey" button below the password field → always available for users who missed the autofill hint.

Passkey authentication inherently satisfies MFA per FIDO2 (device possession + user verification). Users with `mfa_policy=required` who sign in with a passkey skip the TOTP challenge.

## A passkey as the second factor

While the workspace has passkeys on, a passkey also satisfies the MFA requirement of a sign-in that started with something else: a password, an email code, an email link or an identity provider. A passkey-only user is asked for it only when the sign-in needs a second factor: policy `required`, `required_admins` for an admin, or an application asking for multi-factor through `acr_values`. Otherwise they sign in as before. A user with an authenticator app is challenged as always.

- A user with only a passkey, where a second factor is needed, sees **Confirm with your passkey** on the challenge page. They are not sent to set up an authenticator app.
- A user with both sees the code form and **Use a passkey instead**.
- The browser is asked only for that user's own passkeys, with user verification (PIN or biometric) required. Another user's passkey, or one that doesn't verify the user, is refused.
- The step lives as long as the pending sign-in (five minutes) and shares the authenticator code's rate limit. A failed or cancelled attempt issues nothing and leaves the user on the challenge.
- The issued code's `amr` is the first factor's plus `swk` or `hwk` and `mfa`, so `acr_values` asking for multi-factor is satisfied.

With passkeys off, a passkey-only user is treated as having no second factor: they are sent to set up an authenticator app when the workspace requires MFA. See [ADR-34](../adr/ADR-34-passkey-as-second-factor.md).

### Recovery codes

A passkey that is the user's first second factor comes with 8 recovery codes, whatever the MFA policy. The account portal shows them once, right after the passkey is added, and they replace any older codes. A user who already has an authenticator app keeps their codes, and a later passkey adds none.

An administrator impersonating a user can't add or revoke the user's passkeys, or set up, confirm or remove their authenticator app. The account portal shows those buttons disabled, and the server answers `403`.

- On the challenge page, **Use a recovery code instead** takes one in place of the passkey. Each code works once.
- **Security → Two-factor authentication** in the portal shows how many codes are left. **Generate new codes** replaces them, after the user confirms it's them with their authenticator app or a passkey. The old codes stop working. That check is a fresh one: a code or passkey answer is accepted once, and a passkey challenge is bound to the portal session that started it.
- Removing a passkey or the authenticator app deletes the recovery codes; generate a new set from the account portal. This holds even when another factor remains, whoever removes it, including **Reset all**, `reset-admin-passkeys`, `reset-admin-mfa`, and a passkey removed as cloned. A factor added by someone else may have come with codes, so they stop working with it.
- After a user revokes a passkey in the account portal and still has a second factor, the Passkeys page shows a notice that links to **Generate new codes**, which asks for a fresh check before showing a new set.
- Starting an authenticator app in the portal keeps a passkey user's unused codes. A passkey user with no unused codes gets a new set, shown once. The authenticator setup inside a sign-in replaces them once verified, and shows the new set once.
- Wrong answers count per IP and per user. An impersonating administrator can't see or replace the codes.
- A user who loses every passkey and every code still needs an administrator to reset their passkeys from the user's page.

## Admin management

Operators manage a user's credentials in the **Sign-in** section of the user's page (**Directory → Users**, or a user row on **Authentication → MFA and passkeys**):

- **Passkeys** lists each enrolled passkey with its device (via AAGUID lookup) and the date it was added.
- **Revoke** on a passkey removes that one credential, and the user's recovery codes with it.
- **Reset all** removes every passkey for the user, and their recovery codes (blocked when the tenant is passwordless-only and SMTP is not ready — see ADR-17).
- **Reset** next to **Authenticator** removes the TOTP enrollment and the user's recovery codes.

CLI equivalents for master-tenant emergency recovery:

```bash
java -jar kauth.jar cli reset-admin-passkeys --username=admin
java -jar kauth.jar cli reset-admin-mfa --username=admin
```

## Backup and restore

Passkey credentials are **not included in backups**. After a restore to a different origin, users must re-enroll. This is the correct behavior for cryptographic device binding — restoring credentials to a new RP ID would break the signature chain.

## Architecture

- Domain service: `com.kauth.domain.service.WebAuthnService` (parallel to `AuthService`, not layered on `MfaService`). `MfaService.secondFactorFor` reads the credential port to tell whether a passkey can answer the MFA step.
- Yubico integration confined to `com.kauth.adapter.webauthn.*` behind the `RelyingPartyAdapter` port.
- Multi-tenant RP ID: single global RP ID derived from the origin of `KAUTH_BASE_URL`. Slug routing (`/t/<slug>`) does not create per-tenant RP IDs.
- User handle: deterministic SHA-256 of `${tenantId}:${userId}:${KAUTH_SECRET_KEY}` — no PII exposed to authenticators, and stable across DB restores.

See [ADR-16](../adr/ADR-16-passkeys-sibling-to-password.md) for the design rationale.

## Known limitations (v1.20.1)

- **Enterprise attestation is off.** All authenticators are accepted (`attestation=none`). FIDO MDS blocklist verification is a future candidate.
- **User verification is `preferred` at enrollment and sign-in.** Modern platform authenticators always provide it; older U2F-only hardware keys can enroll without. Such a key can't answer the MFA step, which requires it. Per-tenant `required` override is a future candidate.
- **AAGUID display table is bundled.** ~11 common device names ship in `webauthn/aaguid-names.json`. Unknown devices render as "Unknown authenticator". Future release: sync from Yubico Metadata Service.
