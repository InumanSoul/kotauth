-- Per-attempt outcome detail, the next scheduled attempt, and the secret kept during a rotation overlap.
ALTER TABLE webhook_deliveries
    ADD COLUMN IF NOT EXISTS duration_ms INTEGER,
    ADD COLUMN IF NOT EXISTS response_snippet VARCHAR(512),
    ADD COLUMN IF NOT EXISTS error VARCHAR(32),
    ADD COLUMN IF NOT EXISTS next_attempt_at TIMESTAMPTZ;

ALTER TABLE webhook_endpoints
    ADD COLUMN IF NOT EXISTS previous_secret VARCHAR(256),
    ADD COLUMN IF NOT EXISTS previous_secret_expires_at TIMESTAMPTZ;

CREATE INDEX IF NOT EXISTS idx_webhook_deliveries_due ON webhook_deliveries (next_attempt_at) WHERE status = 'pending';
