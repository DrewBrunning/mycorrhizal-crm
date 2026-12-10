-- Reverse 000103. Drops only the short-lived device-authorization flows; the
-- API tokens they minted live in api_tokens and are untouched.
DROP INDEX IF EXISTS idx_device_authorizations_expires_at;
DROP INDEX IF EXISTS idx_device_authorizations_user_id;
DROP TABLE IF EXISTS device_authorizations;
