-- Issue #3905: per-device notification health rows need an 'apns' target kind
-- now that APNs devices can be delivered through an operator-run relay.
-- SQLite cannot ALTER a CHECK constraint, so rebuild the table (the same
-- pattern 000034/000035/000036/000070/000081/000092/000099 used), preserving
-- every existing row, its id, columns, foreign key and unique target index.
-- notification_channel_health holds derived operational counters only; no user
-- content is rewritten.
CREATE TABLE notification_channel_health_new (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    created_at DATETIME,
    updated_at DATETIME,
    user_id INTEGER NOT NULL,
    channel TEXT NOT NULL CHECK (channel IN ('email', 'ntfy', 'gotify', 'push')),
    device_kind TEXT NOT NULL DEFAULT '' CHECK (device_kind IN ('', 'web', 'fcm', 'apns')),
    device_id INTEGER NOT NULL DEFAULT 0,
    consecutive_failures INTEGER NOT NULL DEFAULT 0,
    last_success_at DATETIME,
    last_failure_at DATETIME,
    last_failure_reason TEXT NOT NULL DEFAULT '',
    last_failure_status INTEGER NOT NULL DEFAULT 0,
    disabled_at DATETIME,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

INSERT INTO notification_channel_health_new (
    id, created_at, updated_at, user_id, channel, device_kind, device_id,
    consecutive_failures, last_success_at, last_failure_at,
    last_failure_reason, last_failure_status, disabled_at
)
SELECT
    id, created_at, updated_at, user_id, channel, device_kind, device_id,
    consecutive_failures, last_success_at, last_failure_at,
    last_failure_reason, last_failure_status, disabled_at
FROM notification_channel_health;

DROP TABLE notification_channel_health;
ALTER TABLE notification_channel_health_new RENAME TO notification_channel_health;

CREATE UNIQUE INDEX idx_notification_channel_health_target
    ON notification_channel_health (user_id, channel, device_kind, device_id);
