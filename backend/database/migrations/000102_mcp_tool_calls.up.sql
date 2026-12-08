-- Issue #3351 (ADR 0047 section 5): MCP call history.
--
-- One row per MCP tool invocation -- reads, writes, refusals, invalid input,
-- errors and interrupted calls alike. It is the owner's "what did my assistant
-- do" record, separate from the domain audit log.
--
-- Masking is by allow-list BEFORE storage (controllers/mcp_call_recorder.go):
-- params/response hold ids, counts, limits, date ranges, the search query and
-- changed field NAMES only -- never a token, header, sensitive value, free text
-- or full body. Both columns are additionally encrypted at rest (the
-- "encrypted" serializer, atrest.EncryptedColumns) and size-capped, with the
-- *_truncated flags recording when the cap applied.
--
-- It is an operational audit trail with a retention window (MCP_CALL_RETENTION_DAYS,
-- default 90): hard-deleted by the purge job and with the account, never
-- soft-deleted. api_token_id deliberately has no foreign key so revoking or
-- deleting a token keeps the history of what it did.
CREATE TABLE mcp_tool_calls (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    user_id INTEGER NOT NULL,
    api_token_id INTEGER,
    credential_kind TEXT NOT NULL CHECK (credential_kind IN ('api_token', 'session')),
    tool TEXT NOT NULL,
    operation TEXT NOT NULL DEFAULT '',
    result TEXT NOT NULL CHECK (result IN ('succeeded', 'refused', 'invalid', 'error', 'interrupted')),
    reason_code TEXT NOT NULL DEFAULT '',
    duration_ms INTEGER NOT NULL DEFAULT 0,
    request_id TEXT,
    params TEXT NOT NULL DEFAULT '',
    response TEXT NOT NULL DEFAULT '',
    params_truncated INTEGER NOT NULL DEFAULT 0,
    response_truncated INTEGER NOT NULL DEFAULT 0,
    created_at DATETIME NOT NULL,
    FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
);

CREATE INDEX idx_mcp_tool_calls_user_created ON mcp_tool_calls (user_id, created_at DESC, id DESC);
CREATE INDEX idx_mcp_tool_calls_tool ON mcp_tool_calls (tool);
CREATE INDEX idx_mcp_tool_calls_created_at ON mcp_tool_calls (created_at);
