-- Session/device-grant link (issue #4021) -- rollback. Drops only the link;
-- sessions and grants are kept.
ALTER TABLE sessions DROP COLUMN device_grant_id;
