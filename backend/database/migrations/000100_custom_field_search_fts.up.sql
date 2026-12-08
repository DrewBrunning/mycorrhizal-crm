-- Issue #3158 (backend; web/Android legs follow): full-text search over
-- custom-field values, with a sensitivity-safe index.
--
-- Derived data only: field_values_fts is rebuildable from field_values +
-- field_definitions at any time (services.RebuildSearchIndex) and is checked
-- by services.CheckSearchIndexConsistency (ADR 0012 INV-D9). No base row is
-- rewritten.
--
-- SENSITIVITY RULES (the contract; docs/operations/search-index.md):
--   * normal  - indexed; search returns the field label and a short excerpt.
--   * private - indexed so a query can match it, but search returns the label
--               only, and only on a surface allowed to see private values.
--   * secret  - NEVER indexed. A secret value is not in this table at all.
--   * retired definitions (ADR 0046) are not indexed; retiring removes the
--     rows and restoring re-adds them.
-- The query additionally re-reads the definition's CURRENT sensitivity and
-- retired_at, so a stale row can never widen what a surface sees.
--
-- field_values_search_source is the single definition of "which values are
-- indexed and as what text". The triggers, this migration's backfill, the Go
-- rebuild and the consistency check all read it, so they cannot drift.
-- Typed text: every element of a multi-value is indexed (json_each walks a
-- scalar or an array alike); an enum value is its label; a boolean is
-- true/yes or false/no; a date/datetime is indexed in its stored form plus the
-- written form (month name, day, year). Numbers use SQLite's rendering.
--
-- Keyed by rowid = field_values.id (an INTEGER PRIMARY KEY, stable under
-- VACUUM), so the per-save delete is an index seek, not a scan.

CREATE VIEW field_values_search_source AS
SELECT
    v.id AS field_value_id,
    v.user_id AS user_id,
    v.field_definition_id AS field_definition_id,
    v.entity_id AS entity_id,
    (SELECT group_concat(
        CASE
            WHEN d.type IN ('date', 'datetime') AND e.type = 'text' THEN
                e.value || ' ' ||
                CASE substr(e.value, CASE WHEN substr(e.value, 1, 2) = '--' THEN 3 ELSE 6 END, 2)
                    WHEN '01' THEN 'January' WHEN '02' THEN 'February' WHEN '03' THEN 'March'
                    WHEN '04' THEN 'April' WHEN '05' THEN 'May' WHEN '06' THEN 'June'
                    WHEN '07' THEN 'July' WHEN '08' THEN 'August' WHEN '09' THEN 'September'
                    WHEN '10' THEN 'October' WHEN '11' THEN 'November' WHEN '12' THEN 'December'
                    ELSE '' END ||
                ' ' || CAST(CAST(substr(e.value, CASE WHEN substr(e.value, 1, 2) = '--' THEN 6 ELSE 9 END, 2) AS INTEGER) AS TEXT) ||
                CASE WHEN substr(e.value, 1, 2) = '--' THEN '' ELSE ' ' || substr(e.value, 1, 4) END
            WHEN e.type = 'true' THEN 'true yes'
            WHEN e.type = 'false' THEN 'false no'
            ELSE CAST(e.value AS TEXT)
        END, ' ')
     FROM json_each(v.value) e
     WHERE e.type IN ('text', 'integer', 'real', 'true', 'false')) AS text
FROM field_values v
JOIN field_definitions d ON d.id = v.field_definition_id
WHERE json_valid(v.value)
  AND d.retired_at IS NULL
  AND d.sensitivity IN ('normal', 'private')
  AND d.user_id = v.user_id;

CREATE VIRTUAL TABLE field_values_fts USING fts5(
    text,
    user_id UNINDEXED,
    field_definition_id UNINDEXED,
    entity_id UNINDEXED
);

CREATE TRIGGER field_values_fts_ai AFTER INSERT ON field_values BEGIN
    INSERT INTO field_values_fts(rowid, text, user_id, field_definition_id, entity_id)
    SELECT field_value_id, text, user_id, field_definition_id, entity_id
    FROM field_values_search_source WHERE field_value_id = new.id AND text IS NOT NULL;
END;

CREATE TRIGGER field_values_fts_ad AFTER DELETE ON field_values BEGIN
    DELETE FROM field_values_fts WHERE rowid = old.id;
END;

CREATE TRIGGER field_values_fts_au AFTER UPDATE ON field_values BEGIN
    DELETE FROM field_values_fts WHERE rowid = old.id;
    INSERT INTO field_values_fts(rowid, text, user_id, field_definition_id, entity_id)
    SELECT field_value_id, text, user_id, field_definition_id, entity_id
    FROM field_values_search_source WHERE field_value_id = new.id AND text IS NOT NULL;
END;

-- A definition's sensitivity, retired state or type decides which of its values
-- are indexed and how: re-derive every one of its values. (A rename needs
-- nothing: the label is read live at query time.)
CREATE TRIGGER field_definitions_fts_au AFTER UPDATE ON field_definitions
WHEN old.sensitivity IS NOT new.sensitivity OR old.retired_at IS NOT new.retired_at OR old.type IS NOT new.type
BEGIN
    DELETE FROM field_values_fts WHERE rowid IN (SELECT id FROM field_values WHERE field_definition_id = new.id);
    INSERT INTO field_values_fts(rowid, text, user_id, field_definition_id, entity_id)
    SELECT field_value_id, text, user_id, field_definition_id, entity_id
    FROM field_values_search_source WHERE field_definition_id = new.id AND text IS NOT NULL;
END;

-- A definition delete cascades to field_values; the explicit delete keeps the
-- index clean even where foreign-key actions are not enabled.
CREATE TRIGGER field_definitions_fts_ad BEFORE DELETE ON field_definitions BEGIN
    DELETE FROM field_values_fts WHERE rowid IN (SELECT id FROM field_values WHERE field_definition_id = old.id);
END;

-- Backfill the values that already exist (production data).
INSERT INTO field_values_fts(rowid, text, user_id, field_definition_id, entity_id)
SELECT field_value_id, text, user_id, field_definition_id, entity_id
FROM field_values_search_source WHERE text IS NOT NULL;
