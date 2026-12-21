-- Rollback of 000107 (issue #3905). Restore the pre-relay CHECK constraint;
-- apns rows cannot be represented in the old schema and are dropped (derived
-- operational counters only, like 000092's rollback of unrepresentable audit
-- rows). All other health rows are preserved.
CREATE TABLE notification_channel_health_old (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    created_at DATETIME,
    updated_at DATETIME,
    user_id INTEGER NOT NULL,
    channel TEXT NOT NULL CHECK (channel IN ('email', 'ntfy', 'gotify', 'push')),
    device_kind TEXT NOT NULL DEFAULT '' CHECK (device_kind IN ('', 'web', 'fcm')),
    device_id INTEGER NOT NULL DEFAULT 0,
    consecutive_failures INTEGER NOT NULL DEFAULT 0,
    last_success_at DATETIME,
    last_failure_at DATETIME,
    last_failure_reason TEXT NOT NULL DEFAULT '',
    last_failure_status INTEGER NOT NULL DEFAULT 0,
    disabled_at DATETIME,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

INSERT INTO notification_channel_health_old (
    id, created_at, updated_at, user_id, channel, device_kind, device_id,
    consecutive_failures, last_success_at, last_failure_at,
    last_failure_reason, last_failure_status, disabled_at
)
SELECT
    id, created_at, updated_at, user_id, channel, device_kind, device_id,
    consecutive_failures, last_success_at, last_failure_at,
    last_failure_reason, last_failure_status, disabled_at
FROM notification_channel_health
WHERE device_kind <> 'apns';

DROP TABLE notification_channel_health;
ALTER TABLE notification_channel_health_old RENAME TO notification_channel_health;

CREATE UNIQUE INDEX idx_notification_channel_health_target
    ON notification_channel_health (user_id, channel, device_kind, device_id);
