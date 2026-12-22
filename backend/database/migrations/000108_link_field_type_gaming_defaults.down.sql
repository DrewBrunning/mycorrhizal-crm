-- Rollback of 000108 (issue #3881).
--
-- Delete only the rows this migration inserted and the user never edited
-- since: the exact four default names, still flagged is_default = 1, and with
-- created_at still equal to updated_at (any GORM edit or reorder bumps
-- updated_at). Renamed, edited or reordered rows survive a rollback, as do all
-- user-created rows; a soft-deleted inserted row is removed, restoring the
-- pre-up set.
DELETE FROM link_field_types
WHERE is_default = 1
  AND name IN ('Steam', 'Xbox', 'PlayStation', 'Nintendo Switch')
  AND created_at = updated_at;
