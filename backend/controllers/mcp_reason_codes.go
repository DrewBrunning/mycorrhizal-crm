package controllers

import (
	apperrors "mycorrhizal/errors"
)

// mcpRecordedReasonCodes is the closed set of reason codes the MCP call
// recorder can store in mcp_tool_calls.reason_code (issue #3742). It has two
// parts:
//
//   - the MCP-local classification codes from mcp_call_recorder.go plus the
//     write-scope refusal MCPReasonScope;
//   - the apperrors reason codes that the served MCP write tools can pass
//     through mcpToolErrorFromApp (validation, conditional writes, contact UID,
//     note/activity rules, per-user quotas and idempotency).
//
// Both clients mirror this set in their assistant-activity reason maps and all
// five locales carry a translation for every code.
// backend/internal/compatci's TestMCPRecordedReasonCodesAreMappedByClients
// fails when a client or locale falls behind, and
// TestMCPRecordedReasonCodesCoverToolPaths keeps this list in step with the
// codes the backend can record.
var mcpRecordedReasonCodes = []string{
	MCPReasonInvalidArguments,
	MCPReasonUnknownTool,
	MCPReasonNotServed,
	MCPReasonNotFound,
	MCPReasonToolError,
	MCPReasonInternal,
	MCPReasonCancelled,
	MCPReasonDeadline,
	MCPReasonScope,

	string(apperrors.ReasonValidationRequestFailed),
	string(apperrors.ReasonCommonPreconditionFailed),
	string(apperrors.ReasonContactUIDImmutable),
	string(apperrors.ReasonNoteRequiresContentOrImage),
	string(apperrors.ReasonActivityEndBeforeStart),
	string(apperrors.ReasonAccountResourceQuotaReached),
	string(apperrors.ReasonCommonIdempotencyKeyTooLong),
	string(apperrors.ReasonCommonIdempotencyKeyReused),
	string(apperrors.ReasonCommonRequestInProgress),
	string(apperrors.ReasonCommonRequestResultUnavailable),
	string(apperrors.ReasonCommonRequestBodyUnreadable),
}

// MCPRecordedReasonCodes returns a copy of the reason codes the MCP call
// recorder can store. Clients and contract tests read it as the source of
// truth.
func MCPRecordedReasonCodes() []string {
	out := make([]string, len(mcpRecordedReasonCodes))
	copy(out, mcpRecordedReasonCodes)
	return out
}
