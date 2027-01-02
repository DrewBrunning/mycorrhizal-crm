package controllers

// Edges of account deletion, the admin user list and contact merge, written to
// raise the mutation floors (issue #4596).

import (
	"errors"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func TestGetUsers_TotalPagesOnAnExactMultiple(t *testing.T) {
	db, router := setupRouter(t)
	require.NoError(t, db.Create(&models.User{Username: "two", Email: "two@example.com", Password: "x"}).Error)
	require.NoError(t, db.Create(&models.User{Username: "three", Email: "three@example.com", Password: "x"}).Error)
	require.NoError(t, db.Create(&models.User{Username: "four", Email: "four@example.com", Password: "x"}).Error)
	router.GET("/users", ListUsers)

	for query, pages := range map[string]string{"limit=2": `"total_pages":2`, "limit=3": `"total_pages":2`, "limit=4": `"total_pages":1`} {
		w := httptest.NewRecorder()
		router.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/users?"+query, nil))
		require.Equal(t, http.StatusOK, w.Code)
		assert.Contains(t, w.Body.String(), pages, query)
	}
}

// Sending is_admin=false for someone who is not an admin is not a demotion, so
// the last-admin guard must not apply.
func TestUpdateUser_IsAdminFalseForANonAdminWithOneAdmin(t *testing.T) {
	db, router := setupRouter(t)
	require.NoError(t, db.Model(&models.User{}).Where("username = ?", "tester").Update("is_admin", true).Error)
	target := models.User{Username: "plain", Email: "plain@example.com", Password: "x"}
	require.NoError(t, db.Create(&target).Error)
	router.PATCH("/users/:id", withValidated(func() any { return &models.AdminUserUpdateInput{} }), UpdateUser)

	w := httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodPatch, "/users/"+strconv.Itoa(int(target.ID)),
		strings.NewReader(`{"is_admin":false}`))
	req.Header.Set("Content-Type", "application/json")
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code, w.Body.String())
}

func failWritesTo(t *testing.T, db *gorm.DB, table, op string) {
	t.Helper()
	fail := func(tx *gorm.DB) {
		if tx.Statement.Table == table {
			_ = tx.AddError(errors.New("injected failure"))
		}
	}
	const name = "test:fail_writes"
	switch op {
	case "delete":
		require.NoError(t, db.Callback().Delete().Before("gorm:delete").Register(name, fail))
		t.Cleanup(func() { _ = db.Callback().Delete().Remove(name) })
	default:
		require.NoError(t, db.Callback().Create().Before("gorm:create").Register(name, fail))
		t.Cleanup(func() { _ = db.Callback().Create().Remove(name) })
	}
}

func TestDeleteUser_FailureDeletingTheUserRowRollsBack(t *testing.T) {
	db, router := setupRouter(t)
	logtest.AllowWarnings(t, "the injected write failure is logged")
	target := models.User{Username: "stays", Email: "stays@example.com", Password: "x"}
	require.NoError(t, db.Create(&target).Error)
	require.NoError(t, db.Create(&models.Contact{UserID: target.ID, Firstname: "Kept"}).Error)
	failWritesTo(t, db, "users", "delete")
	router.DELETE("/users/:id", DeleteUser)

	w := httptest.NewRecorder()
	router.ServeHTTP(w, httptest.NewRequest(http.MethodDelete, "/users/"+strconv.Itoa(int(target.ID)), nil))

	assert.Equal(t, http.StatusInternalServerError, w.Code)
	var contacts int64
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ?", target.ID).Count(&contacts).Error)
	assert.EqualValues(t, 1, contacts, "the cascade rolled back")
}

// With no storage directory configured, cleanup must not resolve names against
// the working directory.
func TestDeleteUserFiles_UnconfiguredDirectoryRemovesNothing(t *testing.T) {
	logtest.Guard(t)
	t.Chdir(t.TempDir())
	const name = "9f1c1c1e-2222-4c4c-8888-123456789abc.png"
	require.NoError(t, os.MkdirAll("u1", 0o700))
	for _, p := range []string{name, filepath.Join("u1", name)} {
		require.NoError(t, os.WriteFile(p, []byte("x"), 0o600))
	}
	c, _ := gin.CreateTestContext(httptest.NewRecorder())
	c.Request = httptest.NewRequest(http.MethodDelete, "/", nil)
	c.Set("cfg", config.Config{})

	deleteUserImageFiles(c, 1, []string{name})
	deleteUserAttachmentFiles(c, []string{name})

	assert.FileExists(t, name)
	assert.FileExists(t, filepath.Join("u1", name))
}

// A clean removal logs nothing; logtest.Guard fails the test if it does.
func TestDeleteUserFiles_SuccessfulRemovalIsQuiet(t *testing.T) {
	logtest.Guard(t)
	dir := t.TempDir()
	const name = "9f1c1c1e-2222-4c4c-8888-123456789abc.png"
	require.NoError(t, os.MkdirAll(filepath.Join(dir, "u1"), 0o700))
	require.NoError(t, os.WriteFile(filepath.Join(dir, "u1", name), []byte("x"), 0o600))
	require.NoError(t, os.WriteFile(filepath.Join(dir, name), []byte("x"), 0o600))
	c, _ := gin.CreateTestContext(httptest.NewRecorder())
	c.Request = httptest.NewRequest(http.MethodDelete, "/", nil)
	c.Set("cfg", config.Config{ImagesDir: dir, AttachmentsDir: dir})

	deleteUserImageFiles(c, 1, []string{name})
	deleteUserAttachmentFiles(c, []string{name})

	assert.NoFileExists(t, filepath.Join(dir, name))
	assert.NoFileExists(t, filepath.Join(dir, "u1", name))
}

func TestPolicyConflicts_StayOrderedByField(t *testing.T) {
	db, _ := setupRouter(t)
	var user models.User
	require.NoError(t, db.Where("username = ?", "tester").First(&user).Error)
	keep := models.Contact{UserID: user.ID, Firstname: "Keep"}
	lose := models.Contact{UserID: user.ID, Firstname: "Lose"}
	require.NoError(t, db.Create(&keep).Error)
	require.NoError(t, db.Create(&lose).Error)
	for i, c := range []models.Contact{keep, lose} {
		require.NoError(t, db.Create(&models.CadencePolicy{UserID: user.ID, EntityID: c.VCardUID, TargetIntervalDays: 10 * (i + 1)}).Error)
		require.NoError(t, db.Create(&models.DataDecayPolicy{UserID: user.ID, EntityID: c.VCardUID, IntervalDays: 10 * (i + 1)}).Error)
	}

	for _, appendConflict := range []func(*gorm.DB, uint, string, string, *models.ContactMergeResolution, string) any{
		func(db *gorm.DB, u uint, k, l string, r *models.ContactMergeResolution, m string) any {
			return appendCadencePolicyConflict(db, u, k, l, r, m)
		},
		func(db *gorm.DB, u uint, k, l string, r *models.ContactMergeResolution, m string) any {
			return appendDataDecayPolicyConflict(db, u, k, l, r, m)
		},
	} {
		resolution := &models.ContactMergeResolution{Conflicts: []models.ContactMergeFieldConflict{{Field: "zzz"}}}
		appendConflict(db, user.ID, keep.VCardUID, lose.VCardUID, resolution, "x")
		require.Len(t, resolution.Conflicts, 2)
		assert.Equal(t, "zzz", resolution.Conflicts[1].Field, "the new conflict sorts ahead of it")
	}
}

func TestCommitContactMerge_NoteFailureRollsTheMergeBack(t *testing.T) {
	db, router := setupRouter(t)
	logtest.AllowWarnings(t, "the injected write failure is logged")
	var user models.User
	require.NoError(t, db.Where("username = ?", "tester").First(&user).Error)
	keep := models.Contact{UserID: user.ID, Firstname: "Keep", Nickname: "K"}
	lose := models.Contact{UserID: user.ID, Firstname: "Lose", Nickname: "L"}
	require.NoError(t, db.Create(&keep).Error)
	require.NoError(t, db.Create(&lose).Error)
	failWritesTo(t, db, "notes", "create")
	router.POST("/contacts/merge", withValidated(func() any { return &models.ContactMergeRequest{} }), CommitContactMerge)

	w := httptest.NewRecorder()
	req := httptest.NewRequest(http.MethodPost, "/contacts/merge", strings.NewReader(
		`{"keep_id":`+strconv.Itoa(int(keep.ID))+`,"merge_id":`+strconv.Itoa(int(lose.ID))+
			`,"resolutions":{"firstname":"keep","nickname":"keep"}}`))
	req.Header.Set("Content-Type", "application/json")
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	var n int64
	require.NoError(t, db.Model(&models.Contact{}).Where("id = ?", lose.ID).Count(&n).Error)
	assert.EqualValues(t, 1, n, "the merged contact is still there")
}
