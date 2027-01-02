package services

// Edges of the sensitivity-filter query scope, written to kill the remaining
// survivors in the sensitivity-filter mutation scope (issue #4653).

import (
	"context"
	"encoding/base64"
	"net/http"
	"net/http/httptest"
	"testing"

	"mycorrhizal/models"

	"github.com/emersion/go-webdav/carddav"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestPhoneFTSMatch_WithoutAKeyKeepsOnlyTheDigitsTerm(t *testing.T) {
	assert.Equal(t, `"12"*`, phoneFTSMatch("12", ""))
}

func TestClampSearchLimit_OneIsAllowed(t *testing.T) {
	assert.Equal(t, 1, clampSearchLimit(1))
}

func TestSearchPageScoped_OneRuneTermReturnsNoContacts(t *testing.T) {
	db := newSearchDB(t)
	u := models.User{Username: "scoped-one-rune", Password: "password123!A", Email: "one-rune@example.com"}
	require.NoError(t, db.Create(&u).Error)
	require.NoError(t, db.Create(&models.Contact{UserID: u.ID, Firstname: "Xavier"}).Error)

	res, err := SearchPageScoped(db, u.ID, "x", 10, 0, nil, true)
	require.NoError(t, err)
	assert.Empty(t, res.Contacts)
}

func TestSearchPageScoped_FieldOnlyFillRespectsTheRemainingPageSize(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-mix-page")
	def := cfDef(t, db, u.ID, "contact", "k", "string", "normal", models.FieldConstraints{})
	cfContact(t, db, u.ID, "Mixword") // one name hit
	for _, name := range []string{"Aa", "Bb", "Cc"} {
		c := cfContact(t, db, u.ID, name)
		cfVal(t, db, def, c.VCardUID, `"mixword"`)
	}

	res, err := SearchPageScoped(db, u.ID, "mixword", 2, 0, nil, true)
	require.NoError(t, err)
	assert.Len(t, res.Contacts, 2, "one name hit leaves room for only one field-only hit")
}

func TestSyncSubscription_AppliesBasicAuthWhenEitherCredentialIsSet(t *testing.T) {
	basic := func(user, pass string) string {
		return "Basic " + base64.StdEncoding.EncodeToString([]byte(user+":"+pass))
	}
	for _, tc := range []struct {
		name, username, password, want string
	}{
		{"neither", "", "", ""},
		{"username only", "alice", "", basic("alice", "")},
		{"password only", "", "secret", basic("", "secret")},
		{"both", "alice", "secret", basic("alice", "secret")},
	} {
		t.Run(tc.name, func(t *testing.T) {
			var gotAuth string
			var seen bool
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				seen = true
				gotAuth = r.Header.Get("Authorization")
				w.WriteHeader(http.StatusUnauthorized)
			}))
			defer server.Close()

			db := setupContactSyncTestDB(t)
			cfg := contactSyncTestConfig()
			user := createContactSyncTestUser(t, db)
			sub := newContactTestSubscription(t, db, cfg, user.ID, server.URL+"/addressbooks/test/", tc.username, tc.password)

			_, _, err := NewContactSyncService(false).syncSubscription(context.Background(), db, cfg, sub)
			require.ErrorIs(t, err, ErrContactSyncUnauthorized)
			require.True(t, seen, "the sync must send a request")
			assert.Equal(t, tc.want, gotAuth)
		})
	}
}

func TestReconcileContactSync_StaleLinkDropContinuesToRemainingDeletes(t *testing.T) {
	db := setupContactSyncTestDB(t)
	cfg := contactSyncTestConfig()
	user := createContactSyncTestUser(t, db)
	sub := newContactTestSubscription(t, db, cfg, user.ID, "https://example.com/addressbooks/test/", "", "")

	staleHref := "/addressbooks/test/stale.vcf"
	liveHref := "/addressbooks/test/live.vcf"
	staleObj := carddav.AddressObject{Path: staleHref, ETag: `"e1"`, Card: testCard(t, "stale-uid", "Stale", "One", "stale@example.com")}
	liveObj := carddav.AddressObject{Path: liveHref, ETag: `"e2"`, Card: testCard(t, "live-uid", "Live", "Two", "live@example.com")}
	_, err := reconcileContactSync(db, sub, []carddav.AddressObject{staleObj, liveObj}, nil, false, "")
	require.NoError(t, err)

	var staleLink models.ContactSyncLink
	require.NoError(t, db.Where("subscription_id = ? AND href = ?", sub.ID, staleHref).First(&staleLink).Error)
	require.NoError(t, db.Unscoped().Delete(&models.Contact{}, staleLink.ContactID).Error)

	var liveLink models.ContactSyncLink
	require.NoError(t, db.Where("subscription_id = ? AND href = ?", sub.ID, liveHref).First(&liveLink).Error)

	stats, err := reconcileContactSync(db, sub, nil, []string{staleHref, liveHref}, false, "")
	require.NoError(t, err)
	assert.Equal(t, ContactSyncStats{Archived: 1}, stats, "dropping a stale link must not stop later deletions")

	var liveContact models.Contact
	require.NoError(t, db.First(&liveContact, liveLink.ContactID).Error)
	assert.True(t, liveContact.Archived)
	var remaining int64
	require.NoError(t, db.Model(&models.ContactSyncLink{}).Where("subscription_id = ?", sub.ID).Count(&remaining).Error)
	assert.Zero(t, remaining)
}

func TestGenerateGraphSuggestions_ResultIsSortedBySourceTargetAndType(t *testing.T) {
	db := setupHouseholdServiceTestDB(t)
	user := createHouseholdTestUser(t, db)
	mk := func(uid, name string) models.Contact {
		c := models.Contact{UserID: user.ID, Firstname: name, VCardUID: uid}
		require.NoError(t, db.Create(&c).Error)
		return c
	}
	a, b, d := mk("aaa", "A"), mk("bbb", "B"), mk("ddd", "D")
	z, c := mk("zzz", "Z"), mk("ccc", "C")
	y, x2, w := mk("yyy", "Y"), mk("xxx", "X2"), mk("www", "W")

	// a sibling_of b via y.
	confirmEdge(t, db, user.ID, a.VCardUID, y.VCardUID, "sibling_of")
	confirmEdge(t, db, user.ID, y.VCardUID, b.VCardUID, "sibling_of")
	// a parent_of d via x2.
	confirmEdge(t, db, user.ID, a.VCardUID, x2.VCardUID, "parent_of")
	confirmEdge(t, db, user.ID, x2.VCardUID, d.VCardUID, "sibling_of")
	// z parent_of c via w.
	confirmEdge(t, db, user.ID, z.VCardUID, w.VCardUID, "parent_of")
	confirmEdge(t, db, user.ID, w.VCardUID, c.VCardUID, "sibling_of")

	created, err := GenerateGraphSuggestions(db, user.ID)
	require.NoError(t, err)
	require.Len(t, created, 3)
	assert.Equal(t, "aaa", created[0].SourceID)
	assert.Equal(t, "bbb", created[0].TargetID)
	assert.Equal(t, "sibling_of", created[0].Type)
	assert.Equal(t, "aaa", created[1].SourceID)
	assert.Equal(t, "ddd", created[1].TargetID)
	assert.Equal(t, "parent_of", created[1].Type)
	assert.Equal(t, "zzz", created[2].SourceID)
	assert.Equal(t, "ccc", created[2].TargetID)
}
