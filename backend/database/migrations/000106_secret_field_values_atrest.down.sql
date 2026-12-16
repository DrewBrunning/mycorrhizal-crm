-- Rollback of 000106 (issue #3728).
--
-- Refuses rather than allowing a downgrade over encrypted secret custom-field
-- values: v1.9.x and earlier binaries read field_values.value as plaintext JSON
-- and cannot decrypt encv1: ciphertext, so they would serve ciphertext as
-- value data. There is no SQL-level decryption (the DEK is sealed under the
-- operator master key), so the supported rollback is restoring the
-- pre-migration backup. On a database with no encrypted field_values rows the
-- no-op up is safely undone.
CREATE TEMP TABLE _migration_000106_guard (
    encrypted_values INTEGER NOT NULL
    CONSTRAINT "cannot roll back 000106_secret_field_values_atrest: encrypted custom-field values exist and older binaries cannot decrypt them; restore the pre-migration backup instead"
    CHECK (encrypted_values = 0)
);
INSERT INTO _migration_000106_guard
SELECT COUNT(*) FROM field_values WHERE value LIKE 'encv1:%';
DROP TABLE _migration_000106_guard;
