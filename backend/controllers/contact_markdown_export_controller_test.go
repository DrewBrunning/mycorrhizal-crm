package controllers

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"
)

type mdFixture struct {
	t       *testing.T
	db      *gorm.DB
	router  http.Handler
	user    models.User
	contact models.Contact
}

func newMDFixture(t *testing.T) *mdFixture {
	t.Helper()
	db, router := setupRouter(t)
	router.GET("/contacts/:id/export.md", ExportContactMarkdown)
	f := &mdFixture{t: t, db: db, router: router}
	require.NoError(t, db.First(&f.user).Error)
	f.contact = models.Contact{UserID: f.user.ID, Firstname: "Ada", Lastname: "Lovelace"}
	require.NoError(t, db.Create(&f.contact).Error)
	return f
}

func (f *mdFixture) get(id uint, query string) *httptest.ResponseRecorder {
	f.t.Helper()
	req, _ := http.NewRequest(http.MethodGet, fmt.Sprintf("/contacts/%d/export.md%s", id, query), nil)
	w := httptest.NewRecorder()
	f.router.ServeHTTP(w, req)
	return w
}

func (f *mdFixture) export(query string) string {
	f.t.Helper()
	w := f.get(f.contact.ID, query)
	require.Equal(f.t, http.StatusOK, w.Code, w.Body.String())
	return w.Body.String()
}

func (f *mdFixture) otherUser() models.User {
	u := models.User{Username: "other", Password: "password123", Email: "other@example.com"}
	require.NoError(f.t, f.db.Create(&u).Error)
	return u
}

func TestExportContactMarkdown_ResponseContract(t *testing.T) {
	f := newMDFixture(t)
	w := f.get(f.contact.ID, "")
	require.Equal(t, http.StatusOK, w.Code)
	assert.Equal(t, "text/markdown; charset=utf-8", w.Header().Get("Content-Type"))
	assert.Equal(t, `attachment; filename="Ada Lovelace.md"; filename*=UTF-8''Ada%20Lovelace.md`, w.Header().Get("Content-Disposition"))
	assert.Equal(t, "no-store", w.Header().Get("Cache-Control"))
	assert.Equal(t, "en", w.Header().Get("Content-Language"))
	assert.Equal(t, fmt.Sprint(w.Body.Len()), w.Header().Get("Content-Length"))
	assert.True(t, strings.HasPrefix(w.Body.String(), "# Ada Lovelace\n"))
}

func TestExportContactMarkdown_NameOnlyHasNoEmptySections(t *testing.T) {
	f := newMDFixture(t)
	body := f.export("")
	lines := strings.Split(strings.TrimRight(body, "\n"), "\n")
	for i, l := range lines {
		if strings.HasPrefix(l, "## ") {
			require.Less(t, i+2, len(lines), "section %q has no content", l)
			assert.NotEmpty(t, lines[i+2], "section %q is empty", l)
			assert.False(t, strings.HasPrefix(lines[i+2], "#"), "section %q is empty", l)
		}
	}
	for _, h := range []string{"Timeline", "Reminders", "Gifts", "Attachments", "Custom fields", "Relationships"} {
		assert.NotContains(t, body, "## "+h)
	}
}

func TestExportContactMarkdown_IsDeterministicAcrossCalls(t *testing.T) {
	f := newMDFixture(t)
	require.NoError(t, f.db.Create(&models.Note{UserID: f.user.ID, ContactID: &f.contact.ID, Content: "n", Date: time.Date(2024, 1, 2, 0, 0, 0, 0, time.UTC)}).Error)
	assert.Equal(t, f.export(""), f.export(""))
}

func TestExportContactMarkdown_OwnershipIsolation(t *testing.T) {
	f := newMDFixture(t)
	other := f.otherUser()
	foreign := models.Contact{UserID: other.ID, Firstname: "Foreign", Lastname: "Person"}
	require.NoError(t, f.db.Create(&foreign).Error)

	for _, tc := range []struct {
		name string
		id   string
		want int
	}{
		{"another account's contact", fmt.Sprint(foreign.ID), http.StatusNotFound},
		{"unknown id", "999999", http.StatusNotFound},
		{"non-numeric id", "abc", http.StatusBadRequest},
	} {
		req, _ := http.NewRequest(http.MethodGet, "/contacts/"+tc.id+"/export.md", nil)
		w := httptest.NewRecorder()
		f.router.ServeHTTP(w, req)
		assert.Equal(t, tc.want, w.Code, tc.name)
		assert.NotContains(t, w.Header().Get("Content-Type"), "markdown", tc.name)
		assert.Empty(t, w.Header().Get("Content-Disposition"), tc.name)
		assert.NotContains(t, w.Body.String(), "Foreign", tc.name)
	}

	// A soft-deleted contact is gone, not exportable.
	require.NoError(t, f.db.Delete(&f.contact).Error)
	assert.Equal(t, http.StatusNotFound, f.get(f.contact.ID, "").Code)
}

// Another account's rows that happen to carry this contact's vcard uid (a
// share import deliberately reuses the sender's UID) must never leak in.
func TestExportContactMarkdown_ForeignRowsWithSameUIDAreNotIncluded(t *testing.T) {
	f := newMDFixture(t)
	other := f.otherUser()
	uid := f.contact.VCardUID
	foreignContact := models.Contact{UserID: other.ID, Firstname: "Mallory", VCardUID: uid}
	require.NoError(t, f.db.Create(&foreignContact).Error)
	require.NoError(t, f.db.Create(&models.Gift{UserID: other.ID, EntityID: uid, Status: "idea", Description: "ForeignGift"}).Error)
	require.NoError(t, f.db.Create(&models.Preference{UserID: other.ID, EntityID: uid, Category: "food", Value: "ForeignPref", Sensitivity: "normal"}).Error)
	require.NoError(t, f.db.Create(&models.CadencePolicy{UserID: other.ID, EntityID: uid, TargetIntervalDays: 99}).Error)
	require.NoError(t, f.db.Create(&models.Attachment{UserID: other.ID, ContactVCardUID: uid, StoredName: "x", OriginalName: "foreign.pdf", ContentType: "application/pdf", SizeBytes: 1}).Error)
	require.NoError(t, f.db.Create(&models.Note{UserID: other.ID, ContactID: &foreignContact.ID, Content: "ForeignNote", Date: time.Now()}).Error)
	def := models.FieldDefinition{UserID: other.ID, Label: "ForeignField", Key: "ff", Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText, Projection: "internal-only", Sensitivity: "normal"}
	require.NoError(t, f.db.Create(&def).Error)
	require.NoError(t, f.db.Create(&models.FieldValue{FieldDefinitionID: def.ID, UserID: other.ID, EntityID: uid, Value: json.RawMessage(`"ForeignValue"`)}).Error)
	// A relationship in the owner's account to a contact owned by someone else.
	edge := models.RelationshipEdge{UserID: f.user.ID, SourceID: uid, TargetID: foreignContact.VCardUID, Type: "friend_of", Source: "user-confirmed", Status: "confirmed", Confidence: 1}
	require.NoError(t, f.db.Create(&edge).Error)

	body := f.export("?include_sensitive=true")
	for _, leak := range []string{"ForeignGift", "ForeignPref", "99 days", "foreign.pdf", "ForeignNote", "ForeignField", "ForeignValue", "Mallory"} {
		assert.NotContains(t, body, leak)
	}
}

func TestExportContactMarkdown_SensitivityExcludedByDefault(t *testing.T) {
	f := newMDFixture(t)
	uid := f.contact.VCardUID
	other := models.Contact{UserID: f.user.ID, Firstname: "Bob", Lastname: "Builder"}
	require.NoError(t, f.db.Create(&other).Error)

	for _, s := range []string{"normal", "private", "secret"} {
		def := models.FieldDefinition{UserID: f.user.ID, Label: "Field-" + s, Key: "f_" + s, Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText, Projection: "internal-only", Sensitivity: s}
		require.NoError(t, f.db.Create(&def).Error)
		require.NoError(t, f.db.Create(&models.FieldValue{FieldDefinitionID: def.ID, UserID: f.user.ID, EntityID: uid, Value: json.RawMessage(`"Value-` + s + `"`)}).Error)
		require.NoError(t, f.db.Create(&models.Preference{UserID: f.user.ID, EntityID: uid, Category: "food", Key: "k" + s, Value: "Pref-" + s, Sensitivity: s}).Error)
		require.NoError(t, f.db.Create(&models.OccasionObligation{UserID: f.user.ID, EntityID: uid, Kind: "custom", Label: "Occ-" + s, Active: true, Sensitivity: s}).Error)
		third := models.Contact{UserID: f.user.ID, Firstname: "Rel-" + s}
		require.NoError(t, f.db.Create(&third).Error)
		require.NoError(t, f.db.Create(&models.RelationshipEdge{UserID: f.user.ID, SourceID: uid, TargetID: third.VCardUID, Type: "friend_of", Directional: false, Source: "user-confirmed", Status: "confirmed", Confidence: 1, Sensitivity: s}).Error)

		ent := models.Entity{UserID: f.user.ID, Kind: models.EntityKindOrganisation, Name: "Org-" + s, Sensitivity: s}
		require.NoError(t, ent.SetCore(&models.OrganisationCore{Organization: contactmodel.Organization{Name: "Org-" + s}}))
		require.NoError(t, f.db.Create(&ent).Error)
		require.NoError(t, f.db.Create(&models.ContactEntityLink{UserID: f.user.ID, ContactVCardUID: uid, EntityID: ent.ID, Kind: "organisation", Role: "employee", Sensitivity: s}).Error)
	}
	// An address classified above normal lives inside the card.
	card := contactmodel.Card{Addresses: []contactmodel.Address{
		{ID: "a1", Full: "Public Street 1", Sensitivity: "normal"},
		{ID: "a2", Full: "Private Street 2", Sensitivity: "private"},
		{ID: "a3", Full: "Secret Street 3", Sensitivity: "secret"},
	}}
	require.NoError(t, f.db.Model(&models.Contact{}).Where("id = ?", f.contact.ID).Update("card", mustJSON(t, card)).Error)

	norm := []string{"Field-normal", "Value-normal", "Pref-normal", "Occ-normal", "Rel-normal", "Org-normal", "Public Street 1"}
	hidden := []string{"private", "secret"}
	body := f.export("")
	for _, n := range norm {
		assert.Contains(t, body, n)
	}
	for _, s := range hidden {
		for _, p := range []string{"Field-", "Value-", "Pref-", "Occ-", "Rel-", "Org-"} {
			assert.NotContains(t, body, p+s, "default export leaked %s%s", p, s)
		}
	}
	assert.NotContains(t, body, "Private Street 2")
	assert.NotContains(t, body, "Secret Street 3")

	for _, q := range []string{"?include_sensitive=true", "?include_sensitive=1"} {
		with := f.export(q)
		for _, n := range append(norm, "Field-private", "Value-secret", "Pref-private", "Occ-secret", "Rel-private", "Org-secret", "Private Street 2", "Secret Street 3") {
			assert.Contains(t, with, n, q)
		}
	}
	for _, q := range []string{"?include_sensitive=false", "?include_sensitive=yes", "?include_sensitive=", "?include_sensitive=TRUE"} {
		got := f.export(q)
		assert.NotContains(t, got, "Value-secret", q)
		assert.NotContains(t, got, "Secret Street 3", q)
	}
}

func mustJSON(t *testing.T, v any) string {
	t.Helper()
	b, err := json.Marshal(v)
	require.NoError(t, err)
	return string(b)
}

func TestExportContactMarkdown_RetiredCustomFieldsExcludedAndRestorable(t *testing.T) {
	f := newMDFixture(t)
	uid := f.contact.VCardUID
	mk := func(label string) models.FieldDefinition {
		d := models.FieldDefinition{UserID: f.user.ID, Label: label, Key: strings.ToLower(label), Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText, Projection: "internal-only", Sensitivity: "normal"}
		require.NoError(t, f.db.Create(&d).Error)
		require.NoError(t, f.db.Create(&models.FieldValue{FieldDefinitionID: d.ID, UserID: f.user.ID, EntityID: uid, Value: json.RawMessage(`"` + label + `-value"`)}).Error)
		return d
	}
	active, retired := mk("ActiveLabel"), mk("RetiredLabel")
	require.NoError(t, f.db.Model(&models.FieldDefinition{}).Where("id = ?", retired.ID).Update("retired_at", time.Now().UTC()).Error)

	body := f.export("?include_sensitive=true")
	assert.Contains(t, body, "ActiveLabel-value")
	assert.NotContains(t, body, "RetiredLabel")
	assert.NotContains(t, body, "RetiredLabel-value")
	_ = active

	require.NoError(t, f.db.Model(&models.FieldDefinition{}).Where("id = ?", retired.ID).Update("retired_at", nil).Error)
	assert.Contains(t, f.export(""), "RetiredLabel-value")
}

func TestExportContactMarkdown_CustomFieldsGroupedAndFormatted(t *testing.T) {
	f := newMDFixture(t)
	uid := f.contact.VCardUID
	mk := func(label, group, typ string, pos int, value string) {
		d := models.FieldDefinition{UserID: f.user.ID, Label: label, Key: strings.ToLower(label), Target: models.FieldDefinitionTargetContact, Type: typ, Projection: "internal-only", Sensitivity: "normal", Group: group, Position: pos}
		require.NoError(t, f.db.Create(&d).Error)
		require.NoError(t, f.db.Create(&models.FieldValue{FieldDefinitionID: d.ID, UserID: f.user.ID, EntityID: uid, Value: json.RawMessage(value)}).Error)
	}
	mk("Shoe", "", models.FieldTypeNumber, 0, `42.5`)
	mk("Passport", "Travel", models.FieldTypeText, 1, `"X1"`)
	mk("Vegan", "Diet", models.FieldTypeBoolean, 2, `true`)
	mk("Visa", "Travel", models.FieldTypeText, 3, `["US","FR"]`)
	mk("Blank", "Travel", models.FieldTypeText, 4, `""`)
	mk("Obj", "", models.FieldTypeText, 5, `{"k":1}`)

	body := f.export("")
	assert.Contains(t, body, "- **Shoe:** 42.5")
	assert.Contains(t, body, "### Travel\n\n- **Passport:** X1\n- **Visa:** US, FR\n")
	assert.Contains(t, body, "### Diet\n\n- **Vegan:** Yes\n")
	assert.NotContains(t, body, "Blank")
	assert.Less(t, strings.Index(body, "Shoe"), strings.Index(body, "### Travel"), "ungrouped fields come first")
	assert.Less(t, strings.Index(body, "### Travel"), strings.Index(body, "### Diet"), "groups keep definition order")

	require.NoError(t, f.db.Model(&models.User{}).Where("id = ?", f.user.ID).Update("language", "de").Error)
	assert.Contains(t, f.export(""), "- **Vegan:** Ja")
}

func TestExportContactMarkdown_LocalisedToReader(t *testing.T) {
	f := newMDFixture(t)
	require.NoError(t, f.db.Create(&models.Note{UserID: f.user.ID, ContactID: &f.contact.ID, Content: "Original wording", Date: time.Date(2024, 1, 2, 0, 0, 0, 0, time.UTC)}).Error)
	for lang, heading := range map[string]string{"en": "## Timeline", "de": "## Zeitleiste", "it": "## Cronologia", "es": "## Cronología", "fr": "## Chronologie"} {
		require.NoError(t, f.db.Model(&models.User{}).Where("id = ?", f.user.ID).Update("language", lang).Error)
		w := f.get(f.contact.ID, "")
		require.Equal(t, 200, w.Code)
		assert.Contains(t, w.Body.String(), heading, lang)
		assert.Contains(t, w.Body.String(), "Original wording", lang)
		assert.Equal(t, lang, w.Header().Get("Content-Language"))
	}
	require.NoError(t, f.db.Model(&models.User{}).Where("id = ?", f.user.ID).Update("language", "xx").Error)
	assert.Contains(t, f.export(""), "## Timeline", "an unsupported stored language falls back to English")
}

func TestExportContactMarkdown_SectionsFromEveryDataSource(t *testing.T) {
	f := newMDFixture(t)
	uid := f.contact.VCardUID
	other := models.Contact{UserID: f.user.ID, Firstname: "Charles", Lastname: "Babbage"}
	require.NoError(t, f.db.Create(&other).Error)
	for i := 0; i < 8; i++ { // beyond the detail composite's 5-item preview bound
		require.NoError(t, f.db.Create(&models.Note{UserID: f.user.ID, ContactID: &f.contact.ID, Content: fmt.Sprintf("note-%d", i), Date: time.Date(2024, 1, 1+i, 0, 0, 0, 0, time.UTC)}).Error)
	}
	act := models.Activity{UserID: f.user.ID, Title: "Tea", Location: "London", Date: time.Date(2024, 2, 1, 0, 0, 0, 0, time.UTC), Contacts: []models.Contact{f.contact, other}}
	require.NoError(t, f.db.Create(&act).Error)
	y, m := 1840, 6
	require.NoError(t, f.db.Create(&models.LifeEvent{UserID: f.user.ID, EntityID: uid, Type: "moved_house", Date: &contactmodel.PartialDate{Year: &y, Month: &m}, Source: "user", RelatedEntityIDs: []string{other.VCardUID}}).Error)
	rem := models.Reminder{UserID: f.user.ID, ContactID: &f.contact.ID, Message: "Send book", RemindAt: time.Date(2025, 1, 1, 0, 0, 0, 0, time.UTC), Recurrence: "yearly"}
	require.NoError(t, f.db.Create(&rem).Error)
	require.NoError(t, f.db.Create(&models.CadencePolicy{UserID: f.user.ID, EntityID: uid, TargetIntervalDays: 30}).Error)
	require.NoError(t, f.db.Create(&models.Gift{UserID: f.user.ID, EntityID: uid, Status: "given", Description: "Notebook"}).Error)
	require.NoError(t, f.db.Create(&models.Attachment{UserID: f.user.ID, ContactVCardUID: uid, StoredName: "abc123.bin", OriginalName: "letter.pdf", ContentType: "application/pdf", SizeBytes: 2048}).Error)
	require.NoError(t, f.db.Create(&models.RelationshipEdge{UserID: f.user.ID, SourceID: uid, TargetID: other.VCardUID, Type: "friend_of", Source: "user-confirmed", Status: "confirmed", Confidence: 1}).Error)
	require.NoError(t, f.db.Create(&models.RelationshipEdge{UserID: f.user.ID, SourceID: uid, TargetID: other.VCardUID, Type: "colleague_of", Source: "ai-suggested", Status: "suggested", Confidence: 0.5}).Error)
	circle := models.Circle{UserID: f.user.ID, Name: "Inner"}
	require.NoError(t, f.db.Create(&circle).Error)
	require.NoError(t, f.db.Create(&models.CircleMember{UserID: f.user.ID, CircleID: circle.ID, MemberVCardUID: uid}).Error)
	require.NoError(t, f.db.Model(&models.User{}).Where("id = ?", f.user.ID).Update("self_contact_vcard_uid", uid).Error)
	require.NoError(t, f.db.Model(&models.Contact{}).Where("id = ?", f.contact.ID).Updates(map[string]any{"is_favorite": true, "archived": true}).Error)

	pet := models.Entity{UserID: f.user.ID, Kind: models.EntityKindPet, Name: "Pippin", Sensitivity: "normal"}
	by := 2010
	require.NoError(t, pet.SetCore(&models.PetCore{Species: "Cat", Birth: &contactmodel.PartialDate{Year: &by}}))
	require.NoError(t, f.db.Create(&pet).Error)
	require.NoError(t, f.db.Create(&models.ContactEntityLink{UserID: f.user.ID, ContactVCardUID: uid, EntityID: pet.ID, Kind: "pet", Role: "owner"}).Error)

	body := f.export("")
	for _, want := range []string{
		"- **Status:** This is me, Favourite, Archived",
		"note-0", "note-7", "· Activity: Tea", "  - With: Charles Babbage", "  - Location: London",
		"· Life event: moved house", "  - With: Charles Babbage", "**1840-06**",
		"- **2025-01-01** · Send book (yearly)", "- Every 30 days", "- **Given:** Notebook",
		"- letter.pdf (application/pdf, 2.0 KB)",
		"- Ada Lovelace ↔ friend of ↔ Charles Babbage",
		"**Circles:** Inner",
		"## Pets", "- **Pippin** — owner", "  - Species: Cat", "  - Born: 2010",
	} {
		assert.Contains(t, body, want)
	}
	assert.NotContains(t, body, "colleague", "a suggested edge is not a fact")
	assert.NotContains(t, body, "abc123.bin", "stored names are internal")
	assert.NotContains(t, body, uid)
	assert.NotContains(t, body, other.VCardUID)
	assert.NotContains(t, body, pet.ID)
}

func TestExportContactMarkdown_MarkdownInStoredValuesCannotRestructureDocument(t *testing.T) {
	f := newMDFixture(t)
	require.NoError(t, f.db.Model(&models.Contact{}).Where("id = ?", f.contact.ID).Updates(map[string]any{"firstname": "# Pwned", "lastname": "[x](http://evil)"}).Error)
	require.NoError(t, f.db.Create(&models.Note{UserID: f.user.ID, ContactID: &f.contact.ID, Content: "ok\n## Injected Heading\n<img src=x onerror=alert(1)>", Date: time.Date(2024, 1, 2, 0, 0, 0, 0, time.UTC)}).Error)

	body := f.export("")
	for _, line := range strings.Split(body, "\n") {
		if strings.HasPrefix(line, "#") {
			assert.True(t, line == `# \# Pwned \[x\](http://evil)` || line == "## Timeline" || line == "## Names", "unexpected heading: %q", line)
		}
	}
	assert.NotRegexp(t, `(^|[^\\])<img`, body)
	assert.Contains(t, body, `\<img src=x onerror=alert(1)\>`)
}

func TestMarkdownFilename(t *testing.T) {
	long := strings.Repeat("é", 100)
	for _, tc := range []struct{ in, stem string }{
		{"Ada Lovelace", "Ada Lovelace"},
		{"../../etc/passwd", "etc-passwd"},
		{`a/b\c:d*e?f"g<h>i|j`, "a-b-c-d-e-f-g-h-i-j"},
		{"  ..hidden. ", "hidden"},
		{"", "contact"},
		{"...", "contact"},
		{"CON", "contact-CON"},
		{"nul.txt", "contact-nul.txt"},
		{"com1", "contact-com1"},
		{"Tab\tNew\nLine\x00Z", "Tab New LineZ"},
		{"evil\u202egpj.exe", "evilgpj.exe"},
		{strings.Repeat("a", 200), strings.Repeat("a", 80)},
		{long, strings.Repeat("é", 40)},
	} {
		got := markdownFilenameStem(tc.in)
		assert.Equal(t, tc.stem, got, "%q", tc.in)
		assert.NotContains(t, got, "/")
		assert.LessOrEqual(t, len(got), 80+len("contact-"))
	}
	assert.Equal(t, `attachment; filename="Zo.md"; filename*=UTF-8''Zo%C3%AB.md`, markdownContentDisposition("Zoë"))
	assert.Equal(t, `attachment; filename="contact.md"; filename*=UTF-8''%E6%97%A5%E6%9C%AC.md`, markdownContentDisposition("日本"))
	assert.Equal(t, `attachment; filename="contact.md"; filename*=UTF-8''contact.md`, markdownContentDisposition(""))
	assert.Equal(t, `attachment; filename="a_b.md"; filename*=UTF-8''a%25b.md`, markdownContentDisposition(`a%b`))
	assert.Equal(t, `attachment; filename="contact-con.md"; filename*=UTF-8''contact-con.md`, markdownContentDisposition("con"))
}

func TestExportContactMarkdown_FilenameFollowsContactName(t *testing.T) {
	f := newMDFixture(t)
	require.NoError(t, f.db.Model(&models.Contact{}).Where("id = ?", f.contact.ID).Updates(map[string]any{"firstname": "../../Root", "lastname": "CON"}).Error)
	cd := f.get(f.contact.ID, "").Header().Get("Content-Disposition")
	assert.Equal(t, `attachment; filename="Root CON.md"; filename*=UTF-8''Root%20CON.md`, cd)
}

// Every assembly step surfaces a database failure as a 500 export error, never
// a partial document.
func TestExportContactMarkdown_DatabaseFailureIsAnErrorNotAPartialDocument(t *testing.T) {
	for _, table := range []string{
		"circle_members", "contact_tags", "field_definitions", "field_values", "relationship_edges",
		"contact_entity_links", "entities", "notes", "activities", "life_events", "reminders",
		"cadence_policies", "preferences", "gifts", "occasion_obligations", "attachments", "users",
	} {
		t.Run(table, func(t *testing.T) {
			f := newMDFixture(t)
			logtest.AllowWarnings(t, "a hidden table makes the export fail and log its error")
			uid := f.contact.VCardUID
			def := models.FieldDefinition{UserID: f.user.ID, Label: "F", Key: "f", Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText, Projection: "internal-only", Sensitivity: "normal"}
			require.NoError(t, f.db.Create(&def).Error)
			require.NoError(t, f.db.Create(&models.FieldValue{FieldDefinitionID: def.ID, UserID: f.user.ID, EntityID: uid, Value: json.RawMessage(`"v"`)}).Error)
			peer := models.Contact{UserID: f.user.ID, Firstname: "Peer"}
			require.NoError(t, f.db.Create(&peer).Error)
			require.NoError(t, f.db.Create(&models.RelationshipEdge{UserID: f.user.ID, SourceID: uid, TargetID: peer.VCardUID, Type: "friend_of", Source: "user-confirmed", Status: "confirmed", Confidence: 1}).Error)
			ent := models.Entity{UserID: f.user.ID, Kind: models.EntityKindOrganisation, Name: "Org", Sensitivity: "normal"}
			require.NoError(t, ent.SetCore(&models.OrganisationCore{Organization: contactmodel.Organization{Name: "Org"}}))
			require.NoError(t, f.db.Create(&ent).Error)
			require.NoError(t, f.db.Create(&models.ContactEntityLink{UserID: f.user.ID, ContactVCardUID: uid, EntityID: ent.ID, Kind: "organisation", Role: "employee"}).Error)
			y := 2000
			require.NoError(t, f.db.Create(&models.LifeEvent{UserID: f.user.ID, EntityID: uid, Type: "x", Date: &contactmodel.PartialDate{Year: &y}, RelatedEntityIDs: []string{peer.VCardUID}}).Error)
			require.NoError(t, f.db.Create(&models.Activity{UserID: f.user.ID, Title: "A", Date: time.Now(), Contacts: []models.Contact{f.contact}}).Error)
			dbtest.HideTable(t, f.db, table)

			w := f.get(f.contact.ID, "")
			assert.Equal(t, http.StatusInternalServerError, w.Code)
			assert.NotContains(t, w.Header().Get("Content-Type"), "markdown")
			assert.Empty(t, w.Header().Get("Content-Disposition"))
		})
	}
}

func TestExportContactMarkdown_CorruptEntityCoreIsAnError(t *testing.T) {
	f := newMDFixture(t)
	logtest.AllowWarnings(t, "a corrupt entity core makes the export fail")
	ent := models.Entity{UserID: f.user.ID, Kind: models.EntityKindOrganisation, Name: "Org", Sensitivity: "normal"}
	require.NoError(t, ent.SetCore(&models.OrganisationCore{Organization: contactmodel.Organization{Name: "Org"}}))
	require.NoError(t, f.db.Create(&ent).Error)
	require.NoError(t, f.db.Exec(`UPDATE entities SET core = ? WHERE id = ?`, "{not json", ent.ID).Error)
	require.NoError(t, f.db.Create(&models.ContactEntityLink{UserID: f.user.ID, ContactVCardUID: f.contact.VCardUID, EntityID: ent.ID, Kind: "organisation", Role: "employee"}).Error)
	assert.Equal(t, http.StatusInternalServerError, f.get(f.contact.ID, "").Code)
}

func TestExportContactMarkdown_EntityKindsRenderTheirDetails(t *testing.T) {
	f := newMDFixture(t)
	uid := f.contact.VCardUID
	mk := func(kind string, core any, name, role string) {
		e := models.Entity{UserID: f.user.ID, Kind: kind, Name: name, Sensitivity: "normal"}
		require.NoError(t, e.SetCore(core))
		require.NoError(t, f.db.Create(&e).Error)
		require.NoError(t, f.db.Create(&models.ContactEntityLink{UserID: f.user.ID, ContactVCardUID: uid, EntityID: e.ID, Kind: kind, Role: role, RoleLabel: "Custom role"}).Error)
	}
	mk(models.EntityKindOrganisation, &models.OrganisationCore{Organization: contactmodel.Organization{Name: "Acme"}, URL: "https://acme.example", Notes: "big"}, "Acme", "employee")
	mk(models.EntityKindPlace, &models.PlaceCore{Address: contactmodel.Address{Full: "5 High St"}, Notes: "cosy"}, "Cottage", "resident")
	by, dy := 2010, 2020
	mk(models.EntityKindPet, &models.PetCore{Species: "Dog", Breed: "Lab", Birth: &contactmodel.PartialDate{Year: &by}, Death: &contactmodel.PartialDate{Year: &dy}}, "Rex", "owner")
	// Role falls back to the humanised token when no label is set.
	e := models.Entity{UserID: f.user.ID, Kind: models.EntityKindPet, Name: "Tom", Sensitivity: "normal"}
	require.NoError(t, e.SetCore(&models.PetCore{}))
	require.NoError(t, f.db.Create(&e).Error)
	require.NoError(t, f.db.Create(&models.ContactEntityLink{UserID: f.user.ID, ContactVCardUID: uid, EntityID: e.ID, Kind: "pet", Role: "carer"}).Error)

	body := f.export("")
	for _, want := range []string{
		"## Organisations", "- **Acme** — Custom role", "  - Website: https://acme.example", "  - Notes: big",
		"## Places", "- **Cottage** — Custom role", "  - Address: 5 High St", "  - Notes: cosy",
		"## Pets", "- **Rex** — Custom role", "  - Species: Dog", "  - Breed: Lab", "  - Born: 2010", "  - Died: 2020",
		"- **Tom** — carer",
	} {
		assert.Contains(t, body, want)
	}
}

func TestExportContactMarkdown_RequiresAuthenticatedUser(t *testing.T) {
	gin.SetMode(gin.ReleaseMode)
	db, _ := setupRouter(t)
	r := gin.New()
	r.Use(func(c *gin.Context) { c.Set("db", db); c.Next() })
	r.GET("/contacts/:id/export.md", ExportContactMarkdown)
	req, _ := http.NewRequest(http.MethodGet, "/contacts/1/export.md", nil)
	w := httptest.NewRecorder()
	r.ServeHTTP(w, req)
	assert.Equal(t, http.StatusUnauthorized, w.Code)
	assert.Empty(t, w.Header().Get("Content-Disposition"))
}
