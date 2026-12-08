-- Issue #3157: per-user, per-channel notification delivery health.
--
-- One row per (user, channel, target). device_kind/device_id are '' / 0 for the
-- whole-channel rows (email, ntfy, Gotify) and 'web' / 'fcm' plus the
-- push_subscriptions / device_registrations id for one push device. The row
-- carries counters and an error CLASS only -- never a token, endpoint, topic,
-- address or message body. It is transient operational state (hard-delete,
-- like the push devices it describes) and starts empty: existing
-- notification_deliveries rows have no user and are left untouched.
CREATE TABLE notification_channel_health (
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

CREATE UNIQUE INDEX idx_notification_channel_health_target
    ON notification_channel_health (user_id, channel, device_kind, device_id);
