-- Issue #3451: a terminal sync failure can carry parameters for its message
-- (the "redirected" reason carries the URL the server moved the collection to).
-- JSON object text, '' when there are none. Derived diagnostic state like
-- terminal_reason itself: the next sync run rewrites it.
ALTER TABLE contact_subscriptions ADD COLUMN terminal_reason_params TEXT NOT NULL DEFAULT '';
ALTER TABLE calendar_subscriptions ADD COLUMN terminal_reason_params TEXT NOT NULL DEFAULT '';
