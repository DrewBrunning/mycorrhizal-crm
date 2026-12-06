package controllers

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// adminDeviceGrantRouter mounts the admin device-grant surface on setupRouter's
// seeded acting user. AdminMiddleware is exercised by routes tests; these tests
// pin handler ownership/scoping behaviour.
func adminDeviceGrantRouter(t *testing.T) (*gorm.DB, *gin.Engine) {
	t.Helper()
	db, router := setupRouter(t)
	router.GET("/users/:id/device-grants", AdminListUserDeviceGrants)
	router.POST("/users/:id/device-grants/revoke-all", AdminRevokeAllUserDeviceGrants)
	router.DELETE("/users/:id/device-grants/:grant_id", AdminRevokeUserDeviceGrant)
	return db, router
}

func seedDeviceGrant(t *testing.T, db *gorm.DB, userID uint, label string, revoked bool) models.DeviceGrant {
	t.Helper()
	grant := models.DeviceGrant{
		UserID:    userID,
		TokenHash: fmt.Sprintf("hash-%s-%d", label, time.Now().UnixNano()),
		Label:     label,
	}
	if revoked {
		now := time.Now()
		grant.RevokedAt = &now
	}
	require.NoError(t, db.Create(&grant).Error)
	return grant
}

func adminDoRequest(t *testing.T, router http.Handler, method, path string) *httptest.ResponseRecorder {
	t.Helper()
	req, err := http.NewRequest(method, path, nil)
	require.NoError(t, err)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	return w
}

func decodeDeviceGrantList(t *testing.T, w *httptest.ResponseRecorder) []models.DeviceGrantResponse {
	t.Helper()
	var response struct {
		DeviceGrants []models.DeviceGrantResponse `json:"device_grants"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &response))
	return response.DeviceGrants
}

func TestAdminDeviceGrants_ListScopesToTargetAndOmitsRevoked(t *testing.T) {
	db, router := adminDeviceGrantRouter(t)

	var actor models.User
	require.NoError(t, db.First(&actor).Error)
	target := models.User{Username: "grant-target", Email: "grant-target@example.com", Password: "x"}
	other := models.User{Username: "grant-other", Email: "grant-other@example.com", Password: "x"}
	require.NoError(t, db.Create(&target).Error)
	require.NoError(t, db.Create(&other).Error)

	active := seedDeviceGrant(t, db, target.ID, "Pixel 8a", false)
	seedDeviceGrant(t, db, target.ID, "old tablet", true)
	seedDeviceGrant(t, db, other.ID, "someone else's phone", false)
	seedDeviceGrant(t, db, actor.ID, "admin's own phone", false)

	w := adminDoRequest(t, router, http.MethodGet, "/users/"+strconv.Itoa(int(target.ID))+"/device-grants")
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	grants := decodeDeviceGrantList(t, w)
	require.Len(t, grants, 1)
	assert.Equal(t, active.ID, grants[0].ID)
	assert.Equal(t, "Pixel 8a", grants[0].Label)
	assert.NotContains(t, w.Body.String(), "token")
	assert.NotContains(t, w.Body.String(), "hash")
}

func TestAdminDeviceGrants_ListEmptyAndUserNotFound(t *testing.T) {
	db, router := adminDeviceGrantRouter(t)

	target := models.User{Username: "empty-target", Email: "empty-target@example.com", Password: "x"}
	require.NoError(t, db.Create(&target).Error)

	w := adminDoRequest(t, router, http.MethodGet, "/users/"+strconv.Itoa(int(target.ID))+"/device-grants")
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Empty(t, decodeDeviceGrantList(t, w))
	assert.Contains(t, w.Body.String(), `"device_grants":[]`)

	w = adminDoRequest(t, router, http.MethodGet, "/users/999999/device-grants")
	require.Equal(t, http.StatusNotFound, w.Code, w.Body.String())

	w = adminDoRequest(t, router, http.MethodGet, "/users/not-a-number/device-grants")
	require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
}

func TestAdminDeviceGrants_RevokeOneScopesToTargetAndAudits(t *testing.T) {
	db, router := adminDeviceGrantRouter(t)

	var actor models.User
	require.NoError(t, db.First(&actor).Error)
	target := models.User{Username: "revoke-target", Email: "revoke-target@example.com", Password: "x"}
	other := models.User{Username: "revoke-other", Email: "revoke-other@example.com", Password: "x"}
	require.NoError(t, db.Create(&target).Error)
	require.NoError(t, db.Create(&other).Error)

	mine := seedDeviceGrant(t, db, target.ID, "target phone", false)
	notMine := seedDeviceGrant(t, db, other.ID, "other phone", false)

	// A grant belonging to another user is not reachable through the target path.
	w := adminDoRequest(t, router, http.MethodDelete, "/users/"+strconv.Itoa(int(target.ID))+"/device-grants/"+strconv.Itoa(int(notMine.ID)))
	require.Equal(t, http.StatusNotFound, w.Code, w.Body.String())

	var unchanged models.DeviceGrant
	require.NoError(t, db.First(&unchanged, notMine.ID).Error)
	assert.Nil(t, unchanged.RevokedAt)

	w = adminDoRequest(t, router, http.MethodDelete, "/users/"+strconv.Itoa(int(target.ID))+"/device-grants/"+strconv.Itoa(int(mine.ID)))
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var revoked models.DeviceGrant
	require.NoError(t, db.First(&revoked, mine.ID).Error)
	require.NotNil(t, revoked.RevokedAt)

	var auditCount int64
	require.NoError(t, db.Model(&models.AuditEvent{}).
		Where("entity_type = ? AND entity_id = ? AND operation = ? AND user_id = ?",
			models.AuditEntityAuth, fmt.Sprintf("device_grant:%d", mine.ID), models.AuditOpRevoke, actor.ID).
		Count(&auditCount).Error)
	assert.EqualValues(t, 1, auditCount, "admin revoke must be attributed to the acting admin")
}

func TestAdminDeviceGrants_RevokeAllOnlyTargetsTheUser(t *testing.T) {
	db, router := adminDeviceGrantRouter(t)

	var actor models.User
	require.NoError(t, db.First(&actor).Error)
	target := models.User{Username: "all-target", Email: "all-target@example.com", Password: "x"}
	other := models.User{Username: "all-other", Email: "all-other@example.com", Password: "x"}
	require.NoError(t, db.Create(&target).Error)
	require.NoError(t, db.Create(&other).Error)

	first := seedDeviceGrant(t, db, target.ID, "phone", false)
	second := seedDeviceGrant(t, db, target.ID, "tablet", false)
	seedDeviceGrant(t, db, target.ID, "already revoked", true)
	otherGrant := seedDeviceGrant(t, db, other.ID, "other phone", false)

	w := adminDoRequest(t, router, http.MethodPost, "/users/"+strconv.Itoa(int(target.ID))+"/device-grants/revoke-all")
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.JSONEq(t, `{"revoked":2}`, w.Body.String())

	var active int64
	require.NoError(t, db.Model(&models.DeviceGrant{}).
		Where("user_id = ? AND revoked_at IS NULL", target.ID).Count(&active).Error)
	assert.Zero(t, active)

	var untouched models.DeviceGrant
	require.NoError(t, db.First(&untouched, otherGrant.ID).Error)
	assert.Nil(t, untouched.RevokedAt, "another user's grant must not be revoked")

	var auditCount int64
	require.NoError(t, db.Model(&models.AuditEvent{}).
		Where("entity_type = ? AND entity_id IN ? AND operation = ? AND user_id = ?",
			models.AuditEntityAuth,
			[]string{fmt.Sprintf("device_grant:%d", first.ID), fmt.Sprintf("device_grant:%d", second.ID)},
			models.AuditOpRevoke, actor.ID).
		Count(&auditCount).Error)
	assert.EqualValues(t, 2, auditCount)
}

func TestAdminDeviceGrants_InvalidAndMissingGrant(t *testing.T) {
	db, router := adminDeviceGrantRouter(t)

	target := models.User{Username: "missing-grant-target", Email: "missing-grant-target@example.com", Password: "x"}
	require.NoError(t, db.Create(&target).Error)

	w := adminDoRequest(t, router, http.MethodDelete, "/users/"+strconv.Itoa(int(target.ID))+"/device-grants/not-a-number")
	require.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())

	w = adminDoRequest(t, router, http.MethodDelete, "/users/"+strconv.Itoa(int(target.ID))+"/device-grants/999999")
	require.Equal(t, http.StatusNotFound, w.Code, w.Body.String())
	assert.Contains(t, strings.ToLower(w.Body.String()), "not found")
}

func TestAdminDeviceGrants_HandlersFailClosed(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test logs the closed-database Request error")
	db, router := adminDeviceGrantRouter(t)

	target := models.User{Username: "closed-target", Email: "closed-target@example.com", Password: "x"}
	require.NoError(t, db.Create(&target).Error)
	grant := seedDeviceGrant(t, db, target.ID, "phone", false)

	sqlDB, err := db.DB()
	require.NoError(t, err)
	require.NoError(t, sqlDB.Close())

	for _, tc := range []struct{ method, path string }{
		{http.MethodGet, "/users/" + strconv.Itoa(int(target.ID)) + "/device-grants"},
		{http.MethodDelete, "/users/" + strconv.Itoa(int(target.ID)) + "/device-grants/" + strconv.Itoa(int(grant.ID))},
		{http.MethodPost, "/users/" + strconv.Itoa(int(target.ID)) + "/device-grants/revoke-all"},
	} {
		w := adminDoRequest(t, router, tc.method, tc.path)
		require.Equal(t, http.StatusInternalServerError, w.Code, "%s %s: %s", tc.method, tc.path, w.Body.String())
	}
}

func TestAdminDeviceGrants_UnauthenticatedRevokesAreRejected(t *testing.T) {
	db := dbtest.New(t)
	user := models.User{Username: "admin-unauth", Email: "admin-unauth@example.com", Password: "x"}
	require.NoError(t, db.Create(&user).Error)
	grant := seedDeviceGrant(t, db, user.ID, "phone", false)

	router := gin.New()
	router.Use(func(c *gin.Context) { c.Set("db", db); c.Next() })
	router.DELETE("/users/:id/device-grants/:grant_id", AdminRevokeUserDeviceGrant)
	router.POST("/users/:id/device-grants/revoke-all", AdminRevokeAllUserDeviceGrants)

	for _, tc := range []struct{ method, path string }{
		{http.MethodDelete, "/users/" + strconv.Itoa(int(user.ID)) + "/device-grants/" + strconv.Itoa(int(grant.ID))},
		{http.MethodPost, "/users/" + strconv.Itoa(int(user.ID)) + "/device-grants/revoke-all"},
	} {
		w := adminDoRequest(t, router, tc.method, tc.path)
		require.Equal(t, http.StatusUnauthorized, w.Code, "%s %s: %s", tc.method, tc.path, w.Body.String())
	}

	var stored models.DeviceGrant
	require.NoError(t, db.First(&stored, grant.ID).Error)
	assert.Nil(t, stored.RevokedAt)
}

func TestAdminDeviceGrants_DeviceGrantTableErrorsSurface(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test logs the missing-table Request error")
	db, router := adminDeviceGrantRouter(t)

	target := models.User{Username: "hidden-table-target", Email: "hidden-table-target@example.com", Password: "x"}
	require.NoError(t, db.Create(&target).Error)
	dbtest.HideTable(t, db, "device_grants")

	for _, tc := range []struct{ method, path string }{
		{http.MethodGet, "/users/" + strconv.Itoa(int(target.ID)) + "/device-grants"},
		{http.MethodDelete, "/users/" + strconv.Itoa(int(target.ID)) + "/device-grants/1"},
		{http.MethodPost, "/users/" + strconv.Itoa(int(target.ID)) + "/device-grants/revoke-all"},
	} {
		w := adminDoRequest(t, router, tc.method, tc.path)
		require.Equal(t, http.StatusInternalServerError, w.Code, "%s %s: %s", tc.method, tc.path, w.Body.String())
	}
}
