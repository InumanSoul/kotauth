# ADR-33 — Name fields follow a workspace setting, sign-up asks for one password, and email workspaces assign usernames

**Status:** Accepted.

## Context

The register page asked everyone for a full name, an email address, a username and the password
twice, whatever the workspace signs in with. Three problems followed:

- In a workspace that signs in by email, the username field asked for something the person would
  never use. Email-code sign-up skipped the field by making the address the username. The
  username goes out as `preferred_username` in every ID token, access token and userinfo
  response, whatever the scope, so every application received the address, even one that never
  asked for `email`. The fallback generator's stem, the address's local part, leaked part of it.
- Products that need a first and a last name (receipts, salutations, sorting) had to split
  `name`, which is unreliable across cultures. `given_name` and `family_name` were stored for SCIM
  but never asked for on a form and never emitted.
- Typing the password twice catches typos less well than letting the person see what they typed,
  and costs every sign-up a field. Reset, forced change, invite acceptance and the portal's
  change-password repeated the same pattern.

## Decision

**A name format per workspace.** `Tenant.nameFormat` is `FULL_NAME` (the default) or
`GIVEN_FAMILY`, stored as `tenants.name_format` with a CHECK constraint (V84). It is in the
console (*Settings → Name Fields*), the REST API and backups; a backup without it imports as
`FULL_NAME`. An unknown value is refused, never coerced.

- `FULL_NAME` asks for one field. The name parts stay as they are: unset on sign-up, and
  untouched when a profile edit changes the full name, so parts an administrator or SCIM set
  survive.
- `GIVEN_FAMILY` asks for *First name* and *Last name*, both required, stores both, and builds
  the full name as `"$given $family"`. Given-first is a display choice; applications that need
  another order read the parts. The full name is never split back into parts.
- Changing the setting changes no stored user. A user without parts sees empty first and last
  name fields in the portal and keeps their full name until they save.
- The format applies to the register page, social sign-up completion, invite acceptance and the
  portal profile. Social completion keeps its fields optional: left blank, the provider's name
  stands; under `GIVEN_FAMILY` it takes both parts or neither.

**Name parts as claims.** The ID token and userinfo carry `given_name` and `family_name` when the
user has them and omit them when not, next to `name`, under the same rule `name` already follows.
Discovery lists both in `claims_supported`.

**Email workspaces assign the username.** Where `loginIdentifierMode` is `EMAIL`, the register
page, social sign-up completion and email-code sign-up never ask for a username and ignore one
that is posted. The account gets `user.` followed by 12 random characters from the generator's
unambiguous alphabet, checked against both the username and email namespaces. The portal doesn't
show it: the account menu shows the email address (recorded on the portal session at sign-in),
the profile hides the `@username` line, and deleting the account is confirmed by typing the
address. Where the workspace lets users rename themselves, the rename form still shows the
username. Existing users keep their usernames.

**One password field.** Sign-up, reset, forced change, invite acceptance and the portal's
change-password ask for the new password once. Each has a show/hide toggle (one shared script,
in both the auth and portal bundles, with translated labels) and a hint stating the workspace's
rules, which the input names with `aria-describedby`. The live checklist stays. The services drop
their confirm-password parameters and the "Passwords do not match" error.

**A floor of 8 for new minimums.** A password minimum below 8 (NIST SP 800-63B) is refused when it
is set or changed. A workspace that stored a lower value before keeps it and keeps saving its
other settings; it can only move up. No stored workspace is migrated.

**Invites without a name.** An administrator may invite by address alone. The invite page then
asks the invitee for a name in the workspace's format and refuses acceptance without it. An invite
that carries a name asks for nothing.

## Consequences

- The user table needs no migration: `given_name` and `family_name` already exist (SCIM).
- Applications in an email workspace see opaque `preferred_username` values for new accounts.
  Those that displayed it should display `name` or `email`.
- A portal session created before this release has no account label, so its menu shows the
  username until the next sign-in.
- Email-code sign-up still sets the full name from the address's local part until the person
  edits it; that is a separate change.
