package idempotency_test

import (
	"errors"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/idempotency"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

var t0 = time.Date(2026, 12, 8, 12, 0, 0, 0, time.UTC)

func seedUser(t *testing.T, db *gorm.DB, name string) uint {
	t.Helper()
	u := models.User{Username: name, Password: "password123", Email: name + "@example.com"}
	require.NoError(t, db.Create(&u).Error)
	return u.ID
}

func req(user uint, key, fp string) idempotency.Request {
	return idempotency.Request{UserID: user, Key: key, Method: "POST", Path: "/x", Fingerprint: fp}
}

func appCode(t *testing.T, err *apperrors.AppError) (string, int) {
	t.Helper()
	require.NotNil(t, err)
	return err.Code, err.HTTPStatus
}

func TestClaimReplayLifecycle(t *testing.T) {
	db := dbtest.New(t)
	u := seedUser(t, db, "a")

	claim, replay, err := idempotency.ClaimKey(db, t0, req(u, "k1", "fp"))
	require.Nil(t, err)
	require.Nil(t, replay)
	require.NotNil(t, claim)

	// Pending claim, same input: 409 IDEMPOTENCY_IN_PROGRESS.
	_, _, err = idempotency.ClaimKey(db, t0.Add(time.Second), req(u, "k1", "fp"))
	code, status := appCode(t, err)
	assert.Equal(t, apperrors.ErrCodeIdempotencyInProgress, code)
	assert.Equal(t, http.StatusConflict, status)

	// Different input on the same key: 422, even while pending.
	_, _, err = idempotency.ClaimKey(db, t0, req(u, "k1", "other"))
	code, status = appCode(t, err)
	assert.Equal(t, apperrors.ErrCodeIdempotencyKeyReused, code)
	assert.Equal(t, http.StatusUnprocessableEntity, status)

	claim.Complete(db, t0, 200, `{"ok":true}`)

	// Same key + input after completion replays the stored result.
	c2, replay, err := idempotency.ClaimKey(db, t0, req(u, "k1", "fp"))
	require.Nil(t, err)
	require.Nil(t, c2)
	assert.Equal(t, &idempotency.Replay{Status: 200, Body: `{"ok":true}`}, replay)

	// Keys are per user.
	other := seedUser(t, db, "b")
	c3, replay, err := idempotency.ClaimKey(db, t0, req(other, "k1", "fp"))
	require.Nil(t, err)
	assert.NotNil(t, c3)
	assert.Nil(t, replay)
}

func TestReleaseAllowsCorrectedRetry(t *testing.T) {
	db := dbtest.New(t)
	u := seedUser(t, db, "a")
	claim, _, err := idempotency.ClaimKey(db, t0, req(u, "k", "fp1"))
	require.Nil(t, err)
	claim.Release(db)

	// A corrected retry (even with a different fingerprint) is a fresh claim.
	c2, replay, err := idempotency.ClaimKey(db, t0, req(u, "k", "fp2"))
	require.Nil(t, err)
	assert.NotNil(t, c2)
	assert.Nil(t, replay)
}

func TestPendingTimeoutIsTerminalUnavailable(t *testing.T) {
	db := dbtest.New(t)
	u := seedUser(t, db, "a")
	_, _, err := idempotency.ClaimKey(db, t0, req(u, "k", "fp"))
	require.Nil(t, err)

	// At exactly the timeout it is still plausibly in flight.
	_, _, err = idempotency.ClaimKey(db, t0.Add(idempotency.PendingTimeout), req(u, "k", "fp"))
	code, _ := appCode(t, err)
	assert.Equal(t, apperrors.ErrCodeIdempotencyInProgress, code)

	// One nanosecond later it is terminal-unreplayable, never a re-run.
	_, _, err = idempotency.ClaimKey(db, t0.Add(idempotency.PendingTimeout+time.Nanosecond), req(u, "k", "fp"))
	code, status := appCode(t, err)
	assert.Equal(t, apperrors.ErrCodeIdempotencyResultUnavailable, code)
	assert.Equal(t, http.StatusConflict, status)
}

func TestOversizeResultIsTerminalUnreplayable(t *testing.T) {
	db := dbtest.New(t)
	u := seedUser(t, db, "a")
	claim, _, err := idempotency.ClaimKey(db, t0, req(u, "k", "fp"))
	require.Nil(t, err)
	claim.Complete(db, t0, 200, strings.Repeat("x", idempotency.MaxCachedBytes+1))

	_, replay, err := idempotency.ClaimKey(db, t0, req(u, "k", "fp"))
	assert.Nil(t, replay)
	code, _ := appCode(t, err)
	assert.Equal(t, apperrors.ErrCodeIdempotencyResultUnavailable, code)

	// Exactly at the cap is cached and replayable.
	claim, _, err = idempotency.ClaimKey(db, t0, req(u, "k2", "fp"))
	require.Nil(t, err)
	claim.Complete(db, t0, 200, strings.Repeat("x", idempotency.MaxCachedBytes))
	_, replay, err = idempotency.ClaimKey(db, t0, req(u, "k2", "fp"))
	require.Nil(t, err)
	require.NotNil(t, replay)
	assert.Len(t, replay.Body, idempotency.MaxCachedBytes)
}

func TestStoreFailureMarksTerminalUnreplayable(t *testing.T) {
	db := dbtest.New(t)
	u := seedUser(t, db, "a")
	claim, _, err := idempotency.ClaimKey(db, t0, req(u, "k", "fp"))
	require.Nil(t, err)
	// Break the GORM store path (a trigger the UPDATE trips) but not the raw
	// terminal-marker path, which writes response_status = 0.
	require.NoError(t, db.Exec(`CREATE TRIGGER fail_store BEFORE UPDATE ON idempotency_keys
		WHEN NEW.response_status <> 0 BEGIN SELECT RAISE(ABORT, 'boom'); END`).Error)
	claim.Complete(db, t0, 201, `{"id":1}`)

	_, replay, err := idempotency.ClaimKey(db, t0, req(u, "k", "fp"))
	assert.Nil(t, replay)
	code, _ := appCode(t, err)
	assert.Equal(t, apperrors.ErrCodeIdempotencyResultUnavailable, code)
}

// TestRunToolCallConcurrentSameKeyRunsOnce is the MCP counterpart of the REST
// middleware's concurrent-retry test (issue #3416): eight retries of the same
// (user, key, tool, input) must produce one build, one stored row, and only
// replays or 409 IDEMPOTENCY_IN_PROGRESS for the losers.
func TestRunToolCallConcurrentSameKeyRunsOnce(t *testing.T) {
	db := dbtest.New(t)
	u := seedUser(t, db, "concurrent")
	now := func() time.Time { return t0 }

	const (
		callers = 8
		key     = "concurrent-key"
		tool    = "create_note"
	)
	input := []byte(`{"content":"x"}`)

	var runs int64
	start := make(chan struct{})
	var wg, ready sync.WaitGroup
	ready.Add(callers)
	results := make([]string, callers)
	replayed := make([]bool, callers)
	errs := make([]error, callers)
	for i := 0; i < callers; i++ {
		wg.Add(1)
		go func(i int) {
			defer wg.Done()
			ready.Done()
			<-start
			results[i], replayed[i], errs[i] = idempotency.RunToolCall(db, now, u, key, tool, input, func() (string, error) {
				atomic.AddInt64(&runs, 1)
				return `{"note":1}`, nil
			})
		}(i)
	}
	ready.Wait()
	close(start)
	wg.Wait()

	assert.EqualValues(t, 1, atomic.LoadInt64(&runs), "the build function must run exactly once")

	builders := 0
	for i := 0; i < callers; i++ {
		if errs[i] == nil {
			assert.Equal(t, `{"note":1}`, results[i])
			if !replayed[i] {
				builders++
			}
			continue
		}
		var ae *apperrors.AppError
		require.True(t, errors.As(errs[i], &ae), "caller %d: %v", i, errs[i])
		assert.Equal(t, apperrors.ErrCodeIdempotencyInProgress, ae.Code,
			"a loser must be a replay or IDEMPOTENCY_IN_PROGRESS, never a re-run or another error")
		assert.False(t, replayed[i])
		assert.Empty(t, results[i])
	}
	assert.Equal(t, 1, builders, "exactly one caller builds; every other success is a replay")

	var count int64
	require.NoError(t, db.Model(&models.IdempotencyKey{}).
		Where("user_id = ? AND idempotency_key = ?", u, key).Count(&count).Error)
	assert.EqualValues(t, 1, count, "exactly one key row")
}

func TestKeyTooLong(t *testing.T) {
	assert.Nil(t, idempotency.KeyTooLong(strings.Repeat("k", idempotency.KeyMaxLen)))
	err := idempotency.KeyTooLong(strings.Repeat("k", idempotency.KeyMaxLen+1))
	require.NotNil(t, err)
	assert.Equal(t, http.StatusBadRequest, err.HTTPStatus)
}

func TestFingerprints(t *testing.T) {
	a := idempotency.FingerprintRequest("POST", "/a", []byte("b"))
	assert.Equal(t, a, idempotency.FingerprintRequest("POST", "/a", []byte("b")))
	assert.NotEqual(t, a, idempotency.FingerprintRequest("PUT", "/a", []byte("b")))
	assert.NotEqual(t, a, idempotency.FingerprintRequest("POST", "/b", []byte("b")))
	assert.NotEqual(t, a, idempotency.FingerprintRequest("POST", "/a", []byte("c")))

	// Tool fingerprint: key order, whitespace and the idempotency_key field do
	// not matter; tool name, values and number spelling do.
	f1, err := idempotency.FingerprintToolCall("create_note", []byte(`{"content":"x","date":"2026-01-01T00:00:00Z","idempotency_key":"k1"}`))
	require.NoError(t, err)
	f2, err := idempotency.FingerprintToolCall("create_note", []byte(` { "date":"2026-01-01T00:00:00Z", "content":"x", "idempotency_key":"k2" } `))
	require.NoError(t, err)
	assert.Equal(t, f1, f2)
	f3, _ := idempotency.FingerprintToolCall("create_note", []byte(`{"content":"y","date":"2026-01-01T00:00:00Z"}`))
	f4, _ := idempotency.FingerprintToolCall("create_activity", []byte(`{"content":"x","date":"2026-01-01T00:00:00Z"}`))
	assert.NotEqual(t, f1, f3)
	assert.NotEqual(t, f1, f4)
	n1, _ := idempotency.FingerprintToolCall("t", []byte(`{"n":10000000000000000001}`))
	n2, _ := idempotency.FingerprintToolCall("t", []byte(`{"n":10000000000000000002}`))
	assert.NotEqual(t, n1, n2, "large numbers keep full precision")
	empty, err := idempotency.FingerprintToolCall("t", nil)
	require.NoError(t, err)
	obj, _ := idempotency.FingerprintToolCall("t", []byte(`{}`))
	assert.Equal(t, obj, empty)
	_, err = idempotency.FingerprintToolCall("t", []byte(`[1]`))
	assert.Error(t, err)
}

func TestRunToolCall(t *testing.T) {
	db := dbtest.New(t)
	u := seedUser(t, db, "a")
	now := func() time.Time { return t0 }
	runs := 0
	ok := func() (string, error) { runs++; return `{"note":1}`, nil }
	in := []byte(`{"content":"x","idempotency_key":"k"}`)

	out, replayed, err := idempotency.RunToolCall(db, now, u, "k", "create_note", in, ok)
	require.NoError(t, err)
	assert.False(t, replayed)
	assert.Equal(t, `{"note":1}`, out)

	// Same key + same input (reordered): replayed, fn not re-run.
	out, replayed, err = idempotency.RunToolCall(db, now, u, "k", "create_note", []byte(`{"idempotency_key":"k","content":"x"}`), ok)
	require.NoError(t, err)
	assert.True(t, replayed)
	assert.Equal(t, `{"note":1}`, out)
	assert.Equal(t, 1, runs)

	// Different input: 422.
	_, _, err = idempotency.RunToolCall(db, now, u, "k", "create_note", []byte(`{"content":"z"}`), ok)
	var ae *apperrors.AppError
	require.True(t, errors.As(err, &ae))
	assert.Equal(t, apperrors.ErrCodeIdempotencyKeyReused, ae.Code)

	// A failing fn releases the claim: the corrected retry runs.
	boom := errors.New("domain refusal")
	_, _, err = idempotency.RunToolCall(db, now, u, "k2", "create_note", in, func() (string, error) { return "", boom })
	assert.ErrorIs(t, err, boom)
	out, replayed, err = idempotency.RunToolCall(db, now, u, "k2", "create_note", in, ok)
	require.NoError(t, err)
	assert.False(t, replayed)
	assert.Equal(t, `{"note":1}`, out)

	// Pending claim from a concurrent call: 409 in progress.
	var inner error
	_, _, err = idempotency.RunToolCall(db, now, u, "k3", "create_note", in, func() (string, error) {
		_, _, inner = idempotency.RunToolCall(db, now, u, "k3", "create_note", in, ok)
		return "{}", nil
	})
	require.NoError(t, err)
	require.True(t, errors.As(inner, &ae))
	assert.Equal(t, apperrors.ErrCodeIdempotencyInProgress, ae.Code)

	// Too-long key and non-object input are refused before any claim.
	_, _, err = idempotency.RunToolCall(db, now, u, strings.Repeat("k", 256), "create_note", in, ok)
	assert.Error(t, err)
	_, _, err = idempotency.RunToolCall(db, now, u, "k4", "create_note", []byte(`[1]`), ok)
	assert.Error(t, err)
	var n int64
	require.NoError(t, db.Model(&models.IdempotencyKey{}).Where("idempotency_key = ?", "k4").Count(&n).Error)
	assert.Zero(t, n)
}
