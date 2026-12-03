-- V78: Per-workspace identifier-first sign-in. Off keeps the single sign-in page for every
-- existing workspace.

ALTER TABLE tenant_security_config ADD COLUMN identifier_first_login BOOLEAN NOT NULL DEFAULT FALSE;
