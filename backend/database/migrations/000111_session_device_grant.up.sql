-- Link a session to the device grant its device holds (issue #4021), so that
-- revoking the session can also revoke that device's biometric sign-in.
--
-- Additive and nullable: every existing session and grant is kept, and existing
-- sessions stay NULL (the server cannot know which grant they belong to).
-- Deliberately not a foreign key: grants are revoked with revoked_at and only
-- hard-deleted by the user cascade, which also deletes the sessions, and SQLite
-- cannot DROP COLUMN a column that carries a foreign key.
ALTER TABLE sessions ADD COLUMN device_grant_id INTEGER;
