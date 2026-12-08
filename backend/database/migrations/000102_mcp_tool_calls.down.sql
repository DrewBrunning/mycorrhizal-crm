-- Reverse 000101. Drops only the MCP call history (an audit trail with a
-- retention window); no domain data is touched.
DROP INDEX IF EXISTS idx_mcp_tool_calls_created_at;
DROP INDEX IF EXISTS idx_mcp_tool_calls_tool;
DROP INDEX IF EXISTS idx_mcp_tool_calls_user_created;
DROP TABLE IF EXISTS mcp_tool_calls;
