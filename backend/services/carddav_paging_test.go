package services

// CardDAV sync paging (issue #3465 item 2). The fake's default sync-collection
// response is the whole delta; real servers may cap a response and return 507
// plus an intermediate sync-token. This drives the real SyncSubscription path
// against a fake that deliberately refuses to return more than 10 changes at
// once, proving the client resumes from the intermediate token instead of
// silently treating one page as the whole address book (or falling back to an
// addressbook-query full refetch, which would also work but defeat the point).

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"net/url"
	"testing"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestCardDAVLifecycle_PagedSyncCollection(t *testing.T) {
	db := dbtest.New(t)
	cfg := contactSyncTestConfig()
	user := createContactSyncTestUser(t, db)

	fake := newFakeCardDAVServer(t, "/addressbooks/test/contacts/")
	defer fake.Close()
	fake.pageSize = 10

	const cardCount = 25
	for i := 0; i < cardCount; i++ {
		uid := fmt.Sprintf("paged-uid-%02d", i)
		fake.seedCard("/addressbooks/test/contacts/"+uid+".vcf",
			lifecycleCard(t, uid, "Paged", fmt.Sprintf("Person%02d", i), uid+"@example.com"))
	}

	sub := newFakeSubscription(t, db, cfg, user.ID, fake.bookURL())
	service := NewContactSyncService(false)

	created := 0
	runs := 0
	for runs < 3 && created < cardCount {
		runs++
		stats, err := service.SyncSubscription(context.Background(), db, cfg, sub)
		require.NoError(t, err, "paged sync run %d", runs)
		created += stats.Created
		require.NoError(t, db.First(sub, sub.ID).Error)
	}

	assert.Equal(t, cardCount, created, "every page must be consumed within three runs")
	assert.LessOrEqual(t, runs, 3, "25 cards at pageSize 10 must take at most three sync runs")
	require.Equal(t, int64(cardCount), countContactRows(t, db, user.ID))

	fake.mu.Lock()
	defer fake.mu.Unlock()
	assert.Zero(t, fake.counts.Query,
		"a 507 page with an intermediate sync-token must resume with sync-collection, not fall back to addressbook-query")
	assert.Equal(t, runs, fake.counts.SyncCollection, "each run asks for exactly one sync-collection page")

	// Reload the subscription's token: the final page's token is the server's
	// current token, not the intermediate one from an earlier page.
	assert.Equal(t, fake.currentToken(), sub.SyncToken)

	var links int64
	require.NoError(t, db.Model(&models.ContactSyncLink{}).Where("subscription_id = ?", sub.ID).Count(&links).Error)
	assert.Equal(t, int64(cardCount), links, "each card must have exactly one sync link, with no duplicates across pages")
}

// TestCardDAVSyncCollectionPage_DefensiveBranches drives the malformed/
// non-2xx shapes of a sync-collection multistatus that a real server can
// produce, so the parser degrades to the existing full-refetch fallback rather
// than misreading a page. The happy path (including the 507 marker) is the
// paging test above.
func TestCardDAVSyncCollectionPage_DefensiveBranches(t *testing.T) {
	collectionPath := "/addressbooks/test/contacts/"
	handler := func(body string) http.HandlerFunc {
		return func(w http.ResponseWriter, r *http.Request) {
			w.Header().Set("Content-Type", "application/xml; charset=utf-8")
			w.WriteHeader(http.StatusMultiStatus)
			_, _ = w.Write([]byte(body))
		}
	}
	multistatus := func(responses string) string {
		return `<?xml version="1.0" encoding="utf-8"?>` +
			`<d:multistatus xmlns:d="DAV:">` + responses + `</d:multistatus>`
	}

	t.Run("malformed XML", func(t *testing.T) {
		server := httptest.NewServer(handler(`<not-xml`))
		defer server.Close()
		u, err := url.Parse(server.URL + collectionPath)
		require.NoError(t, err)
		service := NewContactSyncService(false)
		_, err = service.syncCollectionPage(context.Background(), server.Client(), u, "")
		require.Error(t, err, "a body that is not a multistatus must be an error, not an empty delta")
	})

	t.Run("skips href-less and collection responses, then surfaces a failing object", func(t *testing.T) {
		body := multistatus(
			`<d:response><d:status>HTTP/1.1 200 OK</d:status></d:response>` +
				`<d:response><d:href>` + collectionPath + `</d:href><d:propstat><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>` +
				`<d:response><d:href>/addressbooks/test/contacts/not-a-status.vcf</d:href><d:status>HTTP/1.1 nope</d:status><d:propstat><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>` +
				`<d:response><d:href>/addressbooks/test/contacts/boom.vcf</d:href><d:status>HTTP/1.1 500 Oops</d:status></d:response>`)
		server := httptest.NewServer(handler(body))
		defer server.Close()
		u, err := url.Parse(server.URL + collectionPath)
		require.NoError(t, err)
		service := NewContactSyncService(false)
		_, err = service.syncCollectionPage(context.Background(), server.Client(), u, "")
		require.Error(t, err, "a per-object 5xx status must fail the page")
	})

	t.Run("unbuildable request URL", func(t *testing.T) {
		service := NewContactSyncService(false)
		_, err := service.syncCollectionPage(context.Background(), http.DefaultClient,
			&url.URL{Scheme: "http", Host: "[::1"}, "")
		require.Error(t, err, "an invalid URL must be reported, not panicked on")
	})
}
