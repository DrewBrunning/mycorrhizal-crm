package controllers

import (
	"encoding/json"
	"fmt"
	"net/http"
	"testing"
	"time"

	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func setupMigrationRoutes(t *testing.T) (*gorm.DB, *gin.Engine, models.User) {
	t.Helper()
	db, router := setupRouter(t)
	router.POST("/field-definitions", withValidated(func() any { return &models.FieldDefinitionInput{} }), CreateFieldDefinition)
	router.GET("/field-definitions", ListFieldDefinitions)
	router.POST("/field-definitions/:id/restore", RestoreFieldDefinition)
	router.POST("/field-definitions/:id/migrate/preview", withValidated(func() any { return &models.FieldDefinitionMigrationInput{} }), PreviewFieldDefinitionMigration)
	router.POST("/field-definitions/:id/migrate", withValidated(func() any { return &models.FieldDefinitionMigrationInput{} }), MigrateFieldDefinitionValues)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	return db, router, user
}

func createMigrationOldDefinition(t *testing.T, db *gorm.DB, userID uint) models.FieldDefinition {
	t.Helper()
	def := models.FieldDefinition{
		UserID: userID, Label: "Status", Key: "status",
		Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeEnum,
		Constraints: models.FieldConstraints{Values: []string{"single", "married", "divorced", "widowed"}},
		Projection:  "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&def).Error)
	for i, value := range []string{"divorced", "married", "widowed"} {
		contact := models.Contact{UserID: userID, Firstname: fmt.Sprintf("Person%d", i)}
		require.NoError(t, db.Create(&contact).Error)
		require.NoError(t, db.Create(&models.FieldValue{
			FieldDefinitionID: def.ID, UserID: userID, EntityID: contact.VCardUID,
			Value: json.RawMessage(fmt.Sprintf("%q", value)),
		}).Error)
	}
	return def
}

func migrationInput() models.FieldDefinitionMigrationInput {
	return models.FieldDefinitionMigrationInput{
		NewDefinition: models.FieldDefinitionInput{
			Label: "Relationship status", Key: "relationship_status_v2", Type: models.FieldTypeEnum,
			Constraints: models.FieldConstraints{Values: []string{"single", "married", "other"}},
		},
		Mapping: map[string]json.RawMessage{
			"divorced": json.RawMessage(`"other"`),
			"widowed":  json.RawMessage(`"other"`),
		},
	}
}

func TestPreviewMigrationCountsWithoutWriting(t *testing.T) {
	db, router, user := setupMigrationRoutes(t)
	old := createMigrationOldDefinition(t, db, user.ID)
	beforeDefs, beforeValues := tableCounts(t, db)

	w := doLifecycle(t, router, http.MethodPost, "/field-definitions/"+old.ID+"/migrate/preview", migrationInput())
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var body struct {
		Preview models.FieldDefinitionMigrationPreview `json:"migration_preview"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	assert.Equal(t, 3, body.Preview.TotalValues)
	assert.Equal(t, 3, body.Preview.Migrated)
	assert.Zero(t, body.Preview.Dropped)
	assert.Len(t, body.Preview.SampleMigratedEntityIDs, 3)

	afterDefs, afterValues := tableCounts(t, db)
	assert.Equal(t, beforeDefs, afterDefs, "preview must not create a definition")
	assert.Equal(t, beforeValues, afterValues, "preview must not write values")
}

func TestMigrateValuesAppliesAtomicallyAndAudits(t *testing.T) {
	db, router, user := setupMigrationRoutes(t)
	models.NewAuditRecorder(db, models.WithSync())
	old := createMigrationOldDefinition(t, db, user.ID)

	w := doLifecycle(t, router, http.MethodPost, "/field-definitions/"+old.ID+"/migrate", migrationInput())
	require.Equal(t, http.StatusCreated, w.Code, w.Body.String())
	var body struct {
		Result models.FieldDefinitionMigrationResult `json:"migration"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	assert.Equal(t, 3, body.Result.Migrated)
	assert.Zero(t, body.Result.Dropped)
	require.NotEmpty(t, body.Result.NewDefinition.ID)

	var newDef models.FieldDefinition
	require.NoError(t, db.First(&newDef, "id = ?", body.Result.NewDefinition.ID).Error)
	assert.Equal(t, "relationship_status_v2", newDef.Key)

	var newValues []models.FieldValue
	require.NoError(t, db.Where("field_definition_id = ?", newDef.ID).Find(&newValues).Error)
	require.Len(t, newValues, 3)
	seen := map[string]int{}
	for _, v := range newValues {
		seen[string(v.Value)]++
	}
	assert.Equal(t, 2, seen[`"other"`], "the mapped values use their new representation")
	assert.Equal(t, 1, seen[`"married"`], "an unmapped value is attempted unchanged")

	// The old definition and its values are untouched (retire it separately).
	var oldValues int64
	require.NoError(t, db.Model(&models.FieldValue{}).Where("field_definition_id = ?", old.ID).Count(&oldValues).Error)
	assert.EqualValues(t, 3, oldValues)

	var event models.AuditEvent
	require.NoError(t, db.Where("entity_type = ? AND entity_id = ? AND operation = ?",
		models.AuditEntityFieldDefinition, old.ID, models.AuditOpUpdate).First(&event).Error)
	assert.Contains(t, event.BeforeSnapshot, `"migration":true`)
	assert.Contains(t, event.BeforeSnapshot, `"migrated":3`)
}

func TestPreviewMigrationReportsDroppedValues(t *testing.T) {
	db, router, user := setupMigrationRoutes(t)
	old := createMigrationOldDefinition(t, db, user.ID)

	// No mapping for "widowed" and a new enum without it: that value drops.
	input := migrationInput()
	input.Mapping = map[string]json.RawMessage{"divorced": json.RawMessage(`"other"`)}
	w := doLifecycle(t, router, http.MethodPost, "/field-definitions/"+old.ID+"/migrate/preview", input)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var body struct {
		Preview models.FieldDefinitionMigrationPreview `json:"migration_preview"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	assert.Equal(t, 3, body.Preview.TotalValues)
	assert.Equal(t, 2, body.Preview.Migrated)
	assert.Equal(t, 1, body.Preview.Dropped)
	assert.Equal(t, 1, body.Preview.DropReasons["invalid_value"])
	assert.Len(t, body.Preview.SampleDroppedEntityIDs, 1)
}

func TestMigrationChecksKeyConflictRetiredAndOwnership(t *testing.T) {
	db, router, user := setupMigrationRoutes(t)
	old := createMigrationOldDefinition(t, db, user.ID)

	input := migrationInput()
	input.NewDefinition.Key = "status" // the old active key is still reserved
	w := doLifecycle(t, router, http.MethodPost, "/field-definitions/"+old.ID+"/migrate/preview", input)
	assert.Equal(t, http.StatusConflict, w.Code, w.Body.String())

	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", old.ID).
		Update("retired_at", time.Now().UTC()).Error)
	w = doLifecycle(t, router, http.MethodPost, "/field-definitions/"+old.ID+"/migrate/preview", migrationInput())
	assert.Equal(t, http.StatusConflict, w.Code, w.Body.String())

	other := models.User{Username: "migration-other", Password: "password123", Email: "migration-other@example.com"}
	require.NoError(t, db.Create(&other).Error)
	foreign := models.FieldDefinition{
		UserID: other.ID, Label: "Foreign", Key: "foreign", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&foreign).Error)
	w = doLifecycle(t, router, http.MethodPost, "/field-definitions/"+foreign.ID+"/migrate/preview", migrationInput())
	assert.Equal(t, http.StatusNotFound, w.Code, w.Body.String())

	w = doLifecycle(t, router, http.MethodPost, "/field-definitions/"+old.ID+"/migrate", input)
	assert.Equal(t, http.StatusConflict, w.Code, w.Body.String())
}

func TestMigrationHandlersRejectMissingContext(t *testing.T) {
	db, _ := setupRouter(t)

	// Separate routers prove both precondition failures: no validated body and
	// no authenticated user. The real middleware chain rejects these before the
	// handler, but the guards must still abort cleanly if a future route wiring
	// mistake skips one of them.
	noBody := gin.New()
	noBody.Use(func(c *gin.Context) { c.Set("db", db); c.Next() })
	noBody.POST("/preview", PreviewFieldDefinitionMigration)
	noBody.POST("/migrate", MigrateFieldDefinitionValues)

	w := doLifecycle(t, noBody, http.MethodPost, "/preview", migrationInput())
	assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())
	w = doLifecycle(t, noBody, http.MethodPost, "/migrate", migrationInput())
	assert.Equal(t, http.StatusBadRequest, w.Code, w.Body.String())

	noUser := gin.New()
	noUser.Use(func(c *gin.Context) { c.Set("db", db); c.Next() })
	noUser.POST("/preview", withValidated(func() any { return &models.FieldDefinitionMigrationInput{} }), PreviewFieldDefinitionMigration)
	noUser.POST("/migrate", withValidated(func() any { return &models.FieldDefinitionMigrationInput{} }), MigrateFieldDefinitionValues)

	w = doLifecycle(t, noUser, http.MethodPost, "/preview", migrationInput())
	assert.Equal(t, http.StatusUnauthorized, w.Code, w.Body.String())
	w = doLifecycle(t, noUser, http.MethodPost, "/migrate", migrationInput())
	assert.Equal(t, http.StatusUnauthorized, w.Code, w.Body.String())
}

func tableCounts(t *testing.T, db *gorm.DB) (int64, int64) {
	t.Helper()
	var defs, values int64
	require.NoError(t, db.Model(&models.FieldDefinition{}).Count(&defs).Error)
	require.NoError(t, db.Model(&models.FieldValue{}).Count(&values).Error)
	return defs, values
}
