-- Rollback of 000107 (issue #3881).
--
-- Delete only the rows this migration inserted and the user never touched
-- since: the exact four default names, still flagged is_default = 1, and with
-- created_at still equal to updated_at (any GORM edit/soft-delete bumps
-- updated_at). Renamed, edited, reordered or soft-deleted rows survive a
-- rollback, as do all user-created rows.
DELETE FROM link_field_types
WHERE is_default = 1
  AND name IN ('Steam', 'Xbox', 'PlayStation', 'Nintendo Switch')
  AND created_at = updated_at;
