-- Issue #3308: only an open-ended relationship blocks a second one.
--
-- Migration 000055 (issue #928) made (user_id, source_id, target_id, type)
-- unique so a double-clicked or replayed create could not store the same fact
-- twice. That key has no notion of time, so it also refuses a legitimate
-- second period: a remarriage to the same person, a return to the same
-- employer, or a rekindled friendship after a break. Monica v6 resolves the
-- same tension by refusing only a *current* duplicate (monicahq/monica#8052,
-- #8056); an ended link does not count.
--
-- The replacement is a partial unique index scoped to open-ended rows. An edge
-- with any recorded end date belongs to an earlier period and no longer blocks
-- a new one; two open-ended rows with the same tuple still collide, so the
-- double-submit guard is intact. SQLite partial-index predicates must be
-- deterministic, so this cannot say "end_date is in the past"; the
-- application gate (relationshipEdgeDuplicate) additionally treats a future
-- end date as still current.
--
-- Existing databases cannot hold two open-ended rows for one tuple (000055
-- forbade every duplicate), so the new index builds without a cleanup pass.

DROP INDEX IF EXISTS idx_relationship_edges_natural_key;

CREATE UNIQUE INDEX IF NOT EXISTS idx_relationship_edges_current_key
    ON relationship_edges(user_id, source_id, target_id, type)
    WHERE end_date IS NULL;
