package controllers

import (
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// seedInterleavedAuditChain records audit events for the given users in
// round-robin order (so each user's rows are interleaved in the global chain),
// re-links the chain, and returns the ids of every row that belongs to the
// bystanders. The recorder is synchronous so the rows exist before the delete.
func seedInterleavedAuditChain(t *testing.T, db *gorm.DB, bystanders []models.User, target models.User) []uint {
	t.Helper()
	models.NewAuditRecorder(db, models.WithSync())
	users := append([]models.User{target}, bystanders...)
	for round := 0; round < 3; round++ {
		for _, u := range users {
			models.RecordAuditEvent(db, models.AuditEntityUser, strconv.Itoa(round)+"-"+u.Username, models.AuditOpUpdate, u.ID)
		}
	}
	require.NoError(t, models.RecomputeAuditChain(db))
	gaps, err := models.VerifyAuditChain(db)
	require.NoError(t, err)
	require.Empty(t, gaps, "the seeded chain must start valid")

	var ids []uint
	for _, u := range bystanders {
		var rows []uint
		require.NoError(t, db.Model(&models.AuditEvent{}).Where("user_id = ?", u.ID).Order("id asc").Pluck("id", &rows).Error)
		require.NotEmpty(t, rows)
		ids = append(ids, rows...)
	}
	return ids
}

func assertChainIntactAfterUserDelete(t *testing.T, db *gorm.DB, target models.User, bystanderIDs []uint) {
	t.Helper()
	var targetRows int64
	require.NoError(t, db.Model(&models.AuditEvent{}).Where("user_id = ?", target.ID).Count(&targetRows).Error)
	assert.Zero(t, targetRows, "the FK cascade removes the deleted user's audit rows")

	gaps, err := models.VerifyAuditChain(db)
	require.NoError(t, err)
	assert.Empty(t, gaps, "deleting a user must re-link the global audit chain (issue #3444)")

	var surviving []uint
	require.NoError(t, db.Model(&models.AuditEvent{}).Where("id IN ?", bystanderIDs).Order("id asc").Pluck("id", &surviving).Error)
	assert.ElementsMatch(t, bystanderIDs, surviving, "bystanders' audit rows keep their ids")
}

func TestDeleteUser_KeepsAuditChainValid(t *testing.T) {
	gin.SetMode(gin.ReleaseMode)
	db := dbtest.New(t)
	models.DisableAudit(db)
	admin := seedCascadeUser(t, db, "chain-admin")
	target := seedCascadeUser(t, db, "chain-target")
	bystander := seedCascadeUser(t, db, "chain-bystander")
	ids := seedInterleavedAuditChain(t, db, []models.User{admin, bystander}, target)

	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", admin.ID)
		c.Next()
	})
	router.DELETE("/users/:id", DeleteUser)
	req, _ := http.NewRequest("DELETE", "/users/"+strconv.FormatUint(uint64(target.ID), 10), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	assertChainIntactAfterUserDelete(t, db, target, ids)
}

func TestDeleteOwnAccount_KeepsAuditChainValid(t *testing.T) {
	gin.SetMode(gin.ReleaseMode)
	db := dbtest.New(t)
	models.DisableAudit(db)
	cfg := &config.Config{JWTSecretKey: testJWTSecret, JWTExpiryHours: 24}
	admin := seedDeleteAccountUser(t, db, "chain-self-admin", true)
	target := seedDeleteAccountUser(t, db, "chain-self-target", false)
	bystander := seedDeleteAccountUser(t, db, "chain-self-bystander", false)
	ids := seedInterleavedAuditChain(t, db, []models.User{admin, bystander}, target)

	router := selfDeleteRouter(db, cfg, target.ID, true)
	w, _ := doRequest(router, deleteAccountRequest("", map[string]string{"current_password": strongPassword}))
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	assertChainIntactAfterUserDelete(t, db, target, ids)
}

// Issue #3744: deleting a user on an already-broken chain must not launder the
// earlier break.
func TestDeleteUser_BrokenChainNotLaundered(t *testing.T) {
	gin.SetMode(gin.ReleaseMode)
	db := dbtest.New(t)
	models.DisableAudit(db)
	admin := seedCascadeUser(t, db, "brk-admin")
	target := seedCascadeUser(t, db, "brk-target")
	bystander := seedCascadeUser(t, db, "brk-bystander")
	seedInterleavedAuditChain(t, db, []models.User{admin, bystander}, target)

	var victim models.AuditEvent
	require.NoError(t, db.Where("user_id = ?", bystander.ID).Order("id desc").First(&victim).Error)
	require.NoError(t, db.Exec("DROP TRIGGER IF EXISTS audit_events_no_update").Error)
	require.NoError(t, db.Exec("UPDATE audit_events SET entity_id = 'tampered' WHERE id = ?", victim.ID).Error)
	require.NoError(t, db.Exec("CREATE TRIGGER audit_events_no_update BEFORE UPDATE ON audit_events BEGIN SELECT RAISE(ABORT, 'audit_events is append-only: UPDATE is not allowed'); END").Error)

	router := gin.New()
	router.Use(func(c *gin.Context) { c.Set("db", db); c.Set("userID", admin.ID); c.Next() })
	router.DELETE("/users/:id", DeleteUser)
	req, _ := http.NewRequest("DELETE", "/users/"+strconv.FormatUint(uint64(target.ID), 10), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	gaps, err := models.VerifyAuditChain(db)
	require.NoError(t, err)
	require.NotEmpty(t, gaps, "the user delete must not erase an earlier tamper")
}
