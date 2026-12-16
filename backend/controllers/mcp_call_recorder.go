package controllers

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"reflect"
	"regexp"
	"sort"
	"strings"
	"sync"

	"mycorrhizal/internal/clock"
	"mycorrhizal/logger"
	"mycorrhizal/models"

	"github.com/modelcontextprotocol/go-sdk/jsonrpc"
	"github.com/modelcontextprotocol/go-sdk/mcp"
	"gorm.io/gorm"
)

// MCP call history recorder (issue #3351, ADR 0047 section 5).
//
// The recorder is a receiving middleware on the per-request MCP server, so
// EVERY tools/call produces exactly one mcp_tool_calls row whichever way it
// ends: a result, a refusal, input the SDK rejected before the tool ran, an
// unknown or unserved tool, an internal error, or a cancelled request. It
// lives outside the individual tools so a new (write) tool cannot forget it.
//
// # What a tool author does
//
//   - Tag the tool's input fields with `audit:"..."` to say how a value may be
//     stored (see mcpAuditClass). An UNTAGGED field is recorded by NAME only,
//     never by value -- that is exactly the "changed field names, never the
//     values" rule for writes, so a write tool's record/body fields need no
//     tag at all.
//   - Return failures as mcpRefusedf / mcpInvalidf / mcpFailedf (or plain
//     mcpErrorf, recorded as an error) so the history carries the right
//     result and reason code. The error MESSAGE is never stored.
//
// # Masking
//
// Masking is by allow-list, applied before storage (never at render time).
// Stored: ids, counts, limits/offsets, dates, boolean flags, the search query,
// and field names. Never stored: tokens, headers, passwords, private/secret
// values, note/activity/contact free text, attachment bytes, response bodies
// or a full contact record. Argument keys the tool does not declare are
// counted, not named (an attacker-chosen key name is free text). The summary
// strings are capped; the *_truncated flags record when a cap applied. The
// params/response columns are additionally encrypted at rest.

// mcpCaller identifies who made the calls on one MCP request.
type mcpCaller struct {
	UserID    uint
	TokenID   *uint
	Kind      string // models.MCPCredentialAPIToken or MCPCredentialSession
	RequestID string
	// HasScope reports whether the credential holds a scope; nil for a
	// session credential (which, like REST, is not scope-limited).
	HasScope func(scope string) bool
}

// Summary caps. Chosen so a worst-case row stays a few KiB.
const (
	mcpParamsCapBytes   = 2048
	mcpResponseCapBytes = 4096
	mcpQueryCapRunes    = 256
	mcpNamesCap         = 64
)

// MCP-local reason codes recorded in mcp_tool_calls.reason_code. They are not
// apperrors reason codes: a read tool has no REST error envelope, and these
// are stable machine values, never prose.
const (
	MCPReasonInvalidArguments = "invalid_arguments"
	MCPReasonUnknownTool      = "unknown_tool"
	MCPReasonNotServed        = "not_served"
	MCPReasonNotFound         = "not_found"
	MCPReasonToolError        = "tool_error"
	MCPReasonInternal         = "internal_error"
	MCPReasonCancelled        = "cancelled"
	MCPReasonDeadline         = "deadline_exceeded"
)

// mcpUnknownTool is stored in place of a tool name the registry does not know:
// the name came from the caller and could be anything.
const mcpUnknownTool = "(unknown)"

// mcpAuditClass is the value of an input field's `audit` struct tag.
type mcpAuditClass string

const (
	// mcpAuditID: an entity id (positive integer or UUID).
	mcpAuditID mcpAuditClass = "id"
	// mcpAuditCount: a count, limit or offset (integer).
	mcpAuditCount mcpAuditClass = "count"
	// mcpAuditDate: an ISO-8601 date or timestamp.
	mcpAuditDate mcpAuditClass = "date"
	// mcpAuditFlag: a boolean.
	mcpAuditFlag mcpAuditClass = "flag"
	// mcpAuditQuery: the search query (capped; the column is encrypted).
	mcpAuditQuery mcpAuditClass = "query"
)

var (
	mcpUUIDPattern = regexp.MustCompile(`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$`)
	mcpIntPattern  = regexp.MustCompile(`^[0-9]{1,12}$`)
	mcpDatePattern = regexp.MustCompile(`^[0-9]{4}-[0-9]{2}-[0-9]{2}([T ][0-9:.]{1,20}(Z|[+-][0-9]{2}:[0-9]{2})?)?$`)
)

// mcpMasked is a capped, masked summary ready to store.
type mcpMasked struct {
	Text      string
	Truncated bool
}

// mcpFieldAudit describes one declared input field.
type mcpFieldAudit struct {
	class mcpAuditClass // "" = record the name only
}

// mcpDeclaredFields returns json-name -> audit info for the spec's input
// struct, flattening embedded structs the way encoding/json does.
func mcpDeclaredFields(t reflect.Type) map[string]mcpFieldAudit {
	out := map[string]mcpFieldAudit{}
	var walk func(t reflect.Type)
	walk = func(t reflect.Type) {
		for t.Kind() == reflect.Pointer {
			t = t.Elem()
		}
		if t.Kind() != reflect.Struct {
			return
		}
		for i := 0; i < t.NumField(); i++ {
			f := t.Field(i)
			tag := f.Tag.Get("json")
			name, _, _ := strings.Cut(tag, ",")
			if tag == "-" {
				continue
			}
			if f.Anonymous && name == "" {
				walk(f.Type)
				continue
			}
			if !f.IsExported() {
				continue
			}
			if name == "" {
				name = f.Name
			}
			out[name] = mcpFieldAudit{class: mcpAuditClass(f.Tag.Get("audit"))}
		}
	}
	walk(t)
	return out
}

// maskMCPParams reduces raw tool arguments to the allow-listed summary.
func maskMCPParams(spec *ToolSpec, raw json.RawMessage) mcpMasked {
	summary := map[string]any{}
	truncated := false

	var args map[string]json.RawMessage
	if len(raw) > 0 {
		if err := json.Unmarshal(raw, &args); err != nil {
			return mcpMasked{Text: `{"unparseable":true}`}
		}
	}
	if spec == nil {
		if len(args) > 0 {
			summary["unknown_fields"] = len(args)
		}
		return finishMasked(summary, mcpParamsCapBytes, false)
	}

	declared := mcpDeclaredFields(spec.Input)
	var names []string
	unknown := 0
	keys := make([]string, 0, len(args))
	for k := range args {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	for _, key := range keys {
		field, ok := declared[key]
		if !ok {
			unknown++
			continue
		}
		val := args[key]
		switch field.class {
		case mcpAuditID:
			if v, ok := maskID(val); ok {
				summary[key] = v
			}
		case mcpAuditCount:
			var n int64
			if json.Unmarshal(val, &n) == nil {
				summary[key] = n
			}
		case mcpAuditDate:
			var s string
			if json.Unmarshal(val, &s) == nil && len(s) <= 40 && mcpDatePattern.MatchString(s) {
				summary[key] = s
			}
		case mcpAuditFlag:
			var b bool
			if json.Unmarshal(val, &b) == nil {
				summary[key] = b
			}
		case mcpAuditQuery:
			var s string
			if json.Unmarshal(val, &s) == nil {
				if r := []rune(s); len(r) > mcpQueryCapRunes {
					s = string(r[:mcpQueryCapRunes])
					truncated = true
				}
				summary[key] = s
			}
		default:
			// Untagged: the name only (changed-field names for a write).
			names = append(names, key)
		}
	}
	if len(names) > mcpNamesCap {
		names = names[:mcpNamesCap]
		truncated = true
	}
	if len(names) > 0 {
		summary["fields"] = names
	}
	if unknown > 0 {
		summary["unknown_fields"] = unknown
	}
	return finishMasked(summary, mcpParamsCapBytes, truncated)
}

func maskID(raw json.RawMessage) (any, bool) {
	var n int64
	if json.Unmarshal(raw, &n) == nil && n >= 0 {
		return n, true
	}
	var s string
	if json.Unmarshal(raw, &s) == nil && (mcpIntPattern.MatchString(s) || mcpUUIDPattern.MatchString(s)) {
		return s, true
	}
	return nil, false
}

// finishMasked serialises a summary, dropping it to a marker if it still
// exceeds the cap (the field-level caps make that a safety net).
func finishMasked(summary map[string]any, capBytes int, truncated bool) mcpMasked {
	b, err := json.Marshal(summary)
	if err != nil || len(b) > capBytes {
		return mcpMasked{Text: `{"truncated":true}`, Truncated: true}
	}
	return mcpMasked{Text: string(b), Truncated: truncated}
}

// mcpResponseCountKeys are the numeric top-level result fields that are safe
// to keep (paging metadata).
var mcpResponseCountKeys = map[string]bool{"total": true, "limit": true, "offset": true, "count": true}

// maskMCPResponse reduces a tool's output to: the top-level key names (the
// fields returned), the length of each top-level list, paging counts, and the
// id of the entity returned. Values are never kept.
func maskMCPResponse(out any) mcpMasked {
	summary := map[string]any{}
	raw, err := json.Marshal(out)
	if err != nil {
		return mcpMasked{Text: "{}"}
	}
	var obj map[string]json.RawMessage
	if json.Unmarshal(raw, &obj) != nil {
		return mcpMasked{Text: "{}"}
	}
	keys := make([]string, 0, len(obj))
	for k := range obj {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	truncated := false
	if len(keys) > mcpNamesCap {
		keys = keys[:mcpNamesCap]
		truncated = true
	}
	counts := map[string]int{}
	for _, k := range keys {
		v := obj[k]
		trimmed := strings.TrimSpace(string(v))
		switch {
		case strings.HasPrefix(trimmed, "["):
			var arr []json.RawMessage
			if json.Unmarshal(v, &arr) == nil {
				counts[k] = len(arr)
			}
		case mcpResponseCountKeys[k]:
			var n int64
			if json.Unmarshal(v, &n) == nil {
				summary[k] = n
			}
		case k == "id":
			if id, ok := maskID(v); ok {
				summary["id"] = id
			}
		case k == "contact_id":
			// A null contact_id (an unassigned note) records nothing.
			if id, ok := maskID(v); ok && trimmed != "null" {
				summary["contact_id"] = id
			}
		case k == "contact" && strings.HasPrefix(trimmed, "{"):
			var inner struct {
				ID json.RawMessage `json:"id"`
			}
			if json.Unmarshal(v, &inner) == nil && inner.ID != nil {
				if id, ok := maskID(inner.ID); ok {
					summary["contact_id"] = id
				}
			}
		}
	}
	summary["keys"] = keys
	if len(counts) > 0 {
		summary["counts"] = counts
	}
	return finishMasked(summary, mcpResponseCapBytes, truncated)
}

// MCPToolError classification. A failure carries the history result and a
// stable reason code; the message stays out of the history.

func mcpRefusedf(reason, format string, args ...any) *MCPToolError {
	return &MCPToolError{Message: fmt.Sprintf(format, args...), Result: models.MCPCallRefused, Reason: reason}
}

func mcpInvalidf(format string, args ...any) *MCPToolError {
	return &MCPToolError{Message: fmt.Sprintf(format, args...), Result: models.MCPCallInvalid, Reason: MCPReasonInvalidArguments}
}

// mcpCallState carries one call's outcome from the tool wrapper to the
// middleware.
type mcpCallState struct {
	mu   sync.Mutex
	out  any
	terr *MCPToolError
	ran  bool
}

type mcpCallStateKey struct{}

// mcpNoteToolOutcome is the registry's hook: ToolSpec.register calls it with
// what Invoke returned so the middleware can classify and summarise the call.
func mcpNoteToolOutcome(ctx context.Context, out any, terr *MCPToolError) {
	st, _ := ctx.Value(mcpCallStateKey{}).(*mcpCallState)
	if st == nil {
		return
	}
	st.mu.Lock()
	st.out, st.terr, st.ran = out, terr, true
	st.mu.Unlock()
}

// mcpClassify maps how a call ended to (result, reason).
func mcpClassify(ctx context.Context, spec *ToolSpec, res mcp.Result, err error, st *mcpCallState) (string, string) {
	toolResult, _ := res.(*mcp.CallToolResult)
	switch {
	case errors.Is(err, context.DeadlineExceeded) || errors.Is(ctx.Err(), context.DeadlineExceeded):
		return models.MCPCallInterrupted, MCPReasonDeadline
	case errors.Is(err, context.Canceled) || ctx.Err() != nil:
		return models.MCPCallInterrupted, MCPReasonCancelled
	case err != nil:
		var wire *jsonrpc.Error
		if errors.As(err, &wire) && wire.Code == jsonrpc.CodeInvalidParams {
			if spec == nil {
				return models.MCPCallInvalid, MCPReasonUnknownTool
			}
			return models.MCPCallInvalid, MCPReasonInvalidArguments
		}
		return models.MCPCallError, MCPReasonInternal
	case toolResult != nil && toolResult.IsError:
		st.mu.Lock()
		terr, ran := st.terr, st.ran
		st.mu.Unlock()
		switch {
		case !ran:
			// The SDK rejected the arguments against the tool's schema before
			// the tool ran.
			return models.MCPCallInvalid, MCPReasonInvalidArguments
		case terr == nil: // # pragma: no cover — the wrapper only reports IsError with a non-nil terr
			return models.MCPCallError, MCPReasonToolError
		case errors.Is(terr, errMCPToolNotServed):
			return models.MCPCallRefused, MCPReasonNotServed
		}
		result, reason := terr.Result, terr.Reason
		if result == "" {
			result = models.MCPCallError
		}
		if reason == "" {
			reason = MCPReasonToolError
		}
		return result, reason
	}
	return models.MCPCallSucceeded, ""
}

// mcpCallRecorder returns the receiving middleware that records every
// tools/call. A failure to write the history row is logged and never fails or
// alters the tool call.
func mcpCallRecorder(db *gorm.DB, caller mcpCaller, specs []ToolSpec, clk clock.Clock) mcp.Middleware {
	byName := make(map[string]*ToolSpec, len(specs))
	for i := range specs {
		byName[specs[i].Name] = &specs[i]
	}
	return func(next mcp.MethodHandler) mcp.MethodHandler {
		return func(ctx context.Context, method string, req mcp.Request) (mcp.Result, error) {
			call, ok := req.(*mcp.CallToolRequest)
			if method != "tools/call" || !ok || call.Params == nil {
				return next(ctx, method, req)
			}
			st := &mcpCallState{}
			ctx = context.WithValue(ctx, mcpCallStateKey{}, st)
			start := clk.Now()
			res, err := next(ctx, method, req)
			finished := clk.Now()

			spec := byName[call.Params.Name]
			row := models.MCPToolCall{
				UserID:         caller.UserID,
				APITokenID:     caller.TokenID,
				CredentialKind: caller.Kind,
				Tool:           mcpUnknownTool,
				DurationMS:     finished.Sub(start).Milliseconds(),
				CreatedAt:      finished.UTC(),
			}
			if spec != nil {
				row.Tool = spec.Name
				ids := make([]string, 0, len(spec.Operations))
				for _, op := range spec.Operations {
					ids = append(ids, op.ID)
				}
				row.Operation = strings.Join(ids, ",")
			}
			if caller.RequestID != "" {
				id := caller.RequestID
				row.RequestID = &id
			}
			row.Result, row.ReasonCode = mcpClassify(ctx, spec, res, err, st)

			params := maskMCPParams(spec, call.Params.Arguments)
			row.Params, row.ParamsTruncated = params.Text, params.Truncated
			if row.Result == models.MCPCallSucceeded {
				st.mu.Lock()
				out := st.out
				st.mu.Unlock()
				resp := maskMCPResponse(out)
				row.Response, row.ResponseTruncated = resp.Text, resp.Truncated
			}

			// A cancelled request must still leave its row.
			if dbErr := db.WithContext(context.WithoutCancel(ctx)).Create(&row).Error; dbErr != nil {
				logger.Ctx(ctx).Error().Err(dbErr).
					Str(logger.FieldComponent, "mcp").
					Str("tool", row.Tool).
					Msg("failed to record MCP tool call")
			}
			return res, err
		}
	}
}
