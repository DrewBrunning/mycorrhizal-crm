package services

import (
	"fmt"
	"os"
	"testing"

	"mycorrhizal/internal/lint/reasonprose"
)

// TestMain runs this package's tests under the reason-param prose guard
// (issue #2920 item 2): every reason any test here attaches is checked, so a
// prose param on a path no assertion inspects still fails the package.
//
// It then asserts no job-lock renewal goroutine outlived its test. Every
// successful acquireJobLock starts a 60s ticker holding that test's DB handle;
// a test that acquires and never releases would leave it re-stamping a closed
// database, and every tick logs "Job lock renewal failed" into whichever later
// test's logtest recorder happens to be installed — a flake with no visible
// connection to the offending test. Use acquireJobLockT (or release explicitly)
// so the goroutine is always stopped.
func TestMain(m *testing.M) {
	code := reasonprose.RunGuarded(m)
	if leaked := leakedJobLockRenewers(); len(leaked) > 0 {
		fmt.Fprintf(os.Stderr, "FAIL: job-lock renewal goroutine(s) left running after the test binary finished: %v\n", leaked)
		fmt.Fprintln(os.Stderr, "Use acquireJobLockT (or stopJobLockRenewal) so each acquired lock's ticker is stopped before its DB closes.")
		if code == 0 {
			code = 1
		}
	}
	os.Exit(code)
}
