-- ADR 0046 decision 1 and 4 -- custom-field retirement state.
--
-- 1. field_definitions gains a nullable retired_at. NULL means active; a
--    timestamp means the definition is retired. This is deliberately not a
--    GORM deleted_at: retirement is a visible lifecycle state with a restore
--    path, and the existing unique index (user_id, target, key) keeps
--    reserving the key while the data exists. Existing rows are active and
--    their field_values are untouched.
-- 2. Widen the audit_events operation CHECK with 'retire'. entity_type has no
--    CHECK constraint; the field_definition token lives in the Go vocabulary,
--    OpenAPI and the frontend mirror. SQLite cannot ALTER a CHECK constraint,
--    so the table is rebuilt exactly as 000034/.../000092 did; every existing
--    row and chain hash is preserved.

ALTER TABLE field_definitions ADD COLUMN retired_at DATETIME;

DROP TRIGGER IF EXISTS audit_events_no_update;

CREATE TABLE audit_events_new (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    created_at DATETIME,
    updated_at DATETIME,
    entity_type TEXT NOT NULL,
    entity_id TEXT NOT NULL,
    operation TEXT NOT NULL CHECK (operation IN (
        'create', 'update', 'delete',
        'login', 'login_failed', 'register',
        'password_change', 'password_reset', 'password_reset_requested',
        'totp_enable', 'totp_disable', 'recovery_regenerate',
        'revoke', 'role_change', 'two_factor_admin_reset',
        'webauthn_register', 'webauthn_revoke',
        'restore', 'purge',
        'accept', 'decline', 'expire', 'reconfirm',
        'retire'
    )),
    user_id INTEGER NOT NULL,
    before_snapshot TEXT,
    hash TEXT NOT NULL DEFAULT '',
    prev_hash TEXT NOT NULL DEFAULT '',
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

INSERT INTO audit_events_new (id, created_at, updated_at, entity_type, entity_id, operation, user_id, before_snapshot, hash, prev_hash)
SELECT id, created_at, updated_at, entity_type, entity_id, operation, user_id, before_snapshot, hash, prev_hash FROM audit_events;

DROP TABLE audit_events;
ALTER TABLE audit_events_new RENAME TO audit_events;

CREATE INDEX idx_audit_events_entity ON audit_events(entity_type, entity_id);
CREATE INDEX idx_audit_events_user ON audit_events(user_id);
CREATE INDEX idx_audit_events_created ON audit_events(created_at);

CREATE TRIGGER audit_events_no_update
BEFORE UPDATE ON audit_events
BEGIN
    SELECT RAISE(ABORT, 'audit_events is append-only: UPDATE is not allowed');
END;
