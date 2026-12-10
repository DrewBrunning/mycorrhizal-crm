package services

import (
	"context"
	"testing"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #3158: custom-field values are searchable, sensitivity-safe.

func cfUser(t *testing.T, db *gorm.DB, name string) models.User {
	t.Helper()
	u := models.User{Username: name, Password: "password123!A", Email: name + "@example.com"}
	require.NoError(t, db.Create(&u).Error)
	return u
}

func cfDef(t *testing.T, db *gorm.DB, userID uint, target, key, typ, sens string, c models.FieldConstraints) models.FieldDefinition {
	t.Helper()
	d := models.FieldDefinition{UserID: userID, Label: "L-" + key, Key: key, Target: target, Type: typ, Sensitivity: sens, Constraints: c}
	require.NoError(t, db.Create(&d).Error)
	return d
}

func cfVal(t *testing.T, db *gorm.DB, d models.FieldDefinition, entityID, raw string) models.FieldValue {
	t.Helper()
	v := models.FieldValue{FieldDefinitionID: d.ID, UserID: d.UserID, EntityID: entityID, Value: []byte(raw)}
	require.NoError(t, db.Create(&v).Error)
	return v
}

func cfContact(t *testing.T, db *gorm.DB, userID uint, first string) models.Contact {
	t.Helper()
	c := models.Contact{UserID: userID, Firstname: first}
	require.NoError(t, db.Create(&c).Error)
	return c
}

func cfFirstnames(hits []SearchContactHit) []string {
	out := []string{}
	for _, h := range hits {
		out = append(out, h.Firstname)
	}
	return out
}

func TestSearchCustomFields_NormalValueFindsContactWithLabelAndExcerpt(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-normal")
	alice := cfContact(t, db, u.ID, "Alice")
	cfContact(t, db, u.ID, "Bob")
	d := cfDef(t, db, u.ID, "contact", "school", "string", "normal", models.FieldConstraints{})
	cfVal(t, db, d, alice.VCardUID, `"Hogwarts Academy of Magic"`)

	res, err := Search(db, u.ID, "hogwarts", 0, nil)
	require.NoError(t, err)
	require.Len(t, res.Contacts, 1)
	h := res.Contacts[0]
	assert.Equal(t, "Alice", h.Firstname)
	assert.Equal(t, "L-school", h.MatchedField)
	assert.Equal(t, "normal", h.MatchedFieldSensitivity)
	assert.Contains(t, h.Excerpt, "Hogwarts")
	assert.Contains(t, h.MatchedOn, SearchMatchCustomField)

	// Prefix, case-insensitive, multi-token AND within one value.
	res, err = Search(db, u.ID, "HOGW academy", 0, nil)
	require.NoError(t, err)
	assert.Equal(t, []string{"Alice"}, cfFirstnames(res.Contacts))
}

func TestSearchCustomFields_SecretNeverIndexedOnAnySurface(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-secret")
	alice := cfContact(t, db, u.ID, "Alice")
	d := cfDef(t, db, u.ID, "contact", "pin", "text", "secret", models.FieldConstraints{})
	cfVal(t, db, d, alice.VCardUID, `"zebracodeword"`)

	var n int64
	require.NoError(t, db.Raw("SELECT COUNT(*) FROM field_values_fts WHERE field_values_fts MATCH 'zebracodeword'").Scan(&n).Error)
	assert.Zero(t, n, "a secret value must not be in the index at all")
	for _, sens := range []bool{true, false} {
		res, err := SearchPageScoped(db, u.ID, "zebracodeword", 0, 0, nil, sens)
		require.NoError(t, err)
		assert.Empty(t, res.Contacts)
	}
}

func TestSearchCustomFields_PrivateIsLabelOnlyAndOnlyForSensitiveSurfaces(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-private")
	alice := cfContact(t, db, u.ID, "Alice")
	d := cfDef(t, db, u.ID, "contact", "diet", "text", "private", models.FieldConstraints{})
	cfVal(t, db, d, alice.VCardUID, `"quokkacodeword"`)

	res, err := SearchPageScoped(db, u.ID, "quokkacodeword", 0, 0, nil, true)
	require.NoError(t, err)
	require.Len(t, res.Contacts, 1)
	h := res.Contacts[0]
	assert.Equal(t, "L-diet", h.MatchedField)
	assert.Equal(t, "private", h.MatchedFieldSensitivity)
	assert.Empty(t, h.Excerpt, "never the value")
	assert.Empty(t, h.Snippet, "never a snippet of the value")

	// A surface without private access learns nothing: no contact, no count.
	res, err = SearchPageScoped(db, u.ID, "quokkacodeword", 0, 0, nil, false)
	require.NoError(t, err)
	assert.Empty(t, res.Contacts)
	assert.Empty(t, res.Entities)
}

func TestSearchCustomFields_PrivateMatchDoesNotAddFieldToNormalHit(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-mixed")
	alice := cfContact(t, db, u.ID, "Alice")
	priv := cfDef(t, db, u.ID, "contact", "diet", "text", "private", models.FieldConstraints{})
	cfVal(t, db, priv, alice.VCardUID, `"sharedword secretish"`)

	// Alice is found by name on the scoped surface; the private field must not
	// be named even though the query also matches it.
	res, err := SearchPageScoped(db, u.ID, "alice", 0, 0, nil, false)
	require.NoError(t, err)
	require.Len(t, res.Contacts, 1)
	assert.Empty(t, res.Contacts[0].MatchedField)
	assert.Empty(t, res.Contacts[0].Excerpt)
}

func TestSearchCustomFields_CrossAccountAndSoftDeletedContact(t *testing.T) {
	db := newSearchDB(t)
	u1 := cfUser(t, db, "cf-own")
	u2 := cfUser(t, db, "cf-other")
	a := cfContact(t, db, u1.ID, "Alice")
	d := cfDef(t, db, u1.ID, "contact", "school", "string", "normal", models.FieldConstraints{})
	cfVal(t, db, d, a.VCardUID, `"Narwhalton"`)

	res, err := Search(db, u2.ID, "narwhalton", 0, nil)
	require.NoError(t, err)
	assert.Empty(t, res.Contacts)

	require.NoError(t, db.Delete(&a).Error)
	res, err = Search(db, u1.ID, "narwhalton", 0, nil)
	require.NoError(t, err)
	assert.Empty(t, res.Contacts, "a soft-deleted contact is not found by its field values")
}

func TestSearchCustomFields_RetireRestorePurgeAndRename(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-life")
	a := cfContact(t, db, u.ID, "Alice")
	d := cfDef(t, db, u.ID, "contact", "school", "string", "normal", models.FieldConstraints{})
	cfVal(t, db, d, a.VCardUID, `"Narwhalton"`)
	svc := NewCustomFieldService(db)
	ctx := context.Background()

	found := func() []SearchContactHit {
		res, err := Search(db, u.ID, "narwhalton", 0, nil)
		require.NoError(t, err)
		return res.Contacts
	}
	require.Len(t, found(), 1)

	// Rename: the new label is what the hit names, with no reindex needed.
	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", d.ID).Update("label", "Alma mater").Error)
	require.Len(t, found(), 1)
	assert.Equal(t, "Alma mater", found()[0].MatchedField)

	_, appErr := svc.Retire(ctx, u.ID, d.ID)
	require.Nil(t, appErr)
	assert.Empty(t, found(), "retire removes the search rows")
	var n int64
	require.NoError(t, db.Raw("SELECT COUNT(*) FROM field_values_fts").Scan(&n).Error)
	assert.Zero(t, n)

	_, appErr = svc.Restore(ctx, u.ID, d.ID)
	require.Nil(t, appErr)
	assert.Len(t, found(), 1, "restore re-adds them")

	_, appErr = svc.Retire(ctx, u.ID, d.ID)
	require.Nil(t, appErr)
	_, appErr = svc.Purge(ctx, u.ID, d.ID, d.Key)
	require.Nil(t, appErr)
	assert.Empty(t, found())
	require.NoError(t, db.Raw("SELECT COUNT(*) FROM field_values_fts").Scan(&n).Error)
	assert.Zero(t, n)
}

func TestSearchCustomFields_SensitivityChangeReindexes(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-sens")
	a := cfContact(t, db, u.ID, "Alice")
	d := cfDef(t, db, u.ID, "contact", "school", "string", "normal", models.FieldConstraints{})
	cfVal(t, db, d, a.VCardUID, `"Narwhalton"`)
	setSens := func(s string) {
		require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", d.ID).Update("sensitivity", s).Error)
	}
	hit := func(sensitive bool) []SearchContactHit {
		res, err := SearchPageScoped(db, u.ID, "narwhalton", 0, 0, nil, sensitive)
		require.NoError(t, err)
		return res.Contacts
	}

	require.Len(t, hit(false), 1)
	setSens("private")
	assert.Empty(t, hit(false), "normal -> private: the scoped surface loses it at once")
	require.Len(t, hit(true), 1)
	assert.Empty(t, hit(true)[0].Excerpt)
	setSens("secret")
	assert.Empty(t, hit(true), "-> secret: gone everywhere")
	setSens("normal")
	require.Len(t, hit(false), 1, "secret -> normal: indexed again")
}

func TestSearchCustomFields_TypedValues(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-typed")
	a := cfContact(t, db, u.ID, "Alice")
	b := cfContact(t, db, u.ID, "Bob")
	c := cfContact(t, db, u.ID, "Carol")
	enum := cfDef(t, db, u.ID, "contact", "diet", "enum", "normal", models.FieldConstraints{Values: []string{"Vegetarian", "Pescatarian"}})
	cfVal(t, db, enum, a.VCardUID, `"Vegetarian"`)
	date := cfDef(t, db, u.ID, "contact", "met", "date", "normal", models.FieldConstraints{})
	cfVal(t, db, date, b.VCardUID, `"2024-03-05"`)
	num := cfDef(t, db, u.ID, "contact", "shoe", "number", "normal", models.FieldConstraints{})
	cfVal(t, db, num, c.VCardUID, `4271`)
	boolean := cfDef(t, db, u.ID, "contact", "vip", "boolean", "normal", models.FieldConstraints{})
	cfVal(t, db, boolean, a.VCardUID, `true`)
	multi := cfDef(t, db, u.ID, "contact", "langs", "string", "normal", models.FieldConstraints{Multi: true})
	cfVal(t, db, multi, c.VCardUID, `["Swahili","Quechua"]`)
	yearless := cfDef(t, db, u.ID, "contact", "bday", "date", "normal", models.FieldConstraints{})
	cfVal(t, db, yearless, a.VCardUID, `"--12-25"`)

	cases := []struct{ q, want, label, excerptHas string }{
		{"vegetarian", "Alice", "L-diet", "Vegetarian"},
		{"march 5 2024", "Bob", "L-met", "2024-03-05"},
		{"2024-03-05", "Bob", "L-met", "2024-03-05"},
		{"4271", "Carol", "L-shoe", "4271"},
		{"swahili", "Carol", "L-langs", "Swahili"},
		{"quechua", "Carol", "L-langs", "Quechua"},
		{"december 25", "Alice", "L-bday", "--12-25"},
	}
	for _, tc := range cases {
		res, err := Search(db, u.ID, tc.q, 0, nil)
		require.NoError(t, err, tc.q)
		require.Len(t, res.Contacts, 1, tc.q)
		assert.Equal(t, tc.want, res.Contacts[0].Firstname, tc.q)
		assert.Equal(t, tc.label, res.Contacts[0].MatchedField, tc.q)
		assert.Contains(t, res.Contacts[0].Excerpt, tc.excerptHas, tc.q)
	}
	res, err := Search(db, u.ID, "yes", 0, nil)
	require.NoError(t, err)
	require.Len(t, res.Contacts, 1)
	assert.Equal(t, "L-vip", res.Contacts[0].MatchedField)
	assert.Equal(t, "Yes", res.Contacts[0].Excerpt)
	// The excerpt of a multi-value is the matching element, not the list.
	res, err = Search(db, u.ID, "quechua", 0, nil)
	require.NoError(t, err)
	assert.Equal(t, "Quechua", res.Contacts[0].Excerpt)
}

func TestSearchCustomFields_EnumValuesAddedLaterAreSearchable(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-enum")
	a := cfContact(t, db, u.ID, "Alice")
	svc := NewCustomFieldService(db)
	d := cfDef(t, db, u.ID, "contact", "diet", "enum", "normal", models.FieldConstraints{Values: []string{"Vegan"}})
	cfVal(t, db, d, a.VCardUID, `"Vegan"`)
	_, appErr := svc.Update(context.Background(), u.ID, d.ID, models.FieldDefinitionInput{
		Label: "Diet", Key: "diet", Target: "contact", Type: "enum", Projection: "internal-only", Sensitivity: "normal",
		Constraints: models.FieldConstraints{Values: []string{"Vegan", "Kosher"}},
	})
	require.Nil(t, appErr)
	res, err := Search(db, u.ID, "vegan", 0, nil)
	require.NoError(t, err)
	require.Len(t, res.Contacts, 1)
	assert.Equal(t, "Diet", res.Contacts[0].MatchedField, "a relabel is reflected at once")
}

func TestSearchCustomFields_ValueUpdateAndDeleteReindex(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-upd")
	a := cfContact(t, db, u.ID, "Alice")
	d := cfDef(t, db, u.ID, "contact", "school", "string", "normal", models.FieldConstraints{})
	v := cfVal(t, db, d, a.VCardUID, `"Narwhalton"`)
	require.NoError(t, db.Model(&v).Update("value", []byte(`"Platypusburg"`)).Error)
	res, _ := Search(db, u.ID, "narwhalton", 0, nil)
	assert.Empty(t, res.Contacts)
	res, _ = Search(db, u.ID, "platypusburg", 0, nil)
	assert.Len(t, res.Contacts, 1)
	require.NoError(t, db.Delete(&v).Error)
	res, _ = Search(db, u.ID, "platypusburg", 0, nil)
	assert.Empty(t, res.Contacts)
}

func TestSearchCustomFields_EntityTargetsAndDedupeAndPaging(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-ent")
	org := entMake(t, db, u.ID, models.EntityKindOrganisation, "Acme")
	d := cfDef(t, db, u.ID, "organisation", "sector", "string", "normal", models.FieldConstraints{})
	cfVal(t, db, d, org.ID, `"Aerospace widgets"`)
	pd := cfDef(t, db, u.ID, "organisation", "tax", "string", "private", models.FieldConstraints{})
	cfVal(t, db, pd, org.ID, `"taxcodeword"`)

	res, err := Search(db, u.ID, "widgets", 0, nil)
	require.NoError(t, err)
	require.Len(t, res.Entities, 1)
	assert.Equal(t, "Acme", res.Entities[0].Name)
	assert.Equal(t, "L-sector", res.Entities[0].MatchedField)
	assert.Contains(t, res.Entities[0].Excerpt, "widgets")
	assert.Contains(t, res.Entities[0].MatchedOn, SearchMatchCustomField)

	res, err = Search(db, u.ID, "taxcodeword", 0, nil)
	require.NoError(t, err)
	require.Len(t, res.Entities, 1)
	assert.Empty(t, res.Entities[0].Excerpt)
	assert.Equal(t, "private", res.Entities[0].MatchedFieldSensitivity)

	// Name AND field match: one hit, with the field named.
	d2 := cfDef(t, db, u.ID, "organisation", "alias", "string", "normal", models.FieldConstraints{})
	cfVal(t, db, d2, org.ID, `"Acme Rockets"`)
	res, err = Search(db, u.ID, "acme", 0, nil)
	require.NoError(t, err)
	require.Len(t, res.Entities, 1)
	assert.Equal(t, "L-alias", res.Entities[0].MatchedField)

	// Contacts: name hits first, then field-only hits; paging walks the union once.
	for i := 0; i < 5; i++ {
		c := cfContact(t, db, u.ID, "Pagey"+string(rune('A'+i)))
		cd := cfDef(t, db, u.ID, "contact", "k"+string(rune('a'+i)), "string", "normal", models.FieldConstraints{})
		cfVal(t, db, cd, c.VCardUID, `"pagey token"`)
	}
	holder := cfContact(t, db, u.ID, "Zed")
	zd := cfDef(t, db, u.ID, "contact", "zk", "string", "normal", models.FieldConstraints{})
	cfVal(t, db, zd, holder.VCardUID, `"pagey only via field"`)
	seen := []string{}
	for off := 0; off < 10; off += 2 {
		r, err := SearchPageScoped(db, u.ID, "pagey", 2, off, nil, true)
		require.NoError(t, err)
		seen = append(seen, cfFirstnames(r.Contacts)...)
	}
	assert.Len(t, seen, 6)
	assert.Equal(t, "Zed", seen[5], "field-only hits follow the name hits")
	uniq := map[string]bool{}
	for _, s := range seen {
		uniq[s] = true
	}
	assert.Len(t, uniq, 6, "no contact is repeated across pages")
}

func TestSearchCustomFields_RebuildAndConsistency(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-rebuild")
	a := cfContact(t, db, u.ID, "Alice")
	d := cfDef(t, db, u.ID, "contact", "school", "string", "normal", models.FieldConstraints{})
	cfVal(t, db, d, a.VCardUID, `"Narwhalton"`)
	sd := cfDef(t, db, u.ID, "contact", "pin", "string", "secret", models.FieldConstraints{})
	cfVal(t, db, sd, a.VCardUID, `"hidden"`)

	res, err := CheckSearchIndexConsistency(db)
	require.NoError(t, err)
	assert.True(t, res.Clean(), res.Summary())

	// Corrupt: drop the row (missing), plant a secret row (orphan), skew text.
	require.NoError(t, db.Exec("DELETE FROM field_values_fts").Error)
	res, err = CheckSearchIndexConsistency(db)
	require.NoError(t, err)
	require.False(t, res.Clean())
	assert.Equal(t, FTSDivergenceMissingFromIndex, res.Divergences[0].Class)

	var secretValueID int64
	require.NoError(t, db.Raw("SELECT id FROM field_values WHERE field_definition_id = ?", sd.ID).Scan(&secretValueID).Error)
	require.NoError(t, db.Exec("INSERT INTO field_values_fts(rowid, text, user_id, field_definition_id, entity_id) VALUES (?, 'hidden', ?, ?, ?)", secretValueID, u.ID, sd.ID, a.VCardUID).Error)
	res, _ = CheckSearchIndexConsistency(db)
	classes := map[string]bool{}
	for _, dv := range res.Divergences {
		classes[dv.Class] = true
	}
	assert.True(t, classes[FTSDivergenceOrphanInIndex], "a secret value present in the index is an orphan")

	stats, err := RebuildSearchIndexReport(db)
	require.NoError(t, err)
	assert.EqualValues(t, 1, stats.FieldValues, "the secret value is never rebuilt into the index")
	res, _ = CheckSearchIndexConsistency(db)
	assert.True(t, res.Clean(), res.Summary())

	require.NoError(t, db.Exec("UPDATE field_values_fts SET text = 'skewed' WHERE rowid IN (SELECT rowid FROM field_values_fts LIMIT 1)").Error)
	res, _ = CheckSearchIndexConsistency(db)
	require.False(t, res.Clean())
	assert.Equal(t, FTSDivergenceContentMismatch, res.Divergences[0].Class)
	assert.NotContains(t, res.Summary(), "skewed")
}

// TestSearchCustomFields_HouseholdScopeExcludesFieldOnlyOutsider pins the
// household clause on the custom-field-only fill path (#3419). A contact
// outside the household that matches only through a custom-field value must
// not be pulled in after the name/email/... hits are exhausted: the household
// scope applies to field-only hits too, not just contacts_fts hits.
func TestSearchCustomFields_HouseholdScopeExcludesFieldOnlyOutsider(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-household")
	member := cfContact(t, db, u.ID, "Ann")
	outsider := cfContact(t, db, u.ID, "Zoe")

	household := models.Household{UserID: u.ID, Name: "Scope household", Type: models.HouseholdTypeFamilyUnit}
	require.NoError(t, db.Create(&household).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{
		HouseholdID: household.ID, UserID: u.ID, MemberVCardUID: member.VCardUID, Role: "adult",
	}).Error)

	def := cfDef(t, db, u.ID, "contact", "school", "string", "normal", models.FieldConstraints{})
	cfVal(t, db, def, member.VCardUID, `"Narwhalton"`)
	cfVal(t, db, def, outsider.VCardUID, `"Narwhalton"`)

	all, err := Search(db, u.ID, "narwhalton", 0, nil)
	require.NoError(t, err)
	require.Len(t, all.Contacts, 2, "both contacts are custom-field-only hits without the scope")

	hhID := household.ID
	scoped, err := Search(db, u.ID, "narwhalton", 0, &hhID)
	require.NoError(t, err)
	require.Len(t, scoped.Contacts, 1, "the field-only outsider is outside the household")
	assert.Equal(t, member.VCardUID, scoped.Contacts[0].UID)
	assert.Equal(t, "Ann", scoped.Contacts[0].Firstname)
}

// TestSearchCustomFields_PurgeDeleteTriggerRemovesIndexRows exercises the
// field_definitions_fts_ad trigger (#3419): purging a retired definition must
// leave no field_values_fts row for its value ids and no search-visible copy,
// and the index must remain consistent with canonical data.
func TestSearchCustomFields_PurgeDeleteTriggerRemovesIndexRows(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-purge-trigger")
	contact := cfContact(t, db, u.ID, "Alice")
	def := cfDef(t, db, u.ID, "contact", "school", "string", "normal", models.FieldConstraints{})
	value := cfVal(t, db, def, contact.VCardUID, `"Narwhalton"`)

	var n int64
	require.NoError(t, db.Raw("SELECT COUNT(*) FROM field_values_fts WHERE rowid = ?", value.ID).Scan(&n).Error)
	require.EqualValues(t, 1, n, "the active value is indexed")

	svc := NewCustomFieldService(db)
	ctx := context.Background()
	_, appErr := svc.Retire(ctx, u.ID, def.ID)
	require.Nil(t, appErr)

	// The retire UPDATE trigger already removes the live row. Plant one stale
	// row so the definition DELETE trigger is the thing this test exercises.
	//
	// Deleting the definition also cascades to field_values, which would fire
	// field_values_fts_ad and clean the row anyway. Drop that trigger to pin
	// field_definitions_fts_ad specifically; the migration keeps both because
	// foreign-key actions can be disabled (its own comment).
	require.NoError(t, db.Exec("DROP TRIGGER field_values_fts_ad").Error)
	require.NoError(t, db.Exec(
		"INSERT INTO field_values_fts(rowid, text, user_id, field_definition_id, entity_id) VALUES (?, 'narwhalton', ?, ?, ?)",
		value.ID, u.ID, def.ID, contact.VCardUID).Error)
	require.NoError(t, db.Raw("SELECT COUNT(*) FROM field_values_fts WHERE rowid = ?", value.ID).Scan(&n).Error)
	require.EqualValues(t, 1, n, "stale index row planted")

	_, appErr = svc.Purge(ctx, u.ID, def.ID, def.Key)
	require.Nil(t, appErr)

	var defs, values int64
	require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", def.ID).Count(&defs).Error)
	assert.Zero(t, defs, "the purged definition cannot be found")
	require.NoError(t, db.Model(&models.FieldValue{}).Where("field_definition_id = ?", def.ID).Count(&values).Error)
	assert.Zero(t, values)

	require.NoError(t, db.Raw("SELECT COUNT(*) FROM field_values_fts WHERE rowid = ?", value.ID).Scan(&n).Error)
	assert.Zero(t, n, "field_definitions_fts_ad removed the purged definition's value row")
	require.NoError(t, db.Raw("SELECT COUNT(*) FROM field_values_fts WHERE field_values_fts MATCH ?", "narwhalton").Scan(&n).Error)
	assert.Zero(t, n, "the purged value is no longer searchable")

	cons, err := CheckSearchIndexConsistency(db)
	require.NoError(t, err)
	assert.True(t, cons.Clean(), cons.Summary())
}
