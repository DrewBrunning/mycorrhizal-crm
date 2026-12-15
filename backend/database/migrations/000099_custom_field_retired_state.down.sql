-- Reverse 000099: remove the custom-field retirement column and the 'retire'
-- audit operation. SQLite cannot ALTER a CHECK constraint, so audit_events is
-- rebuilt exactly as the up migration did. Destructive by construction, like
-- the earlier audit-version rollbacks: rows with the now-unrepresentable
-- 'retire' operation are discarded; every other row and chain hash is
-- preserved. Dropping retired_at discards only the lifecycle marker;
-- field_values are not touched.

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
        'accept', 'decline', 'expire', 'reconfirm'
    )),
    user_id INTEGER NOT NULL,
    before_snapshot TEXT,
    hash TEXT NOT NULL DEFAULT '',
    prev_hash TEXT NOT NULL DEFAULT '',
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

INSERT INTO audit_events_new (id, created_at, updated_at, entity_type, entity_id, operation, user_id, before_snapshot, hash, prev_hash)
SELECT id, created_at, updated_at, entity_type, entity_id, operation, user_id, before_snapshot, hash, prev_hash FROM audit_events
WHERE operation != 'retire';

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

-- A retired vcard:X-... definition becomes active again when retired_at is
-- dropped. Bump every contact carrying a value for one so CardDAV clients
-- refetch the card whose projected property just reappeared (issue #3733).
UPDATE contacts
SET revision = revision + 1,
    etag = 'e-' || id || '-' || (revision + 1),
    updated_at = datetime('now')
WHERE deleted_at IS NULL
  AND vcard_uid IN (
      SELECT fv.entity_id
      FROM field_values fv
      JOIN field_definitions fd ON fd.id = fv.field_definition_id
      WHERE fd.user_id = contacts.user_id
        AND fd.retired_at IS NOT NULL
        AND fd.projection LIKE 'vcard:%'
        AND length(substr(fd.projection, 7)) > 0
  );

ALTER TABLE field_definitions DROP COLUMN retired_at;
