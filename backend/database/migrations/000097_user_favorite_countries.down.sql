-- Rollback of 000097. Dropping the column loses only the picker's favourites;
-- no address data depends on it.
ALTER TABLE users DROP COLUMN favorite_countries;
