package controllers

import (
	"net/http"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4095: a self-contact bundle restore must preserve PersonalInfoMeta,
// so a secret hobby restored onto an account's "Me" is absent from a contact
// share created with the default (non-sensitive) selection.
func TestContactShare_AfterSelfBundleRestore_ExcludesSecretPersonalInfo(t *testing.T) {
	db, cfg, sender, recipient, third := newContactShareFixtures(t)

	source := models.Contact{UserID: sender.ID}
	models.ApplyRecordToContact(&source, &contactmodel.Record{
		Card: contactmodel.Card{
			UID: "share-self-restore",
			Name: &contactmodel.Name{
				Full:       "Ada Share",
				Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}, {Kind: "surname", Value: "Share"}},
			},
			PersonalInfo: []contactmodel.PersonalInfo{
				{ID: "hobby-normal", Kind: "hobby", Value: "Chess"},
				{ID: "hobby-secret", Kind: "hobby", Value: "Lockpicking"},
			},
		},
		Envelope: contactmodel.CRMEnvelope{PersonalInfoMeta: map[string]contactmodel.PersonalInfoMeta{
			"hobby-secret": {Sensitivity: models.RelationshipSensitivitySecret},
		}},
	}, cfg.ProfilePhotoDir)
	require.NoError(t, db.Create(&source).Error)
	require.NoError(t, db.Model(&models.User{}).Where("id = ?", sender.ID).
		Update("self_contact_vcard_uid", source.VCardUID).Error)

	bundle, _, err := services.BuildAccountBundle(db, sender.ID, cfg.ProfilePhotoDir)
	require.NoError(t, err)
	require.NoError(t, services.EnsureSelfContact(db, &recipient))
	_, _, err = services.ExecuteSourceImportWithActions(t.Context(), db, recipient.ID,
		services.MapAccountBundle(bundle), map[string]services.SourceContactAction{}, nil)
	require.NoError(t, err)
	require.NotNil(t, recipient.SelfContactVCardUID)

	var me models.Contact
	require.NoError(t, db.Where("user_id = ? AND vcard_uid = ?", recipient.ID, *recipient.SelfContactVCardUID).First(&me).Error)

	router := contactShareRouterFor(db, cfg, recipient.ID)
	w := doJSON(t, router, "POST", "/contact-shares", models.ContactShareInput{
		ToUserID:         third.ID,
		VCardUID:         me.VCardUID,
		Sections:         []string{models.SectionPersonalInfo},
		IncludeSensitive: false,
	})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var share models.ContactShare
	require.NoError(t, db.Where("from_user_id = ? AND to_user_id = ?", recipient.ID, third.ID).First(&share).Error)
	assert.Contains(t, share.Payload, "Chess", "the normal hobby is shared")
	assert.NotContains(t, share.Payload, "Lockpicking", "the restored secret hobby must not leave through a contact share")
}
