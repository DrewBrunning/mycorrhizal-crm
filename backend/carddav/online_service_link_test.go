package carddav

import (
	"context"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"mycorrhizal/vcard4"

	"github.com/emersion/go-vcard"
	webdavcarddav "github.com/emersion/go-webdav/carddav"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func seedCardDAVOnlineServiceContact(t *testing.T) (*Backend, *models.Contact, context.Context, string) {
	t.Helper()
	db := dbtest.New(t)
	photoDir := t.TempDir()
	backend := NewBackend(db, photoDir)
	const uid = "online-services-ada"
	contact := models.Contact{UserID: 1, VCardUID: uid}
	rec := &contactmodel.Record{
		UID: uid,
		Card: contactmodel.Card{
			UID:  uid,
			Name: &contactmodel.Name{Full: "Ada Online"},
			SocialProfiles: []contactmodel.OnlineService{
				{ID: "ig-1", Service: "Instagram", User: "alice"},
				{ID: "disc-1", Service: "Discord", User: "bob#1234"},
			},
		},
	}
	models.ApplyRecordToContact(&contact, rec, "")
	require.NoError(t, db.Create(&contact).Error)
	ctx := ContextWithUser(context.Background(), contact.UserID, "tester", db, photoDir, "text/vcard;version=4.0")
	path := "/carddav/addressbooks/tester/contacts/" + uid + ".vcf"
	return backend, &contact, ctx, path
}

func socialFieldByService(t *testing.T, card vcard.Card, service string) *vcard.Field {
	t.Helper()
	for _, f := range card[vcard4.PropSocialprofile] {
		if f.Params.Get(vcard4.ParamServiceType) == service {
			return f
		}
	}
	t.Fatalf("no SOCIALPROFILE for service %q in card %+v", service, card)
	return nil
}

func TestCardDAVGetSynthesizesResolvableOnlineServiceLinks(t *testing.T) {
	backend, contact, ctx, path := seedCardDAVOnlineServiceContact(t)

	single, err := backend.GetAddressObject(ctx, path, nil)
	require.NoError(t, err)
	require.NotNil(t, single)

	ig := socialFieldByService(t, single.Card, "Instagram")
	assert.Equal(t, "https://instagram.com/alice", ig.Value)
	assert.Equal(t, "alice", ig.Params.Get(vcard4.ParamUsername))
	assert.Equal(t, "ig-1", ig.Params.Get(vcard4.ParamPropID))
	disc := socialFieldByService(t, single.Card, "Discord")
	assert.Equal(t, "bob#1234", disc.Value)
	assert.Equal(t, "text", disc.Params.Get(vcard4.ParamValue))
	assert.Equal(t, "disc-1", disc.Params.Get(vcard4.ParamPropID))

	collection := "/carddav/addressbooks/tester/contacts"
	objs, err := backend.ListAddressObjects(ctx, collection, &webdavcarddav.AddressDataRequest{AllProp: true})
	require.NoError(t, err)
	require.Len(t, objs, 1)
	listIG := socialFieldByService(t, objs[0].Card, "Instagram")
	assert.Equal(t, "https://instagram.com/alice", listIG.Value, "listing/REPORT path must synthesize the same URL")
	require.Len(t, objs[0].Card[vcard4.PropSocialprofile], 2)

	// Input row is still untouched in storage until the client writes it back.
	var stored models.Contact
	require.NoError(t, backend.db.First(&stored, contact.ID).Error)
	require.Len(t, stored.Card.SocialProfiles, 2)
	for _, os := range stored.Card.SocialProfiles {
		if os.Service == "Instagram" {
			assert.Equal(t, "alice", os.User)
			assert.Empty(t, os.URI)
		}
	}
}

func TestCardDAVContactToAddressObjectFallsBackToContextUserForLinkTypes(t *testing.T) {
	backend, db := newTestBackend(t)
	ctx := ContextWithUser(context.Background(), 1, "tester", db, backend.photoDir, "text/vcard;version=4.0")
	contact := &models.Contact{
		UserID:   0,
		VCardUID: "zero-user-id",
		Card: contactmodel.Card{
			UID:            "zero-user-id",
			Name:           &contactmodel.Name{Full: "Zero User"},
			SocialProfiles: []contactmodel.OnlineService{{ID: "ig-1", Service: "Instagram", User: "alice"}},
		},
	}
	obj := backend.contactToAddressObject(ctx, contact, nil)
	require.NotNil(t, obj)
	ig := socialFieldByService(t, obj.Card, "Instagram")
	assert.Equal(t, "https://instagram.com/alice", ig.Value)
}

func TestCardDAVGetServesSchemelessOnlineServiceURLAndKeepsStoredRow(t *testing.T) {
	db := dbtest.New(t)
	photoDir := t.TempDir()
	backend := NewBackend(db, photoDir)
	const uid = "online-services-schemeless"
	contact := models.Contact{UserID: 1, VCardUID: uid}
	rec := &contactmodel.Record{
		UID: uid,
		Card: contactmodel.Card{
			UID:  uid,
			Name: &contactmodel.Name{Full: "Ada Schemeless"},
			SocialProfiles: []contactmodel.OnlineService{
				{ID: "li-1", Service: "LinkedIn", URI: "linkedin.com/in/alice"},
			},
		},
	}
	models.ApplyRecordToContact(&contact, rec, "")
	require.NoError(t, db.Create(&contact).Error)
	ctx := ContextWithUser(context.Background(), contact.UserID, "tester", db, photoDir, "text/vcard;version=4.0")
	path := "/carddav/addressbooks/tester/contacts/" + uid + ".vcf"

	obj, err := backend.GetAddressObject(ctx, path, nil)
	require.NoError(t, err)
	require.NotNil(t, obj)
	li := socialFieldByService(t, obj.Card, "LinkedIn")
	assert.Equal(t, "https://linkedin.com/in/alice", li.Value)

	var stored models.Contact
	require.NoError(t, backend.db.First(&stored, contact.ID).Error)
	require.Len(t, stored.Card.SocialProfiles, 1)
	assert.Equal(t, "linkedin.com/in/alice", stored.Card.SocialProfiles[0].URI, "fetch must not rewrite the stored row")
	assert.Empty(t, stored.Card.SocialProfiles[0].User)
}

func TestCardDAVPutOfServedCardStoresSynthesizedURLWithoutDuplicatingRows(t *testing.T) {
	backend, contact, ctx, path := seedCardDAVOnlineServiceContact(t)

	served, err := backend.GetAddressObject(ctx, path, nil)
	require.NoError(t, err)

	_, err = backend.PutAddressObject(ctx, path, served.Card, nil)
	require.NoError(t, err)

	var stored models.Contact
	require.NoError(t, backend.db.First(&stored, contact.ID).Error)
	require.Len(t, stored.Card.SocialProfiles, 2, "PROP-ID identity must keep the row count stable")
	byID := map[string]contactmodel.OnlineService{}
	for _, os := range stored.Card.SocialProfiles {
		byID[os.ID] = os
	}
	ig, ok := byID["ig-1"]
	require.True(t, ok, "Instagram row identity preserved: %+v", stored.Card.SocialProfiles)
	assert.Equal(t, "alice", ig.User)
	assert.Equal(t, "https://instagram.com/alice", ig.URI)
	disc, ok := byID["disc-1"]
	require.True(t, ok, "Discord row identity preserved: %+v", stored.Card.SocialProfiles)
	assert.Equal(t, "bob#1234", disc.User)
	assert.Empty(t, disc.URI)
}

// A scheme-less address is served as https://, so the first echo writes that URL
// back (issue #3904). It must converge there: a second echo changes nothing.
func TestCardDAVEchoOfSchemelessURLWritesOnceThenIsStable(t *testing.T) {
	db := dbtest.New(t)
	photoDir := t.TempDir()
	backend := NewBackend(db, photoDir)
	const uid = "online-services-echo"
	contact := models.Contact{UserID: 1, VCardUID: uid}
	rec := &contactmodel.Record{
		UID: uid,
		Card: contactmodel.Card{
			UID:            uid,
			SocialProfiles: []contactmodel.OnlineService{{ID: "svc-1", URI: "0.AA/0"}},
		},
	}
	models.ApplyRecordToContact(&contact, rec, "")
	require.NoError(t, db.Create(&contact).Error)
	ctx := ContextWithUser(context.Background(), contact.UserID, "tester", db, photoDir, "text/vcard;version=4.0")
	path := "/carddav/addressbooks/tester/contacts/" + uid + ".vcf"

	echo := func() models.Contact {
		served, err := backend.GetAddressObject(ctx, path, nil)
		require.NoError(t, err)
		_, err = backend.PutAddressObject(ctx, path, served.Card, nil)
		require.NoError(t, err)
		var stored models.Contact
		require.NoError(t, db.First(&stored, contact.ID).Error)
		return stored
	}

	first := echo()
	require.Len(t, first.Card.SocialProfiles, 1)
	assert.Equal(t, "https://0.AA/0", first.Card.SocialProfiles[0].URI)

	second := echo()
	assert.Equal(t, first.Revision, second.Revision)
	assert.Equal(t, first.ETag, second.ETag)
	assert.Equal(t, first.Card, second.Card)
}
