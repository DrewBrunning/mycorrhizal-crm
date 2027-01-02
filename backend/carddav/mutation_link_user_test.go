package carddav

// The contact's own UserID, not the request principal, selects the link-type
// registry unless the contact has no owner at all (issue #4653, carddav-backend
// floor).

import (
	"context"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestContactToAddressObject_LinkTypesUseTheContactOwner(t *testing.T) {
	backend, db := newTestBackend(t)
	require.NoError(t, db.Create(&models.User{Username: "owner", Email: "owner@example.com", Password: "x"}).Error)
	require.NoError(t, db.Create(&models.User{Username: "other", Email: "other@example.com", Password: "x"}).Error)

	// User 1 has soft-deleted every link type, so nothing resolves for them;
	// user 2 has no rows and falls back to the default templates.
	seed := models.LinkFieldTypeDefaults[0]
	seed.UserID = 1
	require.NoError(t, db.Create(&seed).Error)
	require.NoError(t, db.Where("user_id = ?", uint(1)).Delete(&models.LinkFieldType{}).Error)

	contact := &models.Contact{
		UserID:   1,
		VCardUID: "owned-by-1",
		Card: contactmodel.Card{
			UID:            "owned-by-1",
			Name:           &contactmodel.Name{Full: "Owned By One"},
			SocialProfiles: []contactmodel.OnlineService{{ID: "ig-1", Service: "Instagram", User: "alice"}},
		},
	}
	ctx := ContextWithUser(context.Background(), 2, "tester", db, backend.photoDir, "text/vcard;version=4.0")
	obj := backend.contactToAddressObject(ctx, contact, nil)
	ig := socialFieldByService(t, obj.Card, "Instagram")
	assert.Equal(t, "alice", ig.Value, "the contact owner's deleted link types must apply, not the request user's")
}

func TestContactToAddressObject_LinkTypesFallBackToContextOnlyForAnOwnerlessContact(t *testing.T) {
	backend, db := newTestBackend(t)
	require.NoError(t, db.Create(&models.User{Username: "owner", Email: "owner@example.com", Password: "x"}).Error)

	seed := models.LinkFieldTypeDefaults[0]
	seed.UserID = 1
	require.NoError(t, db.Create(&seed).Error)
	require.NoError(t, db.Where("user_id = ?", uint(1)).Delete(&models.LinkFieldType{}).Error)

	contact := &models.Contact{
		VCardUID: "ownerless",
		Card: contactmodel.Card{
			UID:            "ownerless",
			Name:           &contactmodel.Name{Full: "Ownerless"},
			SocialProfiles: []contactmodel.OnlineService{{ID: "ig-1", Service: "Instagram", User: "alice"}},
		},
	}
	ctx := ContextWithUser(context.Background(), 1, "tester", db, backend.photoDir, "text/vcard;version=4.0")
	obj := backend.contactToAddressObject(ctx, contact, nil)
	ig := socialFieldByService(t, obj.Card, "Instagram")
	assert.Equal(t, "alice", ig.Value, "an ownerless contact must use the authenticated user's deleted link types")
}
