package services

import (
	"strings"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/meerkat"
	"mycorrhizal/monica"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// The issue #4650 survivors in the Meerkat and Monica snapshot mappers.

func TestMutationMeerkatSnapshot_RelationshipNamesScopingAndReminderFields(t *testing.T) {
	user := int64(1)
	other := int64(2)
	snap := &meerkat.Snapshot{SourceUserID: &user}
	snap.Contacts = []meerkat.Contact{
		{ID: 1, UserID: &user, Firstname: strPtr("Ada")},
		{ID: 2, UserID: &user, Firstname: strPtr("Ben")},
		{ID: 3, UserID: &user, Firstname: strPtr("Deleted"), DeletedAt: strPtr("2024-01-01"), CirclesJSON: strPtr(`["Ghost"]`)},
		{ID: 4, UserID: &other, Firstname: strPtr("Foreign"), CirclesJSON: strPtr(`["Foreign Circle"]`)},
	}
	snap.Relationships = []meerkat.Relationship{
		{ID: 1, UserID: &user, ContactID: int64Ptr(1), RelatedContact: nil, Name: strPtr("Grace Hopper"), Type: strPtr("Friend")},
		{ID: 2, UserID: &user, ContactID: int64Ptr(1), RelatedContact: nil, Name: nil, Type: strPtr("Friend")},
	}
	snap.Notes = []meerkat.Note{
		{ID: 1, UserID: &user, ContactID: nil, Content: strPtr("orphan")},
		{ID: 2, UserID: &other, ContactID: int64Ptr(1), Content: strPtr("foreign note")},
	}
	snap.Reminders = []meerkat.Reminder{
		{ID: 1, UserID: &user, ContactID: nil, Message: strPtr("orphan"), Recurrence: strPtr("once")},
		{ID: 2, UserID: &other, ContactID: int64Ptr(1), Message: strPtr("foreign reminder"), Recurrence: strPtr("once")},
		{ID: 3, UserID: &user, ContactID: int64Ptr(1), Message: strPtr("Check"), RemindAt: strPtr("2030-01-01"), Recurrence: strPtr("once"), ReoccurFromCompletion: int64Ptr(1)},
		{ID: 4, UserID: &user, ContactID: int64Ptr(1), Message: strPtr("Zero"), RemindAt: strPtr("2030-01-02"), Recurrence: strPtr("once"), ReoccurFromCompletion: int64Ptr(0)},
	}

	plan := MapMeerkatSnapshot(snap, nil)

	var graceNamed, unnamedNamed bool
	for _, iss := range plan.Report.Issues {
		if iss.Category == ImportIssueCategoryUnsupported && strings.Contains(iss.Record, "relationship/1") {
			graceNamed = strings.Contains(iss.Message, "Grace Hopper")
		}
		if iss.Category == ImportIssueCategoryUnsupported && strings.Contains(iss.Record, "relationship/2") {
			unnamedNamed = strings.Contains(iss.Message, "target person")
		}
	}
	assert.True(t, graceNamed, "a dangling relationship names the other person")
	assert.True(t, unnamedNamed, "a dangling relationship without a name still reports")

	assert.Empty(t, plan.Notes, "notes with no contact or from another user are skipped")
	assert.Empty(t, plan.Circles, "deleted and other-user contacts do not contribute circles")
	require.Len(t, plan.Reminders, 2, "only the selected user's complete reminders are mapped")
	byID := map[string]MappedReminder{}
	for _, r := range plan.Reminders {
		byID[r.Ref.ExternalID] = r
	}
	assert.Equal(t, "Check", byID["reminder/3"].Message)
	require.NotNil(t, byID["reminder/3"].ReoccurFromCompletion)
	assert.True(t, *byID["reminder/3"].ReoccurFromCompletion)
	require.NotNil(t, byID["reminder/4"].ReoccurFromCompletion)
	assert.False(t, *byID["reminder/4"].ReoccurFromCompletion)
}

func TestMutationMeerkatContactMappingDetails(t *testing.T) {
	plan := &ImportSourcePlan{System: "meerkat"}
	r := ref("contact/1")

	t.Run("no name components leaves Card.Name nil", func(t *testing.T) {
		mc := mapMeerkatContact(meerkat.Contact{ID: 1, Email: strPtr("a@example.com")}, r, plan, false)
		assert.Nil(t, mc.Record.Card.Name)
	})

	t.Run("organization from either field", func(t *testing.T) {
		orgOnly := mapMeerkatContact(meerkat.Contact{ID: 2, Firstname: strPtr("Org"), Organization: strPtr("Acme")}, r, plan, false)
		require.Len(t, orgOnly.Record.Card.Organizations, 1)
		assert.Equal(t, "Acme", orgOnly.Record.Card.Organizations[0].Name)
		assert.Empty(t, orgOnly.Record.Card.Organizations[0].Units)

		deptOnly := mapMeerkatContact(meerkat.Contact{ID: 3, Firstname: strPtr("Dept"), Department: strPtr("R&D")}, r, plan, false)
		require.Len(t, deptOnly.Record.Card.Organizations, 1)
		assert.Equal(t, "", deptOnly.Record.Card.Organizations[0].Name)
		require.Len(t, deptOnly.Record.Card.Organizations[0].Units, 1)
		assert.Equal(t, "R&D", deptOnly.Record.Card.Organizations[0].Units[0].Name)
	})

	t.Run("organized address sets contexts only when typed", func(t *testing.T) {
		raw := `[{"type":"home","street":"1 Main"},{"street":"2 Side"}]`
		addrs := parseMeerkatAddresses(&raw)
		require.Len(t, addrs, 2)
		assert.Equal(t, []string{"home"}, addrs[0].Contexts)
		assert.Empty(t, addrs[1].Contexts)
	})

	t.Run("partial date parsing rejects malformed shapes", func(t *testing.T) {
		for _, raw := range []string{"short", "+2023-1-02", "2023-13-99x"} {
			p := raw
			assert.Nil(t, mapMeerkatPartialDate(&p), "raw %q", raw)
		}
		full := "2023-01-02"
		got := mapMeerkatPartialDate(&full)
		require.NotNil(t, got)
		require.NotNil(t, got.Year)
		assert.Equal(t, 2023, *got.Year)
		require.NotNil(t, got.Month)
		assert.Equal(t, 1, *got.Month)
		require.NotNil(t, got.Day)
		assert.Equal(t, 2, *got.Day)
	})

	t.Run("vcard extra group parameter round-trips", func(t *testing.T) {
		raw := `{"properties":{"X-NOTE":[{"Value":"hi","Params":{"PREF":["1"]},"Group":"item1"},{"Value":"plain"}]}}`
		pt := parseMeerkatVCardExtra(&raw)
		require.Len(t, pt.VCard, 2)
		assert.Equal(t, "item1", pt.VCard[0].Params["group"])
		_, hasGroup := pt.VCard[1].Params["group"]
		assert.False(t, hasGroup, "an empty group must not emit a group param")
	})
}

func TestMutationCollapseReciprocalCandidatesSameSourceKeepsFirst(t *testing.T) {
	candidates := []meerkatEdgeCandidate{
		{edgeID: 1, source: 1, target: 2, typ: "parent_of"},
		{edgeID: 2, source: 1, target: 2, typ: "child_of"},
	}
	out := collapseReciprocalCandidates(candidates)
	require.Len(t, out, 1)
	assert.Equal(t, int64(1), out[0].edgeID)
}

func TestMutationMonicaSnapshot_ActivitiesDebtsAndGifts(t *testing.T) {
	now := time.Date(2026, 8, 1, 0, 0, 0, 0, time.UTC)
	snap := &monica.Snapshot{Relationships: map[int][]monica.Relationship{}}
	contact := &monica.ContactRef{ID: 1}
	snap.Contacts = []monica.Contact{{ID: 1, FirstName: "Ada"}}

	type activityType = struct {
		Name string `json:"name"`
	}
	snap.Activities = []monica.Activity{
		{ID: 1, Summary: "Summary", Description: "desc", HappenedAt: "2023-06-15", ActivityType: &activityType{Name: ""}},
		{ID: 2, Summary: "", Description: "desc2", HappenedAt: "2023-06-15", ActivityType: &activityType{Name: "Call"}},
		{ID: 3, Summary: "Summary3", Description: "desc3", HappenedAt: "2023-06-15", ActivityType: &activityType{Name: "Dinner"}},
	}
	snap.Debts = []monica.Debt{
		{ID: 1, Contact: contact, AmountWithCurrency: "£5", InDebt: "yes", CreatedAt: "2023-01-01T00:00:00Z"},
	}
	snap.Gifts = []monica.Gift{
		{ID: 1, Contact: contact, Name: "Book", Comment: "for birthday", Amount: strPtr("£10"), URL: "https://example.com/g", Status: "idea"},
		{ID: 2, Contact: contact, Name: "NoAmount", Comment: "just a note", Status: "idea"},
		{ID: 3, Contact: contact, Name: "AmountOnly", Comment: "", Amount: strPtr("£34.50"), Status: "idea"},
	}

	plan := MapMonicaSnapshot(snap, now)

	descs := map[string]string{}
	for _, a := range plan.Activities {
		descs[a.Ref.ExternalID] = a.Description
	}
	assert.Equal(t, "desc", descs["activity/1"], "blank activity-type name leaves description alone")
	assert.Equal(t, "desc2", descs["activity/2"], "blank summary suppresses type-prefix logic")
	assert.Equal(t, "Dinner\ndesc3", descs["activity/3"], "type name prefixes non-empty description")

	var debt string
	for _, n := range plan.Notes {
		if n.Ref.ExternalID == "debt/1" {
			debt = n.Content
		}
	}
	assert.Equal(t, "Debt: £5 (I owe them)", debt)

	gifts := map[string]MappedGift{}
	for _, g := range plan.Gifts {
		gifts[g.Ref.ExternalID] = g
	}
	require.Len(t, gifts, 3)
	assert.Equal(t, "for birthday — Amount: £10", gifts["gift/1"].Notes)
	assert.Equal(t, "https://example.com/g", gifts["gift/1"].URL)
	assert.Equal(t, "just a note", gifts["gift/2"].Notes)
	assert.Equal(t, "Amount: £34.50", gifts["gift/3"].Notes)
}

func TestMutationMonicaContactMappingDetails(t *testing.T) {
	plan := &ImportSourcePlan{System: "monica"}
	r := ref("contact/1")

	t.Run("lastname promotes to first when first and nickname are blank", func(t *testing.T) {
		mc := mapMonicaContact(monica.Contact{ID: 1, LastName: "Solo"}, r, plan)
		require.NotNil(t, mc.Record.Card.Name)
		require.Len(t, mc.Record.Card.Name.Components, 1)
		assert.Equal(t, "given", mc.Record.Card.Name.Components[0].Kind)
		assert.Equal(t, "Solo", mc.Record.Card.Name.Components[0].Value)
	})

	t.Run("no name components leaves Card.Name nil", func(t *testing.T) {
		mc := mapMonicaContact(monica.Contact{ID: 2}, r, plan)
		assert.Nil(t, mc.Record.Card.Name)
	})

	t.Run("avatar requires both url and source and only photo or gravatar", func(t *testing.T) {
		avatar := func(url, source *string) monica.Contact {
			c := monica.Contact{ID: 3, FirstName: "A"}
			c.Information.Avatar.URL = url
			c.Information.Avatar.Source = source
			return c
		}
		noSource := mapMonicaContact(avatar(strPtr("https://x/a.png"), nil), r, plan)
		assert.Empty(t, noSource.PhotoURL)
		noURL := mapMonicaContact(avatar(nil, strPtr("photo")), r, plan)
		assert.Empty(t, noURL.PhotoURL)

		photo := mapMonicaContact(avatar(strPtr("https://x/a.png"), strPtr("photo")), r, plan)
		assert.Equal(t, "https://x/a.png", photo.PhotoURL)
		assert.Equal(t, "photo", photo.PhotoSource)
		gravatar := mapMonicaContact(avatar(strPtr("https://x/g.png"), strPtr("gravatar")), r, plan)
		assert.Equal(t, "https://x/g.png", gravatar.PhotoURL)
		assert.Equal(t, "gravatar", gravatar.PhotoSource)
		other := mapMonicaContact(avatar(strPtr("https://x/o.png"), strPtr("upload")), r, plan)
		assert.Empty(t, other.PhotoURL)
	})

	t.Run("tag and address trimming", func(t *testing.T) {
		assert.Equal(t, []string{"Friend"}, mapMonicaTagNames([]monica.Tag{{Name: "  "}, {Name: " Friend "}}))

		withLabel := mapMonicaAddress(monica.Address{Name: "home", Street: "1 Main"})
		require.NotNil(t, withLabel)
		assert.Equal(t, []string{"home"}, withLabel.Contexts)
		withoutLabel := mapMonicaAddress(monica.Address{Street: "1 Main"})
		require.NotNil(t, withoutLabel)
		assert.Empty(t, withoutLabel.Contexts)
	})

	t.Run("phone contact fields need only one signal", func(t *testing.T) {
		var protoOnly monica.ContactField
		protoOnly.Content = "+15551234"
		protoOnly.ContactFieldType.Protocol = strPtr("tel:")
		var kindOnly monica.ContactField
		kindOnly.Content = "+15551235"
		kindOnly.ContactFieldType.Type = strPtr("phone")

		card := &contactmodel.Card{}
		mapMonicaContactField(card, protoOnly)
		mapMonicaContactField(card, kindOnly)
		require.Len(t, card.Phones, 2)
		assert.Empty(t, card.ImppAddresses)
	})

	t.Run("isHTTPURL rejects non-http schemes", func(t *testing.T) {
		assert.True(t, isHTTPURL("http://example.com"))
		assert.True(t, isHTTPURL("https://example.com/path"))
		assert.False(t, isHTTPURL("ftp://example.com"))
		assert.False(t, isHTTPURL("mailto:a@example.com"))
		assert.False(t, isHTTPURL("http:///path"))
		assert.False(t, isHTTPURL("://bad"))
	})

	t.Run("special date accepts exactly ten characters", func(t *testing.T) {
		exact := "2023-01-02"
		got := mapMonicaSpecialDateToPartial(monica.SpecialDate{Date: &exact})
		require.NotNil(t, got)
		require.NotNil(t, got.Year)
		assert.Equal(t, 2023, *got.Year)
		short := "2023-01-0"
		assert.Nil(t, mapMonicaSpecialDateToPartial(monica.SpecialDate{Date: &short}))
	})

	t.Run("reminder message exact composition", func(t *testing.T) {
		now := time.Date(2026, 8, 1, 0, 0, 0, 0, time.UTC)
		contact := &monica.ContactRef{ID: 1}
		descOnly, ok := mapMonicaReminder(monica.Reminder{
			ID: 1, Description: "desc only", FrequencyType: "year", FrequencyNumber: 1,
			NextExpectedDate: strPtr("2030-01-01"), Contact: contact,
		}, now, "")
		require.True(t, ok)
		assert.Equal(t, "desc only", descOnly.Message)

		titleAndDesc, ok := mapMonicaReminder(monica.Reminder{
			ID: 2, Title: "title", Description: "desc", FrequencyType: "year", FrequencyNumber: 1,
			NextExpectedDate: strPtr("2030-01-01"), Contact: contact,
		}, now, "")
		require.True(t, ok)
		assert.Equal(t, "title: desc", titleAndDesc.Message)
	})

	t.Run("reciprocal edge half rule", func(t *testing.T) {
		idx := reciprocalEdgeIndex{{1, 2}: true, {2, 1}: true}
		assert.True(t, idx.isRedundantHalf(2, 1))
		assert.False(t, idx.isRedundantHalf(1, 2))
		self := reciprocalEdgeIndex{{1, 1}: true}
		assert.False(t, self.isRedundantHalf(1, 1))
	})
}

func TestMutationNextRecurrenceOnOrAfterSixMonthsTerminatesCorrectly(t *testing.T) {
	now := time.Date(2026, 8, 1, 0, 0, 0, 0, time.UTC)
	remindAt := time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC)
	want := time.Date(2027, 1, 1, 0, 0, 0, 0, time.UTC)

	done := make(chan time.Time, 1)
	go func() {
		done <- nextRecurrenceOnOrAfter(remindAt, "six-months", now)
	}()
	select {
	case got := <-done:
		assert.Equal(t, want, got)
	case <-time.After(time.Second):
		t.Fatal("nextRecurrenceOnOrAfter did not terminate; a six-month recurrence must advance by 6*p months")
	}
}
