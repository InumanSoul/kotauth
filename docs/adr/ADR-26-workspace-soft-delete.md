# ADR-26 — Deleting a workspace is soft, and hidden at the repository

**Status:** Accepted

## Context

Operators need to retire workspaces: one migrated to another instance by export and import, or one
created and never used. No version offered a delete, so the only way was SQL.

`DELETE FROM tenants` cascades through every foreign key but one: `audit_log.tenant_id` is
`ON DELETE SET NULL`, so the audit log survives the workspace. But `AuditChainHasher.canonicalize`
hashes `tenant_id`. Nulling it changes the input of every row the workspace ever wrote, and
`verify-audit-chain` then reports the whole history as tampered. A hard delete destroys exactly
the evidence the chain exists to protect.

A hard delete would also free the slug. A later workspace with the same slug serves the same
issuer (`{origin}/t/{slug}`), and a relying party still configured for the old one would accept
its tokens.

## Decision

A workspace is deleted by setting `tenants.deleted_at` (V75). Nothing else changes in the
database: the row, its users, applications, keys and audit log stay as they were.

- **`TenantRepository` hides it.** `findBySlug`, `findById` and `findAll` skip deleted rows, so
  every caller, from the OIDC routes to the console's workspace list, sees it as absent without
  having to remember a filter. `existsBySlug` still counts it: creating or importing a workspace
  with that slug is refused, the same `409` as any taken slug.
- **The host policy answers 404 for every `/t/{slug}/...` path of a deleted workspace.** Routes
  that resolve the workspace already fail, but not all of them with a 404 (the token endpoint
  answers an OAuth error for an unknown workspace). `WorkspaceHostPlugin` runs before routing on
  every request, and `WorkspaceHostCache` already reloads from the tenants table every 30 seconds,
  so it carries the deleted slugs too. Its public domain drops out of the host set for the same
  reason: it is built from `findAll`.
- **`WorkspaceDeletionService` is the single path** the console, the admin API and the CLI share.
  It refuses `master`, requires the slug typed back, revokes the workspace's sessions (and with
  them its refresh tokens), and records `ADMIN_TENANT_DELETED` in the **master** workspace's audit
  log. Writing into the deleted workspace's own chain would be harmless to its validity, but the
  master log is where an operator looks for what administrators did to the instance, alongside
  `ADMIN_TENANT_EXPORTED` and `ADMIN_TENANT_IMPORTED`.

## Consequences

- There is no undelete in the product. Setting `deleted_at` back to `NULL` restores a workspace
  completely, because nothing was removed; that is a database operation, deliberately.
- Disk space is not reclaimed. Purging a deleted workspace's rows, while keeping its audit chain
  verifiable, is a later decision (it needs `audit_log.tenant_id` to stop being `SET NULL`).
- Access tokens already issued are signed JWTs and stay valid until they expire; anything that
  checks them against Kotauth (userinfo, introspection, refresh) fails at once.
- Another replica serves the deleted workspace's paths as unknown, rather than as a uniform 404,
  until its host cache reloads (at most 30 seconds).

## Related

- ADR-02 (Flyway migrations) — V75 is additive.
- ADR-03 (audit log split) — the event goes through `AuditLogPort`.
- ADR-06 (`AdminResult<T>`) — refusals are `AdminError`s, not exceptions.
