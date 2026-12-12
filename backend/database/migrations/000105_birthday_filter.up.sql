-- Birthday filter by circle (issue #3441): choose which contacts appear in
-- upcoming birthdays (dashboard widget, GET /contacts/birthdays, the daily
-- reminder email and the birthday.occurred webhook).
--
-- users.birthday_filter_mode is one of all/include/exclude. 'all' is exactly
-- today's behaviour, so every existing user keeps it with no backfill.
--
-- circles.birthday_filter marks a circle as one of the filter's selected
-- circles; the mode says whether the selection is included or excluded. The
-- flag lives on the circle (rather than in a join table) so it is deleted with
-- the circle, travels with the circle in the account bundle, and needs no
-- extra cascade. No contact data is rewritten.
ALTER TABLE users ADD COLUMN birthday_filter_mode TEXT NOT NULL DEFAULT 'all' CHECK (birthday_filter_mode IN ('all', 'include', 'exclude'));
ALTER TABLE circles ADD COLUMN birthday_filter BOOLEAN NOT NULL DEFAULT 0;
