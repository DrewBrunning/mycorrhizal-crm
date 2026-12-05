package carddav

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestHandlerRejectsForeignPrincipalPaths pins issue #3280: the principal
// segment of a CardDAV URL must match the authenticated principal for every
// method. Before the fix, go-webdav's Put/Delete dispatched straight to the
// backend, which resolved the target from the authenticated identity and
// ignored the path's principal, so a foreign PUT/DELETE answered 201/204 and
// silently wrote to the caller's own address book.
//
// The test is end-to-end through the Gin handler (the DAV wire contract), and
// uses two users who own a card with the *same* UID: if path validation were
// only a data-scope filter, a foreign GET would still serve the caller's
// same-UID card, so the 404 assertion proves the path principal itself is
// checked.
func TestHandlerRejectsForeignPrincipalPaths(t *testing.T) {
	gin.SetMode(gin.TestMode)

	db := dbtest.New(t)
	require.NoError(t, db.Create(&models.User{
		Username: "alice", Password: "password123!A", Email: "alice@example.com",
	}).Error)
	require.NoError(t, db.Create(&models.User{
		Username: "bob", Password: "password123!A", Email: "bob@example.com",
	}).Error)

	handler := NewHandler(db, t.TempDir())
	h := handler.GinHandler()

	ctxA := ContextWithUser(context.Background(), 1, "alice", db, handler.photoDir, "")
	ctxB := ContextWithUser(context.Background(), 2, "bob", db, handler.photoDir, "")

	cardPath := func(username, uid string) string {
		return "/carddav/addressbooks/" + username + "/contacts/" + uid + ".vcf"
	}

	const sharedUID = "shared-uid"
	_, err := handler.backend.PutAddressObject(ctxA, cardPath("alice", sharedUID),
		mustParseVCard(t, simpleVCard4(sharedUID, "Alice Card")), nil)
	require.NoError(t, err)
	_, err = handler.backend.PutAddressObject(ctxB, cardPath("bob", sharedUID),
		mustParseVCard(t, simpleVCard4(sharedUID, "Bob Card")), nil)
	require.NoError(t, err)

	do := func(method, urlPath, body string, userID uint, username string) *httptest.ResponseRecorder {
		t.Helper()
		w := httptest.NewRecorder()
		var req *http.Request
		if body == "" {
			req, _ = http.NewRequest(method, urlPath, nil)
		} else {
			req, _ = http.NewRequest(method, urlPath, strings.NewReader(body))
		}
		if method == http.MethodPut {
			req.Header.Set("Content-Type", "text/vcard")
		}
		if method == "PROPFIND" || method == "REPORT" {
			req.Header.Set("Content-Type", "application/xml")
			req.Header.Set("Depth", "1")
		}

		c, _ := gin.CreateTestContext(w)
		c.Request = req
		c.Set("userID", userID)
		c.Set("username", username)
		h(c)
		// Gin's responseWriter defers an empty response's status until the
		// engine flushes it; this test calls the handler directly, so flush
		// explicitly or 201/204 would read back as the recorder's default 200.
		c.Writer.WriteHeaderNow()
		return w
	}

	// unwrittenUID is the UID carried by the foreign PUT body: it must not
	// appear in either user's address book afterwards.
	const unwrittenUID = "foreign-write-uid"

	t.Run("PUT to another principal is rejected and writes nothing", func(t *testing.T) {
		w := do(http.MethodPut, cardPath("alice", unwrittenUID),
			simpleVCard4(unwrittenUID, "Foreign Write"), 2, "bob")

		assert.Contains(t, []int{http.StatusForbidden, http.StatusNotFound}, w.Code,
			"a PUT naming another principal must be rejected, got %d: %s", w.Code, w.Body.String())

		var rows int64
		require.NoError(t, db.Unscoped().Model(&models.Contact{}).
			Where("vcard_uid = ?", unwrittenUID).Count(&rows).Error)
		assert.Zero(t, rows, "a rejected foreign PUT must not create a contact for any user")
	})

	t.Run("PUT to the caller's own principal still succeeds", func(t *testing.T) {
		const ownUID = "own-write-uid"
		w := do(http.MethodPut, cardPath("bob", ownUID),
			simpleVCard4(ownUID, "Own Write"), 2, "bob")

		assert.Equal(t, http.StatusCreated, w.Code, "body: %s", w.Body.String())

		var stored models.Contact
		require.NoError(t, db.Where("user_id = ? AND vcard_uid = ?", uint(2), ownUID).
			First(&stored).Error, "the caller's own PUT must still persist")
	})

	t.Run("DELETE against another principal is rejected and deletes nothing", func(t *testing.T) {
		w := do(http.MethodDelete, cardPath("alice", sharedUID), "", 2, "bob")

		assert.Contains(t, []int{http.StatusForbidden, http.StatusNotFound}, w.Code,
			"a DELETE naming another principal must be rejected, got %d: %s", w.Code, w.Body.String())

		// Neither the foreign owner's card nor the caller's same-UID card may
		// have been touched: rejecting the path must happen before the UID
		// lookup that used to resolve Alice's path to Bob's own row.
		for userID, name := range map[uint]string{1: "alice", 2: "bob"} {
			var stored models.Contact
			require.NoError(t, db.Unscoped().
				Where("user_id = ? AND vcard_uid = ?", userID, sharedUID).
				First(&stored).Error, "%s's same-UID card must still exist", name)
			assert.False(t, stored.DeletedAt.Valid, "%s's card must not be soft-deleted", name)
		}
	})

	t.Run("GET against another principal's path is a 404, not the caller's same-UID card", func(t *testing.T) {
		w := do(http.MethodGet, cardPath("alice", sharedUID), "", 2, "bob")

		assert.Equal(t, http.StatusNotFound, w.Code,
			"a GET naming another principal must be a 404, got %d: %s", w.Code, w.Body.String())
		assert.NotContains(t, w.Body.String(), "Alice Card", "the foreign owner's card must never leak")
		assert.NotContains(t, w.Body.String(), "Bob Card",
			"the path principal is validated, so the caller's same-UID card must not be served under it")
	})

	t.Run("REPORT against another principal's collection is a 404", func(t *testing.T) {
		w := do("REPORT", "/carddav/addressbooks/alice/contacts/", `<?xml version="1.0" encoding="utf-8" ?>
<card:addressbook-query xmlns:d="DAV:" xmlns:card="urn:ietf:params:xml:ns:carddav">
  <d:prop><d:getetag/><card:address-data/></d:prop>
</card:addressbook-query>`, 2, "bob")

		assert.Equal(t, http.StatusNotFound, w.Code,
			"a REPORT naming another principal must be a 404, got %d: %s", w.Code, w.Body.String())
		assert.NotContains(t, w.Body.String(), "Alice Card")
		assert.NotContains(t, w.Body.String(), "shared-uid")
	})

	t.Run("PROPFIND on another principal's principal URL is a 404", func(t *testing.T) {
		w := do("PROPFIND", "/carddav/principals/alice/", `<?xml version="1.0" encoding="utf-8" ?>
<D:propfind xmlns:D="DAV:"><D:prop><D:current-user-principal/></D:prop></D:propfind>`, 2, "bob")

		assert.Equal(t, http.StatusNotFound, w.Code,
			"PROPFIND on a foreign principal URL must be a 404, got %d: %s", w.Code, w.Body.String())
		assert.NotContains(t, w.Body.String(), "/carddav/principals/alice/")
	})

	t.Run("DELETE against the caller's own principal still succeeds", func(t *testing.T) {
		w := do(http.MethodDelete, cardPath("bob", sharedUID), "", 2, "bob")

		assert.Equal(t, http.StatusNoContent, w.Code, "body: %s", w.Body.String())

		var own models.Contact
		require.NoError(t, db.Unscoped().
			Where("user_id = ? AND vcard_uid = ?", uint(2), sharedUID).
			First(&own).Error, "the caller's own card row must still exist (soft delete)")
		assert.True(t, own.DeletedAt.Valid, "the caller's own DELETE must still soft-delete the card")

		var foreign models.Contact
		require.NoError(t, db.Unscoped().
			Where("user_id = ? AND vcard_uid = ?", uint(1), sharedUID).
			First(&foreign).Error)
		assert.False(t, foreign.DeletedAt.Valid, "the foreign owner's card must be untouched")
	})
}

// TestBackend_RequiresOwnCollectionForEveryPathMethod covers the backend
// methods that never reach the wire-level handler in the test above: a foreign
// (or unknown) collection path must be a 404 for reads and writes alike.
func TestBackend_RequiresOwnCollectionForEveryPathMethod(t *testing.T) {
	b, db := newTestBackend(t)
	ctx := ContextWithUser(context.Background(), 2, "bob", db, b.photoDir, "")

	foreign := "/carddav/addressbooks/alice/contacts/"

	_, err := b.GetAddressObject(ctx, foreign+"x.vcf", nil)
	assert.Equal(t, http.StatusNotFound, httpStatusOf(t, err), "get")

	_, err = b.ListAddressObjects(ctx, foreign, nil)
	assert.Equal(t, http.StatusNotFound, httpStatusOf(t, err), "list")

	_, err = b.QueryAddressObjects(ctx, foreign, nil)
	assert.Equal(t, http.StatusNotFound, httpStatusOf(t, err), "query")

	_, err = b.PutAddressObject(ctx, foreign+"x.vcf", mustParseVCard(t, simpleVCard4("x", "X")), nil)
	assert.Equal(t, http.StatusNotFound, httpStatusOf(t, err), "put")

	err = b.DeleteAddressObject(ctx, foreign+"x.vcf")
	assert.Equal(t, http.StatusNotFound, httpStatusOf(t, err), "delete")

	// A path under the caller's own principal but outside the single contacts
	// collection is equally unresolvable (no cross-collection references).
	_, err = b.GetAddressObject(ctx, "/carddav/addressbooks/bob/other/x.vcf", nil)
	assert.Equal(t, http.StatusNotFound, httpStatusOf(t, err), "get from another own collection")

	// A path nested below the card level is not a collection member.
	_, err = b.GetAddressObject(ctx, "/carddav/addressbooks/bob/contacts/nested/x.vcf", nil)
	assert.Equal(t, http.StatusBadRequest, httpStatusOf(t, err), "nested path")

	// The helpers are also the last line of defence when a context carries a
	// user id but no username (the methods normally reject that earlier).
	noUsername := context.WithValue(context.Background(), userIDKey, uint(2))
	_, err = b.addressBookPrefix(noUsername)
	assert.Equal(t, http.StatusUnauthorized, httpStatusOf(t, err), "prefix without username")
	_, err = b.requireOwnContactPath(noUsername, "/carddav/addressbooks/bob/contacts/x.vcf")
	assert.Equal(t, http.StatusUnauthorized, httpStatusOf(t, err), "path without username")
	err = b.requireOwnContactCollection(noUsername, "/carddav/addressbooks/bob/contacts/")
	assert.Equal(t, http.StatusUnauthorized, httpStatusOf(t, err), "collection without username")
}
