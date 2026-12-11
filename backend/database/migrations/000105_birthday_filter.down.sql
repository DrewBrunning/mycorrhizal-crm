-- Birthday filter by circle (issue #3441) -- rollback. Dropping the columns
-- reverts every user to 'all', so upcoming birthdays widen to every contact
-- with a birthday again. No contact data is touched.
ALTER TABLE circles DROP COLUMN birthday_filter;
ALTER TABLE users DROP COLUMN birthday_filter_mode;
