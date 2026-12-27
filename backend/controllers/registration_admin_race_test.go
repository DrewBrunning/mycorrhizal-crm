package controllers

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4071: the bootstrap-admin rule must be a single transaction so two
// concurrent first registrations cannot both see zero users and both become
// admin. Each repetition runs against a fresh real migrated file-backed
// database opened with the production DSN options (dbtest uses
// database.OpenMigratedFile, the production openDSN family with
// _txlock=immediate).

func newConcurrentRegisterEnv(t *testing.T, cfg *config.Config) (*gorm.DB, *gin.Engine) {
	t.Helper()
	gin.SetMode(gin.ReleaseMode)
	// The production recorder is async; matching it here keeps the audit chain
	// off the request's write lock while the registrations race.
	db := dbtest.New(t, dbtest.WithAsyncAudit())
	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("cfg", *cfg)
		c.Next()
	})
	router.POST("/register", middleware.ValidateJSONMiddleware(&models.UserRegistrationInput{}), RegisterUser(cfg))
	return db, router
}

func TestReviewAuth_ConcurrentFirstRegistrationsProduceOneAdmin(t *testing.T) {
	const (
		workers     = 8
		repetitions = 20
	)

	for rep := 0; rep < repetitions; rep++ {
		t.Run(fmt.Sprintf("rep_%02d", rep), func(t *testing.T) {
			db, router := newConcurrentRegisterEnv(t, &config.Config{})

			// Deterministic fail-first seam: pause the first request after its
			// count query until a second count is observed, or for at most
			// 200 ms so the fixed (transactional) code completes normally.
			// On the old check-then-insert code the second request still sees
			// zero users while the first is paused.
			var countCalls atomic.Int32
			secondCount := make(chan struct{})
			var closeSecond sync.Once
			require.NoError(t, db.Callback().Query().After("gorm:query").Register(
				"review_auth:pause_first_user_count",
				func(tx *gorm.DB) {
					sql := strings.ToLower(tx.Statement.SQL.String())
					if tx.Statement.Table != "users" || !strings.Contains(sql, "count(") {
						return
					}
					n := countCalls.Add(1)
					if n == 1 {
						select {
						case <-secondCount:
						case <-time.After(200 * time.Millisecond):
						}
						return
					}
					closeSecond.Do(func() { close(secondCount) })
				},
			))

			type result struct {
				status int
				body   string
			}
			results := make([]result, workers)
			start := make(chan struct{})
			var wg sync.WaitGroup
			for i := 0; i < workers; i++ {
				wg.Add(1)
				go func() {
					defer wg.Done()
					body, err := json.Marshal(models.UserRegistrationInput{
						Username: fmt.Sprintf("racer-r%d-u%d", rep, i),
						Email:    fmt.Sprintf("racer-r%d-u%d@example.com", rep, i),
						Password: strongPassword,
					})
					if err != nil {
						results[i] = result{status: -1, body: err.Error()}
						return
					}
					req, err := http.NewRequest(http.MethodPost, "/register", bytes.NewReader(body))
					if err != nil {
						results[i] = result{status: -2, body: err.Error()}
						return
					}
					req.Header.Set("Content-Type", "application/json")
					w := httptest.NewRecorder()
					<-start
					router.ServeHTTP(w, req)
					results[i] = result{status: w.Code, body: w.Body.String()}
				}()
			}
			close(start)
			wg.Wait()

			for i, r := range results {
				require.Equal(t, http.StatusCreated, r.status, "worker %d body: %s", i, r.body)
			}

			var userCount, adminCount int64
			require.NoError(t, db.Model(&models.User{}).Count(&userCount).Error)
			require.NoError(t, db.Model(&models.User{}).Where("is_admin = ?", true).Count(&adminCount).Error)
			assert.EqualValues(t, workers, userCount, "every concurrent registration must persist")
			assert.EqualValues(t, 1, adminCount, "exactly one first registration may become admin")
		})
	}
}

// Issue #4071 BDD: a failed first registration must not consume the admin
// grant. The failure is injected inside the transaction's create statement.
func TestReviewAuth_FailedFirstRegistrationDoesNotConsumeAdminGrant(t *testing.T) {
	db, router := newRegisterRouter(t, &config.Config{})

	var failedOnce atomic.Bool
	require.NoError(t, db.Callback().Create().Before("gorm:create").Register(
		"review_auth:fail_first_user_create",
		func(tx *gorm.DB) {
			if tx.Statement.Table != "users" {
				return
			}
			if failedOnce.CompareAndSwap(false, true) {
				tx.AddError(errors.New("simulated create failure"))
			}
		},
	))

	w := postRegister(t, router, models.UserRegistrationInput{
		Username: "first-attempt",
		Email:    "first-attempt@example.com",
		Password: strongPassword,
	})
	require.Equal(t, http.StatusConflict, w.Code, w.Body.String())

	var afterFailure int64
	require.NoError(t, db.Model(&models.User{}).Count(&afterFailure).Error)
	assert.Zero(t, afterFailure, "a rolled-back registration must leave no user row")

	w = postRegister(t, router, models.UserRegistrationInput{
		Username: "second-attempt",
		Email:    "second-attempt@example.com",
		Password: strongPassword,
	})
	require.Equal(t, http.StatusCreated, w.Code, w.Body.String())

	var winner models.User
	require.NoError(t, db.Where("username = ?", "second-attempt").First(&winner).Error)
	assert.True(t, winner.IsAdmin, "the successful first registration must receive admin after an earlier rollback")
}

// Issue #4071: a create failure (duplicate email) keeps the pre-existing 409
// error body rather than leaking the transaction change.
func TestReviewAuth_RegistrationDuplicateEmailErrorBodyUnchanged(t *testing.T) {
	db, router := newRegisterRouter(t, &config.Config{})

	w := postRegister(t, router, models.UserRegistrationInput{
		Username: "original",
		Email:    "dup@example.com",
		Password: strongPassword,
	})
	require.Equal(t, http.StatusCreated, w.Code, w.Body.String())

	w = postRegister(t, router, models.UserRegistrationInput{
		Username: "different-username",
		Email:    "dup@example.com",
		Password: strongPassword,
	})
	require.Equal(t, http.StatusConflict, w.Code, w.Body.String())

	var body struct {
		Error struct {
			Code       string         `json:"code"`
			Message    string         `json:"message"`
			ReasonCode string         `json:"reason_code"`
			Details    map[string]any `json:"details"`
		} `json:"error"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body), "body: %s", w.Body.String())
	assert.Equal(t, "ALREADY_EXISTS", body.Error.Code)
	assert.Equal(t, "User already exists", body.Error.Message)
	assert.Equal(t, "account_user_already_exists", body.Error.ReasonCode)
	assert.Equal(t, "dup@example.com", body.Error.Details["email"])

	var count int64
	require.NoError(t, db.Model(&models.User{}).Count(&count).Error)
	assert.EqualValues(t, 1, count, "the duplicate registration must not persist a second row")
}
