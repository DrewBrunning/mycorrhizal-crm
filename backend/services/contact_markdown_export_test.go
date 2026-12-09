package services

import (
	"encoding/json"
	"strings"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"

	"mycorrhizal/contactmodel"
	"mycorrhizal/i18n"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
)

func mdSeed(t *testing.T) (*markdownBuilder, models.User, models.Contact) {
	t.Helper()
	db := dbtest.New(t)
	user := models.User{Username: "md", Password: "password123", Email: "md@example.com"}
	require.NoError(t, db.Create(&user).Error)
	c := models.Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&c).Error)
	return &markdownBuilder{db: db, userID: user.ID, contact: &c, lang: "en", allowed: markdownAllowedSensitivities(MarkdownCeilingSecret), doc: nil}, user, c
}

func TestFieldValueStrings(t *testing.T) {
	require.NoError(t, i18n.Init())
	b := &markdownBuilder{lang: "en"}
	cases := map[string][]string{
		`"x"`:                {"x"},
		`""`:                 nil,
		`null`:               nil,
		`true`:               {"Yes"},
		`false`:              {"No"},
		`3`:                  {"3"},
		`3.25`:               {"3.25"},
		`["a", "", 2, null]`: {"a", "2"},
		`{"k":"v"}`:          {`{"k":"v"}`},
		`not json`:           nil,
	}
	for raw, want := range cases {
		assert.Equal(t, want, b.fieldValueStrings(json.RawMessage(raw)), raw)
	}
	b.lang = "fr"
	assert.Equal(t, []string{"Oui"}, b.fieldValueStrings(json.RawMessage(`true`)))
}

func TestBuildContactMarkdown_ShapesEveryScopedSource(t *testing.T) {
	b, user, c := mdSeed(t)
	db := b.db
	uid := c.VCardUID

	// tags + circles
	tag := models.Tag{UserID: user.ID, Name: "vip"}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&models.ContactTag{UserID: user.ID, TagID: tag.ID, ContactVCardUID: uid}).Error)

	// a field definition with no stored value is skipped
	def := models.FieldDefinition{UserID: user.ID, Label: "Unset", Key: "unset", Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText, Projection: "internal-only", Sensitivity: "normal"}
	require.NoError(t, db.Create(&def).Error)

	// an edge whose other endpoint is not a live contact of the owner is skipped
	require.NoError(t, db.Create(&models.RelationshipEdge{UserID: user.ID, SourceID: uid, TargetID: "00000000-0000-4000-8000-000000000000", Type: "friend_of", Source: "user-confirmed", Status: "confirmed", Confidence: 1}).Error)

	// a link whose entity is hidden by sensitivity is skipped when scope is normal
	ent := models.Entity{UserID: user.ID, Kind: models.EntityKindOrganisation, Name: "Secret Org", Sensitivity: "secret"}
	require.NoError(t, ent.SetCore(&models.OrganisationCore{Organization: contactmodel.Organization{Name: "Secret Org"}}))
	require.NoError(t, db.Create(&ent).Error)
	require.NoError(t, db.Create(&models.ContactEntityLink{UserID: user.ID, ContactVCardUID: uid, EntityID: ent.ID, Kind: "organisation", Role: "employee", Sensitivity: "normal"}).Error)

	// preferences: hobby (rendered under Interests) is skipped, dislike and level are kept
	lvl := "high"
	require.NoError(t, db.Create(&models.Preference{UserID: user.ID, EntityID: uid, Category: models.PreferenceCategoryHobby, Value: "Chess", Sensitivity: "normal"}).Error)
	require.NoError(t, db.Create(&models.Preference{UserID: user.ID, EntityID: uid, Category: models.PreferenceCategoryHobby, Key: models.PreferenceKeyDislike, Value: "Golf", Sensitivity: "normal"}).Error)
	require.NoError(t, db.Create(&models.Preference{UserID: user.ID, EntityID: uid, Category: "food", Value: "Tea", Level: &lvl, Sensitivity: "normal"}).Error)

	// occasion anchor is only used when month and day are both set
	m, d := 12, 25
	require.NoError(t, db.Create(&models.OccasionObligation{UserID: user.ID, EntityID: uid, Kind: "custom", Label: "Anchored", Active: true, AnchorMonth: &m, AnchorDay: &d, Sensitivity: "normal"}).Error)
	require.NoError(t, db.Create(&models.OccasionObligation{UserID: user.ID, EntityID: uid, Kind: "custom", Label: "Half", Active: true, AnchorMonth: &m, Sensitivity: "normal"}).Error)

	out, err := BuildContactMarkdown(db, user.ID, &c, "", MarkdownCeilingNormal)
	require.NoError(t, err)
	assert.Equal(t, "en", out.Language)
	assert.Equal(t, "Ada", out.DisplayName)
	md := out.Markdown
	assert.Contains(t, md, "- **Tags:** vip")
	assert.NotContains(t, md, "Unset")
	assert.NotContains(t, md, "Secret Org")
	assert.Equal(t, 1, strings.Count(md, "Chess"), "a hobby appears once, under Interests")
	assert.NotContains(t, md, "**hobby:**")
	assert.Contains(t, md, "- **hobby / dislike:** Golf")
	assert.Equal(t, 1, strings.Count(md, "vip"), "a tag is not repeated as a keyword")
	assert.Contains(t, md, "- **food:** Tea (high)")
	assert.Contains(t, md, "- **Anchored** — every year on --12-25")
	assert.Contains(t, md, "- **Half**\n")
	assert.NotContains(t, md, "friend of")
}

func TestBuildContactMarkdown_ContactNamesFailureSurfaces(t *testing.T) {
	b, _, _ := mdSeed(t)
	dbtest.HideTable(t, b.db, "contacts")
	_, err := b.contactNames([]string{"x"})
	assert.Error(t, err)
	names, err := b.contactNames(nil)
	assert.NoError(t, err)
	assert.Empty(t, names)
}

func TestBuildContactMarkdown_UnknownUserIsAnError(t *testing.T) {
	db := dbtest.New(t)
	_, err := BuildContactMarkdown(db, 424242, &models.Contact{}, "", MarkdownCeilingNormal)
	assert.Error(t, err)
}

func TestBuildContactMarkdown_MeMarkerAndLanguageFallback(t *testing.T) {
	b, user, c := mdSeed(t)
	require.NoError(t, b.db.Model(&models.User{}).Where("id = ?", user.ID).Updates(map[string]any{"self_contact_vcard_uid": c.VCardUID, "language": "zz"}).Error)
	out, err := BuildContactMarkdown(b.db, user.ID, &c, "", MarkdownCeilingNormal)
	require.NoError(t, err)
	assert.Contains(t, out.Markdown, "- **Status:** This is me")
	assert.Equal(t, "en", out.Language)
}

func TestMarkdownDisplayName(t *testing.T) {
	assert.Equal(t, "Dr Ada M Lovelace Jr", markdownDisplayName(&models.Contact{Prefix: "Dr", Firstname: "Ada", MiddleName: "M", Lastname: "Lovelace", Suffix: "Jr"}))
	assert.Equal(t, "Ada", markdownDisplayName(&models.Contact{Firstname: "Ada"}))
	assert.Equal(t, "", markdownDisplayName(&models.Contact{}))
}

func TestBuildContactMarkdownForMCP_NeverIncludesSecret(t *testing.T) {
	b, user, c := mdSeed(t)
	db := b.db
	uid := c.VCardUID
	for _, s := range []string{"normal", "private", "secret"} {
		def := models.FieldDefinition{UserID: user.ID, Label: "Field-" + s, Key: "f_" + s, Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText, Projection: "internal-only", Sensitivity: s}
		require.NoError(t, db.Create(&def).Error)
		require.NoError(t, db.Create(&models.FieldValue{FieldDefinitionID: def.ID, UserID: user.ID, EntityID: uid, Value: json.RawMessage(`"Value-` + s + `"`)}).Error)
		require.NoError(t, db.Create(&models.Preference{UserID: user.ID, EntityID: uid, Category: "food", Key: "k" + s, Value: "Pref-" + s, Sensitivity: s}).Error)
		require.NoError(t, db.Create(&models.OccasionObligation{UserID: user.ID, EntityID: uid, Kind: "custom", Label: "Occ-" + s, Active: true, Sensitivity: s}).Error)
		third := models.Contact{UserID: user.ID, Firstname: "Rel-" + s}
		require.NoError(t, db.Create(&third).Error)
		require.NoError(t, db.Create(&models.RelationshipEdge{UserID: user.ID, SourceID: uid, TargetID: third.VCardUID, Type: "friend_of", Source: "user-confirmed", Status: "confirmed", Confidence: 1, Sensitivity: s}).Error)
		ent := models.Entity{UserID: user.ID, Kind: models.EntityKindOrganisation, Name: "Org-" + s, Sensitivity: s}
		require.NoError(t, ent.SetCore(&models.OrganisationCore{Organization: contactmodel.Organization{Name: "Org-" + s}}))
		require.NoError(t, db.Create(&ent).Error)
		require.NoError(t, db.Create(&models.ContactEntityLink{UserID: user.ID, ContactVCardUID: uid, EntityID: ent.ID, Kind: "organisation", Role: "employee", Sensitivity: s}).Error)
	}
	card := contactmodel.Card{
		Addresses: []contactmodel.Address{
			{ID: "a1", Full: "Normal St", Sensitivity: "normal"},
			{ID: "a2", Full: "Private St", Sensitivity: "private"},
			{ID: "a3", Full: "Secret St", Sensitivity: "secret"},
		},
		PersonalInfo: []contactmodel.PersonalInfo{
			{ID: "p1", Kind: "hobby", Value: "HobbyNormal"}, {ID: "p2", Kind: "hobby", Value: "HobbyPrivate"}, {ID: "p3", Kind: "hobby", Value: "HobbySecret"},
		},
	}
	env := contactmodel.CRMEnvelope{PersonalInfoMeta: map[string]contactmodel.PersonalInfoMeta{
		"p2": {Sensitivity: "private"}, "p3": {Sensitivity: "secret"},
	}}
	cj, _ := json.Marshal(card)
	ej, _ := json.Marshal(env)
	require.NoError(t, db.Model(&models.Contact{}).Where("id = ?", c.ID).Updates(map[string]any{"card": string(cj), "crm": string(ej)}).Error)
	require.NoError(t, db.First(&c, c.ID).Error)

	secrets := []string{"Field-secret", "Value-secret", "Pref-secret", "Occ-secret", "Rel-secret", "Org-secret", "Secret St", "HobbySecret"}
	privates := []string{"Field-private", "Value-private", "Pref-private", "Occ-private", "Rel-private", "Org-private", "Private St", "HobbyPrivate"}
	normals := []string{"Field-normal", "Pref-normal", "Occ-normal", "Rel-normal", "Org-normal", "Normal St", "HobbyNormal"}

	with, err := BuildContactMarkdownForMCP(db, user.ID, &c, "", true)
	require.NoError(t, err)
	without, err := BuildContactMarkdownForMCP(db, user.ID, &c, "", false)
	require.NoError(t, err)
	for _, n := range normals {
		assert.Contains(t, with.Markdown, n)
		assert.Contains(t, without.Markdown, n)
	}
	for _, p := range privates {
		assert.Contains(t, with.Markdown, p, "private is included when the scope grants it")
		assert.NotContains(t, without.Markdown, p)
	}
	for _, sct := range secrets {
		assert.NotContains(t, with.Markdown, sct, "secret must never reach the MCP-facing output")
		assert.NotContains(t, without.Markdown, sct)
	}

	// The REST/vCard pattern is the only path that can reach secret, and an
	// unknown ceiling fails closed to normal.
	all, err := BuildContactMarkdown(db, user.ID, &c, "", MarkdownCeilingForRESTFlag(true))
	require.NoError(t, err)
	for _, sct := range secrets {
		assert.Contains(t, all.Markdown, sct)
	}
	closed, err := BuildContactMarkdown(db, user.ID, &c, "", "bogus")
	require.NoError(t, err)
	for _, x := range append(privates, secrets...) {
		assert.NotContains(t, closed.Markdown, x)
	}
	assert.Equal(t, MarkdownCeilingNormal, MarkdownCeilingForRESTFlag(false))
}

// TestBuildContactMarkdown_RelationToTrashedContactIsOmitted pins the current
// behaviour for an edge whose other endpoint is soft-deleted (#3419). The
// relation builder resolves names from live contacts only (contactNames uses
// GORM's soft-delete scope), so an edge with a missing endpoint is dropped
// rather than rendered with a blank or fabricated name. The renderer has no
// relation-level unknown-name fallback today, so the section is absent entirely;
// the live edge alongside it proves the relation path itself still works.
func TestBuildContactMarkdown_RelationToTrashedContactIsOmitted(t *testing.T) {
	b, user, c := mdSeed(t)
	db := b.db

	live := models.Contact{UserID: user.ID, Firstname: "Live", Lastname: "Relation"}
	trashed := models.Contact{UserID: user.ID, Firstname: "Trashed", Lastname: "Relation"}
	require.NoError(t, db.Create(&live).Error)
	require.NoError(t, db.Create(&trashed).Error)
	for _, target := range []string{live.VCardUID, trashed.VCardUID} {
		require.NoError(t, db.Create(&models.RelationshipEdge{
			UserID: user.ID, SourceID: c.VCardUID, TargetID: target,
			Type: "friend_of", Source: "user-confirmed", Status: models.RelationshipStatusConfirmed, Confidence: 1,
		}).Error)
	}
	require.NoError(t, db.Delete(&trashed).Error)

	out, err := BuildContactMarkdown(db, user.ID, &c, "", MarkdownCeilingNormal)
	require.NoError(t, err, "a relation to a soft-deleted contact must not panic")

	assert.NotContains(t, out.Markdown, "Trashed", "the soft-deleted endpoint's name must not appear")
	assert.NotContains(t, out.Markdown, "Trashed Relation")
	assert.Contains(t, out.Markdown, "Live Relation", "the live edge still renders")
	assert.Equal(t, 1, strings.Count(out.Markdown, "friend of"), "only the live edge renders")
	assert.NotContains(t, out.Markdown, "Unnamed contact", "no fabricated unknown-name placeholder")
}

// TestBuildContactMarkdown_RetiredCustomFieldOmitted pins ADR 0046: retiring a
// definition hides its value from the Markdown export even though the value row
// is deliberately preserved for a later restore (#3419).
func TestBuildContactMarkdown_RetiredCustomFieldOmitted(t *testing.T) {
	b, user, c := mdSeed(t)
	def := models.FieldDefinition{
		UserID: user.ID, Label: "Retired Label", Key: "retired_label",
		Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText,
		Projection: "internal-only", Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, b.db.Create(&def).Error)
	require.NoError(t, b.db.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: c.VCardUID,
		Value: json.RawMessage(`"Retired Value"`),
	}).Error)

	out, err := BuildContactMarkdown(b.db, user.ID, &c, "", MarkdownCeilingNormal)
	require.NoError(t, err)
	assert.Contains(t, out.Markdown, "Retired Label")
	assert.Contains(t, out.Markdown, "Retired Value")

	require.NoError(t, b.db.Model(&models.FieldDefinition{}).Where("id = ?", def.ID).
		Update("retired_at", time.Now().UTC()).Error)

	out, err = BuildContactMarkdown(b.db, user.ID, &c, "", MarkdownCeilingNormal)
	require.NoError(t, err)
	assert.NotContains(t, out.Markdown, "Retired Label")
	assert.NotContains(t, out.Markdown, "Retired Value")
}
