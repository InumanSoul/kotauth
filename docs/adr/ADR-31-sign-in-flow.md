# ADR-31 — The sign-in flow is a named choice, and identifier-first routes through one seam

**Status:** Accepted.

## Context

Identifier-first sign-in shipped behind a boolean, `identifier_first_login` (V78). It was never
released. A boolean can't grow: the next flows people ask for are routing an organization's
email domain to its identity provider, and per-application flows. Each would add another flag
whose combinations nobody chose. Identifier-first's second step also sent people to the
email-address page to type an address again, after they had just given their identifier.

## Decision

**A named flow.** `SecurityConfig.signInFlow` is `SINGLE_PAGE` (the default) or
`IDENTIFIER_FIRST`, stored as `tenant_security_config.sign_in_flow` with a CHECK constraint
(V83). V83 carries any workspace that had the boolean on over to `IDENTIFIER_FIRST` and drops the
column. The REST field and the backup field are renamed outright to `signInFlow`, because the
boolean was never in a release. An unknown value is rejected (422 in the API, the console's own
error on the form), never coerced. The console shows the choice as two options under *Sign-In
Flow*. As before, a workspace that signs in only with passkeys or providers keeps the single page
whatever the setting.

**One seam for routing.** The first step asks a `SignInRouter` where the identifier goes next.
Today there is one route, `WorkspaceMethods`: the workspace's own second step. Domain routing
adds a route and a router, not another flag. A route may depend on the identifier's form, such
as its email domain, and never on whether an account exists. Otherwise the first step would
reveal what the second step is careful to hide.

**Email from the second step goes to the identifier.** Where the workspace allows email sign-in,
the password step offers *Email me a sign-in code instead*, or *…a link instead* when only
links are on. It is a form of its own that posts the identifier from step 1 to the send endpoint,
which resolves it as ADR-30 describes. It works without JavaScript and shows no address.

## Consequences

- Adding a flow means adding an enum value, a migration widening the CHECK, and its pages. The
  API and backups reject or default values they don't know.
- Backups taken by the unreleased builds that carried `identifierFirstLogin` import as
  `SINGLE_PAGE`.
- The second step never asks for an address, so the code page repeats the identifier, not an
  address (ADR-30).
