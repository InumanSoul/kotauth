-- Serves the last deliveries of each endpoint, newest first, without sorting an endpoint's full history.
CREATE INDEX IF NOT EXISTS idx_webhook_deliveries_endpoint_recent ON webhook_deliveries (endpoint_id, created_at DESC, id DESC);
