-- Reverse 000100. Drops only derived operational counters; no user content.
DROP INDEX IF EXISTS idx_notification_channel_health_target;
DROP TABLE IF EXISTS notification_channel_health;
