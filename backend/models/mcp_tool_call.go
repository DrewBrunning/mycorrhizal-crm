package models

import "time"

// MCP call history (issue #3351, ADR 0047 section 5). One row per MCP tool
// invocation. Params and Response are allow-list-masked summaries (never a
// token, header, sensitive value, free text or full body), capped in size and
// encrypted at rest. Rows are hard-deleted by the retention purge and with the
// account.

// MCP call credential kinds.
const (
	MCPCredentialAPIToken = "api_token"
	MCPCredentialSession  = "session"
)

// MCP call results.
const (
	MCPCallSucceeded   = "succeeded"
	MCPCallRefused     = "refused"
	MCPCallInvalid     = "invalid"
	MCPCallError       = "error"
	MCPCallInterrupted = "interrupted"
)

// MCPToolCallResults lists every valid MCPToolCall.Result.
var MCPToolCallResults = []string{MCPCallSucceeded, MCPCallRefused, MCPCallInvalid, MCPCallError, MCPCallInterrupted}

// MCPToolCall is one recorded MCP tool invocation.
type MCPToolCall struct {
	ID             uint    `gorm:"primaryKey" json:"id"`
	UserID         uint    `gorm:"not null" json:"-"`
	APITokenID     *uint   `gorm:"column:api_token_id" json:"api_token_id"`
	CredentialKind string  `gorm:"not null" json:"credential_kind"`
	Tool           string  `gorm:"not null" json:"tool"`
	Operation      string  `gorm:"not null" json:"operation"`
	Result         string  `gorm:"not null" json:"result"`
	ReasonCode     string  `gorm:"not null" json:"reason_code"`
	DurationMS     int64   `gorm:"column:duration_ms;not null" json:"duration_ms"`
	RequestID      *string `gorm:"column:request_id" json:"request_id"`
	// Params and Response are masked JSON summaries, encrypted at rest.
	Params            string    `gorm:"type:text;not null;serializer:encrypted" json:"-"`
	Response          string    `gorm:"type:text;not null;serializer:encrypted" json:"-"`
	ParamsTruncated   bool      `gorm:"column:params_truncated;not null" json:"params_truncated"`
	ResponseTruncated bool      `gorm:"column:response_truncated;not null" json:"response_truncated"`
	CreatedAt         time.Time `gorm:"not null" json:"created_at"`
}

// TableName pins the migrated table name.
func (MCPToolCall) TableName() string { return "mcp_tool_calls" }
