package services

// Issue #3733: a custom-field definition whose vcard:X-<NAME> projection is
// visible on contact cards must bump the revision / ETag / updated_at of every
// contact carrying a value for it when the definition change alters what the
// card serves (retire, restore, projection change, sensitivity change).
// Contacts whose card does not change are untouched.

import (
	"context"
	"encoding/json"
	"net/http"
	"testing"
	"time"

	"mycorrhizal/internal/dbfault"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

type fieldProjFixture struct {
	db       *gorm.DB
	userID   uint
	svc      *CustomFieldService
	def      models.FieldDefinition
	withVals []models.Contact
	noVal    models.Contact
}

func newFieldProjFixture(t *testing.T, projection string) fieldProjFixture {
	t.Helper()
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "field-proj")
	f := fieldProjFixture{
		db:     db,
		userID: user.ID,
		svc:    NewCustomFieldService(db),
	}
	f.def = models.FieldDefinition{
		UserID: user.ID, Label: "Club", Key: "club", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: projection, Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&f.def).Error)
	for _, name := range []string{"One", "Two"} {
		c := models.Contact{UserID: user.ID, Firstname: name}
		require.NoError(t, db.Create(&c).Error)
		require.NoError(t, db.Create(&models.FieldValue{
			FieldDefinitionID: f.def.ID, UserID: user.ID, EntityID: c.VCardUID, Value: json.RawMessage(`"` + name + `"`),
		}).Error)
		f.withVals = append(f.withVals, c)
	}
	f.noVal = models.Contact{UserID: user.ID, Firstname: "Three"}
	require.NoError(t, db.Create(&f.noVal).Error)
	old := time.Now().Add(-48 * time.Hour)
	require.NoError(t, db.Table("contacts").Where("user_id = ?", user.ID).UpdateColumn("updated_at", old).Error)
	return f
}

func (f fieldProjFixture) stamps(t *testing.T) (withVals []contactStamp, noVal contactStamp) {
	t.Helper()
	for _, c := range f.withVals {
		withVals = append(withVals, stampOf(t, f.db, c))
	}
	return withVals, stampOf(t, f.db, f.noVal)
}

func (f fieldProjFixture) assertBumped(t *testing.T, before []contactStamp, noValBefore contactStamp, msg string) {
	t.Helper()
	for i, c := range f.withVals {
		assertBumped(t, f.db, c, before[i], msg)
	}
	assertUntouched(t, f.db, f.noVal, noValBefore, msg+" (contact without a value)")
}

func (f fieldProjFixture) assertUntouched(t *testing.T, before []contactStamp, noValBefore contactStamp, msg string) {
	t.Helper()
	for i, c := range f.withVals {
		assertUntouched(t, f.db, c, before[i], msg)
	}
	assertUntouched(t, f.db, f.noVal, noValBefore, msg+" (contact without a value)")
}

func (f fieldProjFixture) updateDef(t *testing.T, projection, sensitivity string) {
	t.Helper()
	input := models.FieldDefinitionInput{
		Label: f.def.Label, Key: f.def.Key, Target: f.def.Target, Type: f.def.Type,
		Constraints: f.def.Constraints, Projection: projection, Sensitivity: sensitivity,
	}
	updated, appErr := NewCustomFieldService(f.db).Update(context.Background(), f.userID, f.def.ID, input)
	require.Nil(t, appErr)
	require.NotNil(t, updated)
	f.def = *updated
}

func TestFieldDefinitionProjectionBump_RetireAndRestore(t *testing.T) {
	f := newFieldProjFixture(t, "vcard:X-CLUB")

	before, noValBefore := f.stamps(t)
	_, appErr := f.svc.Retire(context.Background(), f.userID, f.def.ID)
	require.Nil(t, appErr)
	f.assertBumped(t, before, noValBefore, "retiring a projected definition")

	before, noValBefore = f.stamps(t)
	_, appErr = f.svc.Restore(context.Background(), f.userID, f.def.ID)
	require.Nil(t, appErr)
	f.assertBumped(t, before, noValBefore, "restoring a projected definition")
}

func TestFieldDefinitionProjectionBump_UpdateProjectionAndSensitivity(t *testing.T) {
	f := newFieldProjFixture(t, "vcard:X-CLUB")

	before, noValBefore := f.stamps(t)
	f.updateDef(t, "vcard:X-CLUB-RENAMED", models.RelationshipSensitivityNormal)
	f.assertBumped(t, before, noValBefore, "renaming the vCard projection")

	before, noValBefore = f.stamps(t)
	f.updateDef(t, "vcard:X-CLUB-RENAMED", models.RelationshipSensitivityNormal)
	f.assertUntouched(t, before, noValBefore, "an edit that leaves the projection unchanged")

	before, noValBefore = f.stamps(t)
	f.updateDef(t, "vcard:X-CLUB-RENAMED", models.RelationshipSensitivityPrivate)
	f.assertBumped(t, before, noValBefore, "normal -> private removes the property from the sync view")

	before, noValBefore = f.stamps(t)
	f.updateDef(t, "vcard:X-CLUB-RENAMED", models.RelationshipSensitivitySecret)
	f.assertUntouched(t, before, noValBefore, "private -> secret changes neither the full nor the sync view")

	before, noValBefore = f.stamps(t)
	f.updateDef(t, "vcard:X-CLUB-RENAMED", models.RelationshipSensitivityNormal)
	f.assertBumped(t, before, noValBefore, "secret -> normal restores the property to the sync view")
}

func TestFieldDefinitionProjectionBump_InternalOnlyDoesNotBumpUntilProjected(t *testing.T) {
	f := newFieldProjFixture(t, "internal-only")

	before, noValBefore := f.stamps(t)
	_, appErr := f.svc.Retire(context.Background(), f.userID, f.def.ID)
	require.Nil(t, appErr)
	f.assertUntouched(t, before, noValBefore, "retiring an internal-only definition")

	before, noValBefore = f.stamps(t)
	_, appErr = f.svc.Restore(context.Background(), f.userID, f.def.ID)
	require.Nil(t, appErr)
	f.assertUntouched(t, before, noValBefore, "restoring an internal-only definition")

	before, noValBefore = f.stamps(t)
	f.updateDef(t, "vcard:X-NEW", models.RelationshipSensitivityNormal)
	f.assertBumped(t, before, noValBefore, "turning on a vCard projection")
}

func TestFieldDefinitionProjectionBump_SnapshotFailureRollsBack(t *testing.T) {
	db := dbtest.New(t, dbtest.WithFaults())
	user := bundleTestUser(t, db, "field-proj-snap-fail")
	def := models.FieldDefinition{
		UserID: user.ID, Label: "Club", Key: "club", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: "vcard:X-CLUB", Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "One"}
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: contact.VCardUID, Value: json.RawMessage(`"Chess"`),
	}).Error)

	dbfault.For(db).FailMatching("query", "field_values")
	_, appErr := NewCustomFieldService(db).Retire(context.Background(), user.ID, def.ID)
	dbfault.For(db).Disarm()
	require.NotNil(t, appErr)
	assert.Equal(t, http.StatusInternalServerError, appErr.HTTPStatus)

	var reloaded models.FieldDefinition
	require.NoError(t, db.First(&reloaded, "id = ?", def.ID).Error)
	assert.Nil(t, reloaded.RetiredAt, "a failed snapshot must roll the retire back")
}

func TestFieldDefinitionProjectionBump_BumpFailureRollsBack(t *testing.T) {
	f := newFieldProjFixture(t, "vcard:X-CLUB")
	require.NoError(t, f.db.Exec(
		`CREATE TRIGGER fail_contact_bump BEFORE UPDATE ON contacts BEGIN SELECT RAISE(ABORT,'forced'); END`).Error)

	before, noValBefore := f.stamps(t)
	_, appErr := f.svc.Retire(context.Background(), f.userID, f.def.ID)
	require.NotNil(t, appErr)
	assert.Equal(t, http.StatusInternalServerError, appErr.HTTPStatus)

	var reloaded models.FieldDefinition
	require.NoError(t, f.db.First(&reloaded, "id = ?", f.def.ID).Error)
	assert.Nil(t, reloaded.RetiredAt, "a failed contact bump must roll the retire back")
	f.assertUntouched(t, before, noValBefore, "a rolled-back bump leaves every contact untouched")
}

func TestFieldDefinitionProjectionBump_NoValuesNoBump(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "field-proj-none")
	def := models.FieldDefinition{
		UserID: user.ID, Label: "Club", Key: "club", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: "vcard:X-CLUB", Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "NoValue"}
	require.NoError(t, db.Create(&contact).Error)
	old := time.Now().Add(-48 * time.Hour)
	require.NoError(t, db.Table("contacts").Where("id = ?", contact.ID).UpdateColumn("updated_at", old).Error)
	before := stampOf(t, db, contact)

	_, appErr := NewCustomFieldService(db).Retire(context.Background(), user.ID, def.ID)
	require.Nil(t, appErr)
	assertUntouched(t, db, contact, before, "a definition no contact has a value for")
}
