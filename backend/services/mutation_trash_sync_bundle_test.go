package services

// Edges of Trash, CardDAV sync reconcile and account-bundle import, written to
// raise their mutation floors (issue #4596).

import (
	"context"
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func trashWorld(t *testing.T) (*sessionWorld, models.Contact) {
	t.Helper()
	w := newSessionWorld(t)
	c := models.Contact{UserID: w.user.ID, Firstname: "Binned"}
	require.NoError(t, w.db.Create(&c).Error)
	return w, c
}

func TestTrashLookups_MissingRowsAreNotLive(t *testing.T) {
	db := dbtest.New(t)
	ok, err := contactLiveByUID(db, 1, "nobody")
	require.NoError(t, err)
	assert.False(t, ok)
	ok, err = liveRowExists(db, "contacts", 1, "id", 99)
	require.NoError(t, err)
	assert.False(t, ok)
	taken, err := uidHeldByAnotherContact(db, 1, models.Contact{VCardUID: "nobody"})
	require.NoError(t, err)
	assert.False(t, taken)
}

func TestCaptureContactDeletion_NothingAttachedCapturesNoSoftRows(t *testing.T) {
	w, c := trashWorld(t)
	payload, err := captureContactDeletion(w.db, c, w.user.ID)
	require.NoError(t, err)
	assert.Empty(t, payload.Soft)
}

func TestPurgeContact_RecordsThePurge(t *testing.T) {
	w, c := trashWorld(t)
	require.NoError(t, DeleteContact(w.db, c, w.user.ID, time.Date(2026, 11, 7, 12, 0, 0, 0, time.UTC)))
	_, err := PurgeContact(w.db, w.user.ID, c.ID)
	require.NoError(t, err)

	var n int64
	require.NoError(t, w.db.Model(&models.AuditEvent{}).
		Where("entity_id = ? AND operation = ?", c.VCardUID, models.AuditOpPurge).Count(&n).Error)
	assert.EqualValues(t, 1, n)
}

// A snapshot left behind for a contact that is not in the Trash is dropped, and
// the rest of the Trash is still emptied.
func TestEmptyTrash_SkipsAStaleSnapshotAndCarriesOn(t *testing.T) {
	w, live := trashWorld(t)
	binned := models.Contact{UserID: w.user.ID, Firstname: "Gone"}
	require.NoError(t, w.db.Create(&binned).Error)
	require.NoError(t, w.db.Create(&models.ContactDeletionSnapshot{UserID: w.user.ID, ContactID: live.ID, Payload: "{}"}).Error)
	require.NoError(t, DeleteContact(w.db, binned, w.user.ID, time.Date(2026, 11, 7, 12, 0, 0, 0, time.UTC)))

	_, n, err := EmptyTrash(w.db, w.user.ID)
	require.NoError(t, err)
	assert.Equal(t, 1, n)
	var left int64
	require.NoError(t, w.db.Model(&models.ContactDeletionSnapshot{}).Where("user_id = ?", w.user.ID).Count(&left).Error)
	assert.Zero(t, left)
}

func TestStepKeyedByUID(t *testing.T) {
	byUID := CascadeStep{Match: func(target ContactCascadeTarget) (string, []any) { return "uid = ?", []any{target.VCardUID} }}
	byID := CascadeStep{Match: func(target ContactCascadeTarget) (string, []any) { return "id = ?", []any{target.ID} }}
	assert.True(t, stepKeyedByUID(byUID))
	assert.False(t, stepKeyedByUID(byID))
}

func TestStatusCode_NeedsOnlyTwoFields(t *testing.T) {
	assert.Equal(t, 200, statusCode("HTTP/1.1 200"))
	assert.Equal(t, 0, statusCode("HTTP/1.1"))
}

func TestSyncCollectionPage_ClassifiesResponses(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusMultiStatus)
		_, _ = w.Write([]byte(`<?xml version="1.0"?><D:multistatus xmlns:D="DAV:">
<D:response><D:href>/book</D:href><D:propstat><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
<D:response><D:href>/book/changed.vcf</D:href><D:propstat><D:status>HTTP/1.1 404 Not Found</D:status></D:propstat><D:propstat><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
<D:response><D:href>/book/gone.vcf</D:href><D:status>HTTP/1.1 404 Not Found</D:status></D:response>
<D:response><D:href>/book/dead.vcf</D:href><D:status>HTTP/1.1 410 Gone</D:status><D:propstat><D:status>HTTP/1.1 200 OK</D:status></D:propstat></D:response>
<D:sync-token>next</D:sync-token></D:multistatus>`))
	}))
	defer server.Close()
	book, err := url.Parse(server.URL + "/book/")
	require.NoError(t, err)

	page, err := (&ContactSyncService{}).syncCollectionPage(context.Background(), server.Client(), book, "")
	require.NoError(t, err)
	assert.Equal(t, "next", page.SyncToken)
	require.Len(t, page.changed, 1, "the collection itself is not a changed card")
	assert.Equal(t, "/book/changed.vcf", page.changed[0].Path)
	assert.Equal(t, []string{"/book/gone.vcf", "/book/dead.vcf"}, page.deleted, "a response status beats its propstats")
}

func TestStripBundleProjectedEchoes(t *testing.T) {
	// A missing half is left alone rather than dereferenced.
	stripBundleProjectedEchoes(bundleProjectedEchoIndex{tagNames: map[string]map[string]bool{"u": {"x": true}}}, "u",
		nil, &contactmodel.Passthrough{}, nil)
	stripBundleProjectedEchoes(bundleProjectedEchoIndex{}, "u", &contactmodel.Card{}, nil, nil)

	// A contact with no projections is not rewritten.
	card, passthrough := contactmodel.Card{}, contactmodel.Passthrough{}
	stripBundleProjectedEchoes(indexBundleProjectedEchoes(nil), "u", &card, &passthrough, nil)
	assert.Nil(t, card.Keywords)
	assert.Nil(t, card.RelatedTo)
	assert.Nil(t, card.PersonalInfo)
	assert.Nil(t, passthrough.VCard)
}

func TestIndexBundleProjectedEchoes_OnlyLikedHobbies(t *testing.T) {
	bundle := &models.AccountBundle{}
	bundle.Plan.Preferences = []models.AccountBundlePreference{
		{EntityID: "u", Category: models.PreferenceCategoryHobby, Key: "like", Value: "Chess"},
		{EntityID: "u", Category: models.PreferenceCategoryHobby, Key: models.PreferenceKeyDislike, Value: "Golf"},
		{EntityID: "u", Category: models.PreferenceCategoryFood, Key: "like", Value: "Olives"},
		{EntityID: "u", Category: models.PreferenceCategoryHobby, Key: "like", Value: ""},
	}
	assert.Equal(t, map[string]bool{"Chess": true}, indexBundleProjectedEchoes(bundle).hobbyValues["u"])
}
