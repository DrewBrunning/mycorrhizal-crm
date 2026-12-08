package middleware

import (
	"bytes"
	"io"
	"net/http"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/idempotency"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// IdempotencyKeyHeader is the request header a client sets to make a
// non-idempotent POST safe to retry (CON-04, issue #459, ADR 0010).
const IdempotencyKeyHeader = "Idempotency-Key"

// idempotencyReplayedHeader is set on a replayed response so a client (or a
// test) can tell a cached replay from a freshly-executed request.
const idempotencyReplayedHeader = "Idempotency-Replayed"

// maxIdempotencyKeyLen bounds the client-supplied token. 255 is generous for a
// UUID/ULID/random string and keeps the row small.
const maxIdempotencyKeyLen = idempotency.KeyMaxLen

// maxCachedResponseBytes caps what is stored for replay. A create response is a
// few KB; anything larger is not cached (the key is marked
// terminal-but-unreplayable, never re-run) rather than bloating the table.
const maxCachedResponseBytes = idempotency.MaxCachedBytes // 256 KiB

// idempotencyPendingTimeout bounds how long a claimed-but-unfinished key may be
// reported as "in progress". No live request can outlive the HTTP server's
// write timeout, and that timeout is validated to at most 300s
// (config.Config.WriteTimeout), so a pending row older than this cannot still
// be in flight: it is one whose response store never landed. Such a row is
// terminal (the handler's write already committed) and must not be re-run
// (issue #995) — see ErrIdempotencyResultUnavailable.
const idempotencyPendingTimeout = idempotency.PendingTimeout

// IdempotencyMiddleware implements the one CON-04 mechanism: a client-supplied
// Idempotency-Key, the stored outcome of the request that first used it, and a
// verbatim replay of that outcome for every later request with the same
// (user, key). It composes with retries the client never told us about — the
// ambiguous failure where the write committed but the response was lost.
//
// It is inert unless the request is a POST carrying an Idempotency-Key, so it
// is safe to install once on the whole authenticated group: GET/PUT/PATCH/
// DELETE and un-keyed POSTs pass straight through (PUT/DELETE are already
// idempotent; ADR 0010 explains why POST is the only method that needs this).
//
// Flow on a keyed POST:
//   - claim the key with INSERT ... ON CONFLICT DO NOTHING (the unique index
//     idx_idempotency_keys_user_key makes this race-safe)
//   - claimed  -> run the handler, capture the response, store it on 2xx
//     (delete the pending row on non-2xx so a corrected retry is allowed)
//   - not claimed -> look at the existing row:
//   - different request fingerprint -> 422 IDEMPOTENCY_KEY_REUSED
//   - still pending                  -> 409 IDEMPOTENCY_IN_PROGRESS
//   - completed                      -> replay stored status + body
//   - completed with no stored response (the response store failed, or the
//     body was too large to cache) -> 409 IDEMPOTENCY_RESULT_UNAVAILABLE:
//     terminal, never re-runs the handler (the write already committed). A
//     pending row older than idempotencyPendingTimeout is treated the same
//     way, so a lost response store can never wedge a key "in progress" until
//     the TTL purge and then double-apply on the first retry after it (#995).
func IdempotencyMiddleware() gin.HandlerFunc {
	return func(c *gin.Context) {
		key := c.GetHeader(IdempotencyKeyHeader)
		if c.Request.Method != http.MethodPost || key == "" {
			c.Next()
			return
		}
		if tooLong := idempotency.KeyTooLong(key); tooLong != nil {
			apperrors.AbortWithError(c, tooLong)
			return
		}

		userIDVal, ok := c.Get("userID")
		if !ok {
			// Unauthenticated: AuthMiddleware will reject it. Nothing to key on.
			c.Next()
			return
		}
		userID, ok := userIDVal.(uint)
		if !ok {
			c.Next()
			return
		}

		db := c.MustGet("db").(*gorm.DB)
		clk := clock.FromContext(c)

		body, err := io.ReadAll(c.Request.Body)
		if err != nil {
			apperrors.AbortWithError(c, apperrors.ErrValidation("Failed to read request body").WithReason(apperrors.ReasonCommonRequestBodyUnreadable, nil))
			return
		}
		_ = c.Request.Body.Close()
		c.Request.Body = io.NopCloser(bytes.NewReader(body))

		// The claim/replay/settle logic is the shared idempotency service
		// (issue #3349); the MCP write tools use the same functions.
		now := clk.Now().UTC()
		claim, replay, claimErr := idempotency.ClaimKey(db, now, idempotency.Request{
			UserID:      userID,
			Key:         key,
			Method:      c.Request.Method,
			Path:        c.Request.URL.EscapedPath(),
			Fingerprint: fingerprintRequest(c.Request.Method, c.Request.URL.RequestURI(), body),
		})
		if claimErr != nil {
			apperrors.AbortWithError(c, claimErr)
			return
		}
		if replay != nil {
			replayStoredResponse(c, replay)
			return
		}

		// We own the key. Run the handler with the response captured.
		rc := &responseCapture{ResponseWriter: c.Writer, body: &bytes.Buffer{}}
		c.Writer = rc
		c.Next()
		c.Writer = rc.ResponseWriter

		// Only a 2xx is stored; any other status drops the pending claim so a
		// corrected retry re-runs the handler rather than replaying a failure.
		if status := rc.Status(); status >= 200 && status < 300 {
			claim.Complete(db, clk.Now(), status, rc.body.String())
			return
		}
		claim.Release(db)
	}
}

// fingerprintRequest hashes the parts of a request that must match for a
// replay to be the right answer: method, the concrete request target (path and
// query — never the route template, which erases path parameters), and the raw
// body.
func fingerprintRequest(method, path string, body []byte) string {
	return idempotency.FingerprintRequest(method, path, body)
}

func replayStoredResponse(c *gin.Context, row *idempotency.Replay) {
	c.Header(idempotencyReplayedHeader, "true")
	c.Header("Content-Type", "application/json; charset=utf-8")
	c.String(row.Status, "%s", row.Body)
	c.Abort()
}

// responseCapture tees the handler's response into a buffer so a 2xx body can
// be stored for replay, while still writing through to the real client.
type responseCapture struct {
	gin.ResponseWriter
	body *bytes.Buffer
}

func (w *responseCapture) Write(b []byte) (int, error) {
	w.body.Write(b)
	return w.ResponseWriter.Write(b)
}

// WriteString is an interface-conformance shim: it exists only to satisfy
// gin.ResponseWriter's WriteString method (gin-gonic/gin@v1.12.0/response_writer.go:37).
// Gin's rendering never calls it — render.WriteString funnels through
// fmt.Fprintf(w, ...), which ends in Write — and no handler in this codebase
// calls c.Writer.WriteString directly. Provably dead, kept only for the
// interface.
func (w *responseCapture) WriteString(s string) (int, error) {
	w.body.WriteString(s)                  // # pragma: no cover — interface-conformance shim gin never invokes; see the method comment
	return w.ResponseWriter.WriteString(s) // # pragma: no cover — interface-conformance shim gin never invokes; see the method comment
}
