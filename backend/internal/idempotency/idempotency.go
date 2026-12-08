// Package idempotency is the shared claim/replay/settle service behind both the
// HTTP Idempotency-Key middleware and the MCP write tools (issue #3349, ADR
// 0047 §3, ADR 0010). It is a leaf package (models/errors/logger only) so
// middleware can import it; services cannot be, since services imports
// middleware.
package idempotency

import (
	"bytes"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"time"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/logger"
	"mycorrhizal/models"

	"gorm.io/gorm"
	"gorm.io/gorm/clause"
)

// The HTTP
// middleware (middleware/idempotency.go, Idempotency-Key on a POST) and the MCP
// write tools (idempotency_key on a create) claim, replay and settle keys
// through these functions, so both surfaces apply one set of semantics over
// the same idempotency_keys table, keyed by (user_id, key):
//
//   - same key + same fingerprint, completed  -> replay the stored result
//   - same key + different fingerprint        -> 422 IDEMPOTENCY_KEY_REUSED
//   - same key, claim still pending           -> 409 IDEMPOTENCY_IN_PROGRESS
//   - completed with nothing stored, or a pending claim older than
//     PendingTimeout (terminal-unreplayable, issue #995)
//     -> 409 IDEMPOTENCY_RESULT_UNAVAILABLE, never a re-run
//   - only a successful write is stored; a refusal/validation/domain error
//     Releases the claim so a corrected retry is allowed.

const (
	// KeyMaxLen bounds the client-supplied token.
	KeyMaxLen = 255
	// MaxCachedBytes caps a stored result; a larger success is
	// marked terminal-unreplayable instead of cached.
	MaxCachedBytes = 256 << 10
	// PendingTimeout bounds how long a claimed-but-unfinished key
	// may be reported as "in progress" (see the middleware for the derivation).
	PendingTimeout = 10 * time.Minute

	// MCPMethod is the Method recorded on an MCP-claimed key.
	MCPMethod = "MCP"
)

// KeyTooLong returns the 400 for an over-long key, or nil.
func KeyTooLong(key string) *apperrors.AppError {
	if len(key) <= KeyMaxLen {
		return nil
	}
	return apperrors.ErrInvalidInput("Idempotency-Key", "must be at most 255 characters").
		WithReason(apperrors.ReasonCommonIdempotencyKeyTooLong, map[string]any{"max": KeyMaxLen})
}

// FingerprintRequest hashes the parts of a request that must match for a
// replay to be the right answer: method, the concrete request target (path and
// query — never the route template) and the raw body.
func FingerprintRequest(method, path string, body []byte) string {
	h := sha256.New()
	h.Write([]byte(method))
	h.Write([]byte{'\n'})
	h.Write([]byte(path))
	h.Write([]byte{'\n'})
	h.Write(body)
	return hex.EncodeToString(h.Sum(nil))
}

// FingerprintToolCall is the MCP fingerprint: tool name plus the canonical form
// of its input (object keys sorted, insignificant whitespace removed, numbers
// kept verbatim) with the top-level idempotency_key field removed, so a retry
// that differs only in key order or spacing still replays while a different
// input is IDEMPOTENCY_KEY_REUSED. input must be a JSON object (or empty).
func FingerprintToolCall(tool string, input []byte) (string, error) {
	canon, err := canonicalToolInput(input)
	if err != nil {
		return "", err
	}
	return FingerprintRequest(MCPMethod, tool, canon), nil
}

func canonicalToolInput(input []byte) ([]byte, error) {
	if len(bytes.TrimSpace(input)) == 0 {
		return []byte("{}"), nil
	}
	dec := json.NewDecoder(bytes.NewReader(input))
	dec.UseNumber()
	var obj map[string]any
	if err := dec.Decode(&obj); err != nil {
		return nil, err
	}
	delete(obj, "idempotency_key")
	return json.Marshal(obj) // map keys are emitted sorted
}

// Request identifies one keyed write.
type Request struct {
	UserID      uint
	Key         string
	Method      string
	Path        string // request target for REST; the tool name for MCP
	Fingerprint string
}

// Replay is a stored result to return verbatim.
type Replay struct {
	Status int
	Body   string
}

// Claim is the right to run a keyed write once. Settle it with
// Complete (success) or Release (anything else).
type Claim struct {
	id uint
}

// ClaimKey claims (user, key) with an INSERT ... ON CONFLICT DO
// NOTHING (idx_idempotency_keys_user_key makes this race-safe). Exactly one
// result is non-nil: a claim (run the write), a replay (return it), or the
// error to answer (422/409/500).
func ClaimKey(db *gorm.DB, now time.Time, req Request) (*Claim, *Replay, *apperrors.AppError) {
	now = now.UTC()
	row := models.IdempotencyKey{
		UserID:             req.UserID,
		Key:                req.Key,
		Method:             req.Method,
		Path:               req.Path,
		RequestFingerprint: req.Fingerprint,
		State:              models.IdempotencyStatePending,
		CreatedAt:          now,
		UpdatedAt:          now,
	}
	claim := db.Clauses(clause.OnConflict{DoNothing: true}).Create(&row)
	if claim.Error != nil {
		return nil, nil, apperrors.ErrDatabase("Failed to record idempotency key").WithError(claim.Error)
	}
	if claim.RowsAffected != 0 {
		return &Claim{id: row.ID}, nil, nil
	}

	// Someone else claimed this key first (an earlier attempt, or a concurrent
	// retry). Serve from the stored outcome.
	var existing models.IdempotencyKey
	if err := db.Where("user_id = ? AND idempotency_key = ?", req.UserID, req.Key).First(&existing).Error; err != nil {
		return nil, nil, apperrors.ErrDatabase("Failed to load idempotency key").WithError(err)
	}
	if existing.RequestFingerprint != req.Fingerprint {
		return nil, nil, apperrors.ErrIdempotencyKeyReused()
	}
	if existing.State != models.IdempotencyStateCompleted {
		// A pending row is "still being processed" only while it can plausibly
		// be in flight. Past PendingTimeout it lost its response
		// store (or the process died after claiming); the write may already
		// have committed, so it is terminal — never a re-run (issue #995).
		if existing.State == models.IdempotencyStatePending &&
			now.Sub(existing.CreatedAt) <= PendingTimeout {
			return nil, nil, apperrors.ErrIdempotencyInProgress()
		}
		return nil, nil, apperrors.ErrIdempotencyResultUnavailable()
	}
	if existing.ResponseStatus == 0 {
		// Completed with no stored result: terminal-but-unreplayable.
		return nil, nil, apperrors.ErrIdempotencyResultUnavailable()
	}
	return nil, &Replay{Status: existing.ResponseStatus, Body: existing.ResponseBody}, nil
}

// Complete stores the successful result for replay. A body over
// MaxCachedBytes, or a failed store, leaves the key
// terminal-but-unreplayable rather than releasing it: the write committed, so
// a retry must not re-run it.
func (c *Claim) Complete(db *gorm.DB, now time.Time, status int, body string) {
	if len(body) > MaxCachedBytes {
		logger.Warn().Int("bytes", len(body)).
			Msg("idempotency: response too large to cache; marking key terminal")
		c.markTerminal(db, now)
		return
	}
	upd := db.Model(&models.IdempotencyKey{}).
		Where("id = ?", c.id).
		Updates(map[string]any{
			"state":           models.IdempotencyStateCompleted,
			"response_status": status,
			"response_body":   body,
			"updated_at":      now.UTC(),
		})
	if upd.Error != nil {
		logger.Error().Err(upd.Error).Msg("idempotency: failed to store response for replay")
		c.markTerminal(db, now)
	}
}

// markTerminal flips the claim to state=completed with response_status=0 and
// no body (issue #995). It is a raw UPDATE so it repairs the row even when the
// failure was in the GORM store path; `response_status = 0` means it can never
// clobber a result the primary store actually wrote.
func (c *Claim) markTerminal(db *gorm.DB, now time.Time) {
	res := db.Exec(
		"UPDATE idempotency_keys SET state = ?, response_status = 0, response_body = '', updated_at = ? WHERE id = ? AND response_status = 0",
		models.IdempotencyStateCompleted, now.UTC(), c.id)
	if res.Error != nil {
		logger.Error().Err(res.Error).Msg("idempotency: failed to mark key terminal after response-store failure")
	}
}

// Release drops the pending claim so a corrected retry re-runs the write
// rather than replaying a failure or sticking as "in progress".
func (c *Claim) Release(db *gorm.DB) {
	if err := db.Where("id = ?", c.id).Delete(&models.IdempotencyKey{}).Error; err != nil {
		logger.Error().Err(err).Msg("idempotency: failed to drop pending row after non-2xx")
	}
}

// RunToolCall runs fn at most once per (user, key) for an MCP write tool.
// fn returns the tool result JSON on success or the error to surface. It
// returns the result (stored or fresh), whether it was a replay, and the error
// to answer; a returned error never leaves a pending claim behind (except the
// documented terminal-unreplayable case after a committed write).
func RunToolCall(db *gorm.DB, now func() time.Time, userID uint, key, tool string, input []byte, fn func() (string, error)) (result string, replayed bool, err error) {
	if tooLong := KeyTooLong(key); tooLong != nil {
		return "", false, tooLong
	}
	fp, ferr := FingerprintToolCall(tool, input)
	if ferr != nil {
		return "", false, apperrors.ErrValidation("tool input must be a JSON object").WithReason(apperrors.ReasonCommonRequestBodyUnreadable, nil)
	}
	claim, replay, cerr := ClaimKey(db, now(), Request{
		UserID: userID, Key: key, Method: MCPMethod, Path: tool, Fingerprint: fp,
	})
	if cerr != nil {
		return "", false, cerr
	}
	if replay != nil {
		return replay.Body, true, nil
	}
	out, runErr := fn()
	if runErr != nil {
		claim.Release(db)
		return "", false, runErr
	}
	claim.Complete(db, now(), 200, out)
	return out, false, nil
}
