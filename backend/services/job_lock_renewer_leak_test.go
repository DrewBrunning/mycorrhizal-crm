package services

import (
	"sort"
	"testing"
	"time"

	"gorm.io/gorm"
)

// acquireJobLockT wraps acquireJobLock and guarantees the renewal goroutine it
// starts is stopped when the test ends. acquireJobLock only lets the caller run
// the job; the 60s ticker it starts is normally stopped by releaseJobLock, but
// tests that assert on the acquired state and never release would otherwise
// leave it ticking against a closed DB. It then logs "Job lock renewal failed"
// (sql: database is closed) into whichever later test's logtest recorder is
// installed — the flake that failed TestDeletePushSubscription on PR #3685.
// Registering the stop as a t.Cleanup means it runs before dbtest's own
// teardown closes the handle (t.Cleanup is LIFO).
func acquireJobLockT(t *testing.T, db *gorm.DB, jobName string, minInterval time.Duration) (bool, error) {
	t.Helper()
	acquired, err := acquireJobLock(db, jobName, minInterval)
	if acquired {
		t.Cleanup(func() { stopJobLockRenewal(jobName) })
	}
	return acquired, err
}

// leakedJobLockRenewers returns the sorted job names whose renewal goroutine
// was started but never stopped. TestMain fails the package when it is
// non-empty, so a future acquire-only test cannot silently reintroduce the
// cross-test log flake.
func leakedJobLockRenewers() []string {
	jobLockRenewersMu.Lock()
	defer jobLockRenewersMu.Unlock()
	leaked := make([]string, 0, len(jobLockRenewers))
	for job := range jobLockRenewers {
		leaked = append(leaked, job)
	}
	sort.Strings(leaked)
	return leaked
}
