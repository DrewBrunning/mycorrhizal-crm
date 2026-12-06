package models

import (
	"encoding/json"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestApplyRelationshipEdges(t *testing.T) {
	existing := []contactmodel.Relation{{Target: "urn:uuid:z", Relations: []string{"friend"}}}
	require.Equal(t, existing, applyRelationshipEdges(existing, nil, "a"))

	// A type with no vCard home projects nothing.
	nonProjecting := []RelationshipEdge{{SourceID: "a", TargetID: "b", Type: "co_parent_of"}}
	require.Equal(t, existing, applyRelationshipEdges(existing, nonProjecting, "a"))

	edges := []RelationshipEdge{{SourceID: "a", TargetID: "b", Type: "parent_of"}}
	fromSource := applyRelationshipEdges(nil, edges, "a")
	require.NotEmpty(t, fromSource)
	fromTarget := applyRelationshipEdges(nil, edges, "b")
	require.NotEmpty(t, fromTarget)
	assert.NotEqual(t, fromSource, fromTarget, "the two sides read the role differently")

	once := applyRelationshipEdges(nil, edges, "a")
	assert.Equal(t, once, applyRelationshipEdges(once, edges, "a"), "the same edge must not be added twice")
}

func TestApplyTagNames(t *testing.T) {
	require.Equal(t, []string{"existing"}, applyTagNames([]string{"existing"}, nil))
	require.Equal(t, []string{"existing"}, applyTagNames([]string{"existing"}, []string{"existing"}))
	assert.Equal(t, []string{"existing", "new"}, applyTagNames([]string{"existing"}, []string{"", "new"}))
}

func TestApplyPreferenceProjections(t *testing.T) {
	existing := []contactmodel.PersonalInfo{{Kind: "hobby", Value: "chess"}}
	require.Equal(t, existing, applyPreferenceProjections(existing, nil))

	level := "high"
	prefs := []Preference{
		{Value: "chess"}, // already present
		{Key: PreferenceKeyDislike, Value: "parties"}, // never a hobby
		{Value: ""},                     // nothing to project
		{Value: "piano", Level: &level}, // new, with level
		{Value: "piano"},                // duplicate of the previous row
	}
	got := applyPreferenceProjections(existing, prefs)
	assert.Equal(t, []contactmodel.PersonalInfo{
		{Kind: "hobby", Value: "chess"},
		{Kind: "hobby", Value: "piano", Level: "high"},
	}, got)
}

func TestApplyCustomFieldProjections(t *testing.T) {
	existing := []contactmodel.JCardProp{{Name: "x-existing"}}
	require.Equal(t, existing, applyCustomFieldProjections(existing, nil))

	fields := []projectedField{
		{Projection: "vcard:"},           // no property name
		{Projection: "vcard:x-existing"}, // already present
		{Projection: "vcard:X-NEW", FieldValue: FieldValue{Value: json.RawMessage(`"value"`)}},
	}
	got := applyCustomFieldProjections(existing, fields)
	require.Len(t, got, 2)
	assert.Equal(t, "X-NEW", got[1].Name)
}

func TestLoadRecordProjectionIndexEmptyInputs(t *testing.T) {
	empty := loadRecordProjectionIndex(nil, 1, nil)
	assert.Empty(t, empty.relationships)
	assert.Empty(t, empty.tagNames)
	assert.Empty(t, empty.preferences)
	assert.Empty(t, empty.customFields)
	assert.Empty(t, empty.entities)

	db := dbtest.New(t)
	empty = loadRecordProjectionIndex(db, 1, nil)
	assert.Empty(t, empty.entities)
}

func TestLoadRecordProjectionIndexEntityLookupFailure(t *testing.T) {
	db := dbtest.New(t)
	user := User{Username: "batch-entity-fail", Password: "password123!A", Email: "batch-entity-fail@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)

	dbtest.HideTable(t, db, "contact_entity_links")
	idx := loadRecordProjectionIndex(db, user.ID, []string{contact.VCardUID})
	assert.Empty(t, idx.entities, "a failed entity lookup degrades to no projection")
}

func TestLoadersEmptyResults(t *testing.T) {
	db := dbtest.New(t)
	uid := "no-such-uid"
	assert.Empty(t, loadRelationshipEdgesFor(db, 1, []string{uid}, false))
	assert.Empty(t, loadTagNamesFor(db, 1, []string{uid}))
	assert.Empty(t, loadPreferencesFor(db, 1, []string{uid}, false))
	assert.Empty(t, loadCustomFieldsFor(db, 1, []string{uid}, false))
}

func TestLoadTagNamesFor_SharedTagAcrossContacts(t *testing.T) {
	db := dbtest.New(t)
	user := User{Username: "batch-tags", Password: "password123!A", Email: "batch-tags@example.com"}
	require.NoError(t, db.Create(&user).Error)
	a := Contact{UserID: user.ID, Firstname: "Ada"}
	b := Contact{UserID: user.ID, Firstname: "Ben"}
	require.NoError(t, db.Create(&a).Error)
	require.NoError(t, db.Create(&b).Error)
	tag := Tag{UserID: user.ID, Name: "Book club"}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&ContactTag{UserID: user.ID, TagID: tag.ID, ContactVCardUID: a.VCardUID}).Error)
	require.NoError(t, db.Create(&ContactTag{UserID: user.ID, TagID: tag.ID, ContactVCardUID: b.VCardUID}).Error)

	names := loadTagNamesFor(db, user.ID, []string{a.VCardUID, b.VCardUID})
	assert.Equal(t, []string{"Book club"}, names[a.VCardUID])
	assert.Equal(t, []string{"Book club"}, names[b.VCardUID])
}

func TestLoadTagNamesFor_SkipsEmptyName(t *testing.T) {
	db := dbtest.New(t)
	user := User{Username: "batch-empty-tag", Password: "password123!A", Email: "batch-empty-tag@example.com"}
	require.NoError(t, db.Create(&user).Error)
	contact := Contact{UserID: user.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&contact).Error)
	tag := Tag{UserID: user.ID, Name: ""}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&ContactTag{UserID: user.ID, TagID: tag.ID, ContactVCardUID: contact.VCardUID}).Error)

	names := loadTagNamesFor(db, user.ID, []string{contact.VCardUID})
	assert.Empty(t, names[contact.VCardUID], "an empty tag name is not a keyword")
}

func TestLoadRelationshipEdgesFor_SelfEdgeAppearsOnce(t *testing.T) {
	db := dbtest.New(t)
	user := User{Username: "batch-self-edge", Password: "password123!A", Email: "batch-self-edge@example.com"}
	require.NoError(t, db.Create(&user).Error)
	require.NoError(t, db.Create(&RelationshipEdge{
		UserID: user.ID, SourceID: "same-uid", TargetID: "same-uid", Type: "friend_of",
		Directional: false, Source: RelationshipSourceUserConfirmed, Confidence: 1,
		Status: RelationshipStatusConfirmed, Sensitivity: RelationshipSensitivityNormal,
	}).Error)

	edges := loadRelationshipEdgesFor(db, user.ID, []string{"same-uid"}, false)
	assert.Len(t, edges["same-uid"], 1)
}

func TestRecordsForContactsForSync_MixedUsersUsesPerContactFallback(t *testing.T) {
	db := dbtest.New(t)
	photoDir := t.TempDir()
	one := User{Username: "batch-user-one", Password: "password123!A", Email: "batch-user-one@example.com"}
	two := User{Username: "batch-user-two", Password: "password123!A", Email: "batch-user-two@example.com"}
	require.NoError(t, db.Create(&one).Error)
	require.NoError(t, db.Create(&two).Error)
	a := Contact{UserID: one.ID, Firstname: "Ada"}
	b := Contact{UserID: two.ID, Firstname: "Ben"}
	require.NoError(t, db.Create(&a).Error)
	require.NoError(t, db.Create(&b).Error)

	records := RecordsForContactsForSync([]Contact{a, b}, photoDir, db)
	require.Len(t, records, 2)
	assert.Equal(t, RecordForContactForSync(&b, photoDir, db), records[1],
		"a mixed-owner batch must not apply the first owner's index to the second contact")
}
