package models

import (
	"bytes"
	"encoding/json"
	"os"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

type sharedLinkVector struct {
	Name  string `json:"name"`
	Types []struct {
		Name     string `json:"name"`
		Protocol string `json:"protocol"`
		Position int    `json:"position"`
	} `json:"types"`
	Row struct {
		Service string `json:"service"`
		User    string `json:"user"`
		URI     string `json:"uri"`
	} `json:"row"`
	ExpectURL *string `json:"expectUrl"`
}

// TestLinkTypeMatchingSharedVectors reads the repo-root vector table shared
// with the web and Android matcher implementations.
func TestLinkTypeMatchingSharedVectors(t *testing.T) {
	t.Parallel()
	raw, err := os.ReadFile("../../testdata/link-type-matching.json")
	require.NoError(t, err)
	var vectors []sharedLinkVector
	require.NoError(t, json.Unmarshal(raw, &vectors))
	require.NotEmpty(t, vectors)

	for _, v := range vectors {
		t.Run(v.Name, func(t *testing.T) {
			types := make([]LinkFieldType, len(v.Types))
			for i, lt := range v.Types {
				types[i] = LinkFieldType{Name: lt.Name, Protocol: lt.Protocol, Position: lt.Position}
			}
			row := contactmodel.OnlineService{Service: v.Row.Service, User: v.Row.User, URI: v.Row.URI}
			got, ok := ResolveOnlineServiceURL(row, types)
			if v.ExpectURL == nil {
				assert.False(t, ok, "resolved %q, want no URL", got)
				assert.Empty(t, got)
				return
			}
			require.True(t, ok, "expected %q, got no URL", *v.ExpectURL)
			assert.Equal(t, *v.ExpectURL, got)
		})
	}
}

func TestMatchLinkFieldTypeNormalizesAndPrefersFullName(t *testing.T) {
	t.Parallel()
	types := []LinkFieldType{
		{Name: "X/Twitter", Protocol: "https://x.com/{value}", Position: 0},
		{Name: "Twitter", Protocol: "https://twitter.example/{value}", Position: 5},
	}
	got := MatchLinkFieldType("  @TWITTER ", types)
	require.NotNil(t, got)
	assert.Equal(t, "Twitter", got.Name, "an exact full-name match beats a segment match")
	assert.Nil(t, MatchLinkFieldType("", types))
}

func TestMatchLinkFieldTypeSkipsEmptyTypeNames(t *testing.T) {
	t.Parallel()
	types := []LinkFieldType{
		{Name: "", Protocol: "https://empty.example/{value}", Position: 0},
		{Name: "Instagram", Protocol: "https://instagram.com/{value}", Position: 1},
	}
	got := MatchLinkFieldType("Instagram", types)
	require.NotNil(t, got)
	assert.Equal(t, "Instagram", got.Name)
}

func TestResolveOnlineServiceURLNeedsAHandle(t *testing.T) {
	t.Parallel()
	if got, ok := ResolveOnlineServiceURL(contactmodel.OnlineService{Service: "Instagram"}, LinkFieldTypeDefaults); ok {
		t.Fatalf("ResolveOnlineServiceURL with no uri/user = %q, true; want false", got)
	}
}

func TestApplyLinkTypesToVCardRecordNilRecordIsNoop(t *testing.T) {
	t.Parallel()
	ApplyLinkTypesToVCardRecord(nil, LinkFieldTypeDefaults)
}

func TestApplyLinkTypesToVCardRecordUsesUserWhenURIHasDisallowedScheme(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{
			Service: "Instagram", URI: "javascript:alert(1)", User: "alice",
		}},
	}}
	ApplyLinkTypesToVCardRecord(rec, LinkFieldTypeDefaults)
	require.Len(t, rec.Card.SocialProfiles, 1)
	got := rec.Card.SocialProfiles[0]
	assert.Equal(t, "https://instagram.com/alice", got.URI)
	assert.Equal(t, "alice", got.User)
}

func TestLoadLinkFieldTypesForExportNilDBUsesDefaults(t *testing.T) {
	t.Parallel()
	got := LoadLinkFieldTypesForExport(nil, 1)
	require.NotEmpty(t, got)
	assert.Equal(t, len(LinkFieldTypeDefaults), len(got))
}

func TestApplyLinkTypesToVCardRecordDoesNotMutateSharedContactCard(t *testing.T) {
	t.Parallel()
	impp := []contactmodel.OnlineService{{ID: "s1", Service: "Signal", User: "alice"}}
	social := []contactmodel.OnlineService{{ID: "s2", Service: "Instagram", User: "alice"}}
	contactCard := contactmodel.Card{
		UID:            "shared-card",
		ImppAddresses:  impp,
		SocialProfiles: social,
	}
	before, err := json.Marshal(contactCard)
	require.NoError(t, err)

	rec := &contactmodel.Record{Card: contactCard}
	ApplyLinkTypesToVCardRecord(rec, LinkFieldTypeDefaults)

	after, err := json.Marshal(contactCard)
	require.NoError(t, err)
	assert.True(t, bytes.Equal(before, after), "stored/cached Contact.Card must stay byte-identical:\nbefore=%s\nafter=%s", before, after)

	require.Len(t, rec.Card.ImppAddresses, 1)
	assert.Equal(t, "https://signal.me/#p/alice", rec.Card.ImppAddresses[0].URI)
	assert.Equal(t, "alice", rec.Card.ImppAddresses[0].User)
	require.Len(t, rec.Card.SocialProfiles, 1)
	assert.Equal(t, "https://instagram.com/alice", rec.Card.SocialProfiles[0].URI)
	assert.Equal(t, "alice", rec.Card.SocialProfiles[0].User)
}

func TestApplyLinkTypesToVCardRecordBareURIBecomesHandleAndURL(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Instagram", URI: "@alice"}},
	}}
	ApplyLinkTypesToVCardRecord(rec, LinkFieldTypeDefaults)
	require.Len(t, rec.Card.SocialProfiles, 1)
	got := rec.Card.SocialProfiles[0]
	assert.Equal(t, "https://instagram.com/alice", got.URI)
	assert.Equal(t, "@alice", got.User, "bare uri handle is preserved as USERNAME/X-USERNAME")
}

func TestApplyLinkTypesToVCardRecordNormalizesSchemelessURLs(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{
			{Service: "LinkedIn", URI: "linkedin.com/in/alice"},
			{Service: "Facebook", URI: "facebook.com/alice", User: "alice"},
		},
	}}
	ApplyLinkTypesToVCardRecord(rec, LinkFieldTypeDefaults)
	require.Len(t, rec.Card.SocialProfiles, 2)
	first := rec.Card.SocialProfiles[0]
	assert.Equal(t, "https://linkedin.com/in/alice", first.URI)
	assert.Empty(t, first.User, "a scheme-less URL leaves the username unchanged")
	second := rec.Card.SocialProfiles[1]
	assert.Equal(t, "https://facebook.com/alice", second.URI)
	assert.Equal(t, "alice", second.User)
}

func TestApplyLinkTypesToVCardRecordLeavesUnresolvableURIWithUserUntouched(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Instagram", URI: "foo bar", User: "alice"}},
	}}
	ApplyLinkTypesToVCardRecord(rec, LinkFieldTypeDefaults)
	require.Len(t, rec.Card.SocialProfiles, 1)
	got := rec.Card.SocialProfiles[0]
	assert.Equal(t, "foo bar", got.URI)
	assert.Equal(t, "alice", got.User)
}

func TestApplyLinkTypesToVCardRecordLeavesUnresolvableRowsUntouched(t *testing.T) {
	t.Parallel()
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{ID: "d1", Service: "Discord", User: "alice"}},
	}}
	ApplyLinkTypesToVCardRecord(rec, LinkFieldTypeDefaults)
	require.Len(t, rec.Card.SocialProfiles, 1)
	assert.Empty(t, rec.Card.SocialProfiles[0].URI)
	assert.Equal(t, "alice", rec.Card.SocialProfiles[0].User)
}

func TestApplyLinkTypesToVCardRecordLeavesUnsafeSchemelessURIUntouched(t *testing.T) {
	t.Parallel()
	row := contactmodel.OnlineService{Service: "Instagram", URI: "instagram.com/a\x01b"}
	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{row},
	}}
	ApplyLinkTypesToVCardRecord(rec, LinkFieldTypeDefaults)
	require.Len(t, rec.Card.SocialProfiles, 1)
	assert.Equal(t, row, rec.Card.SocialProfiles[0], "a scheme-less URL that fails the safe-URL check must not fall back to the template")
	_, ok := ResolveOnlineServiceURL(row, LinkFieldTypeDefaults)
	assert.False(t, ok, "an unsafe scheme-less URI must not resolve through the template")
}

func TestLoadLinkFieldTypesForExportDefaultsWhenUserHasNoRows(t *testing.T) {
	t.Parallel()
	db := dbtest.New(t)

	got := LoadLinkFieldTypesForExport(db, 9001)
	require.NotEmpty(t, got)
	assert.Equal(t, len(LinkFieldTypeDefaults), len(got))
	require.NotNil(t, MatchLinkFieldType("Instagram", got))
}

func TestLoadLinkFieldTypesForExportUserDeletedEveryType(t *testing.T) {
	t.Parallel()
	db := dbtest.New(t)
	user := User{Username: "softdeletedlinkuser", Password: "password123!A", Email: "softdeletedlink@example.com"}
	require.NoError(t, db.Create(&user).Error)
	userID := user.ID
	seed := make([]LinkFieldType, len(LinkFieldTypeDefaults))
	for i, d := range LinkFieldTypeDefaults {
		d.UserID = userID
		d.IsDefault = true
		seed[i] = d
	}
	require.NoError(t, db.Create(&seed).Error)
	require.NoError(t, db.Where("user_id = ?", userID).Delete(&LinkFieldType{}).Error)

	got := LoadLinkFieldTypesForExport(db, userID)
	assert.Empty(t, got, "deleting every type is the user's choice: nothing resolves")

	rec := &contactmodel.Record{Card: contactmodel.Card{
		SocialProfiles: []contactmodel.OnlineService{{Service: "Instagram", User: "alice"}},
	}}
	ApplyLinkTypesToVCardRecord(rec, got)
	assert.Empty(t, rec.Card.SocialProfiles[0].URI)
}

func TestLoadLinkFieldTypesForExportLiveRowsOrderedByPosition(t *testing.T) {
	t.Parallel()
	db := dbtest.New(t)
	user := User{Username: "orderedlinkuser", Password: "password123!A", Email: "orderedlink@example.com"}
	require.NoError(t, db.Create(&user).Error)
	userID := user.ID
	rows := []LinkFieldType{
		{UserID: userID, Name: "Second", Protocol: "https://second.example/{value}", Category: LinkFieldTypeCategoryOther, Position: 20},
		{UserID: userID, Name: "First", Protocol: "https://first.example/{value}", Category: LinkFieldTypeCategoryOther, Position: 10},
		{UserID: userID, Name: "Deleted", Protocol: "https://deleted.example/{value}", Category: LinkFieldTypeCategoryOther, Position: 0},
	}
	require.NoError(t, db.Create(&rows).Error)
	require.NoError(t, db.Where("user_id = ? AND name = ?", userID, "Deleted").Delete(&LinkFieldType{}).Error)

	got := LoadLinkFieldTypesForExport(db, userID)
	require.Len(t, got, 2)
	assert.Equal(t, "First", got[0].Name)
	assert.Equal(t, "Second", got[1].Name)
}
