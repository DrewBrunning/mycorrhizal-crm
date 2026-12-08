package services

import (
	"errors"
	"fmt"
	"strconv"
	"strings"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/models"
)

// Shared conditional-write helpers (issue #3349, ADR 0047 §3, ADR 0008).
//
// The REST controllers (If-Match header) and the MCP write tools (if_match
// input field) both enforce optimistic concurrency through these functions, so
// a stale write is refused with the identical 412 PRECONDITION_FAILED shape
// (`expected_revision` + `if_match` details) on either surface.

// IfMatchSatisfied is the pure predicate behind CheckIfMatch: it reports
// whether the raw If-Match value permits a write against a row currently at
// currentRevision. An empty value is "no precondition" and always permits the
// write; "*" permits it (the caller loaded the row, so it exists); otherwise at
// least one comma-separated member must equal the decimal revision. Quotes and
// a weak `W/` prefix are tolerated.
func IfMatchSatisfied(ifMatch string, currentRevision int64) bool {
	ifMatch = strings.TrimSpace(ifMatch)
	if ifMatch == "" {
		return true
	}
	want := strconv.FormatInt(currentRevision, 10)
	for _, tok := range strings.Split(ifMatch, ",") {
		tok = strings.TrimSpace(tok)
		tok = strings.TrimPrefix(tok, "W/")
		tok = strings.Trim(tok, `"`)
		if tok == "*" || tok == want {
			return true
		}
	}
	return false
}

// CheckIfMatch enforces an optional conditional-write precondition against the
// freshly loaded row's current revision. It returns nil when the write may
// proceed (no precondition, or it matches) and the 412 PRECONDITION_FAILED
// error otherwise; the caller must then return without touching the row.
func CheckIfMatch(ifMatch string, currentRevision int64) *apperrors.AppError {
	if IfMatchSatisfied(ifMatch, currentRevision) {
		return nil
	}
	return apperrors.ErrPreconditionFailed("").WithReason(apperrors.ReasonCommonPreconditionFailed, nil).
		WithDetails("expected_revision", currentRevision).
		WithDetails("if_match", ifMatch)
}

// ClassifyRevisionConflict maps an error from a revision-bearing entity's
// Save/Updates (the atomic compare-and-swap in models/revision_cas.go, ADR
// 0018) onto its API error: 404 when the row vanished, 412 when it moved past
// the revision this request loaded. It returns nil for any other error so the
// caller handles it as a database failure.
func ClassifyRevisionConflict(entityName string, err error) *apperrors.AppError {
	var conflict *models.ErrRevisionConflict
	if !errors.As(err, &conflict) {
		return nil
	}
	if conflict.Deleted {
		return apperrors.ErrNotFound(entityName).WithDetails("id", fmt.Sprint(conflict.ID))
	}
	return apperrors.ErrPreconditionFailed("").WithReason(apperrors.ReasonCommonPreconditionFailed, nil).
		WithDetails("expected_revision", conflict.ExpectedRevision).
		WithDetails("reason", "revision changed concurrently")
}
