-- WebAuthn assertion challenges held until their one answer (ADR-34). Only the SHA-256 of the
-- challenge is stored. A finish consumes its row with a conditional DELETE.
CREATE TABLE webauthn_challenges (
    challenge_hash CHAR(64)     PRIMARY KEY,
    tenant_id      INT          NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    purpose        VARCHAR(16)  NOT NULL CHECK (purpose IN ('SIGN_IN', 'SECOND_FACTOR')),
    user_id        INT          NULL REFERENCES users(id) ON DELETE CASCADE,
    binding        VARCHAR(64)  NULL,
    request_json   TEXT         NOT NULL,
    expires_at     TIMESTAMPTZ  NOT NULL,
    CHECK ((purpose = 'SECOND_FACTOR') = (user_id IS NOT NULL))
);

CREATE INDEX idx_webauthn_challenges_expires_at ON webauthn_challenges (expires_at);
