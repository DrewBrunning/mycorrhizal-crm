package carddav

// GHSA-vc54-fx27-hrjw, the same echo class as RELATED for the two other
// read-time projections onto a served card: hobby preferences
// (models.projectPreferences, HOBBY) and vcard:X- custom fields
// (models.projectCustomFields, Passthrough.VCard). A full-overwrite client that
// GETs a card, edits something unrelated and PUTs it back must not turn either
// projection into stored state: otherwise the copy outlives the source row and
// escapes its sensitivity filter.

import (
	"context"
	"encoding/json"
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

const (
	echoHobby     = "Bouldering"
	echoFieldProp = "X-SHOE-SIZE"
	echoFieldVal  = "fortytwo"
	echoNote      = "edited on the phone"
)

type projectionEcho struct {
	backend *Backend
	db      *gorm.DB
	contact models.Contact
	pref    models.Preference
	def     models.FieldDefinition
	ctx     context.Context
	path    string
}

func newProjectionEcho(t *testing.T) projectionEcho {
	t.Helper()
	backend, db := newTestBackend(t)
	user := models.User{Username: "proj-user", Email: "proj-user@example.com", Password: "unused"}
	require.NoError(t, db.Create(&user).Error)
	require.EqualValues(t, 1, user.ID, "the DAV context below is user 1")

	c := models.Contact{UserID: 1}
	models.ApplyRecordToContact(&c, &contactmodel.Record{Card: contactmodel.Card{
		UID:  uuid.NewString(),
		Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}}},
	}}, "")
	require.NoError(t, db.Create(&c).Error)

	pref := models.Preference{
		UserID: 1, EntityID: c.VCardUID, Category: models.PreferenceCategoryHobby,
		Value: echoHobby, Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&pref).Error)

	def := models.FieldDefinition{
		UserID: 1, Label: "Shoe size", Key: "shoe_size", Target: "contact", Type: "string",
		Projection: "vcard:" + echoFieldProp, Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&def).Error)
	raw, err := json.Marshal(echoFieldVal)
	require.NoError(t, err)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: 1, EntityID: c.VCardUID, Value: raw,
	}).Error)

	return projectionEcho{
		backend: backend, db: db, contact: c, pref: pref, def: def,
		ctx:  ContextWithUser(context.Background(), 1, "tester", db, backend.photoDir, ""),
		path: "/carddav/addressbooks/tester/contacts/" + c.VCardUID + ".vcf",
	}
}

func (p projectionEcho) served(t *testing.T) string {
	t.Helper()
	obj, err := p.backend.GetAddressObject(p.ctx, p.path, nil)
	require.NoError(t, err)
	return encodeCard(t, obj.Card)
}

// echo GETs the card, makes one real edit (a NOTE) so the PUT is not skipped as
// a byte-identical echo, and PUTs it back with the projections still on it.
func (p projectionEcho) echo(t *testing.T) {
	t.Helper()
	obj, err := p.backend.GetAddressObject(p.ctx, p.path, nil)
	require.NoError(t, err)
	body := encodeCard(t, obj.Card)
	require.Contains(t, body, echoHobby, "precondition: the hobby is projected")
	require.Contains(t, body, echoFieldProp, "precondition: the custom field is projected")
	obj.Card.Add(vcard.FieldNote, &vcard.Field{Value: echoNote})
	_, err = p.backend.PutAddressObject(p.ctx, p.path, obj.Card, nil)
	require.NoError(t, err)
	require.Contains(t, p.served(t), echoNote, "precondition: the real edit was saved")
}

func (p projectionEcho) stored(t *testing.T) models.Contact {
	t.Helper()
	var stored models.Contact
	require.NoError(t, p.db.Where("user_id = ? AND vcard_uid = ?", uint(1), p.contact.VCardUID).First(&stored).Error)
	return stored
}

func storedHobbies(c models.Contact) []string {
	var out []string
	for _, pi := range c.Card.PersonalInfo {
		out = append(out, pi.Value)
	}
	return out
}

func storedProps(c models.Contact) []string {
	var out []string
	for _, prop := range c.Passthrough.VCard {
		out = append(out, strings.ToUpper(prop.Name))
	}
	return out
}

func TestCardDAV_EchoedProjectionsAreNotStored(t *testing.T) {
	p := newProjectionEcho(t)
	p.echo(t)
	stored := p.stored(t)
	assert.NotContains(t, storedHobbies(stored), echoHobby, "the projected hobby must not become stored PersonalInfo")
	assert.NotContains(t, storedProps(stored), echoFieldProp, "the projected custom field must not become stored passthrough")
}

func TestCardDAV_EchoedProjectionsDoNotLeakOnceSensitive(t *testing.T) {
	for _, sens := range []string{models.RelationshipSensitivityPrivate, models.RelationshipSensitivitySecret} {
		t.Run(sens, func(t *testing.T) {
			p := newProjectionEcho(t)
			p.echo(t)
			require.NoError(t, p.db.Model(&models.Preference{}).Where("id = ?", p.pref.ID).Update("sensitivity", sens).Error)
			require.NoError(t, p.db.Model(&models.FieldDefinition{}).Where("id = ?", p.def.ID).Update("sensitivity", sens).Error)
			body := p.served(t)
			assert.NotContains(t, body, echoHobby, "a %s hobby must not leave through sync", sens)
			assert.NotContains(t, body, echoFieldVal, "a %s custom field must not leave through sync", sens)
		})
	}
}

func TestCardDAV_EchoedProjectionsDoNotOutliveTheSource(t *testing.T) {
	p := newProjectionEcho(t)
	p.echo(t)
	require.NoError(t, p.db.Delete(&models.Preference{}, "id = ?", p.pref.ID).Error)
	require.NoError(t, p.db.Delete(&models.FieldValue{}, "field_definition_id = ?", p.def.ID).Error)
	body := p.served(t)
	assert.NotContains(t, body, echoHobby, "a deleted hobby must not keep serving")
	assert.NotContains(t, body, echoFieldVal, "a deleted custom-field value must not keep serving")
}

// A changed custom-field value must be what syncs next, not the stale copy an
// earlier echo stored (projectCustomFields is first-wins by property name).
func TestCardDAV_EchoedCustomFieldDoesNotShadowANewValue(t *testing.T) {
	p := newProjectionEcho(t)
	p.echo(t)
	raw, err := json.Marshal("fortythree")
	require.NoError(t, err)
	require.NoError(t, p.db.Model(&models.FieldValue{}).Where("field_definition_id = ?", p.def.ID).Update("value", raw).Error)
	body := p.served(t)
	assert.Contains(t, body, "fortythree")
	assert.NotContains(t, body, echoFieldVal)
}

// Suppression drops only exact copies of current projections: a hobby the
// client adds, and an X- property whose value the client edited, are stored.
func TestCardDAV_ProjectionEchoKeepsClientAddedAndEditedValues(t *testing.T) {
	p := newProjectionEcho(t)
	obj, err := p.backend.GetAddressObject(p.ctx, p.path, nil)
	require.NoError(t, err)
	obj.Card.Add("HOBBY", &vcard.Field{Value: "Chess"})
	obj.Card.Set(echoFieldProp, &vcard.Field{Value: "edited"})
	_, err = p.backend.PutAddressObject(p.ctx, p.path, obj.Card, nil)
	require.NoError(t, err)

	stored := p.stored(t)
	assert.Contains(t, storedHobbies(stored), "Chess", "a client-added hobby is stored")
	assert.NotContains(t, storedHobbies(stored), echoHobby, "the projected hobby is not")
	var edited bool
	for _, prop := range stored.Passthrough.VCard {
		if strings.EqualFold(prop.Name, echoFieldProp) && strings.Contains(string(prop.Value), "edited") {
			edited = true
		}
	}
	assert.True(t, edited, "an edited X- value is the client's own data and is stored")
}

// Suppression fails closed: if a projection lookup fails, the PUT is refused
// rather than storing what may be an echo.
func TestCardDAV_PutAbortsWhenAnEchoLookupFails(t *testing.T) {
	for _, table := range []string{"relationship_edges", "preferences", "field_values"} {
		t.Run(table, func(t *testing.T) {
			p := newProjectionEcho(t)
			obj, err := p.backend.GetAddressObject(p.ctx, p.path, nil)
			require.NoError(t, err)
			obj.Card.Add("RELATED", newRelatedField("urn:uuid:"+uuid.NewString(), "friend"))
			require.NoError(t, p.db.Exec("DROP TABLE "+table).Error)
			_, err = p.backend.PutAddressObject(p.ctx, p.path, obj.Card, nil)
			assert.Error(t, err, "a failed %s lookup must refuse the PUT", table)
		})
	}
}
