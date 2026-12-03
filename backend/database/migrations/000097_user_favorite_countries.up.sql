-- Issue #3206 (part of the #3156 localized-country-picker decision): a
-- per-account, ordered list of favourite countries (ISO 3166-1 alpha-2) that
-- the web and Android country pickers float to the top.
--
-- Nullable JSON text, like users.enabled_contact_fields. NULL means "never
-- chosen" and is served as an empty list, so every existing account behaves
-- exactly as before: no backfill, no existing row is rewritten, and the list
-- is display-only (it never touches a stored address).
ALTER TABLE users ADD COLUMN favorite_countries TEXT;
