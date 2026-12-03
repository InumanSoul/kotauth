-- V83: The sign-in flow becomes a choice of named flows, replacing V78's boolean (ADR-31).
-- Workspaces that had identifier-first on keep it.

ALTER TABLE tenant_security_config
    ADD COLUMN sign_in_flow VARCHAR(20) NOT NULL DEFAULT 'SINGLE_PAGE'
    CHECK (sign_in_flow IN ('SINGLE_PAGE', 'IDENTIFIER_FIRST'));

UPDATE tenant_security_config SET sign_in_flow = 'IDENTIFIER_FIRST' WHERE identifier_first_login;

ALTER TABLE tenant_security_config DROP COLUMN identifier_first_login;
