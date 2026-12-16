-- Issue #3728: secret custom-field values are encrypted at rest in
-- field_values.value (only definitions with sensitivity = 'secret'; normal
-- and private values stay plaintext for the search view/FTS triggers).
--
-- No schema change: the data-format boundary is enforced by the application
-- (FieldValue.BeforeSave, the sensitivity-transition paths, the merge raw
-- UPDATE and the ledgered startup backfill services.EncryptSecretFieldValuesAtRest).
-- This migration records the boundary so an older binary (which reads
-- field_values.value as plaintext JSON) refuses an ahead-of-binary database on
-- startup, and its down migration explicitly refuses rolling the boundary back
-- while encrypted values exist. Rollback is restore-from-pre-upgrade-backup.

-- Harmless no-op so the append-only migration pair is a valid SQL script.
CREATE TEMP TABLE _migration_000106_marker (marker INTEGER);
DROP TABLE _migration_000106_marker;
