-- V77: An application can brand the hosted sign-in pages while its OAuth flow is open.
--
-- Both nullable: an application without them renders the workspace's sign-in pages unchanged.
-- brand_color holds a hex colour (#rgb to #rrggbbaa), validated by the application service.

ALTER TABLE clients ADD COLUMN IF NOT EXISTS login_tagline VARCHAR(200) NULL;
ALTER TABLE clients ADD COLUMN IF NOT EXISTS brand_color VARCHAR(9) NULL;
