package carddav

import (
	"context"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4095: a self-contact bundle restore must keep PersonalInfoMeta's
// sensitivity, so a restored secret hobby is absent from a CardDAV GET.
func TestCardDAV_GetAfterBundleSelfRestore_ExcludesSecretPersonalInfo(t *testing.T) {
	logtest.Guard(t)
	backend, db := newTestBackend(t)
	seedCardDAVUser(t, db)

	var sourceUser models.User
	require.NoError(t, db.First(&sourceUser, 1).Error)
	source := models.Contact{UserID: sourceUser.ID}
	models.ApplyRecordToContact(&source, &contactmodel.Record{
		Card: contactmodel.Card{
			UID: "self-restore-carddav",
			Name: &contactmodel.Name{
				Full:       "Ada Carddav",
				Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}, {Kind: "surname", Value: "Carddav"}},
			},
			PersonalInfo: []contactmodel.PersonalInfo{
				{ID: "hobby-normal", Kind: "hobby", Value: "Chess"},
				{ID: "hobby-secret", Kind: "hobby", Value: "Lockpicking"},
			},
		},
		Envelope: contactmodel.CRMEnvelope{PersonalInfoMeta: map[string]contactmodel.PersonalInfoMeta{
			"hobby-normal": {Favorite: true},
			"hobby-secret": {Sensitivity: models.RelationshipSensitivitySecret},
		}},
	}, "")
	require.NoError(t, db.Create(&source).Error)
	require.NoError(t, db.Model(&models.User{}).Where("id = ?", sourceUser.ID).
		Update("self_contact_vcard_uid", source.VCardUID).Error)

	bundle, _, err := services.BuildAccountBundle(db, sourceUser.ID, "")
	require.NoError(t, err)

	dest := models.User{Username: "carddav-dest", Email: "carddav-dest@example.com", Password: "password123"}
	require.NoError(t, db.Create(&dest).Error)
	require.NoError(t, services.EnsureSelfContact(db, &dest))
	report, _, err := services.ExecuteSourceImportWithActions(t.Context(), db, dest.ID,
		services.MapAccountBundle(bundle), map[string]services.SourceContactAction{}, nil)
	require.NoError(t, err)
	require.Empty(t, report.Issues)
	require.NotNil(t, dest.SelfContactVCardUID)

	var me models.Contact
	require.NoError(t, db.Where("user_id = ? AND vcard_uid = ?", dest.ID, *dest.SelfContactVCardUID).First(&me).Error)
	ctx := ContextWithUser(context.Background(), dest.ID, dest.Username, db, backend.photoDir, "")
	obj, err := backend.GetAddressObject(ctx, "/carddav/addressbooks/"+dest.Username+"/contacts/"+me.VCardUID+".vcf", nil)
	require.NoError(t, err)

	body := encodeCard(t, obj.Card)
	assert.Contains(t, body, "Chess", "the normal hobby is still served")
	assert.NotContains(t, body, "Lockpicking", "the restored secret hobby must be absent from CardDAV GET")
}
