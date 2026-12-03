# ADR-30 — Email codes asked for by sign-in identifier, without an account oracle or lockout

**Status:** Accepted. Amends ADR-15.

## Context

An email code could only be asked for by email address. A workspace that signs in by username,
or by either, had no way to send one to the account a username names, and identifier-first's
second step posted whatever was typed as the address, so a username matched nobody and nothing
was sent.

Sending by username makes two existing weaknesses worse, because usernames are often public:

- **An account oracle.** An unknown address got a bare handle and no stored challenge. Its fifth
  wrong code answered "Invalid code", while a real account's answered "Too many attempts".
- **A lockout anyone could trigger.** Failed challenges were counted on the user, and at the
  threshold set the account's `locked_until`, which locks password sign-in too. Anyone who knew
  the address could lock the account out of every sign-in method.

Each new send also deleted the account's other pending codes, so anyone could cancel the code
the owner was about to type.

## Decision

**Sending by identifier.** `EmailOtpService.sendOtpForIdentifier` and
`CredentialFlowService.initiateMagicLinkForIdentifier` resolve what was typed with
`UserIdentifierResolver`, under the workspace's `loginIdentifierMode`, exactly as password sign-in
does. The code or link goes to the account's address. The address is never returned and the code
page never shows it, masked or not; the page repeats what was typed and says "If an account
matches…". Forms that take the workspace's identifier post `identifier`; address-only forms keep
posting `email`.

**Every send stores a challenge.** When nothing will be sent, a *decoy* is stored: a challenge
with no user (`user_id` NULL, V82) and a hash no code produces. Sends become decoys for:

- an unknown or ambiguous identifier
- a disabled account
- an address that is another account's username
- sign-up turned off
- an account over its send cap

From there a decoy runs every verify step a real challenge runs: attempt count, cap, expiry and
lockout. A guess fails the same way, with the same message, and the hosted route pads both send
and verify to the same 200 ms. Only an address that matches nothing can start a sign-up, and only
where the workspace allows email-code sign-up and doesn't sign in by username alone.

**Send caps.**

- **Per account:** three codes, and separately three links, per 15 minutes, across all IP
  addresses (`otp_account` and `magic_link_account` limiters).
- **Per IP address:** the existing limiter.

A throttled send is answered like any other.

**Superseding codes.** A send replaces only the challenge the asking browser held (read from its
auth-context cookie), not the account's other codes.

**Lockout by IP address, never by account.** A challenge spent on wrong codes adds to a count
for the pair (typed identifier hash, IP address) in `email_otp_lockouts`. At
`emailOtpLockoutThreshold`, that pair is refused for `lockoutDurationMinutes`: even the right
code is answered "Too many attempts". A correct code clears the pair's count. `users.locked_until`
is no longer written by this path, and the account-locked email is no longer sent from it. The
count is keyed by what was typed, not by the account, so a lockout on an unknown name looks the
same as one on a real account.

Expired challenges, decoys included, and stale lockout counts are purged hourly, a day after
they expire.

## Consequences

- **What a stranger who knows a username can do:**
  - lock out their own IP address
  - spend the account's send cap, which delays a new code by at most 15 minutes

  They can't lock the account, cancel a code the owner already holds, or touch password,
  passkey and provider sign-in.
- **Distributed guessing:** five guesses per code and the per-IP lockout bound each address, and
  the per-account send cap bounds how many codes there are to guess at: at most three live codes
  per account per 15 minutes, each with five guesses.
- **The API path:** `send-otp`/`verify-otp` pass the calling backend's address, so their lockout is
  effectively per typed address for that backend. API sends supersede nothing, so up to three API
  codes can be live at once.
- **Unverified addresses** behave as on the email path: the code is sent, a correct one marks the
  address verified, and ADR-29's hold applies through `finishSignIn` as for every first factor.
- **MFA:** a code asked for by username signs in through the same `/email-otp/verify` and
  `finishSignIn`, so the MFA gate applies unchanged.
- `users.failed_otp_challenges` is left in place, unused, for the v2.0 migration baseline.
