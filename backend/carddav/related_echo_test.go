package carddav

// GHSA-vc54-fx27-hrjw: RELATED on a served card is read-time projection of
// confirmed relationship edges (models.projectRelationshipEdges), never stored
// state. A client that GETs a card and PUTs it back unchanged (DAVx5, iOS and
// every other full-overwrite client) must not turn that projection into stored
// Card.RelatedTo passthrough — otherwise a later edge delete leaves a ghost
// RELATED behind, and reclassifying the edge as private/secret still leaks it
// through sync from the stored copy.

import (
	"context"
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/emersion/go-vcard"
	"github.com/google/uuid"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

type relatedEcho struct {
	backend *Backend
	db      *gorm.DB
	a, b    models.Contact
	edge    models.RelationshipEdge
	ctx     context.Context
	path    string
}

func newRelatedEcho(t *testing.T, ownRelated []contactmodel.Relation) relatedEcho {
	t.Helper()
	backend, db := newTestBackend(t)
	user := models.User{Username: "rel-user", Email: "rel-user@example.com", Password: "unused"}
	require.NoError(t, db.Create(&user).Error)
	require.EqualValues(t, 1, user.ID, "the DAV context below is user 1")
	mk := func(given string, rel []contactmodel.Relation) models.Contact {
		c := models.Contact{UserID: 1}
		models.ApplyRecordToContact(&c, &contactmodel.Record{Card: contactmodel.Card{
			UID:       uuid.NewString(),
			Name:      &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: given}}},
			RelatedTo: rel,
		}}, "")
		require.NoError(t, db.Create(&c).Error)
		return c
	}
	a := mk("Ada", ownRelated)
	b := mk("Byron", nil)
	edge := models.RelationshipEdge{
		ID: uuid.NewString(), UserID: 1, SourceID: a.VCardUID, TargetID: b.VCardUID,
		Type: "parent_of", Directional: true,
		Status: models.RelationshipStatusConfirmed, Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&edge).Error)
	return relatedEcho{
		backend: backend, db: db, a: a, b: b, edge: edge,
		ctx:  ContextWithUser(context.Background(), 1, "tester", db, backend.photoDir, ""),
		path: "/carddav/addressbooks/tester/contacts/" + a.VCardUID + ".vcf",
	}
}

func (r relatedEcho) served(t *testing.T) string {
	t.Helper()
	obj, err := r.backend.GetAddressObject(r.ctx, r.path, nil)
	require.NoError(t, err)
	return encodeCard(t, obj.Card)
}

func (r relatedEcho) echo(t *testing.T) {
	t.Helper()
	obj, err := r.backend.GetAddressObject(r.ctx, r.path, nil)
	require.NoError(t, err)
	require.Contains(t, encodeCard(t, obj.Card), r.b.VCardUID, "precondition: the edge is projected as RELATED")
	_, err = r.backend.PutAddressObject(r.ctx, r.path, obj.Card, nil)
	require.NoError(t, err)
}

func (r relatedEcho) storedRelated(t *testing.T) []contactmodel.Relation {
	t.Helper()
	var stored models.Contact
	require.NoError(t, r.db.Where("user_id = ? AND vcard_uid = ?", uint(1), r.a.VCardUID).First(&stored).Error)
	return stored.Card.RelatedTo
}

func TestCardDAV_EchoedRelatedIsNotStored(t *testing.T) {
	r := newRelatedEcho(t, nil)
	r.echo(t)
	assert.Empty(t, r.storedRelated(t), "the projected RELATED must not become stored passthrough")
}

func TestCardDAV_EchoedRelatedDoesNotOutliveTheEdge(t *testing.T) {
	r := newRelatedEcho(t, nil)
	r.echo(t)
	require.NoError(t, r.db.Delete(&r.edge).Error)
	assert.NotContains(t, r.served(t), r.b.VCardUID, "a deleted edge must not keep serving RELATED")
}

func TestCardDAV_EchoedRelatedDoesNotLeakOnceSensitive(t *testing.T) {
	for _, sens := range []string{models.RelationshipSensitivityPrivate, models.RelationshipSensitivitySecret} {
		t.Run(sens, func(t *testing.T) {
			r := newRelatedEcho(t, nil)
			r.echo(t)
			require.NoError(t, r.db.Model(&r.edge).Update("sensitivity", sens).Error)
			assert.NotContains(t, r.served(t), r.b.VCardUID, "a %s edge must not leave through sync", sens)
			assert.NotContains(t, strings.ToUpper(r.served(t)), "RELATED")
		})
	}
}

// Echo suppression is value-based and fails safe for the user: a RELATED the
// contact already stores (imported passthrough) survives an echo, and a RELATED
// the client adds to some other target is stored as usual.
func TestCardDAV_EchoKeepsOwnAndClientAddedRelated(t *testing.T) {
	own := contactmodel.Relation{Target: "urn:uuid:" + uuid.NewString(), Relations: []string{"friend"}}
	r := newRelatedEcho(t, []contactmodel.Relation{own})
	obj, err := r.backend.GetAddressObject(r.ctx, r.path, nil)
	require.NoError(t, err)
	added := uuid.NewString()
	obj.Card.Add("RELATED", newRelatedField("urn:uuid:"+added, "colleague"))
	_, err = r.backend.PutAddressObject(r.ctx, r.path, obj.Card, nil)
	require.NoError(t, err)

	targets := map[string]bool{}
	for _, rel := range r.storedRelated(t) {
		targets[rel.Target] = true
	}
	assert.True(t, targets[own.Target], "imported RELATED is kept")
	assert.True(t, targets["urn:uuid:"+added], "client-added RELATED is kept")
	assert.False(t, targets["urn:uuid:"+r.b.VCardUID], "projected RELATED is not stored")
}

func newRelatedField(target, typ string) *vcard.Field {
	return &vcard.Field{Value: target, Params: vcard.Params{vcard.ParamType: {typ}}}
}
