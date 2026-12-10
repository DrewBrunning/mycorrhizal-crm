package services

import (
	"context"
	"encoding/json"
	"fmt"
	"sync"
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

// TestMigrateValuesConcurrentReplacementKeepsCommittedCount pins that a value
// replacement racing a field migration can never leave a half-applied result
// (issue #3416). Both writers take the immediate write transaction, so one runs
// first. Either way the new definition ends with the values that were valid at
// commit time: the replaced entity contributes to neither the old values the
// migration copies nor the new definition's surviving set.
func TestMigrateValuesConcurrentReplacementKeepsCommittedCount(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "migration-concurrent")
	old := seedMigrationDefinition(t, db, user.ID, "status", models.FieldDefinitionTargetContact, "internal-only")
	ids := seedMigrationValues(t, db, user.ID, old, `"a"`, `"b"`, `"c"`)
	svc := NewCustomFieldService(db)

	start := make(chan struct{})
	var wg, ready sync.WaitGroup
	ready.Add(2)
	var migrateResult *models.FieldDefinitionMigrationResult
	var migrateErr, replaceErr *errors.AppError

	wg.Add(2)
	go func() {
		defer wg.Done()
		ready.Done()
		<-start
		migrateResult, migrateErr = svc.MigrateValues(context.Background(), user.ID, old.ID, models.FieldDefinitionMigrationInput{
			NewDefinition: models.FieldDefinitionInput{
				Label: "Status v2", Key: "status_v2", Type: models.FieldTypeString,
			},
		})
	}()
	go func() {
		defer wg.Done()
		ready.Done()
		<-start
		// Full replace for one contact with no values: this deletes that
		// contact's values for every active contact definition, including the
		// new one if the migration has already committed.
		_, replaceErr = svc.ReplaceFieldValues(context.Background(), user.ID, ids[0], models.FieldDefinitionTargetContact, nil)
	}()
	ready.Wait()
	close(start)
	wg.Wait()

	require.Nil(t, migrateErr)
	require.Nil(t, replaceErr)
	require.NotNil(t, migrateResult)

	var oldRemaining, newStored int64
	require.NoError(t, db.Model(&models.FieldValue{}).Where("field_definition_id = ?", old.ID).Count(&oldRemaining).Error)
	require.NoError(t, db.Model(&models.FieldValue{}).Where("field_definition_id = ?", migrateResult.NewDefinition.ID).Count(&newStored).Error)

	// Two of the three old values are valid after the race: the concurrent
	// replacement removes exactly one entity's value, either before the copy
	// (migration reports 2) or after it (migration reports 3 and the replacement
	// then also removes that entity's new value). Either serial order converges.
	assert.EqualValues(t, 2, oldRemaining)
	assert.EqualValues(t, 2, newStored, "the new definition holds the values valid at commit time")
	assert.Contains(t, []int{2, 3}, migrateResult.Migrated)
	assert.Equal(t, 0, migrateResult.Dropped)
}

func TestMigrationValueKeyUsesUnquotedStringsAndCompactJSON(t *testing.T) {
	assert.Equal(t, "active", migrationValueKey(json.RawMessage(`"active"`)))
	assert.Equal(t, "42", migrationValueKey(json.RawMessage(` 42 `)))
}

// Defensive branches: a valid stored row and a decoded request body cannot
// carry malformed JSON, but the helpers must fall through to validation (which
// then drops the value) rather than panic or coerce garbage.
func TestMigrationCoercionHandlesMalformedValues(t *testing.T) {
	_, isArray := decodeJSONArray(json.RawMessage(`[1,]`))
	assert.False(t, isArray)

	assert.Equal(t, json.RawMessage(""), widenMigrationValue(json.RawMessage(""), models.FieldTypeString))
	assert.Equal(t, json.RawMessage(`5x`), widenMigrationValue(json.RawMessage(`5x`), models.FieldTypeString))
	assert.Equal(t, json.RawMessage(`t!`), widenMigrationValue(json.RawMessage(`t!`), models.FieldTypeString))

	assert.Nil(t, encodeJSONArray([]json.RawMessage{json.RawMessage(`{`)}))
}

// seedMigrationValues creates one contact per raw JSON value and returns the
// entity ids in insertion order, so a test can map an expected value back to
// the contact it came from.
func seedMigrationValues(t *testing.T, db *gorm.DB, userID uint, def models.FieldDefinition, raws ...string) []string {
	t.Helper()
	ids := make([]string, 0, len(raws))
	for i, raw := range raws {
		contact := models.Contact{UserID: userID, Firstname: fmt.Sprintf("Migrate%d", i)}
		require.NoError(t, db.Create(&contact).Error)
		require.NoError(t, db.Create(&models.FieldValue{
			FieldDefinitionID: def.ID, UserID: userID, EntityID: contact.VCardUID,
			Value: json.RawMessage(raw),
		}).Error)
		ids = append(ids, contact.VCardUID)
	}
	return ids
}

// assertMigrationOutcome runs both halves of the migration: the preview must
// report the same plan, and apply must persist exactly the migrated values and
// leave the dropped entities without a new-value row.
func assertMigrationOutcome(t *testing.T, db *gorm.DB, userID uint, old models.FieldDefinition, input models.FieldDefinitionMigrationInput, ids []string, wantValues map[string]string, wantReasons map[string]int) {
	t.Helper()
	svc := NewCustomFieldService(db)
	wantDropped := len(ids) - len(wantValues)

	preview, appErr := svc.PreviewMigration(context.Background(), userID, old.ID, input)
	require.Nil(t, appErr)
	assert.Equal(t, len(ids), preview.TotalValues)
	assert.Equal(t, len(wantValues), preview.Migrated)
	assert.Equal(t, wantDropped, preview.Dropped)
	assert.Equal(t, wantReasons, preview.DropReasons)

	result, appErr := svc.MigrateValues(context.Background(), userID, old.ID, input)
	require.Nil(t, appErr)
	assert.Equal(t, len(wantValues), result.Migrated)
	assert.Equal(t, wantDropped, result.Dropped)
	assert.Equal(t, wantReasons, result.DropReasons)

	var stored []models.FieldValue
	require.NoError(t, db.Where("field_definition_id = ?", result.NewDefinition.ID).Find(&stored).Error)
	got := make(map[string]string, len(stored))
	for _, v := range stored {
		got[v.EntityID] = string(v.Value)
	}
	assert.Equal(t, wantValues, got)
}

func TestMigrationSingleToMultiKeepsValuesAsLists(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "migration-single-to-multi")
	old := models.FieldDefinition{
		UserID: user.ID, Label: "Pets", Key: "pets", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&old).Error)
	ids := seedMigrationValues(t, db, user.ID, old, `"cat"`, `"dog"`)

	assertMigrationOutcome(t, db, user.ID, old, models.FieldDefinitionMigrationInput{
		NewDefinition: models.FieldDefinitionInput{
			Label: "Pets", Key: "pets_multi", Type: models.FieldTypeString,
			Constraints: models.FieldConstraints{Multi: true},
		},
	}, ids, map[string]string{
		ids[0]: `["cat"]`,
		ids[1]: `["dog"]`,
	}, map[string]int{})
}

func TestMigrationMultiToSingleKeepsOneAndDropsMany(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "migration-multi-to-single")
	old := models.FieldDefinition{
		UserID: user.ID, Label: "Pronouns", Key: "pronouns", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Constraints: models.FieldConstraints{Multi: true},
		Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&old).Error)
	ids := seedMigrationValues(t, db, user.ID, old, `["only"]`, `["a","b"]`, `[]`)

	assertMigrationOutcome(t, db, user.ID, old, models.FieldDefinitionMigrationInput{
		NewDefinition: models.FieldDefinitionInput{
			Label: "Pronouns", Key: "pronouns_single", Type: models.FieldTypeString,
		},
	}, ids, map[string]string{
		ids[0]: `"only"`,
	}, map[string]int{"multiple_values": 2})
}

func TestMigrationNumberToStringWidensToText(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "migration-number-to-string")
	old := models.FieldDefinition{
		UserID: user.ID, Label: "Rank", Key: "rank", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeNumber, Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&old).Error)
	ids := seedMigrationValues(t, db, user.ID, old, `5`)

	assertMigrationOutcome(t, db, user.ID, old, models.FieldDefinitionMigrationInput{
		NewDefinition: models.FieldDefinitionInput{
			Label: "Rank", Key: "rank_text", Type: models.FieldTypeString,
		},
	}, ids, map[string]string{
		ids[0]: `"5"`,
	}, map[string]int{})
}

func TestMigrationBooleanToStringWidensToText(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "migration-boolean-to-string")
	old := models.FieldDefinition{
		UserID: user.ID, Label: "Subscribed", Key: "subscribed", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeBoolean, Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&old).Error)
	ids := seedMigrationValues(t, db, user.ID, old, `true`)

	assertMigrationOutcome(t, db, user.ID, old, models.FieldDefinitionMigrationInput{
		NewDefinition: models.FieldDefinitionInput{
			Label: "Subscribed", Key: "subscribed_text", Type: models.FieldTypeText,
		},
	}, ids, map[string]string{
		ids[0]: `"true"`,
	}, map[string]int{})
}

func TestMigrationMapsElementToSeveralTargets(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "migration-element-expands")
	old := models.FieldDefinition{
		UserID: user.ID, Label: "Pronouns", Key: "pronouns", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeEnum, Constraints: models.FieldConstraints{
			Values: []string{"she", "they"}, Multi: true,
		},
		Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&old).Error)
	ids := seedMigrationValues(t, db, user.ID, old, `["she"]`)

	assertMigrationOutcome(t, db, user.ID, old, models.FieldDefinitionMigrationInput{
		NewDefinition: models.FieldDefinitionInput{
			Label: "Pronouns", Key: "pronouns_v2", Type: models.FieldTypeEnum,
			Constraints: models.FieldConstraints{Values: []string{"she/her", "they"}, Multi: true},
		},
		Mapping: map[string]json.RawMessage{"she": json.RawMessage(`["she/her","they"]`)},
	}, ids, map[string]string{
		ids[0]: `["she/her","they"]`,
	}, map[string]int{})
}

func TestMigrationMapsElementsOfMultiValuedSource(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "migration-per-element")
	old := models.FieldDefinition{
		UserID: user.ID, Label: "Pronouns", Key: "pronouns", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeEnum, Constraints: models.FieldConstraints{
			Values: []string{"she", "they"}, Multi: true,
		},
		Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&old).Error)
	ids := seedMigrationValues(t, db, user.ID, old, `["she","they"]`)

	assertMigrationOutcome(t, db, user.ID, old, models.FieldDefinitionMigrationInput{
		NewDefinition: models.FieldDefinitionInput{
			Label: "Pronouns", Key: "pronouns_v2", Type: models.FieldTypeEnum,
			Constraints: models.FieldConstraints{Values: []string{"she/her", "they"}, Multi: true},
		},
		Mapping: map[string]json.RawMessage{"she": json.RawMessage(`"she/her"`)},
	}, ids, map[string]string{
		ids[0]: `["she/her","they"]`,
	}, map[string]int{})
}

func TestMigrationWholeValueMappingWinsOverPerElementMapping(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "migration-whole-value")
	old := models.FieldDefinition{
		UserID: user.ID, Label: "Pronouns", Key: "pronouns", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeEnum, Constraints: models.FieldConstraints{
			Values: []string{"she", "they"}, Multi: true,
		},
		Projection: "internal-only", Sensitivity: "normal",
	}
	require.NoError(t, db.Create(&old).Error)
	ids := seedMigrationValues(t, db, user.ID, old, `["she","they"]`)

	assertMigrationOutcome(t, db, user.ID, old, models.FieldDefinitionMigrationInput{
		NewDefinition: models.FieldDefinitionInput{
			Label: "Pronouns", Key: "pronouns_v2", Type: models.FieldTypeEnum,
			Constraints: models.FieldConstraints{Values: []string{"multiple", "she/her", "they"}, Multi: true},
		},
		Mapping: map[string]json.RawMessage{
			`["she","they"]`: json.RawMessage(`["multiple"]`),
			"she":            json.RawMessage(`"she/her"`),
		},
	}, ids, map[string]string{
		ids[0]: `["multiple"]`,
	}, map[string]int{})
}
