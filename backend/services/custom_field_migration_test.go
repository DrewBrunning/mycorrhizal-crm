package services

import (
	"context"
	"encoding/json"
	"testing"
	"time"

	"mycorrhizal/errors"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// ADR 0046 decision 2: apply is atomic. A value-write failure must roll back
// the new definition, every value and the audit event.
func TestMigrateValuesRollsBackOnFailure(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "migration-rollback")
	old := models.FieldDefinition{
		UserID: user.ID, Label: "Status", Key: "status", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&old).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: old.ID, UserID: user.ID, EntityID: contact.VCardUID,
		Value: json.RawMessage(`"active"`),
	}).Error)

	require.NoError(t, db.Exec(
		`CREATE TRIGGER migrate_fail BEFORE INSERT ON field_values BEGIN SELECT RAISE(ABORT, 'forced migration failure'); END`).Error)

	var defsBefore, valuesBefore int64
	require.NoError(t, db.Model(&models.FieldDefinition{}).Count(&defsBefore).Error)
	require.NoError(t, db.Model(&models.FieldValue{}).Count(&valuesBefore).Error)

	_, appErr := NewCustomFieldService(db).MigrateValues(context.Background(), user.ID, old.ID, models.FieldDefinitionMigrationInput{
		NewDefinition: models.FieldDefinitionInput{
			Label: "Status v2", Key: "status_v2", Type: models.FieldTypeString,
		},
	})
	require.NotNil(t, appErr)

	var defsAfter, valuesAfter, auditAfter int64
	require.NoError(t, db.Model(&models.FieldDefinition{}).Count(&defsAfter).Error)
	require.NoError(t, db.Model(&models.FieldValue{}).Count(&valuesAfter).Error)
	require.NoError(t, db.Model(&models.AuditEvent{}).
		Where("entity_type = ? AND operation = ?", models.AuditEntityFieldDefinition, models.AuditOpUpdate).
		Count(&auditAfter).Error)
	assert.Equal(t, defsBefore, defsAfter, "the new definition must roll back")
	assert.Equal(t, valuesBefore, valuesAfter, "migrated values must roll back")
	assert.Zero(t, auditAfter, "the migration audit event must roll back")
}

func seedMigrationDefinition(t *testing.T, db *gorm.DB, userID uint, key, target, projection string) models.FieldDefinition {
	t.Helper()
	def := models.FieldDefinition{
		UserID: userID, Label: key, Key: key, Target: target,
		Type: models.FieldTypeString, Projection: projection, Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&def).Error)
	return def
}

func TestPreviewMigrationRejectsInvalidSchemaChanges(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "migration-invalid")
	old := seedMigrationDefinition(t, db, user.ID, "status", models.FieldDefinitionTargetContact, "internal-only")

	t.Run("target mismatch", func(t *testing.T) {
		_, appErr := NewCustomFieldService(db).PreviewMigration(context.Background(), user.ID, old.ID, models.FieldDefinitionMigrationInput{
			NewDefinition: models.FieldDefinitionInput{
				Label: "Status", Key: "status_v2", Target: models.FieldDefinitionTargetOrganisation, Type: models.FieldTypeString,
			},
		})
		require.NotNil(t, appErr)
		assert.Equal(t, string(errors.ReasonContactFieldDefinitionTargetMismatch), appErr.ReasonCode)
	})

	t.Run("projection invalid for entity target", func(t *testing.T) {
		entityOld := seedMigrationDefinition(t, db, user.ID, "org_size", models.FieldDefinitionTargetOrganisation, "internal-only")
		_, appErr := NewCustomFieldService(db).PreviewMigration(context.Background(), user.ID, entityOld.ID, models.FieldDefinitionMigrationInput{
			NewDefinition: models.FieldDefinitionInput{
				Label: "Org size", Key: "org_size_v2", Type: models.FieldTypeString, Projection: "vcard",
			},
		})
		require.NotNil(t, appErr)
		assert.Equal(t, string(errors.ReasonContactFieldDefinitionProjectionTargetInvalid), appErr.ReasonCode)
	})

	t.Run("key held by a retired definition", func(t *testing.T) {
		retiredAt := time.Now().UTC()
		retired := models.FieldDefinition{
			UserID: user.ID, Label: "Old status", Key: "status_retired", Target: models.FieldDefinitionTargetContact,
			Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: "normal", RetiredAt: &retiredAt,
		}
		require.NoError(t, db.Create(&retired).Error)
		source := seedMigrationDefinition(t, db, user.ID, "status_source", models.FieldDefinitionTargetContact, "internal-only")

		_, appErr := NewCustomFieldService(db).PreviewMigration(context.Background(), user.ID, source.ID, models.FieldDefinitionMigrationInput{
			NewDefinition: models.FieldDefinitionInput{
				Label: "New status", Key: "status_retired", Type: models.FieldTypeString,
			},
		})
		require.NotNil(t, appErr)
		assert.Equal(t, errors.ErrCodeAlreadyExists, appErr.Code)
		assert.Equal(t, true, appErr.Details["retired"])
	})
}

func TestMigrateValuesReturnsPlanValidationError(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "migration-plan-error")
	old := seedMigrationDefinition(t, db, user.ID, "status", models.FieldDefinitionTargetContact, "internal-only")

	_, appErr := NewCustomFieldService(db).MigrateValues(context.Background(), user.ID, old.ID, models.FieldDefinitionMigrationInput{
		NewDefinition: models.FieldDefinitionInput{
			Label: "Status", Key: "status_v2", Target: models.FieldDefinitionTargetOrganisation, Type: models.FieldTypeString,
		},
	})
	require.NotNil(t, appErr)
	assert.Equal(t, string(errors.ReasonContactFieldDefinitionTargetMismatch), appErr.ReasonCode)
}

func TestMigrateValuesReportsDefinitionInsertFailure(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "migration-definition-error")
	old := seedMigrationDefinition(t, db, user.ID, "status", models.FieldDefinitionTargetContact, "internal-only")
	require.NoError(t, db.Exec(
		`CREATE TRIGGER migrate_definition_fail BEFORE INSERT ON field_definitions BEGIN SELECT RAISE(ABORT, 'forced definition failure'); END`).Error)

	_, appErr := NewCustomFieldService(db).MigrateValues(context.Background(), user.ID, old.ID, models.FieldDefinitionMigrationInput{
		NewDefinition: models.FieldDefinitionInput{
			Label: "Status v2", Key: "status_v2", Type: models.FieldTypeString,
		},
	})
	require.NotNil(t, appErr)
	assert.Equal(t, errors.ErrCodeDatabase, appErr.Code)
}

func TestMigrateValuesReportsValueLoadFailure(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "migration-load-error")
	old := seedMigrationDefinition(t, db, user.ID, "status", models.FieldDefinitionTargetContact, "internal-only")
	dbtest.HideTable(t, db, "field_values")

	_, appErr := NewCustomFieldService(db).MigrateValues(context.Background(), user.ID, old.ID, models.FieldDefinitionMigrationInput{
		NewDefinition: models.FieldDefinitionInput{
			Label: "Status v2", Key: "status_v2", Type: models.FieldTypeString,
		},
	})
	require.NotNil(t, appErr)
	assert.Equal(t, errors.ErrCodeDatabase, appErr.Code)
}

func TestMigrationValueKeyUsesUnquotedStringsAndCompactJSON(t *testing.T) {
	assert.Equal(t, "active", migrationValueKey(json.RawMessage(`"active"`)))
	assert.Equal(t, "42", migrationValueKey(json.RawMessage(` 42 `)))
}
