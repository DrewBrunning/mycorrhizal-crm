-- Self-contact initialization flag (issue #3987) -- rollback.
-- Drops only the flag; self-contact pointers and contacts are untouched, so a
-- rolled-back server returns to the previous lazy self-contact behaviour.
ALTER TABLE users DROP COLUMN self_contact_initialized;
