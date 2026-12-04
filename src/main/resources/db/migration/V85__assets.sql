CREATE TABLE assets (
    id             BIGSERIAL    PRIMARY KEY,
    tenant_id      INT          NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    application_id INT          NULL REFERENCES clients(id) ON DELETE CASCADE,
    slot           VARCHAR(32)  NOT NULL CHECK (slot IN ('LOGO', 'FAVICON', 'LOGIN_BACKGROUND', 'APP_ICON')),
    content_type   VARCHAR(32)  NOT NULL,
    sha256         CHAR(64)     NOT NULL,
    bytes          BYTEA        NOT NULL,
    width          INT          NOT NULL,
    height         INT          NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CHECK ((slot = 'APP_ICON') = (application_id IS NOT NULL))
);

CREATE UNIQUE INDEX uq_assets_workspace_slot ON assets (tenant_id, slot) WHERE application_id IS NULL;
CREATE UNIQUE INDEX uq_assets_application_slot ON assets (tenant_id, application_id) WHERE application_id IS NOT NULL;
CREATE INDEX idx_assets_tenant_sha256 ON assets (tenant_id, sha256);
