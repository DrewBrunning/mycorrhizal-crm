package services

import (
	"context"
	"encoding/json"
	"net/http"
	"sync"
	"testing"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func seedStringDefinitionWithValue(t *testing.T, db *gorm.DB, value string) (models.User, models.FieldDefinition) {
	t.Helper()
	user := bundleTestUser(t, db, "cf-update-tx")
	five := 5
	def := models.FieldDefinition{
		UserID: user.ID, Label: "Nick", Key: "nick", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: "normal",
		Constraints: models.FieldConstraints{MaxLength: &five},
	}
	require.NoError(t, db.Create(&def).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: contact.VCardUID,
		Value: json.RawMessage(`"` + value + `"`),
	}).Error)
	return user, def
}

// Issue #3410: the value count, shape check and revalidation must read inside
// the transaction that saves the definition, so a concurrent value writer is
// serialized with the check (_txlock=immediate, backend trap 9).
func TestCustomFieldUpdate_ValueChecksRunInsideTransaction(t *testing.T) {
	db := dbtest.New(t)
	user, def := seedStringDefinitionWithValue(t, db, "abc")

	var mu sync.Mutex
	var inTx []bool
	require.NoError(t, db.Callback().Query().Before("gorm:query").Register("probe_field_values_tx", func(d *gorm.DB) {
		if d.Statement.Table != "field_values" {
			return
		}
		_, ok := d.Statement.ConnPool.(gorm.TxCommitter)
		mu.Lock()
		inTx = append(inTx, ok)
		mu.Unlock()
	}))

	three := 3
	_, appErr := NewCustomFieldService(db).Update(context.Background(), user.ID, def.ID, models.FieldDefinitionInput{
		Label: "Nick", Key: "nick", Type: models.FieldTypeString,
		Constraints: models.FieldConstraints{MaxLength: &three},
	})
	require.Nil(t, appErr)
	require.NotEmpty(t, inTx, "the update must read field_values")
	for i, ok := range inTx {
		assert.True(t, ok, "field_values read #%d ran outside the transaction", i)
	}
}

// The AppError returned from the transaction closure survives unwrapping
// (backend trap 8): refusals stay 400 with their reason and details.
func TestCustomFieldUpdate_RefusalsSurviveTransaction(t *testing.T) {
	db := dbtest.New(t)
	user, def := seedStringDefinitionWithValue(t, db, "abcde")
	svc := NewCustomFieldService(db)

	two := 2
	_, appErr := svc.Update(context.Background(), user.ID, def.ID, models.FieldDefinitionInput{
		Label: "Nick", Key: "nick", Type: models.FieldTypeString,
		Constraints: models.FieldConstraints{MaxLength: &two},
	})
	require.NotNil(t, appErr)
	assert.Equal(t, http.StatusBadRequest, appErr.HTTPStatus)
	assert.Equal(t, string(apperrors.ReasonContactFieldDefinitionConstraintsIncompatible), appErr.ReasonCode)
	assert.EqualValues(t, 1, appErr.Details["incompatible_count"])

	_, appErr = svc.Update(context.Background(), user.ID, def.ID, models.FieldDefinitionInput{
		Label: "Nick", Key: "nick", Type: models.FieldTypeNumber,
	})
	require.NotNil(t, appErr)
	assert.Equal(t, http.StatusBadRequest, appErr.HTTPStatus)
	assert.Equal(t, string(apperrors.ReasonContactFieldDefinitionShapeImmutable), appErr.ReasonCode)
	assert.EqualValues(t, 1, appErr.Details["value_count"])
}

// A failing definition save is still a 500, not a flattened or lost error.
func TestCustomFieldUpdate_SaveFailureIs500(t *testing.T) {
	db := dbtest.New(t)
	user, def := seedStringDefinitionWithValue(t, db, "abc")
	require.NoError(t, db.Exec(
		`CREATE TRIGGER fd_fail BEFORE UPDATE ON field_definitions BEGIN SELECT RAISE(ABORT,'forced'); END`).Error)
	_, appErr := NewCustomFieldService(db).Update(context.Background(), user.ID, def.ID, models.FieldDefinitionInput{
		Label: "Renamed", Key: "nick", Type: models.FieldTypeString, Constraints: def.Constraints,
	})
	require.NotNil(t, appErr)
	assert.Equal(t, http.StatusInternalServerError, appErr.HTTPStatus)
}
