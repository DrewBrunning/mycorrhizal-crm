-- Rollback of 000098 (issue #3308).
--
-- The down migration restores the pre-up schema exactly. It deliberately
-- refuses to run on a database that has used the feature: an ended period plus
-- a current one for the same tuple are two legitimate rows now, and 000055's
-- full-tuple unique index cannot be built over them. Silently deleting one of
-- those periods to make the rollback succeed would be data loss, so the
-- CREATE UNIQUE INDEX fails and the operator must resolve the duplicates
-- first. On a database with no such pair the DROP+CREATE is a clean inverse.

DROP INDEX IF EXISTS idx_relationship_edges_current_key;

CREATE UNIQUE INDEX IF NOT EXISTS idx_relationship_edges_natural_key
    ON relationship_edges(user_id, source_id, target_id, type);
