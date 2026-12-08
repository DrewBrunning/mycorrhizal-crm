package services

import (
	"strings"
	"testing"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestSearchCustomFields_ExcerptShapes(t *testing.T) {
	long := strings.Repeat("longword ", 40)
	assert.Equal(t, searchExcerptMaxRunes+1, len([]rune(customFieldExcerpt("string", `"`+long+`"`, "longword"))), "truncated with an ellipsis")
	assert.Equal(t, "No", customFieldExcerpt("boolean", `false`, "no"))
	assert.Equal(t, "3.5", customFieldExcerpt("number", `3.5`, "3.5"))
	assert.Equal(t, "", customFieldExcerpt("string", `[null,{"a":1}]`, "x"), "unrenderable elements are skipped")
	assert.Equal(t, "b", customFieldExcerpt("string", `["a","b"]`, "b"))
	assert.Equal(t, "a", customFieldExcerpt("string", `["a","b"]`, "zzz"), "no element matches: the first one")
	assert.Equal(t, "", customFieldExcerpt("string", `raw`, "raw"), "non-JSON renders nothing")
}

func TestSearchCustomFields_SecondMatchingFieldAndEmptyTerm(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-two")
	a := cfContact(t, db, u.ID, "Alice")
	d1 := cfDef(t, db, u.ID, "contact", "one", "string", "normal", models.FieldConstraints{})
	d2 := cfDef(t, db, u.ID, "contact", "two", "string", "normal", models.FieldConstraints{})
	cfVal(t, db, d1, a.VCardUID, `"sharedtoken one"`)
	cfVal(t, db, d2, a.VCardUID, `"sharedtoken two"`)
	res, err := Search(db, u.ID, "sharedtoken", 0, nil)
	require.NoError(t, err)
	require.Len(t, res.Contacts, 1, "one hit even when two fields match")

	m, err := customFieldMatches(db, u.ID, "   ", true, []string{a.VCardUID}, customFieldContactTargets)
	require.NoError(t, err)
	assert.Empty(t, m)
	rows, err := fillFromFieldOnlyContacts(db, u.ID, "  ", true, "", nil, "SELECT 1", nil, 5, 0)
	require.NoError(t, err)
	assert.Empty(t, rows)
	ents, err := searchEntityFieldOnlyHits(db, u.ID, "  ", 5, 0)
	require.NoError(t, err)
	assert.Empty(t, ents)
}

func TestSearchCustomFields_PagingBeyondNameHits(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-page")
	d := cfDef(t, db, u.ID, "contact", "k", "string", "normal", models.FieldConstraints{})
	for _, n := range []string{"Aa", "Bb", "Cc"} {
		c := cfContact(t, db, u.ID, n)
		cfVal(t, db, d, c.VCardUID, `"pageword"`)
	}
	cfContact(t, db, u.ID, "Pageword") // the one name hit
	od := cfDef(t, db, u.ID, "organisation", "k", "string", "normal", models.FieldConstraints{})
	for _, n := range []string{"Ent1", "Ent2"} {
		e := entMake(t, db, u.ID, models.EntityKindOrganisation, n)
		cfVal(t, db, od, e.ID, `"pageword"`)
	}
	entMake(t, db, u.ID, models.EntityKindOrganisation, "Pageword Org")

	// Offset 2 starts past the single name hit: only field-only rows remain.
	res, err := SearchPageScoped(db, u.ID, "pageword", 2, 2, nil, true)
	require.NoError(t, err)
	assert.Len(t, res.Contacts, 2)
	res, err = SearchPage(db, u.ID, "pageword", 5, 3, nil)
	require.NoError(t, err)
	assert.Len(t, res.Contacts, 1, "the last field-only contact")
	assert.Empty(t, res.Entities)
	res, err = SearchPage(db, u.ID, "pageword", 1, 2, nil)
	require.NoError(t, err)
	assert.Len(t, res.Entities, 1, "entity page starting past the name hits is filled by field-only entities")
	// Household-style clause with the sensitive-address path and offset past hits.
	res, err = SearchPageScoped(db, u.ID, "pageword", 5, 4, nil, false)
	require.NoError(t, err)
	assert.Empty(t, res.Contacts)
}

func TestSearchCustomFields_IndexErrorsPropagate(t *testing.T) {
	db := newSearchDB(t)
	u := cfUser(t, db, "cf-err")
	cfContact(t, db, u.ID, "Errword")
	entMake(t, db, u.ID, models.EntityKindPet, "Errword Pet")
	require.NoError(t, db.Exec("DROP TRIGGER field_values_fts_ai").Error)
	require.NoError(t, db.Exec("DROP TRIGGER field_values_fts_au").Error)
	require.NoError(t, db.Exec("DROP TRIGGER field_values_fts_ad").Error)
	require.NoError(t, db.Exec("DROP TRIGGER field_definitions_fts_au").Error)
	require.NoError(t, db.Exec("DROP TRIGGER field_definitions_fts_ad").Error)
	require.NoError(t, db.Exec("DROP TABLE field_values_fts").Error)

	for _, limit := range []int{1, 5} { // 1: page full of name hits, so the enrichment query errors; 5: the field-only query errors first
		_, err := SearchPageScoped(db, u.ID, "errword", limit, 0, nil, true)
		assert.Error(t, err, "contacts, limit %d", limit)
		_, err = SearchPage(db, u.ID, "errword", limit, 0, nil)
		assert.Error(t, err, "entities, limit %d", limit)
	}
	_, err := SearchPage(db, u.ID, "errword", 5, 3, nil)
	assert.Error(t, err, "past the name hits")
	// The entities leg directly (SearchPageScoped fails first above).
	_, err = searchEntitiesWithFields(db, u.ID, "errword", 1, 0)
	assert.Error(t, err, "annotate step")
	_, err = searchEntitiesWithFields(db, u.ID, "errword", 5, 0)
	assert.Error(t, err, "field-only step")
	_, err = searchEntitiesWithFields(db, u.ID, "errword", 5, 3)
	assert.Error(t, err, "field-only step past the name hits")
	require.NoError(t, db.Exec("DROP TABLE entities_fts").Error)
	_, err = searchEntitiesWithFields(db, u.ID, "errword", 5, 3)
	assert.Error(t, err, "name step")
	_, err = CheckSearchIndexConsistency(db)
	assert.Error(t, err)
	_, err = RebuildSearchIndexReport(db)
	assert.Error(t, err)
}
