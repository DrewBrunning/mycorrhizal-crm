package services

import (
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4098: nine scheduled jobs released their lock with success=true no
// matter what happened, so a run that could not do its own work still recorded
// last_outcome=ran and advanced last_run_at (defeating job_stopped and
// mislabelling job_runs as success).

// seedJobLockAtAge seeds an existing job_executions row whose last_run_at is
// `age` in the past, so a run acquires (rather than being deduped) and its
// release outcome/last_run_at can be asserted. An existing row is required:
// the first-ever acquisition sets last_run_at itself.
func seedJobLockAtAge(t *testing.T, db *gorm.DB, jobName string, age time.Duration) time.Time {
	t.Helper()
	stale := time.Now().Add(-age).UTC()
	require.NoError(t, db.Create(&models.JobExecution{
		JobName:     jobName,
		LastRunAt:   stale,
		LastOutcome: models.JobOutcomeRan,
	}).Error)
	return stale
}

func assertJobExecutionFailed(t *testing.T, db *gorm.DB, jobName string, stale time.Time) {
	t.Helper()
	var job models.JobExecution
	require.NoError(t, db.Where("job_name = ?", jobName).First(&job).Error)
	assert.Equal(t, models.JobOutcomeFailed, job.LastOutcome,
		"a run that could not do its work must be recorded failed, not ran")
	assert.Equal(t, stale.Unix(), job.LastRunAt.Unix(),
		"a failed run must not advance last_run_at — that is what lets job_stopped fire")
	assert.Nil(t, job.LockedAt, "the lock must still be released")
}

func assertJobExecutionSucceeded(t *testing.T, db *gorm.DB, jobName string, stale time.Time) {
	t.Helper()
	var job models.JobExecution
	require.NoError(t, db.Where("job_name = ?", jobName).First(&job).Error)
	assert.Equal(t, models.JobOutcomeRan, job.LastOutcome, "a successful run must be recorded ran")
	assert.Greater(t, job.LastRunAt.Unix(), stale.Unix(), "a successful run must advance last_run_at")
	assert.Nil(t, job.LockedAt, "the lock must be released")
}

// failQueriesOnTable makes every SELECT against table fail, leaving the job
// lock's own job_executions statements untouched.
func failQueriesOnTable(t *testing.T, db *gorm.DB, table string) {
	t.Helper()
	name := "test:fail-queries:" + table
	fail := func(tx *gorm.DB) {
		if tx.Statement.Table == table {
			_ = tx.AddError(fmt.Errorf("injected query failure on %s", table))
		}
	}
	require.NoError(t, db.Callback().Query().Before("gorm:query").Register(name, fail))
	require.NoError(t, db.Callback().Row().Before("gorm:row").Register(name, fail))
	t.Cleanup(func() {
		_ = db.Callback().Query().Remove(name)
		_ = db.Callback().Row().Remove(name)
	})
}

// failCreatesOnTable makes every INSERT into table fail, leaving the job lock's
// own update of an existing row untouched.
func failCreatesOnTable(t *testing.T, db *gorm.DB, table string) {
	t.Helper()
	name := "test:fail-creates:" + table
	require.NoError(t, db.Callback().Create().Before("gorm:create").Register(name, func(tx *gorm.DB) {
		if tx.Statement.Table == table {
			_ = tx.AddError(fmt.Errorf("injected write failure on %s", table))
		}
	}))
	t.Cleanup(func() { _ = db.Callback().Create().Remove(name) })
}

func storageSampleConfigForTest(t *testing.T) config.Config {
	t.Helper()
	dir := t.TempDir()
	return config.Config{
		DBPath:                     filepath.Join(dir, "x.db"),
		ProfilePhotoDir:            filepath.Join(dir, "photos"),
		AttachmentsDir:             filepath.Join(dir, "attachments"),
		StorageSampleRetentionDays: 180,
	}
}

// TestScheduledJobs_FailureIsRecordedOnJobExecution is the issue #4098
// scenario outline: one fault-injection case per job, each with a seeded
// existing job_executions row, asserting last_outcome=failed and unchanged
// last_run_at.
func TestScheduledJobs_FailureIsRecordedOnJobExecution(t *testing.T) {
	cases := []struct {
		name    string
		jobName string
		run     func(t *testing.T, db *gorm.DB) error
	}{
		{
			name:    "overdue cadences",
			jobName: models.JobNameCadenceOverdue,
			run: func(t *testing.T, db *gorm.DB) error {
				failQueriesOnTable(t, db, "cadence_policies")
				_, err := ProcessOverdueCadences(db, config.Config{})
				return err
			},
		},
		{
			name:    "reach-out detection",
			jobName: models.JobNameReachOutDetection,
			run: func(t *testing.T, db *gorm.DB) error {
				failQueriesOnTable(t, db, "audit_events")
				_, err := DetectReachOutSuggestions(db, config.Config{})
				return err
			},
		},
		{
			name:    "alert evaluation",
			jobName: models.JobNameAlertEval,
			run: func(t *testing.T, db *gorm.DB) error {
				failQueriesOnTable(t, db, "system_events")
				return EvaluateAlerts(db, config.Config{AlertingEnabled: true, AlertEvalIntervalMinutes: 15})
			},
		},
		{
			name:    "DB integrity check",
			jobName: models.JobNameDBIntegrityCheck,
			run: func(t *testing.T, db *gorm.DB) error {
				failQueriesOnTable(t, db, "audit_events")
				return CheckDBIntegrityScheduled(db, config.Config{DBIntegrityCheckEnabled: true, DBIntegrityCheckIntervalHours: 24})
			},
		},
		{
			name:    "Immich sync",
			jobName: models.JobNameImmichSync,
			run: func(t *testing.T, db *gorm.DB) error {
				failQueriesOnTable(t, db, "immich_configs")
				return SyncImmichWithRateLimit(db, immichTestConfig())
			},
		},
		{
			name:    "restore drill",
			jobName: models.JobNameRestoreDrill,
			run: func(t *testing.T, db *gorm.DB) error {
				return RunRestoreDrillScheduled(db, config.Config{
					DBPath:                      filepath.Join(t.TempDir(), "missing.db"),
					DBRestoreDrillEnabled:       true,
					DBRestoreDrillIntervalHours: 168,
				})
			},
		},
		{
			name:    "storage sample",
			jobName: models.JobNameStorageSample,
			run: func(t *testing.T, db *gorm.DB) error {
				failCreatesOnTable(t, db, "storage_samples")
				return RecordStorageSampleScheduled(db, storageSampleConfigForTest(t))
			},
		},
		{
			name:    "webhook retries",
			jobName: models.JobNameWebhookRetries,
			run: func(t *testing.T, db *gorm.DB) error {
				failQueriesOnTable(t, db, "webhook_deliveries")
				return ProcessWebhookRetries(db, config.Config{})
			},
		},
		{
			name:    "calendar sync",
			jobName: models.JobNameCalendarSync,
			run: func(t *testing.T, db *gorm.DB) error {
				failQueriesOnTable(t, db, "calendar_subscriptions")
				return SyncCalendarsWithRateLimit(db, calendarTestConfig())
			},
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			db := dbtest.New(t)
			stale := seedJobLockAtAge(t, db, tc.jobName, 1000*time.Hour)

			runErr := tc.run(t, db)
			assert.Error(t, runErr, "a run that could not do its work must return an error")
			assertJobExecutionFailed(t, db, tc.jobName, stale)
		})
	}
}

// TestScheduledJobs_FoundProblemIsStillSuccess pins the other half of the
// matrix: finding a problem is a successful run — the problem already has its
// own record/alert.
func TestScheduledJobs_FoundProblemIsStillSuccess(t *testing.T) {
	t.Run("DB integrity corruption finding", func(t *testing.T) {
		db := dbtest.New(t)
		user := models.User{Username: "found-db-problem", Password: "password123!A", Email: "found-db-problem@example.com"}
		require.NoError(t, db.Create(&user).Error)
		require.NoError(t, db.Create(&models.RelationshipEdge{
			UserID: user.ID, SourceID: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa",
			TargetID: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", Type: "friend_of",
			Source: models.RelationshipSourceUserConfirmed, Confidence: 1,
			Status: models.RelationshipStatusConfirmed, Sensitivity: models.RelationshipSensitivityNormal,
		}).Error)

		stale := seedJobLockAtAge(t, db, models.JobNameDBIntegrityCheck, 23*time.Hour+45*time.Minute)
		cfg := config.Config{DBIntegrityCheckEnabled: true, DBIntegrityCheckIntervalHours: 24}
		require.NoError(t, CheckDBIntegrityScheduled(db, cfg))
		assertJobExecutionSucceeded(t, db, models.JobNameDBIntegrityCheck, stale)

		var data models.OperationalCheckResult
		require.NoError(t, db.Where("check_name = ?", models.CheckNameDataIntegrity).First(&data).Error)
		assert.Equal(t, models.OpCheckStatusFailed, data.Status, "the violation is still recorded")
	})

	t.Run("restore drill row-count mismatch", func(t *testing.T) {
		path := filepath.Join(t.TempDir(), "found-drill-problem.db")
		db := dbtest.NewAt(t, path)
		t.Cleanup(func() {
			if sqlDB, err := db.DB(); err == nil {
				sqlDB.Close()
			}
		})
		user := seedNotes(t, db, "found-drill-problem", 5)

		var injected int32
		require.NoError(t, db.Callback().Row().Before("gorm:row").Register("test:inject-post-snapshot-write", func(tx *gorm.DB) {
			if !strings.Contains(tx.Statement.SQL.String(), `FROM "notes"`) {
				return
			}
			if !atomic.CompareAndSwapInt32(&injected, 0, 1) {
				return
			}
			require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "post-snapshot write", Date: time.Now()}).Error)
		}))
		hits, _ := newTestWebhookServer(t, db, user.ID, EventRestoreDrillFailed)

		stale := seedJobLockAtAge(t, db, models.JobNameRestoreDrill, 168*time.Hour)
		cfg := config.Config{DBPath: path, DBRestoreDrillEnabled: true, DBRestoreDrillIntervalHours: 168}
		require.NoError(t, RunRestoreDrillScheduled(db, cfg))
		assert.Equal(t, int32(1), atomic.LoadInt32(&injected))
		assertJobExecutionSucceeded(t, db, models.JobNameRestoreDrill, stale)

		var ev models.SystemEvent
		require.NoError(t, db.Where("event_type = ?", models.SysEventBackupFailed).Order("id desc").First(&ev).Error)
		require.Eventually(t, func() bool {
			var deliveries int64
			return db.Model(&models.WebhookDelivery{}).Count(&deliveries).Error == nil && deliveries >= 1
		}, 3*time.Second, 10*time.Millisecond, "a mismatch must still notify as before")
		assert.GreaterOrEqual(t, atomic.LoadInt32(hits), int32(1))
	})

	t.Run("Immich one connection fails", func(t *testing.T) {
		db := newImmichJobLockDB(t)
		user, contact := seedImmichUser(t, db)
		fake := newFakeImmichServer(t, "sekret")
		defer fake.Close()
		connectImmichForUser(t, db, user.ID, contact.VCardUID, fake.URL(), "sekret")
		fake.FailWithStatus = http.StatusInternalServerError

		stale := seedJobLockAtAge(t, db, models.JobNameImmichSync, 45*time.Minute)
		require.NoError(t, SyncImmichWithRateLimit(db, immichTestConfig()))
		assertJobExecutionSucceeded(t, db, models.JobNameImmichSync, stale)

		var ic models.ImmichConfig
		require.NoError(t, db.Where("user_id = ?", user.ID).First(&ic).Error)
		assert.Equal(t, "error", ic.LastSyncStatus, "the connection failure is recorded on the connection")
	})

	t.Run("calendar sync one subscription fails", func(t *testing.T) {
		db := dbtest.New(t)
		cfg := calendarTestConfig()
		user := createCalendarTestUser(t, db)
		brokenServer := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			w.WriteHeader(http.StatusServiceUnavailable)
		}))
		defer brokenServer.Close()
		sub := newTestSubscription(t, db, cfg, user.ID, brokenServer.URL+"/cal.ics", "", "")

		stale := seedJobLockAtAge(t, db, models.JobNameCalendarSync, 45*time.Minute)
		require.NoError(t, SyncCalendarsWithRateLimit(db, cfg))
		assertJobExecutionSucceeded(t, db, models.JobNameCalendarSync, stale)

		var refreshed models.CalendarSubscription
		require.NoError(t, db.First(&refreshed, sub.ID).Error)
		assert.Equal(t, models.CalendarSyncStatusError, refreshed.LastSyncStatus,
			"the subscription failure is recorded on the subscription")
	})
}

// TestScheduledJobs_PartlyFailedCadenceRunDoesNotResendWebhooks pins the
// overdue-cadence exception: a failed run does not advance last_run_at, so
// retrying on restart could resend webhooks already emitted. When at least one
// webhook was emitted the lock releases as success (last_run_at advances, the
// next immediate run is skipped) while the returned error still marks job_runs
// failed.
func TestScheduledJobs_PartlyFailedCadenceRunDoesNotResendWebhooks(t *testing.T) {
	db := dbtest.New(t)
	t.Cleanup(WaitForWebhookGoroutines)
	cfg := config.Config{}

	userA := models.User{Username: "cadence-partial-a", Password: "password123!A", Email: "cadence-partial-a@example.com"}
	require.NoError(t, db.Create(&userA).Error)
	contactA := models.Contact{UserID: userA.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contactA).Error)
	seedOverduePolicy(t, db, userA, contactA)

	userB := models.User{Username: "cadence-partial-b", Password: "password123!A", Email: "cadence-partial-b@example.com"}
	require.NoError(t, db.Create(&userB).Error)
	contactB := models.Contact{UserID: userB.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&contactB).Error)
	seedOverduePolicy(t, db, userB, contactB)

	var hits int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		atomic.AddInt32(&hits, 1)
		w.WriteHeader(http.StatusOK)
	}))
	defer server.Close()
	require.NoError(t, db.Create(&models.Webhook{
		UserID: userA.ID, Name: "vikunja", URL: server.URL,
		Events: []string{"cadence.overdue"}, Secret: "s", IsActive: true,
	}).Error)

	stale := seedJobLockAtAge(t, db, models.JobNameCadenceOverdue, 23*time.Hour+45*time.Minute)
	// Loading user B's contact row fails (unreadable card), while user A's
	// data loads and emits its webhook.
	require.NoError(t, db.Exec(`UPDATE contacts SET card = '{not valid json' WHERE id = ?`, contactB.ID).Error)

	emitted, runErr := ProcessOverdueCadences(db, cfg)
	require.Error(t, runErr, "loading user B's data failed, so the run must report failure")
	assert.GreaterOrEqual(t, emitted, 1, "user A's overdue cadence must still emit its webhook")
	assertJobExecutionSucceeded(t, db, models.JobNameCadenceOverdue, stale)

	WaitForWebhookGoroutines()
	assert.GreaterOrEqual(t, atomic.LoadInt32(&hits), int32(1), "user A's webhook must be delivered")

	emittedAgain, errAgain := ProcessOverdueCadences(db, cfg)
	require.ErrorIs(t, errAgain, ErrJobSkipped, "an immediate second run must be skipped")
	assert.Zero(t, emittedAgain)
	WaitForWebhookGoroutines()
	assert.Equal(t, int32(1), atomic.LoadInt32(&hits), "the webhook must not be sent twice")
}

// TestScheduledJobs_SkippedAndDisabledOutcomesUnchanged pins that skipped and
// disabled runs keep their existing recording semantics.
func TestScheduledJobs_SkippedAndDisabledOutcomesUnchanged(t *testing.T) {
	t.Run("skipped runs return ErrJobSkipped and record deduped", func(t *testing.T) {
		cases := []struct {
			jobName string
			run     func(db *gorm.DB) error
		}{
			{models.JobNameCadenceOverdue, func(db *gorm.DB) error {
				_, err := ProcessOverdueCadences(db, config.Config{})
				return err
			}},
			{models.JobNameReachOutDetection, func(db *gorm.DB) error {
				_, err := DetectReachOutSuggestions(db, config.Config{})
				return err
			}},
			{models.JobNameAlertEval, func(db *gorm.DB) error {
				return EvaluateAlerts(db, config.Config{AlertingEnabled: true, AlertEvalIntervalMinutes: 15})
			}},
			{models.JobNameDBIntegrityCheck, func(db *gorm.DB) error {
				return CheckDBIntegrityScheduled(db, config.Config{DBIntegrityCheckEnabled: true, DBIntegrityCheckIntervalHours: 24})
			}},
			{models.JobNameImmichSync, func(db *gorm.DB) error {
				return SyncImmichWithRateLimit(db, immichTestConfig())
			}},
			{models.JobNameRestoreDrill, func(db *gorm.DB) error {
				return RunRestoreDrillScheduled(db, config.Config{DBRestoreDrillEnabled: true, DBRestoreDrillIntervalHours: 168})
			}},
			{models.JobNameStorageSample, func(db *gorm.DB) error {
				return RecordStorageSampleScheduled(db, storageSampleConfigForTest(t))
			}},
			{models.JobNameWebhookRetries, func(db *gorm.DB) error {
				return ProcessWebhookRetries(db, config.Config{})
			}},
			{models.JobNameCalendarSync, func(db *gorm.DB) error {
				return SyncCalendarsWithRateLimit(db, calendarTestConfig())
			}},
		}
		for _, tc := range cases {
			t.Run(tc.jobName, func(t *testing.T) {
				db := dbtest.New(t)
				require.NoError(t, db.Create(&models.JobExecution{
					JobName:     tc.jobName,
					LastRunAt:   time.Now(),
					LastOutcome: models.JobOutcomeRan,
				}).Error)
				err := tc.run(db)
				require.ErrorIs(t, err, ErrJobSkipped)
				var job models.JobExecution
				require.NoError(t, db.Where("job_name = ?", tc.jobName).First(&job).Error)
				assert.Equal(t, models.JobOutcomeDeduped, job.LastOutcome)
				assert.Nil(t, job.LockedAt)
			})
		}
	})

	t.Run("disabled runs return nil and touch no job row", func(t *testing.T) {
		cases := []struct {
			name    string
			jobName string
			run     func(db *gorm.DB) error
		}{
			{"alert evaluation", models.JobNameAlertEval, func(db *gorm.DB) error {
				return EvaluateAlerts(db, config.Config{AlertingEnabled: false})
			}},
			{"DB integrity", models.JobNameDBIntegrityCheck, func(db *gorm.DB) error {
				return CheckDBIntegrityScheduled(db, config.Config{DBIntegrityCheckEnabled: false})
			}},
			{"restore drill", models.JobNameRestoreDrill, func(db *gorm.DB) error {
				return RunRestoreDrillScheduled(db, config.Config{DBRestoreDrillEnabled: false})
			}},
		}
		for _, tc := range cases {
			t.Run(tc.name, func(t *testing.T) {
				db := dbtest.New(t)
				require.NoError(t, tc.run(db))
				var count int64
				require.NoError(t, db.Model(&models.JobExecution{}).Where("job_name = ?", tc.jobName).Count(&count).Error)
				assert.Zero(t, count, "a disabled job must never touch job_executions")
			})
		}
	})
}

// scheduledJobFaultCases lists every job whose entry point must return the
// lock-acquire and lock-release failures from issue #4098, with the minimal
// configuration each needs to reach the lock when the feature is enabled.
func scheduledJobFaultCases() []struct {
	name    string
	jobName string
	cfg     func(t *testing.T) config.Config
	run     func(db *gorm.DB, cfg config.Config) error
} {
	return []struct {
		name    string
		jobName string
		cfg     func(t *testing.T) config.Config
		run     func(db *gorm.DB, cfg config.Config) error
	}{
		{
			name:    "overdue cadences",
			jobName: models.JobNameCadenceOverdue,
			cfg:     func(t *testing.T) config.Config { return config.Config{} },
			run: func(db *gorm.DB, cfg config.Config) error {
				_, err := ProcessOverdueCadences(db, cfg)
				return err
			},
		},
		{
			name:    "reach-out detection",
			jobName: models.JobNameReachOutDetection,
			cfg:     func(t *testing.T) config.Config { return config.Config{} },
			run: func(db *gorm.DB, cfg config.Config) error {
				_, err := DetectReachOutSuggestions(db, cfg)
				return err
			},
		},
		{
			name:    "alert evaluation",
			jobName: models.JobNameAlertEval,
			cfg: func(t *testing.T) config.Config {
				return alertTestConfig(filepath.Join(t.TempDir(), "alerts.db"))
			},
			run: func(db *gorm.DB, cfg config.Config) error {
				return EvaluateAlerts(db, cfg)
			},
		},
		{
			name:    "DB integrity check",
			jobName: models.JobNameDBIntegrityCheck,
			cfg: func(t *testing.T) config.Config {
				return config.Config{DBIntegrityCheckEnabled: true, DBIntegrityCheckIntervalHours: 24}
			},
			run: func(db *gorm.DB, cfg config.Config) error {
				return CheckDBIntegrityScheduled(db, cfg)
			},
		},
		{
			name:    "Immich sync",
			jobName: models.JobNameImmichSync,
			cfg:     func(t *testing.T) config.Config { return immichTestConfig() },
			run: func(db *gorm.DB, cfg config.Config) error {
				return SyncImmichWithRateLimit(db, cfg)
			},
		},
		{
			name:    "restore drill",
			jobName: models.JobNameRestoreDrill,
			cfg: func(t *testing.T) config.Config {
				return config.Config{
					DBPath:                      filepath.Join(t.TempDir(), "missing.db"),
					DBRestoreDrillEnabled:       true,
					DBRestoreDrillIntervalHours: 168,
				}
			},
			run: func(db *gorm.DB, cfg config.Config) error {
				return RunRestoreDrillScheduled(db, cfg)
			},
		},
		{
			name:    "storage sample",
			jobName: models.JobNameStorageSample,
			cfg:     func(t *testing.T) config.Config { return storageSampleConfigForTest(t) },
			run: func(db *gorm.DB, cfg config.Config) error {
				return RecordStorageSampleScheduled(db, cfg)
			},
		},
		{
			name:    "webhook retries",
			jobName: models.JobNameWebhookRetries,
			cfg:     func(t *testing.T) config.Config { return config.Config{} },
			run: func(db *gorm.DB, cfg config.Config) error {
				return ProcessWebhookRetries(db, cfg)
			},
		},
		{
			name:    "calendar sync",
			jobName: models.JobNameCalendarSync,
			cfg:     func(t *testing.T) config.Config { return calendarTestConfig() },
			run: func(db *gorm.DB, cfg config.Config) error {
				return SyncCalendarsWithRateLimit(db, cfg)
			},
		},
	}
}

// failJobExecutionQueriesAfterFirst fails every job_executions query after the
// acquire lookup, so a job that runs its work still reaches releaseJobLock and
// its release-failure branch is exercised.
func failJobExecutionQueriesAfterFirst(t *testing.T, db *gorm.DB) {
	t.Helper()
	var calls int32
	name := "test:fail-job-execution-queries-after-first"
	fail := func(tx *gorm.DB) {
		if tx.Statement.Table == "job_executions" && atomic.AddInt32(&calls, 1) > 1 {
			_ = tx.AddError(errors.New("injected job_executions query failure"))
		}
	}
	require.NoError(t, db.Callback().Query().Before("gorm:query").Register(name, fail))
	require.NoError(t, db.Callback().Row().Before("gorm:row").Register(name, fail))
	t.Cleanup(func() {
		_ = db.Callback().Query().Remove(name)
		_ = db.Callback().Row().Remove(name)
	})
}

func TestScheduledJobs_LockAcquisitionFailureIsReturned(t *testing.T) {
	for _, tc := range scheduledJobFaultCases() {
		t.Run(tc.name, func(t *testing.T) {
			db := dbtest.New(t)
			dbtest.HideTable(t, db, "job_executions")
			cfg := tc.cfg(t)

			err := tc.run(db, cfg)
			require.Error(t, err, "an unreadable job lock must be returned, not swallowed")
			assert.NotErrorIs(t, err, ErrJobSkipped)
		})
	}
}

func TestScheduledJobs_ReleaseFailureIsReturned(t *testing.T) {
	for _, tc := range scheduledJobFaultCases() {
		t.Run(tc.name, func(t *testing.T) {
			db := dbtest.New(t)
			seedJobLockAtAge(t, db, tc.jobName, 1000*time.Hour)
			failJobExecutionQueriesAfterFirst(t, db)
			cfg := tc.cfg(t)

			err := tc.run(db, cfg)
			require.ErrorContains(t, err, "injected job_executions query failure",
				"a failed lock release must be joined into the job's returned error")
		})
	}
}

func TestScheduledJobs_CadenceActivityLoadFailureIsReturned(t *testing.T) {
	db := dbtest.New(t)
	user := models.User{Username: "cadence-activity-fail", Password: "password123!A", Email: "cadence-activity-fail@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	seedOverduePolicy(t, db, user, contact)
	stale := seedJobLockAtAge(t, db, models.JobNameCadenceOverdue, 23*time.Hour+45*time.Minute)

	dbtest.HideTable(t, db, "activities")
	emitted, err := ProcessOverdueCadences(db, config.Config{})
	require.Error(t, err, "failing to load a user's activities must fail the run")
	assert.Zero(t, emitted)
	assert.Contains(t, err.Error(), "loading activities for user")
	assertJobExecutionFailed(t, db, models.JobNameCadenceOverdue, stale)
}

func TestScheduledJobs_ReachOutPerContactAndUserFailuresAreReturned(t *testing.T) {
	db := dbtest.New(t)
	user := models.User{Username: "reachout-bad-snapshot", Password: "password123!A", Email: "reachout-bad-snapshot@example.com"}
	require.NoError(t, db.Create(&user).Error)
	// An unparseable before-snapshot makes processContactBaseline fail for one
	// contact; the per-contact error must reach both the user loop and the job.
	require.NoError(t, db.Create(&models.AuditEvent{
		UserID:         user.ID,
		EntityType:     models.AuditEntityContact,
		EntityID:       "bad-snapshot-contact",
		Operation:      models.AuditOpUpdate,
		BeforeSnapshot: "{not-json",
		CreatedAt:      time.Now().UTC(),
		UpdatedAt:      time.Now().UTC(),
	}).Error)
	stale := seedJobLockAtAge(t, db, models.JobNameReachOutDetection, 1000*time.Hour)

	created, err := DetectReachOutSuggestions(db, config.Config{})
	require.Error(t, err, "a per-contact processing failure must fail the run")
	assert.Zero(t, created)
	assert.Contains(t, err.Error(), "parsing before-snapshot")
	assert.Contains(t, err.Error(), "contact bad-snapshot-contact")
	assert.Contains(t, err.Error(), "user ")
	assertJobExecutionFailed(t, db, models.JobNameReachOutDetection, stale)
}

func TestScheduledJobs_StorageIntegrityPassErrorIsReturned(t *testing.T) {
	db := dbtest.New(t)
	stale := seedJobLockAtAge(t, db, models.JobNameDBIntegrityCheck, 23*time.Hour+45*time.Minute)
	fail := func(tx *gorm.DB) {
		if strings.Contains(tx.Statement.SQL.String(), "PRAGMA integrity_check") {
			_ = tx.AddError(errors.New("injected pragma failure"))
		}
	}
	for _, register := range []func() error{
		func() error {
			return db.Callback().Raw().Before("gorm:raw").Register("test:fail-storage-pragma-raw", fail)
		},
		func() error {
			return db.Callback().Query().Before("gorm:query").Register("test:fail-storage-pragma-query", fail)
		},
		func() error {
			return db.Callback().Row().Before("gorm:row").Register("test:fail-storage-pragma-row", fail)
		},
	} {
		require.NoError(t, register())
	}
	t.Cleanup(func() {
		_ = db.Callback().Raw().Remove("test:fail-storage-pragma-raw")
		_ = db.Callback().Query().Remove("test:fail-storage-pragma-query")
		_ = db.Callback().Row().Remove("test:fail-storage-pragma-row")
	})

	cfg := config.Config{DBIntegrityCheckEnabled: true, DBIntegrityCheckIntervalHours: 24}
	err := CheckDBIntegrityScheduled(db, cfg)
	require.ErrorContains(t, err, "storage integrity check could not run")
	assertJobExecutionFailed(t, db, models.JobNameDBIntegrityCheck, stale)
}
