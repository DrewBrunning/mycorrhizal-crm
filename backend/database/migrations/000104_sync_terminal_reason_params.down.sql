-- Rollback of 000104. The column is derived diagnostic state rebuilt by the
-- next sync run, so dropping it loses nothing durable.
ALTER TABLE calendar_subscriptions DROP COLUMN terminal_reason_params;
ALTER TABLE contact_subscriptions DROP COLUMN terminal_reason_params;
