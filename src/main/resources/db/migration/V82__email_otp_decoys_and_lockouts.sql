-- V82: Email codes sent to an identifier, without telling a known account from an unknown one.
--
-- An identifier with no account gets a decoy challenge: a real row with no user, so checking a
-- code against it runs the same steps as against a real one. lockout_key is a hash of what was
-- typed; failed codes are counted per key and IP address in email_otp_lockouts, so a stranger's
-- failures lock out only their own address, never the account (ADR-30).

ALTER TABLE email_otp_challenges ALTER COLUMN user_id DROP NOT NULL;
ALTER TABLE email_otp_challenges ADD COLUMN lockout_key VARCHAR(64) NOT NULL DEFAULT '';

CREATE TABLE email_otp_lockouts (
    tenant_id          INTEGER      NOT NULL REFERENCES tenants(id) ON DELETE CASCADE,
    lockout_key        VARCHAR(64)  NOT NULL,
    ip_address         VARCHAR(64)  NOT NULL,
    failed_challenges  INTEGER      NOT NULL DEFAULT 0,
    locked_until       TIMESTAMPTZ,
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    PRIMARY KEY (tenant_id, lockout_key, ip_address)
);
