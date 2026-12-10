package controllers

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// setupAuditRouter builds a real-schema router with the audit endpoints and
// the audit recorder registered, so hooks fire into the same DB the handler
// reads.
func setupAuditRouter(t *testing.T, cfg config.Config) (*gorm.DB, *gin.Engine, models.User) {
	t.Helper()
	db := dbtest.New(t)
	// The audit recorder is a package-level global. Leaving it pointing at this
	// test's temp-dir DB would make every later test (which has no audit DB of
	// its own) fire audit hooks into a file the testing framework has already
	// deleted — the source of intermittent, order-dependent failures. Reset it
	// when this test finishes so unrelated tests skip audit wiring again.

	user := models.User{Username: "auditctrl", Password: "password123!A", Email: "auditctrl@example.com"}
	require.NoError(t, db.Create(&user).Error)

	gin.SetMode(gin.ReleaseMode)
	router := gin.Default()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", user.ID)
		c.Set("cfg", cfg)
		c.Next()
	})
	router.GET("/audit", ListAuditEvents)
	router.POST("/audit/:id/undo", UndoAuditEvent)
	return db, router, user
}

func TestUndoAuditEvent_RestoresContact(t *testing.T) {
	db, router, user := setupAuditRouter(t, config.Config{AuditRetentionDays: 90})

	contact := models.Contact{UserID: user.ID, Firstname: "Original", Lastname: "Name"}
	require.NoError(t, db.Create(&contact).Error)
	contact.Firstname = "Changed"
	require.NoError(t, db.Save(&contact).Error)

	var event models.AuditEvent
	require.NoError(t, db.Where("entity_type = ? AND entity_id = ? AND operation = ?",
		models.AuditEntityContact, contact.VCardUID, models.AuditOpUpdate).First(&event).Error)

	req, _ := http.NewRequest("POST", "/audit/"+auditItoa(event.ID)+"/undo", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var reloaded models.Contact
	require.NoError(t, db.Where("vcard_uid = ?", contact.VCardUID).First(&reloaded).Error)
	assert.Equal(t, "Original", reloaded.Firstname, "undo must restore the pre-update firstname")
}

// TestUndoAuditEvent_PreservesCardOnlyData pins T75 trigger 3 at the handler
// level: undoContact rebuilds from the event's before snapshot, which has
// never carried Card/CRM/Passthrough (all json:"-", see T82). Before T75 the
// stopgap's predecessor overwrote the contact's Card with a Record rebuilt
// from that snapshot, deleting every Card-only member; the T75 stopgap
// restores only the flat state and lets BeforeSave's merge carry the
// Card-only data through.
func TestUndoAuditEvent_PreservesCardOnlyData(t *testing.T) {
	db, router, user := setupAuditRouter(t, config.Config{AuditRetentionDays: 90})

	contact := &models.Contact{UserID: user.ID}
	models.ApplyRecordToContact(contact, richCardOnlyRecordCtrl(), "")
	require.NoError(t, db.Create(contact).Error)

	// A flat-only edit produces an update event whose snapshot can express
	// only flat fields.
	contact.Firstname = "Changed"
	require.NoError(t, db.Save(contact).Error)

	var event models.AuditEvent
	require.NoError(t, db.Where("entity_type = ? AND entity_id = ? AND operation = ?",
		models.AuditEntityContact, contact.VCardUID, models.AuditOpUpdate).Order("id desc").First(&event).Error)

	req, _ := http.NewRequest("POST", "/audit/"+auditItoa(event.ID)+"/undo", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var reloaded models.Contact
	require.NoError(t, db.Where("vcard_uid = ?", contact.VCardUID).First(&reloaded).Error)
	assert.Equal(t, "Ada", reloaded.Firstname, "undo must restore the pre-update firstname from the flat snapshot")
	assertCardOnlyDataPreserved(t, reloaded)
}

func TestUndoAuditEvent_RejectsDeleteOperation(t *testing.T) {
	db, router, user := setupAuditRouter(t, config.Config{AuditRetentionDays: 90})

	contact := models.Contact{UserID: user.ID, Firstname: "To Delete"}
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Delete(&contact).Error)

	var event models.AuditEvent
	require.NoError(t, db.Where("entity_type = ? AND entity_id = ? AND operation = ?",
		models.AuditEntityContact, contact.VCardUID, models.AuditOpDelete).First(&event).Error)

	req, _ := http.NewRequest("POST", "/audit/"+auditItoa(event.ID)+"/undo", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusBadRequest, w.Code, "undo of a delete event must be rejected")
}

func TestUndoAuditEvent_RejectsPastRetention(t *testing.T) {
	db, router, user := setupAuditRouter(t, config.Config{AuditRetentionDays: 1})

	contact := models.Contact{UserID: user.ID, Firstname: "Old"}
	require.NoError(t, db.Create(&contact).Error)
	contact.Firstname = "Newer"
	require.NoError(t, db.Save(&contact).Error)

	var event models.AuditEvent
	require.NoError(t, db.Where("entity_type = ? AND entity_id = ? AND operation = ?",
		models.AuditEntityContact, contact.VCardUID, models.AuditOpUpdate).First(&event).Error)

	// Age the event beyond the 1-day retention window. The append-only UPDATE
	// trigger rejects UPDATE, so delete and re-insert the row with a past
	// created_at (DELETE is not trigger-blocked; the purge is the sanctioned
	// deleter).
	oldCreated := time.Now().AddDate(0, 0, -3)
	require.NoError(t, db.Delete(&event).Error)
	event.CreatedAt = oldCreated
	event.UpdatedAt = oldCreated
	event.ID = 0
	require.NoError(t, db.Create(&event).Error)

	req, _ := http.NewRequest("POST", "/audit/"+auditItoa(event.ID)+"/undo", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusGone, w.Code, "undo past retention must be rejected with 410")
}

func TestUndoAuditEvent_RejectsAnotherUsersEvent(t *testing.T) {
	db, router, _ := setupAuditRouter(t, config.Config{AuditRetentionDays: 90})

	// Another user's contact + audit event.
	other := models.User{Username: "auditother", Password: "password123!A", Email: "auditother@example.com"}
	require.NoError(t, db.Create(&other).Error)
	contact := models.Contact{UserID: other.ID, Firstname: "Theirs"}
	require.NoError(t, db.Create(&contact).Error)
	contact.Firstname = "Edited"
	require.NoError(t, db.Save(&contact).Error)

	var event models.AuditEvent
	require.NoError(t, db.Where("entity_type = ? AND entity_id = ? AND operation = ?",
		models.AuditEntityContact, contact.VCardUID, models.AuditOpUpdate).First(&event).Error)

	var before models.Contact
	require.NoError(t, db.First(&before, contact.ID).Error)

	req, _ := http.NewRequest("POST", "/audit/"+auditItoa(event.ID)+"/undo", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")

	var after models.Contact
	require.NoError(t, db.Unscoped().First(&after, contact.ID).Error)
	assert.Equal(t, before, after, "a rejected cross-user undo must not change the contact")
	assert.Equal(t, "Edited", after.Firstname, "another user's contact must not be reverted")
	assert.Equal(t, other.ID, after.UserID)
}

func TestListAuditEvents_ScopedToUser(t *testing.T) {
	db, router, user := setupAuditRouter(t, config.Config{AuditRetentionDays: 90})

	other := models.User{Username: "auditlist", Password: "password123!A", Email: "auditlist@example.com"}
	require.NoError(t, db.Create(&other).Error)
	mine := models.Contact{UserID: user.ID, Firstname: "Mine"}
	theirs := models.Contact{UserID: other.ID, Firstname: "Theirs"}
	require.NoError(t, db.Create(&mine).Error)
	require.NoError(t, db.Create(&theirs).Error)

	req, _ := http.NewRequest("GET", "/audit?entity_type="+models.AuditEntityContact+"&entity_id="+mine.VCardUID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)
	var resp struct {
		Events []models.AuditEvent `json:"audit_events"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	require.Len(t, resp.Events, 1)
	assert.Equal(t, mine.VCardUID, resp.Events[0].EntityID)
}

func auditItoa(id uint) string {
	return strconv.FormatUint(uint64(id), 10)
}

// Undoing an edit that toggled the ambient flag (issue #1733) reverts it: the
// flag rides the contact save, so Undo must restore it like any other field.
func TestUndoAuditEvent_RestoresAmbientFlag(t *testing.T) {
	db, router, user := setupAuditRouter(t, config.Config{AuditRetentionDays: 90})

	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	contact.Ambient = true
	require.NoError(t, db.Save(&contact).Error)

	var event models.AuditEvent
	require.NoError(t, db.Where("entity_type = ? AND entity_id = ? AND operation = ?",
		models.AuditEntityContact, contact.VCardUID, models.AuditOpUpdate).Order("id desc").First(&event).Error)

	req, _ := http.NewRequest("POST", "/audit/"+auditItoa(event.ID)+"/undo", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var reloaded models.Contact
	require.NoError(t, db.Where("vcard_uid = ?", contact.VCardUID).First(&reloaded).Error)
	assert.False(t, reloaded.Ambient, "undo must revert the ambient flag the edit set")
	assert.Nil(t, reloaded.CRM.Ambient, "the persisted envelope must follow the restored flat flag")
}

func TestUndoAuditEvent_RejectsUnsupportedEntityType(t *testing.T) {
	db, router, user := setupAuditRouter(t, config.Config{AuditRetentionDays: 90})
	event := models.AuditEvent{
		EntityType: "note", EntityID: "some-note", Operation: models.AuditOpUpdate, UserID: user.ID,
	}
	require.NoError(t, db.Create(&event).Error)

	req, _ := http.NewRequest("POST", "/audit/"+auditItoa(event.ID)+"/undo", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	assert.Equal(t, http.StatusBadRequest, w.Code)
	code, _ := wireReason(t, w)
	assert.Equal(t, "audit_undo_entity_unsupported", code)
}
