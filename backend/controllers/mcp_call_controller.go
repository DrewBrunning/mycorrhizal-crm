package controllers

import (
	"encoding/json"
	"errors"
	"net/http"
	"strings"
	"time"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// MCP call history API (issue #3351, ADR 0047 section 5): the owner's own
// assistant activity. Read-only and owner-scoped in the query -- there is no
// admin or cross-account access, and no write or delete route (retention is the
// only deletion path). The masked params/response summaries are only on the
// detail response; the list carries the row metadata.

const (
	mcpCallsDefaultLimit = 25
	mcpCallsMaxLimit     = 100
	mcpCallToolMaxLen    = 64
)

// MCPToolCallItem is one history row in a list response.
type MCPToolCallItem struct {
	ID                uint      `json:"id"`
	APITokenID        *uint     `json:"api_token_id"`
	TokenName         string    `json:"token_name"`
	CredentialKind    string    `json:"credential_kind"`
	Tool              string    `json:"tool"`
	Operation         string    `json:"operation"`
	Result            string    `json:"result"`
	ReasonCode        string    `json:"reason_code"`
	DurationMS        int64     `json:"duration_ms"`
	RequestID         *string   `json:"request_id"`
	ParamsTruncated   bool      `json:"params_truncated"`
	ResponseTruncated bool      `json:"response_truncated"`
	CreatedAt         time.Time `json:"created_at"`
}

// MCPToolCallDetail is a history row plus its masked summaries, decoded into
// JSON objects (never a free-text field).
type MCPToolCallDetail struct {
	MCPToolCallItem
	Params   json.RawMessage `json:"params"`
	Response json.RawMessage `json:"response"`
}

// MCPToolCallList is the paginated list response.
type MCPToolCallList struct {
	Items      []MCPToolCallItem `json:"items"`
	NextCursor string            `json:"next_cursor"`
	Limit      int               `json:"limit"`
}

func mcpCallItem(row models.MCPToolCall, tokenNames map[uint]string) MCPToolCallItem {
	item := MCPToolCallItem{
		ID: row.ID, APITokenID: row.APITokenID, CredentialKind: row.CredentialKind,
		Tool: row.Tool, Operation: row.Operation, Result: row.Result, ReasonCode: row.ReasonCode,
		DurationMS: row.DurationMS, RequestID: row.RequestID,
		ParamsTruncated: row.ParamsTruncated, ResponseTruncated: row.ResponseTruncated,
		CreatedAt: row.CreatedAt,
	}
	if row.APITokenID != nil {
		item.TokenName = tokenNames[*row.APITokenID]
	}
	return item
}

// mcpCallTokenNames resolves token names for the page, owner-scoped and
// including revoked or deleted tokens so history keeps naming what made a call.
func mcpCallTokenNames(db *gorm.DB, userID uint, rows []models.MCPToolCall) (map[uint]string, error) {
	seen := map[uint]bool{}
	var ids []uint
	for _, r := range rows {
		if r.APITokenID != nil && !seen[*r.APITokenID] {
			seen[*r.APITokenID] = true
			ids = append(ids, *r.APITokenID)
		}
	}
	names := map[uint]string{}
	if len(ids) == 0 {
		return names, nil
	}
	var tokens []models.ApiToken
	if err := db.Unscoped().Select("id", "name").Where("user_id = ? AND id IN ?", userID, ids).Find(&tokens).Error; err != nil {
		return nil, err
	}
	for _, t := range tokens {
		names[t.ID] = t.Name
	}
	return names, nil
}

// mcpCallTimeBound parses a since/until value (RFC3339 or YYYY-MM-DD); a bare
// until date is inclusive of that whole day.
func mcpCallTimeBound(field, raw string, endOfDay bool) (time.Time, *apperrors.AppError) {
	if t, err := time.Parse(time.RFC3339, raw); err == nil {
		return t.UTC(), nil
	}
	if t, err := time.Parse("2006-01-02", raw); err == nil {
		if endOfDay {
			t = t.AddDate(0, 0, 1).Add(-time.Nanosecond)
		}
		return t.UTC(), nil
	}
	return time.Time{}, apperrors.ErrInvalidInput(field, "must be an RFC3339 timestamp or YYYY-MM-DD date").
		WithReason(apperrors.ReasonValidationTimestampInvalid, nil)
}

// ListMCPCalls returns the caller's MCP call history, newest first.
//
// Filters: tool (exact name), result, since / until (RFC3339 or YYYY-MM-DD),
// limit (default 25, max 100) and an opaque cursor from the previous page's
// next_cursor (empty on the last page).
func ListMCPCalls(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	query := db.Model(&models.MCPToolCall{}).Where("user_id = ?", userID)

	if tool := strings.TrimSpace(c.Query("tool")); tool != "" {
		if len(tool) > mcpCallToolMaxLen {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("tool", "must be at most 64 characters").WithReason(apperrors.ReasonValidationInvalid, nil))
			return
		}
		query = query.Where("tool = ?", tool)
	}
	if result := c.Query("result"); result != "" {
		valid := false
		for _, r := range models.MCPToolCallResults {
			valid = valid || r == result
		}
		if !valid {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("result", "must be one of: "+strings.Join(models.MCPToolCallResults, ", ")).WithReason(apperrors.ReasonValidationInvalid, nil))
			return
		}
		query = query.Where("result = ?", result)
	}
	if raw := c.Query("since"); raw != "" {
		t, aerr := mcpCallTimeBound("since", raw, false)
		if aerr != nil {
			apperrors.AbortWithError(c, aerr)
			return
		}
		query = query.Where("created_at >= ?", t)
	}
	if raw := c.Query("until"); raw != "" {
		t, aerr := mcpCallTimeBound("until", raw, true)
		if aerr != nil {
			apperrors.AbortWithError(c, aerr)
			return
		}
		query = query.Where("created_at <= ?", t)
	}
	if raw := c.Query("cursor"); raw != "" {
		cursor, err := DecodeCursor(raw)
		var afterID uint
		valid := err == nil
		if valid {
			afterID, valid = parseCursorID(cursor)
		}
		if !valid {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("cursor", "cursor is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
			return
		}
		// Rows are inserted in time order, so id order is history order.
		query = query.Where("id < ?", afterID)
	}

	limit := parsePositiveOrDefault(c.DefaultQuery("limit", "25"), mcpCallsDefaultLimit)
	if limit > mcpCallsMaxLimit {
		limit = mcpCallsMaxLimit
	}

	var rows []models.MCPToolCall
	if err := query.Order("id DESC").Limit(limit + 1).Find(&rows).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to list assistant activity").WithError(err))
		return
	}
	nextCursor := ""
	if len(rows) > limit {
		rows = rows[:limit]
		last := rows[len(rows)-1]
		nextCursor = EncodeCursor(last.CreatedAt, last.ID)
	}
	names, err := mcpCallTokenNames(db, userID, rows)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to list assistant activity").WithError(err))
		return
	}
	items := make([]MCPToolCallItem, 0, len(rows))
	for _, r := range rows {
		items = append(items, mcpCallItem(r, names))
	}
	c.JSON(http.StatusOK, MCPToolCallList{Items: items, NextCursor: nextCursor, Limit: limit})
}

// GetMCPCall returns one of the caller's history rows with its masked
// params/response. Another account's id is a 404, indistinguishable from a
// missing one.
func GetMCPCall(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}
	id, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}
	var row models.MCPToolCall
	if err := db.Where("user_id = ? AND id = ?", userID, id).First(&row).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("MCP call").WithDetails("id", c.Param("id")))
			return
		}
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to load assistant activity").WithError(err))
		return
	}
	names, err := mcpCallTokenNames(db, userID, []models.MCPToolCall{row})
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to load assistant activity").WithError(err))
		return
	}
	c.JSON(http.StatusOK, MCPToolCallDetail{
		MCPToolCallItem: mcpCallItem(row, names),
		Params:          mcpSummaryJSON(row.Params),
		Response:        mcpSummaryJSON(row.Response),
	})
}

// mcpSummaryJSON returns a stored summary as a JSON object ("{}" when empty or
// not valid JSON -- the recorder only writes objects).
func mcpSummaryJSON(stored string) json.RawMessage {
	if stored != "" && json.Valid([]byte(stored)) {
		return json.RawMessage(stored)
	}
	return json.RawMessage("{}")
}
