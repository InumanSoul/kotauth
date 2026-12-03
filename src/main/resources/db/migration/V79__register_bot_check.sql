-- V79: Per-workspace bot check on the register page (Cloudflare Turnstile first). Off for every
-- existing workspace. The secret key holds AES-256-GCM ciphertext, like smtp_password.

ALTER TABLE tenants
    ADD COLUMN bot_check_enabled    BOOLEAN      NOT NULL DEFAULT FALSE,
    ADD COLUMN bot_check_provider   VARCHAR(20)  NOT NULL DEFAULT 'TURNSTILE'
        CHECK (bot_check_provider IN ('TURNSTILE')),
    ADD COLUMN bot_check_site_key   VARCHAR(255),
    ADD COLUMN bot_check_secret_key TEXT,
    ADD COLUMN bot_check_fail_open  BOOLEAN      NOT NULL DEFAULT FALSE;
