package controllers

import (
	"net/http"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4587: CardDAV fills online-service links from the user's link types
// at serve time, so changing a link type must move the ETag of every contact
// whose served links changed, and of no other.

type linkBumpFixture struct {
	db     *gorm.DB
	router *gin.Engine
	user   models.User
	other  models.User
}

func newLinkBumpFixture(t *testing.T) linkBumpFixture {
	t.Helper()
	db := dbtest.New(t)
	user, other := createLinkFieldTypeTestUsers(t, db)
	return linkBumpFixture{db: db, router: newLinkFieldTypeRealDBRouter(db, user.ID), user: user, other: other}
}

func (f linkBumpFixture) linkType(t *testing.T, name, template string, position int) models.LinkFieldType {
	t.Helper()
	lt := models.LinkFieldType{UserID: f.user.ID, Name: name, Protocol: template, Category: models.LinkFieldTypeCategorySocial, Position: position}
	require.NoError(t, f.db.Create(&lt).Error)
	return lt
}

func (f linkBumpFixture) contact(t *testing.T, userID uint, rows ...contactmodel.OnlineService) models.Contact {
	t.Helper()
	c := models.Contact{UserID: userID, Firstname: "Ada"}
	require.NoError(t, f.db.Create(&c).Error)
	rec := models.RecordForContact(&c, "", nil)
	rec.Card.SocialProfiles = rows
	models.ApplyRecordToContact(&c, rec, "")
	require.NoError(t, f.db.Save(&c).Error)
	return c
}

func (f linkBumpFixture) etag(t *testing.T, id uint) string {
	t.Helper()
	var c models.Contact
	require.NoError(t, f.db.Unscoped().First(&c, id).Error)
	return c.ETag
}

// assertBumped runs change and checks which contacts' ETags moved.
func (f linkBumpFixture) assertBumped(t *testing.T, change func(), bumped, kept []models.Contact) {
	t.Helper()
	before := map[uint]string{}
	for _, c := range append(append([]models.Contact{}, bumped...), kept...) {
		before[c.ID] = f.etag(t, c.ID)
	}
	change()
	for _, c := range bumped {
		assert.NotEqual(t, before[c.ID], f.etag(t, c.ID), "contact %d must be bumped", c.ID)
	}
	for _, c := range kept {
		assert.Equal(t, before[c.ID], f.etag(t, c.ID), "contact %d must not be bumped", c.ID)
	}
}

func (f linkBumpFixture) do(t *testing.T, method, path string, body any, want int) {
	t.Helper()
	w := linkFieldTypeDoJSON(t, f.router, method, path, body)
	require.Equal(t, want, w.Code, w.Body.String())
}

var mastodonBob = contactmodel.OnlineService{Service: "Mastodon", User: "bob"}

func TestLinkFieldTypeBump_Create(t *testing.T) {
	f := newLinkBumpFixture(t)
	// An existing row, so the lazy defaults are not in play.
	f.linkType(t, "Signal", "https://signal.me/#p/{value}", 0)
	affected := f.contact(t, f.user.ID, mastodonBob)
	plain := f.contact(t, f.user.ID)
	full := f.contact(t, f.user.ID, contactmodel.OnlineService{Service: "Mastodon", URI: "https://full.example/@bob"})
	foreign := f.contact(t, f.other.ID, mastodonBob)
	trashed := f.contact(t, f.user.ID, mastodonBob)
	require.NoError(t, f.db.Delete(&trashed).Error)

	f.assertBumped(t, func() {
		f.do(t, "POST", "/link-field-types", models.LinkFieldTypeInput{
			Name: "Mastodon", Protocol: "https://old.example/@{value}", Category: models.LinkFieldTypeCategorySocial,
		}, http.StatusCreated)
	}, []models.Contact{affected}, []models.Contact{plain, full, foreign, trashed})
}

func TestLinkFieldTypeBump_Update(t *testing.T) {
	f := newLinkBumpFixture(t)
	lt := f.linkType(t, "Mastodon", "https://old.example/@{value}", 0)
	affected := f.contact(t, f.user.ID, mastodonBob)
	plain := f.contact(t, f.user.ID)
	in := models.LinkFieldTypeInput{Name: "Mastodon", Protocol: lt.Protocol, Category: models.LinkFieldTypeCategoryOther, Icon: "mdiAt"}

	// Only the icon and category change: nothing a client downloads moves.
	f.assertBumped(t, func() { f.do(t, "PUT", "/link-field-types/"+lt.ID, in, http.StatusOK) },
		nil, []models.Contact{affected, plain})

	in.Protocol = "https://new.example/@{value}"
	f.assertBumped(t, func() { f.do(t, "PUT", "/link-field-types/"+lt.ID, in, http.StatusOK) },
		[]models.Contact{affected}, []models.Contact{plain})
}

func TestLinkFieldTypeBump_Delete(t *testing.T) {
	f := newLinkBumpFixture(t)
	f.linkType(t, "Signal", "https://signal.me/#p/{value}", 0)
	lt := f.linkType(t, "Mastodon", "https://old.example/@{value}", 1)
	affected := f.contact(t, f.user.ID, mastodonBob)
	plain := f.contact(t, f.user.ID)

	f.assertBumped(t, func() { f.do(t, "DELETE", "/link-field-types/"+lt.ID, nil, http.StatusOK) },
		[]models.Contact{affected}, []models.Contact{plain})
}

func TestLinkFieldTypeBump_Reorder(t *testing.T) {
	f := newLinkBumpFixture(t)
	// Both match "Mastodon" by name segment, so position decides.
	a := f.linkType(t, "Mastodon/A", "https://a.example/@{value}", 0)
	b := f.linkType(t, "Mastodon/B", "https://b.example/@{value}", 1)
	affected := f.contact(t, f.user.ID, mastodonBob)
	plain := f.contact(t, f.user.ID)

	f.assertBumped(t, func() {
		f.do(t, "PUT", "/link-field-types/reorder", models.LinkFieldTypeReorderInput{Order: []string{b.ID, a.ID}}, http.StatusOK)
	}, []models.Contact{affected}, []models.Contact{plain})
}

func TestLinkFieldTypeBump_FailedBumpRollsBackTheChange(t *testing.T) {
	f := newLinkBumpFixture(t)
	lt := f.linkType(t, "Mastodon", "https://old.example/@{value}", 0)
	f.contact(t, f.user.ID, mastodonBob)
	require.NoError(t, f.db.Exec("CREATE TRIGGER fail_bump BEFORE UPDATE OF etag ON contacts BEGIN SELECT RAISE(ABORT, 'boom'); END").Error)

	f.do(t, "PUT", "/link-field-types/"+lt.ID, models.LinkFieldTypeInput{
		Name: "Mastodon", Protocol: "https://new.example/@{value}", Category: lt.Category,
	}, http.StatusInternalServerError)
	f.do(t, "DELETE", "/link-field-types/"+lt.ID, nil, http.StatusInternalServerError)

	var stored models.LinkFieldType
	require.NoError(t, f.db.First(&stored, "id = ?", lt.ID).Error)
	assert.Equal(t, "https://old.example/@{value}", stored.Protocol)
}

// A snapshot that cannot be taken aborts the change.
func TestLinkFieldTypeBump_FailedSnapshotAbortsTheChange(t *testing.T) {
	f := newLinkBumpFixture(t)
	lt := f.linkType(t, "Mastodon", "https://old.example/@{value}", 0)
	dbtest.HideTable(t, f.db, "contacts")

	f.do(t, "DELETE", "/link-field-types/"+lt.ID, nil, http.StatusInternalServerError)

	require.NoError(t, f.db.First(&models.LinkFieldType{}, "id = ?", lt.ID).Error, "the type must survive")
}
