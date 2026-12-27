package embedded

import (
	"fmt"
	"path/filepath"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/models"

	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4098: the seven task wrappers that used to discard the service
// result must pass the error through to execJob so job_runs.result is
// failure (and job_executions.last_outcome is failed) when the underlying work
// cannot run. Mirrors TestPurgeTaskWrappers_PropagateFailureToJobRuns (#975).
func TestScheduledJobTaskWrappers_PropagateFailureToJobRuns(t *testing.T) {
	failQueriesOnTable := func(t *testing.T, db *gorm.DB, table string) {
		t.Helper()
		name := "test:embedded:fail-queries:" + table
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
	failCreatesOnTable := func(t *testing.T, db *gorm.DB, table string) {
		t.Helper()
		name := "test:embedded:fail-creates:" + table
		require.NoError(t, db.Callback().Create().Before("gorm:create").Register(name, func(tx *gorm.DB) {
			if tx.Statement.Table == table {
				_ = tx.AddError(fmt.Errorf("injected write failure on %s", table))
			}
		}))
		t.Cleanup(func() { _ = db.Callback().Create().Remove(name) })
	}

	cases := []struct {
		name    string
		jobName string
		cfg     func(t *testing.T) config.Config
		inject  func(t *testing.T, db *gorm.DB)
		task    func(db *gorm.DB, cfg config.Config) func() error
	}{
		{
			name:    "overdue cadences",
			jobName: models.JobNameCadenceOverdue,
			cfg:     func(t *testing.T) config.Config { return config.Config{} },
			inject:  func(t *testing.T, db *gorm.DB) { failQueriesOnTable(t, db, "cadence_policies") },
			task: func(db *gorm.DB, cfg config.Config) func() error {
				task := cadenceOverdueTask(db, cfg)
				return func() error { _, err := task(); return err }
			},
		},
		{
			name:    "reach-out detection",
			jobName: models.JobNameReachOutDetection,
			cfg:     func(t *testing.T) config.Config { return config.Config{} },
			inject:  func(t *testing.T, db *gorm.DB) { failQueriesOnTable(t, db, "audit_events") },
			task: func(db *gorm.DB, cfg config.Config) func() error {
				task := reachOutTask(db, cfg)
				return func() error { _, err := task(); return err }
			},
		},
		{
			name:    "alert evaluation",
			jobName: models.JobNameAlertEval,
			cfg: func(t *testing.T) config.Config {
				return config.Config{AlertingEnabled: true, AlertEvalIntervalMinutes: 15}
			},
			inject: func(t *testing.T, db *gorm.DB) { failQueriesOnTable(t, db, "system_events") },
			task:   alertEvalTask,
		},
		{
			name:    "DB integrity check",
			jobName: models.JobNameDBIntegrityCheck,
			cfg: func(t *testing.T) config.Config {
				return config.Config{DBIntegrityCheckEnabled: true, DBIntegrityCheckIntervalHours: 24}
			},
			inject: func(t *testing.T, db *gorm.DB) { failQueriesOnTable(t, db, "audit_events") },
			task:   dbIntegrityTask,
		},
		{
			name:    "Immich sync",
			jobName: models.JobNameImmichSync,
			cfg:     func(t *testing.T) config.Config { return config.Config{} },
			inject:  func(t *testing.T, db *gorm.DB) { failQueriesOnTable(t, db, "immich_configs") },
			task:    immichSyncTask,
		},
		{
			name:    "restore drill",
			jobName: models.JobNameRestoreDrill,
			cfg: func(t *testing.T) config.Config {
				return config.Config{
					DBPath:                      filepath.Join(t.TempDir(), "missing.db"),
					DBRestoreDrillEnabled:       true,
					DBRestoreDrillIntervalHours: 24,
				}
			},
			inject: func(t *testing.T, db *gorm.DB) {},
			task:   restoreDrillTask,
		},
		{
			name:    "storage sample",
			jobName: models.JobNameStorageSample,
			cfg: func(t *testing.T) config.Config {
				dir := t.TempDir()
				return config.Config{
					DBPath:          filepath.Join(dir, "x.db"),
					ProfilePhotoDir: filepath.Join(dir, "photos"),
					AttachmentsDir:  filepath.Join(dir, "attachments"),
				}
			},
			inject: func(t *testing.T, db *gorm.DB) { failCreatesOnTable(t, db, "storage_samples") },
			task:   storageSampleTask,
		},
		{
			name:    "webhook retries",
			jobName: models.JobNameWebhookRetries,
			cfg:     func(t *testing.T) config.Config { return config.Config{} },
			inject:  func(t *testing.T, db *gorm.DB) { failQueriesOnTable(t, db, "webhook_deliveries") },
			task:    webhookRetriesTask,
		},
		{
			name:    "calendar sync",
			jobName: models.JobNameCalendarSync,
			cfg:     func(t *testing.T) config.Config { return config.Config{} },
			inject:  func(t *testing.T, db *gorm.DB) { failQueriesOnTable(t, db, "calendar_subscriptions") },
			task:    calendarSyncTask,
		},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			db := newMainTestDB(t)
			require.NoError(t, db.Create(&models.JobExecution{
				JobName:     tc.jobName,
				LastRunAt:   time.Now().Add(-1000 * time.Hour),
				LastOutcome: models.JobOutcomeRan,
			}).Error)
			cfg := tc.cfg(t)
			tc.inject(t, db)

			runJob(db, tc.jobName, models.JobTriggerScheduled, tc.task(db, cfg))

			var run models.JobRun
			require.NoError(t, db.Where("job_name = ?", tc.jobName).First(&run).Error)
			require.Equal(t, models.JobRunResultFailure, run.Result,
				"a failing scheduled job must record job_runs.result=failure, not success")
			require.NotEmpty(t, run.Error)

			var exec models.JobExecution
			require.NoError(t, db.Where("job_name = ?", tc.jobName).First(&exec).Error)
			require.Equal(t, models.JobOutcomeFailed, exec.LastOutcome,
				"a failing scheduled job must finalize the job lock as failed")
		})
	}
}

// TestCadenceOverdueTask_PartlyFailedRunRecordsFailureAndStaysSkipped pins the
// issue #4098 partial-cadence exception end-to-end through execJob: job_runs
// records failure (the returned error reaches the task wrapper), while the
// presence of an emitted webhook makes the lock release as success so an
// immediate second run is skipped instead of resending webhooks.
func TestCadenceOverdueTask_PartlyFailedRunRecordsFailureAndStaysSkipped(t *testing.T) {
	db := newMainTestDB(t)
	cfg := config.Config{}

	userA := models.User{Username: "partial-embedded-a", Password: "password123!A", Email: "partial-embedded-a@example.com"}
	require.NoError(t, db.Create(&userA).Error)
	contactA := models.Contact{UserID: userA.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contactA).Error)
	activity := models.Activity{
		UserID: userA.ID, Title: "Last call", Date: time.Now().AddDate(0, 0, -40),
		Type: models.InteractionTypeCall, Contacts: []models.Contact{contactA},
	}
	require.NoError(t, db.Create(&activity).Error)
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: userA.ID, EntityID: contactA.VCardUID, TargetIntervalDays: 30,
	}).Error)

	userB := models.User{Username: "partial-embedded-b", Password: "password123!A", Email: "partial-embedded-b@example.com"}
	require.NoError(t, db.Create(&userB).Error)
	contactB := models.Contact{UserID: userB.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&contactB).Error)
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: userB.ID, EntityID: contactB.VCardUID, TargetIntervalDays: 30,
	}).Error)
	// User B's contact card cannot be decoded, so loading user B's data fails
	// while user A's overdue cadence still emits a webhook.
	require.NoError(t, db.Exec(`UPDATE contacts SET card = '{not valid json' WHERE id = ?`, contactB.ID).Error)

	stale := time.Now().Add(-(23*time.Hour + 45*time.Minute)).UTC()
	require.NoError(t, db.Create(&models.JobExecution{
		JobName: models.JobNameCadenceOverdue, LastRunAt: stale, LastOutcome: models.JobOutcomeRan,
	}).Error)

	runJobReport(db, models.JobNameCadenceOverdue, models.JobTriggerScheduled, cadenceOverdueTask(db, cfg))

	var runs []models.JobRun
	require.NoError(t, db.Where("job_name = ?", models.JobNameCadenceOverdue).Order("id DESC").Find(&runs).Error)
	require.NotEmpty(t, runs)
	require.Equal(t, models.JobRunResultFailure, runs[0].Result,
		"the returned error must reach execJob so job_runs records failure")

	var exec models.JobExecution
	require.NoError(t, db.Where("job_name = ?", models.JobNameCadenceOverdue).First(&exec).Error)
	require.Equal(t, models.JobOutcomeRan, exec.LastOutcome,
		"with a webhook emitted the lock releases as success so the next boot will not resend it")
	require.Greater(t, exec.LastRunAt.Unix(), stale.Unix(), "last_run_at advances so the immediate next run is skipped")

	runJobReport(db, models.JobNameCadenceOverdue, models.JobTriggerScheduled, cadenceOverdueTask(db, cfg))
	require.NoError(t, db.Where("job_name = ?", models.JobNameCadenceOverdue).Order("id DESC").Find(&runs).Error)
	require.Equal(t, models.JobRunResultSkipped, runs[0].Result,
		"an immediate second run must be skipped")
}
