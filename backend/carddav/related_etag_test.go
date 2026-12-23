package carddav

// Issue #3447: a relationship edge is projected into BOTH endpoints' served
// vCards as RELATED lines, so any write that changes what is served must also
// change the endpoints' CardDAV ETags. Otherwise clients never refetch and an
// If-Match PUT made from a stale view is accepted.

import (
	"bytes"
	"context"
	"net/http"
	"testing"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/emersion/go-vcard"
	"github.com/emersion/go-webdav"
	webdavcarddav "github.com/emersion/go-webdav/carddav"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

const (
	relUIDA = "11111111-1111-4111-8111-111111111111"
	relUIDB = "22222222-2222-4222-8222-222222222222"
)

func relFixture(t *testing.T) (*Backend, *gorm.DB, context.Context, uint) {
	t.Helper()
	db := dbtest.New(t)
	user := models.User{Username: "tester", Password: "password123!A", Email: "tester@example.com"}
	require.NoError(t, db.Create(&user).Error)
	b := NewBackend(db, t.TempDir())
	ctx := ContextWithUser(context.Background(), user.ID, "tester", db, b.photoDir, "text/vcard;version=4.0")
	for _, p := range []struct{ uid, name string }{{relUIDA, "Alice"}, {relUIDB, "Bob"}} {
		_, err := b.PutAddressObject(ctx, "/carddav/addressbooks/tester/contacts/"+p.uid+".vcf",
			mustParseVCard(t, simpleVCard4(p.uid, p.name)), nil)
		require.NoError(t, err)
	}
	return b, db, ctx, user.ID
}

func servedState(t *testing.T, b *Backend, ctx context.Context, uid string) (etag string, raw string) {
	t.Helper()
	obj, err := b.GetAddressObject(ctx, "/carddav/addressbooks/tester/contacts/"+uid+".vcf", nil)
	require.NoError(t, err)
	var buf bytes.Buffer
	require.NoError(t, vcard.NewEncoder(&buf).Encode(obj.Card))
	return obj.ETag, buf.String()
}

func TestCardDAV_RelationshipEdgeChangesBumpServedETag(t *testing.T) {
	type step struct {
		name string
		// seed runs before the "before" snapshot; mutate is the change under test.
		seed   func(t *testing.T, db *gorm.DB, uid uint) *models.RelationshipEdge
		mutate func(t *testing.T, db *gorm.DB, uid uint, e *models.RelationshipEdge)
		// mustBump asserts a bump even when the served bytes are unchanged
		// (cases that cannot be told apart cheaply); the universal rule below
		// is: changed bytes => changed ETag.
		wantChange bool
		wantStill  bool // the served bytes must NOT change and neither may the ETag
	}
	newEdge := func(uid uint, status, sens string) *models.RelationshipEdge {
		return &models.RelationshipEdge{UserID: uid, SourceID: relUIDA, TargetID: relUIDB,
			Type: "parent_of", Status: status, Sensitivity: sens}
	}
	create := func(t *testing.T, db *gorm.DB, e *models.RelationshipEdge) { require.NoError(t, db.Create(e).Error) }
	seedEdge := func(status, sens string) func(*testing.T, *gorm.DB, uint) *models.RelationshipEdge {
		return func(t *testing.T, db *gorm.DB, uid uint) *models.RelationshipEdge {
			e := newEdge(uid, status, sens)
			require.NoError(t, db.Create(e).Error)
			return e
		}
	}
	none := func(*testing.T, *gorm.DB, uint) *models.RelationshipEdge { return nil }

	steps := []step{
		{name: "create confirmed", seed: none, wantChange: true,
			mutate: func(t *testing.T, db *gorm.DB, uid uint, _ *models.RelationshipEdge) {
				create(t, db, newEdge(uid, "confirmed", "normal"))
			}},
		{name: "create suggested is not projected", seed: none, wantStill: true,
			mutate: func(t *testing.T, db *gorm.DB, uid uint, _ *models.RelationshipEdge) {
				create(t, db, newEdge(uid, "suggested", "normal"))
			}},
		{name: "confirm a suggested edge", seed: seedEdge("suggested", "normal"), wantChange: true,
			mutate: func(t *testing.T, db *gorm.DB, _ uint, e *models.RelationshipEdge) {
				e.Status = "confirmed"
				require.NoError(t, db.Save(e).Error)
			}},
		{name: "reclassify to private", seed: seedEdge("confirmed", "normal"), wantChange: true,
			mutate: func(t *testing.T, db *gorm.DB, _ uint, e *models.RelationshipEdge) {
				e.Sensitivity = "private"
				require.NoError(t, db.Save(e).Error)
			}},
		{name: "reclassify private edge to normal", seed: seedEdge("confirmed", "private"), wantChange: true,
			mutate: func(t *testing.T, db *gorm.DB, _ uint, e *models.RelationshipEdge) {
				e.Sensitivity = "normal"
				require.NoError(t, db.Save(e).Error)
			}},
		{name: "retype", seed: seedEdge("confirmed", "normal"), wantChange: true,
			mutate: func(t *testing.T, db *gorm.DB, _ uint, e *models.RelationshipEdge) {
				e.Type = "spouse_of"
				require.NoError(t, db.Save(e).Error)
			}},
		{name: "delete confirmed", seed: seedEdge("confirmed", "normal"), wantChange: true,
			mutate: func(t *testing.T, db *gorm.DB, _ uint, e *models.RelationshipEdge) {
				require.NoError(t, db.Delete(e).Error)
			}},
		{name: "delete suggested is not projected", seed: seedEdge("suggested", "normal"), wantStill: true,
			mutate: func(t *testing.T, db *gorm.DB, _ uint, e *models.RelationshipEdge) {
				require.NoError(t, db.Delete(e).Error)
			}},
		{name: "metadata edit does not need to alter the served card", seed: seedEdge("confirmed", "normal"),
			mutate: func(t *testing.T, db *gorm.DB, _ uint, e *models.RelationshipEdge) {
				e.Metadata = map[string]interface{}{"note": "x"}
				require.NoError(t, db.Save(e).Error)
			}},
	}

	for _, tc := range steps {
		t.Run(tc.name, func(t *testing.T) {
			b, db, ctx, uid := relFixture(t)
			edge := tc.seed(t, db, uid)

			beforeA, rawA := servedState(t, b, ctx, relUIDA)
			beforeB, rawB := servedState(t, b, ctx, relUIDB)
			tc.mutate(t, db, uid, edge)
			afterA, newRawA := servedState(t, b, ctx, relUIDA)
			afterB, newRawB := servedState(t, b, ctx, relUIDB)

			for _, e := range []struct {
				who                   string
				etagBefore, etagAfter string
				rawBefore, rawAfter   string
			}{
				{"source", beforeA, afterA, rawA, newRawA},
				{"target", beforeB, afterB, rawB, newRawB},
			} {
				bytesChanged := e.rawBefore != e.rawAfter
				etagChanged := e.etagBefore != e.etagAfter
				if bytesChanged {
					require.True(t, etagChanged, "%s: served vCard changed but ETag stayed %s", e.who, e.etagBefore)
				}
				if tc.wantChange {
					require.True(t, bytesChanged && etagChanged, "%s: expected served change and ETag bump", e.who)
				}
				if tc.wantStill {
					require.False(t, bytesChanged || etagChanged, "%s: an unprojected edge must not move the card or ETag", e.who)
				}
			}
		})
	}
}

// A stale If-Match from before the edge existed must now be refused.
func TestCardDAV_StaleIfMatchAfterEdgeChangeIs412(t *testing.T) {
	b, db, ctx, uid := relFixture(t)
	etag, _ := servedState(t, b, ctx, relUIDB)
	require.NoError(t, db.Create(&models.RelationshipEdge{UserID: uid, SourceID: relUIDA, TargetID: relUIDB,
		Type: "parent_of", Status: "confirmed", Sensitivity: "normal"}).Error)
	newETag, _ := servedState(t, b, ctx, relUIDB)
	require.NotEqual(t, etag, newETag)

	_, err := b.PutAddressObject(ctx, "/carddav/addressbooks/tester/contacts/"+relUIDB+".vcf",
		mustParseVCard(t, simpleVCard4(relUIDB, "Bob edited from a stale view")),
		&webdavcarddav.PutAddressObjectOptions{IfMatch: webdav.ConditionalMatch(`"` + etag + `"`)})
	require.Equal(t, http.StatusPreconditionFailed, putStatus(t, err))
}
