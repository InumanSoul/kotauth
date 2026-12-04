# Sign-in identifier modes

Kotauth v1.24.0 adds a per-workspace choice of what a user types into the
identifier field of the hosted login form: username, email address, or
either.

## The three modes

The **What users type to identify themselves** section of **Authentication →
Sign-in methods** (`/admin/workspaces/<slug>/authentication/sign-in-methods`)
offers three options:

- **Username** — users sign in with their username. This is the
  default, and preserves the behaviour every workspace had before v1.24.0.
- **Email address** — users sign in with their email address.
- **Username or email** — users may enter either. If a submitted value
  matches one account's username and a *different* account's email, sign-in
  is refused rather than guessing which account was meant. The refusal is
  the same generic failure as any other bad credential, so it is not
  externally distinguishable from a wrong password.

**Existing workspaces are unaffected until an admin changes this setting.**
Migration `V65` defaults every existing tenant to `USERNAME`, so upgrading
to v1.24.0 does not change what anyone can sign in with.

The hosted login form adapts its identifier label, input type, and
`autocomplete` hint to the workspace's mode — for example, `Email address`
renders an `email`-type field with `autocomplete="email"`, while
`Username` keeps a plain text field so a value that happens to look
like an email is not blocked by native browser validation.

## Identifier first, password second

A workspace can split the hosted sign-in page in two steps, the way large
consumer sign-ins work: **Authentication → Sign-in methods → Sign-in flow → Identifier first**, or
`"signInFlow": "IDENTIFIER_FIRST"` with `PATCH /workspace`. The default is
`SINGLE_PAGE`, so every existing workspace keeps the single page.

- **First step:** the identifier field for the workspace's mode, a
  **Continue** button, the passkey button and the social-provider buttons.
- **Second step:** the identifier as a chip with a **Change** link back to
  the first step, then the password field and **Forgot password?**. Where
  the workspace allows email sign-in, **Email me a code instead** (or **…a
  link instead** when only links are on) sends one to the account the
  identifier names, without asking for an address again. On a workspace
  without passwords the email link and code are the second step. A workspace that signs in only with passkeys or providers has
  no second step to show and keeps the single page.
- **Nothing says whether an account exists.** Every identifier reaches the
  second step, and a wrong password fails with the same generic message for
  an account and for no account.
- **The identifier never appears in a URL.** It is kept in the signed
  auth-context cookie of the sign-in flow (the five-minute `KOTAUTH_AUTH_CONTEXT`
  cookie scoped to `/t/<slug>`), and the password step reads it from there,
  ignoring the copy in the form, which is only there for password managers.
  Starting a new flow at `/authorize` starts again at the first step.
- **Both steps are rate limited**, each with its own bucket of the sign-in
  limiter (five a minute per IP and workspace), so typing the identifier
  doesn't use up the password step's attempts.

## Email sign-in does not require a verified address

This is a deliberate decision, not an oversight. Username sign-in has never
checked whether a user's email is verified, and gating email sign-in on
verification would lock out invite- and SCIM-provisioned users who have
never completed the verification step — exactly the accounts this feature
exists to serve. Do not add an `emailVerified` check to the email or either
lookup path; it would be a regression, not a fix.

## Preventing an unresolvable pair

Usernames and email addresses share one namespace per workspace: user A's
username can never equal user B's email address, a pair `EITHER` mode could
not resolve. Kotauth refuses that pair whichever mode the workspace uses, so
switching to `EITHER` later never surfaces a latent collision.

Two layers enforce it. Admin user creation and update, SCIM,
self-registration and the account portal check before writing and answer
with a readable message. Underneath, the database keeps every username and
email of a workspace under one key (migration V70), so every write path is
covered, including social sign-in, JIT provisioning and two requests racing
each other: the second write fails instead of creating the pair.

Pairs created before V70 are kept: sign-in refuses to guess between them,
and an administrator resolves one by renaming it. Backup import refuses an
export that contains such a pair; rename one of the two users on the source
deployment and export again.

A user whose username **is their own** email address is unaffected and
remains fully supported; that is the shape most integrators actually want.

## Auto-generated and admin-editable usernames

When a user is provisioned without a username — an admin-created invite or
API call that supplies only a name and email — Kotauth generates one: a
readable stem from the given name (falling back to the email's local part),
followed by a short random suffix, checked against both the username and
email namespaces so generation can never manufacture the collision above.
This applies to the admin API and admin UI only. SCIM's `userName` is
REQUIRED per RFC 7643, so a SCIM push omitting it is rejected rather than
generated.

### Email-only workspaces

A workspace that signs in by email never asks anyone for a username: not on
the register page, not when finishing a sign-up through a social provider,
and not when an email code opens a new account. Each new account gets
`user.` followed by 12 random characters. The username still goes out as
`preferred_username`, so it is deliberately opaque: it carries nothing of the
address. The account portal shows the email address instead (in the account
menu, and as what to type to delete the account) and hides the `@username`
line. Accounts created before keep their usernames.

Usernames are no longer immutable. An administrator can rename a user's
username from the admin UI or the admin API, subject to the same collision
check. Renaming validates only the new value — a stored username that
predates this validation (or predates any format checking at all, as with
self-registration and backup-imported accounts) does not block unrelated
edits to the same user, such as updating their email or name.

### Users renaming themselves

A workspace can let users change their own username in the account portal:
**Settings → Account portal → What users can change themselves → Username**, or
`usernameChangeEnabled` with `PATCH /workspace`. It is off by default, so
usernames stay with administrators until an operator turns it on.

- The rules are the administrator's: the same format, uniqueness, and
  collision with another user's email.
- A user can rename themselves once every 30 days. An administrator rename
  doesn't start or reset that wait.
- Ten attempts an hour per user, successful or not, so the "already taken"
  answer can't be used to list a workspace's usernames.
- Sessions stay signed in. Tokens issued afterwards carry the new
  `preferred_username`; `sub` never changes, so relying parties that key on
  it are unaffected.
- The audit log records `USER_USERNAME_CHANGED` with the old and new
  username. An administrator rename stays `ADMIN_USER_UPDATED`.
- A released username isn't reserved: another user can take it at once.
- Not available while an administrator is impersonating the user.

## Username normalization

Every path that can create or rename a username — admin create, admin
rename, self-service rename, self-registration, social login, JIT provisioning, email-OTP
sign-up, and backup import — now normalizes it the same way before writing:
trimmed of surrounding whitespace, lowercased, then required to match
`[a-zA-Z0-9._@+-]+`. A value that fails to normalize into something valid
is rejected rather than stored as-is. Self-registration previously ran no
username validation at all; it is now covered by the same rule as every
other path.

One consequence: sign-in matches usernames **case-insensitively**. Storage
is always lowercase, and the identifier submitted at sign-in is lowercased
before lookup, so a user who originally signed up or was created as `Dave`
still signs in as `Dave`, `DAVE`, or `dave` — their stored username is
`dave`.

## Upgrading to v1.24.0

Migration `V66` normalizes every username already in the database to the
rule above, then adds a unique index on `(tenant_id, lower(username))` so
two usernames differing only by case (or by punctuation collapsed to `.`)
can no longer coexist. This has two consequences an operator must plan for
before upgrading:

- **Existing sign-in identifiers can change.** A user stored as `"John
  Doe"` becomes `john.doe`; a user stored as `Dave` becomes `dave`. Anyone
  whose stored username was not already trimmed, lowercase, and
  pattern-valid needs to be told their new sign-in identifier before or
  right after the upgrade.
- **The migration aborts the upgrade if it would have to merge two
  identities.** If two usernames in the same tenant would normalize to the
  same value — e.g. `Dave` and `dave`, or `john.doe` and `John Doe` — `V66`
  raises an exception and the migration (and therefore the upgrade) does
  not complete. This is deliberate: silently merging or dropping one of the
  two accounts would be worse than a blocked upgrade. The operator must
  rename one of the colliding accounts by hand and re-run the migration.
- **The migration aborts the upgrade if a username would normalize to
  nothing at all.** A username made entirely of characters outside
  `[a-z0-9._@+-]` — most notably a non-Latin username such as `Иван` or
  `用户` — collapses to an empty string under `V66`'s own rewrite rule.
  `users.username` is `NOT NULL` with no format `CHECK` before this
  migration, so an empty string would otherwise commit silently, and that
  user could never sign in by username again with no error and no log line
  anywhere. `V66` refuses to let that happen: it raises an exception naming
  the tenant and the row's `id` (never the raw username, the same
  restraint the collision check above already uses) and the migration does
  not complete. **The operator must rename that user by hand, on the
  pre-upgrade version, to something matching `[a-z0-9._@+-]+` before
  re-running the migration.** This is a real possibility for any
  self-hosted install used outside the anglosphere — `AuthService.register`
  historically ran no username validation at all, so such rows can exist in
  the wild.

Run these queries against the target database **before** upgrading.

Every tenant/username group that would collide once normalized. This
mirrors `V66`'s own normalization exactly — lowercase, trim, collapse
forbidden-character runs to `.`, then strip leading/trailing `.`/`_`/`-`:

```sql
SELECT tenant_id,
       regexp_replace(
         regexp_replace(
           regexp_replace(lower(btrim(username)), '[^a-z0-9._@+-]+', '.', 'g'),
           '^[._-]+', ''
         ),
         '[._-]+$', ''
       ) AS normalized,
       count(*)
FROM users
GROUP BY 1, 2
HAVING count(*) > 1;
```

Any row this returns is an upgrade blocker: rename one of the colliding
usernames (through the admin UI or API, on the pre-upgrade version) until
the query returns nothing, then upgrade.

Every row that would normalize to an empty or otherwise still-invalid
value — the companion query for the non-Latin-username case above:

```sql
SELECT id, tenant_id, username
FROM users
WHERE regexp_replace(
        regexp_replace(
          regexp_replace(lower(btrim(username)), '[^a-z0-9._@+-]+', '.', 'g'),
          '^[._-]+', ''
        ),
        '[._-]+$', ''
      ) !~ '^[a-z0-9._@+-]+$';
```

Any row this returns is also an upgrade blocker: rename the user (through
the admin UI or API, on the pre-upgrade version) to a username matching
`[a-z0-9._@+-]+` until the query returns nothing, then upgrade.

## Sign-in failure message

The generic sign-in failure changed from "Invalid username or password." to
**"Invalid sign-in details."**, since the old wording named "username",
which was misleading for a workspace in `EMAIL` mode.

## A note on whitespace

The identifier submitted at sign-in is now trimmed of surrounding whitespace
before lookup; previously it was passed through raw. In `USERNAME` mode this
means a username pasted with a trailing space, which previously failed, now
signs in. This is safe because every write path — `createUser`, `register`,
social login, JIT provisioning, email-OTP sign-up, and backup import —
normalizes (trims and lowercases) before storing, so a stored username can
no longer carry leading or trailing whitespace at all; trimming at lookup
can only ever resolve the same account the untrimmed value would have,
never a different one. Backup import used to be the one exception, writing
a restored username verbatim; it now normalizes and rejects the record
instead if the result isn't valid (see Upgrading, below, for the equivalent
cleanup `V66` performs on rows already in the database).

## A note on rolling deploys

During a rolling deploy, old and new replicas serve traffic side by side.
Switching a workspace's mode away from `USERNAME` takes effect immediately
in the database, but a request that happens to land on an old replica still
resolves by username only, regardless of the new setting, until that
replica is replaced.

`V66` itself has the same exposure. It runs once, at the start of the
deploy, and rewrites every stored username immediately — but an old
replica still running the previous release's code may do a case-exact
username comparison somewhere in its own request handling (rather than
going through a case-insensitive lookup). For the window between `V66`
running and the last old replica draining, such a replica will fail to
match a user whose stored username `V66` just rewrote — e.g. a user stored
as `Dave` is now `dave` in the database, and an old replica comparing the
submitted value byte-for-byte against the row it fetches will not find it.
This resolves itself as soon as the rolling deploy finishes and only new
replicas remain; there is no user-visible action to take beyond finishing
the deploy promptly.
