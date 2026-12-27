package services

import (
	"errors"
	"sync"
	"testing"
	"time"

	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// TestJobCatchupWindow pins the single derivation for every scheduled job's
// de-dup window (issue #526, ADR 0011): period minus the shared JobCatchupMargin,
// with the margin clamped to a quarter of the period for sub-hour jobs so the
// window stays close to the period instead of collapsing.
func TestJobCatchupWindow(t *testing.T) {
	cases := []struct {
		name   string
		period time.Duration
		want   time.Duration
	}{
		{"zero/unknown period -> bare margin", 0, JobCatchupMargin},
		{"negative period -> bare margin", -time.Hour, JobCatchupMargin},
		{"daily job", 24 * time.Hour, 24*time.Hour - 30*time.Minute},
		{"six-hourly job", 6 * time.Hour, 6*time.Hour - 30*time.Minute},
		{"two-hour job (margin still 30m, < period/4)", 2 * time.Hour, 2*time.Hour - 30*time.Minute},
		{"one-hour job (margin clamped to 15m = period/4)", time.Hour, time.Hour - 15*time.Minute},
		{"fifteen-minute job (margin clamped to 3m45s)", 15 * time.Minute, 15*time.Minute - (15*time.Minute)/4},
		{"five-minute job (margin clamped to 1m15s)", 5 * time.Minute, 5*time.Minute - (5*time.Minute)/4},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			assert.Equal(t, tc.want, JobCatchupWindow(tc.period))
			// The window is always strictly inside (0, period] for a positive period.
			if tc.period > 0 {
				got := JobCatchupWindow(tc.period)
				assert.Greater(t, got, time.Duration(0))
				assert.LessOrEqual(t, got, tc.period)
			}
		})
	}
}

func jobExec(t *testing.T, db *gorm.DB, name string) models.JobExecution {
	t.Helper()
	var je models.JobExecution
	require.NoError(t, db.Where("job_name = ?", name).First(&je).Error)
	return je
}

// TestAcquireJobLock_RecordsOutcome exercises the ADR 0011 rule-4 outcome
// ledger on JobExecution.LastOutcome against the real migrated schema (dbtest,
// CLAUDE.md backend trap #1 — the last_outcome column comes from migration
// 000048, not AutoMigrate).
func TestAcquireJobLock_RecordsOutcome(t *testing.T) {
	db := dbtest.New(t)
	const job = "test_catchup_job"
	window := JobCatchupWindow(24 * time.Hour)

	// First ever run: acquired, transiently "running", finalised to "ran".
	ok, err := acquireJobLockT(t, db, job, window)
	require.NoError(t, err)
	require.True(t, ok)
	assert.Equal(t, models.JobOutcomeRunning, jobExec(t, db, job).LastOutcome)

	require.NoError(t, releaseJobLock(db, job, true))
	after := jobExec(t, db, job)
	assert.Equal(t, models.JobOutcomeRan, after.LastOutcome)
	firstRunAt := after.LastRunAt

	// Immediate retry (inside the window): suppressed and recorded as deduped,
	// LastRunAt untouched.
	ok, err = acquireJobLockT(t, db, job, window)
	require.NoError(t, err)
	require.False(t, ok, "a run inside the de-dup window must be suppressed")
	deduped := jobExec(t, db, job)
	assert.Equal(t, models.JobOutcomeDeduped, deduped.LastOutcome)
	assert.Equal(t, firstRunAt.UnixMilli(), deduped.LastRunAt.UnixMilli(), "a deduped run must not advance LastRunAt")

	// Simulate the process having been down for >2 windows: the next run is a
	// catch-up, and the marker survives release.
	require.NoError(t, db.Model(&models.JobExecution{}).Where("job_name = ?", job).
		Update("last_run_at", time.Now().Add(-3*window)).Error)
	ok, err = acquireJobLockT(t, db, job, window)
	require.NoError(t, err)
	require.True(t, ok)
	assert.Equal(t, models.JobOutcomeCaughtUp, jobExec(t, db, job).LastOutcome)
	require.NoError(t, releaseJobLock(db, job, true))
	assert.Equal(t, models.JobOutcomeCaughtUp, jobExec(t, db, job).LastOutcome, "release keeps a caught_up marker")

	// A failing run is recorded as failed.
	require.NoError(t, db.Model(&models.JobExecution{}).Where("job_name = ?", job).
		Update("last_run_at", time.Now().Add(-3*window)).Error)
	ok, err = acquireJobLockT(t, db, job, window)
	require.NoError(t, err)
	require.True(t, ok)
	require.NoError(t, releaseJobLock(db, job, false))
	assert.Equal(t, models.JobOutcomeFailed, jobExec(t, db, job).LastOutcome)
}

// TestAcquireJobLock_TwoMissedOccurrencesRunOnce is ADR 0011 rules 1+2 at the
// lock layer: however many scheduled occurrences the process slept through, the
// next start runs the job exactly once — the following retry inside the window
// is suppressed.
func TestAcquireJobLock_TwoMissedOccurrencesRunOnce(t *testing.T) {
	db := dbtest.New(t)
	const job = "test_missed_occurrences"
	period := 24 * time.Hour
	window := JobCatchupWindow(period)

	// Seed a lock row whose last run was three periods ago — three missed
	// daily occurrences.
	require.NoError(t, db.Create(&models.JobExecution{
		JobName:   job,
		LastRunAt: time.Now().Add(-3 * period),
	}).Error)

	runs := 0
	for i := 0; i < 2; i++ {
		ok, err := acquireJobLockT(t, db, job, window)
		require.NoError(t, err)
		if ok {
			runs++
			require.NoError(t, releaseJobLock(db, job, true))
		}
	}
	assert.Equal(t, 1, runs, "three missed daily occurrences must produce exactly one catch-up run, not three")
	assert.Equal(t, models.JobOutcomeDeduped, jobExec(t, db, job).LastOutcome, "the second attempt was suppressed")
}

// Issue #3457 part 1: a database failure is returned, not swallowed as a skip.
func TestAcquireJobLock_DatabaseErrorIsReturned(t *testing.T) {
	db := dbtest.New(t)
	dbtest.HideTable(t, db, "job_executions")

	ok, err := acquireJobLockT(t, db, "test_lock_db_error", time.Hour)
	require.Error(t, err)
	assert.False(t, ok)
}

// A lock held by another instance remains a quiet skip, not an error.
func TestAcquireJobLock_HeldByOtherInstanceIsNotAnError(t *testing.T) {
	db := dbtest.New(t)
	const job = "test_lock_held"
	fake := clock.NewFake(time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC))
	defer SetClock(fake)()
	defer asInstance("A")()

	ok, err := acquireJobLockT(t, db, job, 0)
	require.NoError(t, err)
	require.True(t, ok)

	restore := asInstance("B")
	defer restore()
	ok, err = acquireJobLockT(t, db, job, 0)
	require.NoError(t, err)
	assert.False(t, ok)
}

func asInstance(id string) (restore func()) {
	prev := jobInstanceID
	jobInstanceID = func() string { return id }
	return func() { jobInstanceID = prev }
}

// Issue #3457 part 2: without renewal a lock goes stale after 5 minutes and
// another instance takes over; a renewal at minute 4 keeps it held at minute 6.
func TestJobLock_RenewalPreventsTakeover(t *testing.T) {
	const job = "test_lock_renewal"
	start := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)

	t.Run("no renewal: stale after 6 minutes", func(t *testing.T) {
		db := dbtest.New(t)
		fake := clock.NewFake(start)
		defer SetClock(fake)()
		restoreA := asInstance("A")
		ok, err := acquireJobLockT(t, db, job, 0)
		require.NoError(t, err)
		require.True(t, ok)
		stopJobLockRenewal(job)
		restoreA()

		fake.Advance(6 * time.Minute)
		defer asInstance("B")()
		ok, err = acquireJobLockT(t, db, job, 0)
		require.NoError(t, err)
		assert.True(t, ok, "a lock unrenewed for 6 minutes is stale and may be taken over")
	})

	t.Run("renewed at minute 4: still held at minute 6", func(t *testing.T) {
		db := dbtest.New(t)
		fake := clock.NewFake(start)
		defer SetClock(fake)()
		restoreA := asInstance("A")
		ok, err := acquireJobLockT(t, db, job, 0)
		require.NoError(t, err)
		require.True(t, ok)
		stopJobLockRenewal(job)

		fake.Advance(4 * time.Minute)
		require.NoError(t, renewJobLock(db, job, "A"))
		restoreA()

		fake.Advance(2 * time.Minute)
		defer asInstance("B")()
		ok, err = acquireJobLockT(t, db, job, 0)
		require.NoError(t, err)
		assert.False(t, ok, "a renewed lock must not be taken over")
	})
}

func TestRenewJobLock_LostLockIsReported(t *testing.T) {
	db := dbtest.New(t)
	require.NoError(t, db.Create(&models.JobExecution{JobName: "test_lock_lost", LastRunAt: time.Now()}).Error)
	err := renewJobLock(db, "test_lock_lost", "A")
	assert.ErrorIs(t, err, errJobLockLost)
}

// The ticker started by acquireJobLock re-stamps locked_at until release.
func TestJobLock_TickerRenewsUntilRelease(t *testing.T) {
	db := dbtest.New(t)
	const job = "test_lock_ticker"
	fake := clock.NewFake(time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC))
	defer SetClock(fake)()
	defer asInstance("A")()
	prev := jobLockRenewInterval
	jobLockRenewInterval = 5 * time.Millisecond
	defer func() { jobLockRenewInterval = prev }()

	ok, err := acquireJobLockT(t, db, job, 0)
	require.NoError(t, err)
	require.True(t, ok)

	fake.Advance(4 * time.Minute)
	require.Eventually(t, func() bool {
		je := jobExec(t, db, job)
		return je.LockedAt != nil && je.LockedAt.Equal(fake.Now())
	}, 2*time.Second, 5*time.Millisecond, "the ticker must renew locked_at")

	require.NoError(t, releaseJobLock(db, job, true))
	stamped := jobExec(t, db, job)
	assert.Nil(t, stamped.LockedAt)
	fake.Advance(time.Minute)
	time.Sleep(50 * time.Millisecond)
	assert.Nil(t, jobExec(t, db, job).LockedAt, "no renewal after release")
}

func TestRenewJobLock_DatabaseErrorIsReturned(t *testing.T) {
	db := dbtest.New(t)
	dbtest.HideTable(t, db, "job_executions")
	err := renewJobLock(db, "test_lock_renew_err", "A")
	require.Error(t, err)
	assert.NotErrorIs(t, err, errJobLockLost)
}

// The renewal goroutine stops by itself once the lock is lost.
func TestJobLock_TickerStopsWhenLockLost(t *testing.T) {
	db := dbtest.New(t)
	const job = "test_lock_ticker_lost"
	defer asInstance("A")()
	prev := jobLockRenewInterval
	jobLockRenewInterval = 5 * time.Millisecond
	defer func() { jobLockRenewInterval = prev }()

	require.NoError(t, db.Create(&models.JobExecution{JobName: job, LastRunAt: time.Now(), LockedBy: "B"}).Error)
	exited := startJobLockRenewal(db, job)
	defer stopJobLockRenewal(job)

	select {
	case <-exited:
	case <-time.After(2 * time.Second):
		t.Fatal("renewal goroutine did not stop after the lock was lost")
	}
}

// A renewal goroutine must stop, quietly, once its database handle closes. In
// production a graceful shutdown closes the DB while a job may still be
// finishing; in tests a renewer that outlives its test would otherwise keep
// warning against the closed handle every interval, and whichever later test
// happens to be running when it ticks fails its logtest guard for a leak it did
// not cause (the services-1 flake on #3686).
func TestJobLock_TickerStopsWhenDatabaseClosed(t *testing.T) {
	db := dbtest.New(t)
	const job = "test_lock_ticker_db_closed"
	defer asInstance("A")()
	prev := jobLockRenewInterval
	jobLockRenewInterval = 5 * time.Millisecond
	defer func() { jobLockRenewInterval = prev }()

	now := Now()
	require.NoError(t, db.Create(&models.JobExecution{
		JobName: job, LastRunAt: now, LockedAt: &now, LockedBy: "A",
	}).Error)

	rec := logtest.Capture(t)
	exited := startJobLockRenewal(db, job)
	defer stopJobLockRenewal(job)

	sqlDB, err := db.DB()
	require.NoError(t, err)
	require.NoError(t, sqlDB.Close())

	select {
	case <-exited:
	case <-time.After(2 * time.Second):
		t.Fatal("renewal goroutine did not stop after its database handle was closed")
	}
	rec.AssertNoWarnings(t)
}

func TestIsDBClosed(t *testing.T) {
	cases := []struct {
		name string
		err  error
		want bool
	}{
		{"nil", nil, false},
		{"unrelated", errors.New("database is locked"), false},
		{"database closed", errors.New("sql: database is closed"), true},
		{"connection closed", errors.New("sql: connection is already closed"), true},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			assert.Equal(t, tc.want, isDBClosed(tc.err))
		})
	}
}

// Stopping a renewer waits for an in-flight renewal. Without the wait, a
// renewal that raced releaseJobLock found the lock cleared, warned "Job lock
// renewal failed" after the job was over, and raced whichever later test was
// installing its log recorder (issue #4307).
func TestJobLock_StopWaitsForInFlightRenewal(t *testing.T) {
	db := dbtest.New(t)
	const job = "test_lock_stop_waits"
	defer asInstance("A")()
	prev := jobLockRenewInterval
	jobLockRenewInterval = 5 * time.Millisecond
	defer func() { jobLockRenewInterval = prev }()

	now := Now()
	require.NoError(t, db.Create(&models.JobExecution{
		JobName: job, LastRunAt: now, LockedAt: &now, LockedBy: "A",
	}).Error)

	entered := make(chan struct{})
	release := make(chan struct{})
	var once sync.Once
	require.NoError(t, db.Callback().Update().Before("gorm:update").Register("test:block_renewal", func(*gorm.DB) {
		once.Do(func() {
			close(entered)
			<-release
		})
	}))

	exited := startJobLockRenewal(db, job)
	<-entered

	stopped := make(chan struct{})
	go func() {
		stopJobLockRenewal(job)
		close(stopped)
	}()
	select {
	case <-stopped:
		t.Error("stop returned while a renewal was still in flight")
	case <-time.After(100 * time.Millisecond):
	}

	close(release)
	<-stopped
	select {
	case <-exited:
	default:
		t.Error("stop returned before the renewal goroutine exited")
		<-exited
	}
}

// Starting a renewer for a job that already has one stops the old one first.
func TestJobLock_RestartStopsPreviousRenewer(t *testing.T) {
	db := dbtest.New(t)
	const job = "test_lock_restart"
	first := startJobLockRenewal(db, job)
	second := startJobLockRenewal(db, job)
	defer stopJobLockRenewal(job)

	select {
	case <-first:
	default:
		t.Fatal("the previous renewer is still running")
	}
	select {
	case <-second:
		t.Fatal("the new renewer stopped")
	default:
	}
}
