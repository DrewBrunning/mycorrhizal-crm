-- Rollback of 000100. field_values_fts is derived data, so dropping it loses
-- nothing; every field_values and field_definitions row is untouched.
DROP TRIGGER IF EXISTS field_definitions_fts_ad;
DROP TRIGGER IF EXISTS field_definitions_fts_au;
DROP TRIGGER IF EXISTS field_values_fts_au;
DROP TRIGGER IF EXISTS field_values_fts_ad;
DROP TRIGGER IF EXISTS field_values_fts_ai;
DROP TABLE IF EXISTS field_values_fts;
DROP VIEW IF EXISTS field_values_search_source;
