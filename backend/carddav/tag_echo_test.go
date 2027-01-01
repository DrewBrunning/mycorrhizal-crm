package carddav

import (
	"testing"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/emersion/go-vcard"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4586: a CardDAV client echoes the projected tag names back as
// CATEGORIES; they must not become stored keywords.
func TestCardDAV_EchoedTagIsNotStored(t *testing.T) {
	r := newRelatedEcho(t, nil)
	tag := models.Tag{UserID: 1, Name: "climbing"}
	require.NoError(t, r.db.Create(&tag).Error)
	tagging := models.ContactTag{TagID: tag.ID, UserID: 1, ContactVCardUID: r.a.VCardUID}
	require.NoError(t, r.db.Create(&tagging).Error)
	// An unchanged PUT is a no-op (issue #3465), so edit something.
	obj, err := r.backend.GetAddressObject(r.ctx, r.path, nil)
	require.NoError(t, err)
	require.Equal(t, "climbing", obj.Card.Value(vcard.FieldCategories), "precondition: the tag is projected")
	obj.Card.SetValue(vcard.FieldNote, "edited on the phone")
	_, err = r.backend.PutAddressObject(r.ctx, r.path, obj.Card, nil)
	require.NoError(t, err)
	require.NoError(t, r.db.Delete(&tagging).Error)

	var stored models.Contact
	require.NoError(t, r.db.First(&stored, r.a.ID).Error)
	assert.Empty(t, stored.Card.Keywords)
	assert.NotContains(t, r.served(t), "climbing")
}

func TestCardDAV_PutAbortsWhenATagLookupFails(t *testing.T) {
	logtest.AllowWarnings(t, "the hidden table makes the tag projection log its lookup failure")
	r := newRelatedEcho(t, nil)
	obj, err := r.backend.GetAddressObject(r.ctx, r.path, nil)
	require.NoError(t, err)
	obj.Card.SetValue(vcard.FieldCategories, "sailing")
	dbtest.HideTable(t, r.db, "contact_tags")

	_, err = r.backend.PutAddressObject(r.ctx, r.path, obj.Card, nil)
	require.ErrorContains(t, err, "tag projection")
}
