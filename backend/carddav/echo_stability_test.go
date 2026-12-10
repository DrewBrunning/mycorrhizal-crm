package carddav

// Echo stability through our own CardDAV server (issue #3465 item 1).
//
// A CardDAV client's normal write loop is GET -> edit -> PUT the whole card
// back. When it does that without changing anything, the server must treat the
// PUT as an echo: the persisted Record must stay semantically identical, no
// unknown/client-echoed properties may accumulate in Passthrough, and the ETag
// must not change (a changed ETag makes every client re-fetch on every sync).
//
// This drives the real HTTP-shaped backend over the TEST-02 canonical fixture
// (every live contact) under both vCard 3.0 and 4.0 content negotiation, so a
// single adapter's projection/import asymmetry cannot hide behind the other.

import (
	"context"
	"fmt"
	"reflect"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/canonicalfixture"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/semanticequal"
	"mycorrhizal/models"

	"github.com/emersion/go-webdav"
	webdavcarddav "github.com/emersion/go-webdav/carddav"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func TestCardDAV_EchoStabilityCanonicalFixture(t *testing.T) {
	for _, version := range []struct {
		name   string
		accept string
	}{
		{name: "vcard4", accept: "text/vcard;version=4.0"},
		{name: "vcard3", accept: "text/vcard;version=3.0"},
	} {
		t.Run(version.name, func(t *testing.T) {
			db := dbtest.New(t)
			manifest, err := canonicalfixture.Read()
			require.NoError(t, err)
			dataset, err := canonicalfixture.Populate(db, manifest)
			require.NoError(t, err)

			photoDir := t.TempDir()
			backend := NewBackend(db, photoDir)
			ctx := ContextWithUser(context.Background(), dataset.User.ID, dataset.User.Username, db, photoDir, version.accept)

			live := 0
			for _, entry := range manifest.Contacts {
				if entry.SoftDeleted {
					// A tombstoned fixture contact is deliberately not served;
					// there is no echo to test for it.
					continue
				}
				live++
				contact := dataset.Contacts[entry.Name]
				path := "/carddav/addressbooks/" + dataset.User.Username + "/contacts/" + contact.VCardUID + ".vcf"
				t.Run(entry.Name, func(t *testing.T) {
					echoOnce(t, backend, db, ctx, photoDir, path, contact.ID, entry.Name)
				})
			}
			require.NotZero(t, live, "the canonical fixture must yield live contacts")
		})
	}
}

// echoOnce performs GET -> PUT(If-Match) -> GET, then a second identical echo,
// and asserts the stored record and ETag are stable across both.
func echoOnce(t *testing.T, backend *Backend, db *gorm.DB, ctx context.Context, photoDir, path string, contactID uint, name string) {
	t.Helper()

	first, err := backend.GetAddressObject(ctx, path, nil)
	require.NoError(t, err, "%s: GET before echo", name)
	require.NotNil(t, first)

	before := recordForID(t, db, photoDir, contactID)
	beforePassthrough := before.Passthrough

	// First echo: PUT the exact card the server served, guarded by its ETag.
	_, err = backend.PutAddressObject(ctx, path, first.Card, &webdavcarddav.PutAddressObjectOptions{
		IfMatch: webdav.ConditionalMatch(fmt.Sprintf("%q", first.ETag)),
	})
	require.NoError(t, err, "%s: first echo PUT", name)

	afterFirst, err := backend.GetAddressObject(ctx, path, nil)
	require.NoError(t, err, "%s: GET after first echo", name)
	afterFirstRecord := recordForID(t, db, photoDir, contactID)
	report := semanticequal.Compare(before, afterFirstRecord)
	assert.True(t, report.Equal(),
		"%s: an unchanged echo must not change the stored record:\n%s", name, report.DiffText())
	assert.True(t, reflect.DeepEqual(beforePassthrough, afterFirstRecord.Passthrough),
		"%s: an unchanged echo must not add passthrough properties: before=%#v after=%#v",
		name, beforePassthrough, afterFirstRecord.Passthrough)

	// Second echo: PUT the card served after the first echo. This is the
	// "client syncs twice with no local edit" case; the ETag must be stable.
	_, err = backend.PutAddressObject(ctx, path, afterFirst.Card, &webdavcarddav.PutAddressObjectOptions{
		IfMatch: webdav.ConditionalMatch(fmt.Sprintf("%q", afterFirst.ETag)),
	})
	require.NoError(t, err, "%s: second echo PUT", name)

	afterSecond, err := backend.GetAddressObject(ctx, path, nil)
	require.NoError(t, err, "%s: GET after second echo", name)
	assert.Equal(t, afterFirst.ETag, afterSecond.ETag,
		"%s: a second unchanged echo must leave the ETag unchanged", name)
	assert.True(t, semanticequal.Compare(before, recordForID(t, db, photoDir, contactID)).Equal(),
		"%s: a second unchanged echo must still leave the stored record semantically equal", name)
}

func recordForID(t *testing.T, db *gorm.DB, photoDir string, id uint) *contactmodel.Record {
	t.Helper()
	var c models.Contact
	require.NoError(t, db.First(&c, id).Error)
	return models.RecordForContact(&c, photoDir, db)
}
