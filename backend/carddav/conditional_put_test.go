package carddav

import (
	"bytes"
	"context"
	"errors"
	"net/http"
	"net/http/httptest"
	"reflect"
	"testing"

	"mycorrhizal/models"

	"github.com/emersion/go-webdav"
	webdavcarddav "github.com/emersion/go-webdav/carddav"
	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/require"
)

// Issue #3446: If-None-Match was ignored and If-Match on a missing/trashed
// resource created a new live row. RFC 7232 §3.1/§3.2.

func putStatus(t *testing.T, err error) int {
	t.Helper()
	require.Error(t, err)
	// go-webdav's HTTPError lives in an internal package; read its Code field.
	for e := err; e != nil; e = errors.Unwrap(e) {
		v := reflect.Indirect(reflect.ValueOf(e))
		if v.Kind() == reflect.Struct {
			if f := v.FieldByName("Code"); f.IsValid() && f.Kind() == reflect.Int {
				return int(f.Int())
			}
		}
	}
	t.Fatalf("error carries no HTTP status code: %v", err)
	return 0
}

func TestPutAddressObject_IfNoneMatchStarOnExistingIs412(t *testing.T) {
	backend, db := newTestBackend(t)
	ctx := ContextWithUser(context.Background(), 1, "tester", db, backend.photoDir, "")
	const uid = "inm-existing"
	path := "/carddav/addressbooks/tester/contacts/" + uid + ".vcf"
	_, err := backend.PutAddressObject(ctx, path, mustParseVCard(t, simpleVCard4(uid, "Alice")), nil)
	require.NoError(t, err)
	var before models.Contact
	require.NoError(t, db.Where("user_id = ? AND vcard_uid = ?", uint(1), uid).First(&before).Error)

	_, err = backend.PutAddressObject(ctx, path, mustParseVCard(t, simpleVCard4(uid, "Overwritten")),
		&webdavcarddav.PutAddressObjectOptions{IfNoneMatch: webdav.ConditionalMatch("*")})
	require.Equal(t, http.StatusPreconditionFailed, putStatus(t, err))

	var after models.Contact
	require.NoError(t, db.Where("user_id = ? AND vcard_uid = ?", uint(1), uid).First(&after).Error)
	require.Equal(t, before.Revision, after.Revision, "a rejected create-only PUT must not write")
	require.Equal(t, before.ETag, after.ETag)

	// A genuine create with If-None-Match: * still succeeds.
	_, err = backend.PutAddressObject(ctx, "/carddav/addressbooks/tester/contacts/inm-new.vcf",
		mustParseVCard(t, simpleVCard4("inm-new", "Bob")),
		&webdavcarddav.PutAddressObjectOptions{IfNoneMatch: webdav.ConditionalMatch("*")})
	require.NoError(t, err)
}

func TestPutAddressObject_IfMatchOnTrashedIs412NoResurrection(t *testing.T) {
	backend, db := newTestBackend(t)
	ctx := ContextWithUser(context.Background(), 1, "tester", db, backend.photoDir, "")
	const uid = "im-trashed"
	path := "/carddav/addressbooks/tester/contacts/" + uid + ".vcf"
	_, err := backend.PutAddressObject(ctx, path, mustParseVCard(t, simpleVCard4(uid, "Alice")), nil)
	require.NoError(t, err)
	var c models.Contact
	require.NoError(t, db.Where("user_id = ? AND vcard_uid = ?", uint(1), uid).First(&c).Error)
	etag := c.ETag
	require.NoError(t, db.Delete(&c).Error) // soft delete = Trash

	_, err = backend.PutAddressObject(ctx, path, mustParseVCard(t, simpleVCard4(uid, "Resurrected")),
		&webdavcarddav.PutAddressObjectOptions{IfMatch: webdav.ConditionalMatch(`"` + etag + `"`)})
	require.Equal(t, http.StatusPreconditionFailed, putStatus(t, err))

	var live int64
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ? AND vcard_uid = ?", uint(1), uid).Count(&live).Error)
	require.Zero(t, live, "If-Match on a trashed contact must not create a live row")
}

func TestPutAddressObject_IfMatchOnNeverExistingIs412(t *testing.T) {
	backend, db := newTestBackend(t)
	ctx := ContextWithUser(context.Background(), 1, "tester", db, backend.photoDir, "")
	const uid = "im-missing"
	_, err := backend.PutAddressObject(ctx, "/carddav/addressbooks/tester/contacts/"+uid+".vcf",
		mustParseVCard(t, simpleVCard4(uid, "Ghost")),
		&webdavcarddav.PutAddressObjectOptions{IfMatch: webdav.ConditionalMatch(`"e-1-1"`)})
	require.Equal(t, http.StatusPreconditionFailed, putStatus(t, err))
	var n int64
	require.NoError(t, db.Model(&models.Contact{}).Where("vcard_uid = ?", uid).Count(&n).Error)
	require.Zero(t, n)
}

func TestHandlerPut_ConditionalHeaders412(t *testing.T) {
	gin.SetMode(gin.TestMode)
	backend, db := newTestBackend(t)
	handler := NewHandler(db, backend.photoDir)
	ctx := ContextWithUser(context.Background(), 1, "alice", db, handler.photoDir, "")
	_, err := handler.backend.PutAddressObject(ctx, "/carddav/addressbooks/alice/contacts/h-existing.vcf",
		mustParseVCard(t, simpleVCard4("h-existing", "Existing")), nil)
	require.NoError(t, err)
	h := handler.GinHandler()

	put := func(uid, header, value string) int {
		w := httptest.NewRecorder()
		c, _ := gin.CreateTestContext(w)
		body := bytes.NewBufferString(simpleVCard4(uid, "X"))
		c.Request, _ = http.NewRequest(http.MethodPut, "/carddav/addressbooks/alice/contacts/"+uid+".vcf", body)
		c.Request.Header.Set("Content-Type", "text/vcard")
		c.Request.Header.Set(header, value)
		c.Set("userID", uint(1))
		c.Set("username", "alice")
		h(c)
		return w.Code
	}
	require.Equal(t, http.StatusPreconditionFailed, put("h-existing", "If-None-Match", "*"))
	require.Equal(t, http.StatusPreconditionFailed, put("h-missing", "If-Match", `"e-9-9"`))
	// A genuine create with If-None-Match: * is accepted (the status line for a
	// create vs replace is #3438's concern, so only require success here).
	require.Less(t, put("h-fresh", "If-None-Match", "*"), 300)
}
