-- V75: A workspace can be deleted, softly.
--
-- tenants.deleted_at marks a retired workspace. Every lookup by slug or id skips it, so its
-- discovery document, sign-in pages, tokens, admin API and console all answer 404, but the row
-- and everything that references it stay: audit_log keeps its tenant_id, so the workspace's
-- tamper-evident chain still verifies, and the slug stays taken, so a later workspace never
-- reuses an old issuer.
--
-- A hard DELETE FROM tenants is still not supported: audit_log.tenant_id is ON DELETE SET NULL,
-- and nulling it breaks the chain hash of every row the workspace ever wrote.

ALTER TABLE tenants ADD COLUMN deleted_at TIMESTAMPTZ NULL;
