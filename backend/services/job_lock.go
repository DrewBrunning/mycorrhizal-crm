package services

import (
	"errors"
	"fmt"
	"os"
	"strings"
	"sync"
	"time"

	"mycorrhizal/logger"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// The scheduled-job de-duplication / catch-up primitive (issue #526, ADR 0011).
//
// The scheduler is in-process gocron with no persistent schedule, so a fire
// time the process slept through is never replayed. What rescues a missed run
// is the paired boot-time `initial` trigger next to every scheduled job: on
// start each job fires immediately, and acquireJobLock suppresses it if the
// row's LastRunAt is inside the job's de-dup window. That gives
// "catch up on next start, exactly once per scheduled period":
//
//  1. a missed occurrence fires at the next opportunity (process start / next tick);
//  2. at most one logical occurrence per job per scheduled period runs — two
//     missed daily occurrences produce one run, not two;
//  3. de-dup is ultimately on the user-visible event too (notificationDeliveryKey
//     for reminders), not only the job row;
//  4. the outcome is recorded on JobExecution (ran / deduped / caught_up /
//     failed), so an operator can tell a caught-up run from a suppressed one.

// JobCatchupMargin is the single shared slack subtracted from a job's
// scheduled period to get its de-dup window. One constant for the whole fleet
// (ADR 0011) — it must be large enough to absorb clock skew and a slow run so
// the *scheduled* tick right after a boot `initial` run is still suppressed,
// and small enough that a genuinely missed occasion is not.
const JobCatchupMargin = 30 * time.Minute

// JobCatchupWindow returns the de-dup window for a job scheduled every
// `period`: the period minus JobCatchupMargin, so the scheduled tick that
// fires right after a boot `initial` run is still suppressed while a genuinely
// missed occurrence (a full period elapsed) is not. For a sub-hour job the
// margin is clamped to a quarter of the period so the window stays close to
// `period` instead of collapsing. A run is suppressed when the last
// successful run was inside this window.
func JobCatchupWindow(period time.Duration) time.Duration {
	if period <= 0 {
		return JobCatchupMargin
	}
	margin := JobCatchupMargin
	if q := period / 4; margin > q {
		margin = q
	}
	return period - margin
}

// errJobRanTooRecently is the sentinel acquireJobLock's transaction returns
// when it suppresses a run inside the de-dup window (as opposed to the lock
// being held by another instance). It lets the caller record the `deduped`
// outcome outside the rolled-back transaction.
var errJobRanTooRecently = errors.New("job ran too recently")

// errJobLockedElsewhere is the sentinel acquireJobLock's transaction returns
// when another instance holds a fresh lock. Like errJobRanTooRecently it is a
// normal skip, not a failure; every other error is a real database failure and
// is returned to the caller so the run is recorded as failed (issue #3457).
var errJobLockedElsewhere = errors.New("job locked by another instance")

// A running job re-stamps its lock's locked_at every jobLockRenewInterval so a
// job that outlives jobLockStaleAfter (a restore drill, a calendar or Immich
// sync, a reminder digest) is never taken over by another instance (issue
// #3457). Staleness stays 5 minutes; the renewal interval is well inside it.
const jobLockStaleAfter = 5 * time.Minute

var jobLockRenewInterval = 60 * time.Second

// jobInstanceID is the identity stamped into locked_by. A var so tests can act
// as a second instance.
var jobInstanceID = getInstanceID

// The job-lock transactions are the one write where "give up and leave it
// locked" is the worst outcome (issue #1176): a transient SQLITE_BUSY on the
// release leaves the row's locked_at set, so the next scheduled run is
// suppressed until the stale-lock window reclaims it. _txlock=immediate +
// busy_timeout(5000) (CLAUDE.md trap #9) make a contended write retry on the
// busy handler, but the budget is wall-clock — a whole-process stall longer
// than 5s can still surface a busy even though the lock was never saturated.
// A short bounded retry absorbs exactly that transient case; a busy that
// survives every attempt is genuine sustained contention and is surfaced.
const (
	jobLockBusyMaxAttempts = 5
	jobLockBusyBackoff     = 25 * time.Millisecond
)

// isSQLiteBusy reports whether err is SQLite's lock-busy backstop — the error
// openDSN's busy_timeout produces once a writer has queued the whole budget
// without acquiring the write lock ("database is locked (5) (SQLITE_BUSY)").
// The driver reports it as a plain string, so this matches on the message
// rather than a typed code (same check the errors middleware and the #797 CI
// harness use).
func isSQLiteBusy(err error) bool {
	if err == nil {
		return false
	}
	msg := strings.ToLower(err.Error())
	return strings.Contains(msg, "database is locked") || strings.Contains(msg, "sqlite_busy")
}

// isDBClosed reports whether err is database/sql's closed-handle error
// ("sql: database is closed"; a checked-out connection closed underneath the
// pool reports "sql: connection is already closed"). A renewal ticker cannot
// outlive its handle: a graceful shutdown closes the DB while a job may still
// be finishing, and a handle closed at test cleanup otherwise leaves the
// goroutine warning every interval forever against a database it can no longer
// reach — into whichever test happens to be running when it ticks (the
// services-1 flake on #3686). The driver's sentinel for a closed DB is
// unexported, so match on the message like isSQLiteBusy does.
func isDBClosed(err error) bool {
	if err == nil {
		return false
	}
	msg := strings.ToLower(err.Error())
	return strings.Contains(msg, "database is closed") || strings.Contains(msg, "connection is already closed")
}

// retryJobLockOnBusy runs op, retrying only when it fails with SQLite's
// lock-busy backstop. A busy means the failed transaction rolled back and
// persisted nothing, so re-running it is safe and idempotent; the retry is
// bounded (jobLockBusyMaxAttempts) with exponential backoff (base
// jobLockBusyBackoff) so a sustained lock is reported to the caller rather
// than retried forever. Any other error — including errJobRanTooRecently and
// "job locked by another instance" — is returned immediately.
func retryJobLockOnBusy(op func() error) error {
	backoff := jobLockBusyBackoff
	for attempt := 1; ; attempt++ {
		err := op()
		if !isSQLiteBusy(err) || attempt >= jobLockBusyMaxAttempts {
			return err
		}
		logger.Warn().Err(err).Int("attempt", attempt).Dur("backoff", backoff).
			Msg("Job lock transaction hit SQLITE_BUSY; retrying")
		time.Sleep(backoff)
		backoff *= 2
	}
}

// getInstanceID returns a unique identifier for this server instance.
func getInstanceID() string {
	hostname, err := os.Hostname()
	if err != nil {
		hostname = "unknown"
	}
	return fmt.Sprintf("%s-%d", hostname, os.Getpid())
}

// acquireJobLock attempts to acquire the lock for jobName. Returns true if the
// caller may run the job, false if it was run inside `minInterval` (derive it
// with JobCatchupWindow) or is currently locked by another instance.
//
// It also records the run's outcome on the JobExecution row (issue #526 rule
// 4): `deduped` when suppressed inside the window; `caught_up` when acquired
// after the row sat idle for >= 2*minInterval (roughly two full periods — an
// unambiguous "the process was down long enough to miss an occurrence" signal
// that never mislabels a normal cadence run); otherwise `running`, which
// releaseJobLock finalises to `ran` / `failed`.
func acquireJobLock(db *gorm.DB, jobName string, minInterval time.Duration) (bool, error) {
	now := Now()
	instanceID := jobInstanceID()
	lockTimeout := jobLockStaleAfter

	err := retryJobLockOnBusy(func() error {
		return db.Transaction(func(tx *gorm.DB) error {
			var job models.JobExecution

			lookupErr := tx.Where("job_name = ?", jobName).First(&job).Error
			if lookupErr != nil && !errors.Is(lookupErr, gorm.ErrRecordNotFound) {
				return lookupErr
			}

			if errors.Is(lookupErr, gorm.ErrRecordNotFound) {
				job = models.JobExecution{
					JobName:     jobName,
					LastRunAt:   now,
					LockedAt:    &now,
					LockedBy:    instanceID,
					LastOutcome: models.JobOutcomeRunning,
				}
				if err := tx.Create(&job).Error; err != nil {
					return err
				}
				logger.Info().Str("job", jobName).Str("instance", instanceID).Msg("Acquired job lock (first run)")
				return nil
			}

			timeSinceLastRun := now.Sub(job.LastRunAt)
			if timeSinceLastRun < minInterval {
				logger.Info().
					Str("job", jobName).
					Dur("since_last_run", timeSinceLastRun).
					Dur("min_interval", minInterval).
					Msg("Skipping job - ran too recently")
				return errJobRanTooRecently
			}

			// Another instance holding a fresh lock wins.
			if job.LockedAt != nil {
				lockAge := now.Sub(*job.LockedAt)
				if lockAge < lockTimeout && job.LockedBy != instanceID {
					logger.Info().
						Str("job", jobName).
						Str("locked_by", job.LockedBy).
						Dur("lock_age", lockAge).
						Msg("Skipping job - locked by another instance")
					return errJobLockedElsewhere
				}
				if lockAge >= lockTimeout {
					logger.Warn().
						Str("job", jobName).
						Str("previous_instance", job.LockedBy).
						Dur("lock_age", lockAge).
						Msg("Taking over stale lock")
				}
			}

			job.LockedAt = &now
			job.LockedBy = instanceID
			if timeSinceLastRun >= 2*minInterval {
				job.LastOutcome = models.JobOutcomeCaughtUp
			} else {
				job.LastOutcome = models.JobOutcomeRunning
			}
			if err := tx.Save(&job).Error; err != nil {
				return err
			}

			logger.Info().Str("job", jobName).Str("instance", instanceID).Msg("Acquired job lock")
			return nil
		})
	})

	if errors.Is(err, errJobRanTooRecently) {
		// Record the suppression outside the rolled-back transaction (rule 4).
		if uErr := db.Model(&models.JobExecution{}).
			Where("job_name = ?", jobName).
			Update("last_outcome", models.JobOutcomeDeduped).Error; uErr != nil {
			logger.Warn().Err(uErr).Str("job", jobName).Msg("Failed to record deduped outcome")
		}
		return false, nil
	}
	if errors.Is(err, errJobLockedElsewhere) {
		return false, nil
	}
	if err != nil {
		// A genuine failure (not busy-exhausted skip, not held, not too
		// recent): surface it so the job runner records a failed run and
		// alerts, instead of a silent skip.
		logger.Error().Err(err).Str("job", jobName).Msg("Job lock acquisition failed")
		return false, err
	}
	startJobLockRenewal(db, jobName)
	return true, nil
}

// jobLockRenewers holds the stop function of each running job's renewal
// goroutine, keyed by job name (one lock holder per job per process).
var (
	jobLockRenewersMu sync.Mutex
	jobLockRenewers   = map[string]func(){}
)

// startJobLockRenewal starts the ticker that keeps jobName's lock fresh until
// releaseJobLock stops it. Every acquireJobLock caller pairs the acquire with a
// deferred/following releaseJobLock, which is what stops it. Stopping waits for
// the goroutine to exit, so an in-flight renewal never runs against a released
// lock. The returned channel closes when the goroutine has exited (tests wait on
// it).
func startJobLockRenewal(db *gorm.DB, jobName string) (exited <-chan struct{}) {
	done := make(chan struct{})
	var once sync.Once
	exitedCh := make(chan struct{})
	stop := func() {
		once.Do(func() { close(done) })
		<-exitedCh
	}

	jobLockRenewersMu.Lock()
	prev := jobLockRenewers[jobName]
	jobLockRenewers[jobName] = stop
	jobLockRenewersMu.Unlock()

	interval := jobLockRenewInterval
	instanceID := jobInstanceID()
	go func() {
		defer close(exitedCh)
		ticker := time.NewTicker(interval)
		defer ticker.Stop()
		for {
			select {
			case <-done:
				return
			case <-ticker.C:
				if err := renewJobLock(db, jobName, instanceID); err != nil {
					if isDBClosed(err) {
						// The handle is gone (shutdown, or a test's cleanup
						// closing its database): there is nothing left to
						// renew and nothing actionable to warn about.
						logger.Debug().Err(err).Str("job", jobName).Msg("Job lock renewal stopped: database closed")
						return
					}
					logger.Warn().Err(err).Str("job", jobName).Msg("Job lock renewal failed")
					if errors.Is(err, errJobLockLost) {
						return
					}
				}
			}
		}
	}()
	// Outside the mutex: stopping the previous renewer waits for it to exit.
	if prev != nil {
		prev()
	}
	return exitedCh
}

// stopJobLockRenewal stops jobName's renewer, if any, and waits for it to exit.
func stopJobLockRenewal(jobName string) {
	jobLockRenewersMu.Lock()
	stop := jobLockRenewers[jobName]
	delete(jobLockRenewers, jobName)
	jobLockRenewersMu.Unlock()
	if stop != nil {
		stop()
	}
}

// errJobLockLost is returned by renewJobLock when the row is no longer locked
// by this instance (the lock was taken over or released).
var errJobLockLost = errors.New("job lock no longer held by this instance")

// renewJobLock re-stamps locked_at for a lock instanceID still holds, keeping
// it from going stale while a long job runs (issue #3457).
func renewJobLock(db *gorm.DB, jobName, instanceID string) error {
	now := Now()
	return retryJobLockOnBusy(func() error {
		res := db.Model(&models.JobExecution{}).
			Where("job_name = ? AND locked_by = ? AND locked_at IS NOT NULL", jobName, instanceID).
			Update("locked_at", now)
		if res.Error != nil {
			return res.Error
		}
		if res.RowsAffected == 0 {
			return errJobLockLost
		}
		return nil
	})
}

// releaseJobLock releases the lock, updates LastRunAt on success, and finalises
// the outcome recorded by acquireJobLock: a `running` marker becomes `ran`, a
// `caught_up` marker is kept, and any outcome on a failed run becomes `failed`.
func releaseJobLock(db *gorm.DB, jobName string, success bool) error {
	stopJobLockRenewal(jobName)
	now := Now()
	instanceID := jobInstanceID()

	return retryJobLockOnBusy(func() error {
		return db.Transaction(func(tx *gorm.DB) error {
			var job models.JobExecution
			if err := tx.Where("job_name = ?", jobName).First(&job).Error; err != nil {
				return err
			}

			if job.LockedBy != instanceID {
				logger.Warn().
					Str("job", jobName).
					Str("expected", instanceID).
					Str("actual", job.LockedBy).
					Msg("Lock was taken by another instance")
				return nil
			}

			if success {
				job.LastRunAt = now
				if job.LastOutcome == models.JobOutcomeRunning || job.LastOutcome == "" {
					job.LastOutcome = models.JobOutcomeRan
				}
				// A caught_up marker is deliberately preserved.
			} else {
				job.LastOutcome = models.JobOutcomeFailed
			}
			job.LockedAt = nil
			job.LockedBy = ""

			return tx.Save(&job).Error
		})
	})
}
