package services

import (
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/monica"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestMonicaV6Helpers(t *testing.T) {
	t.Parallel()

	t.Run("display name", func(t *testing.T) {
		assert.Nil(t, v6DisplayName(nil))
		names := []monica.V6Name{{GivenName: v6Ptr("First")}, {IsDisplay: true, GivenName: v6Ptr("Second")}}
		require.NotNil(t, v6DisplayName(names))
		assert.Equal(t, "Second", *v6DisplayName(names).GivenName)
	})

	t.Run("partial dates", func(t *testing.T) {
		assert.Nil(t, v6PartialDate("", false, false))
		assert.Nil(t, v6PartialDate("not a date", false, false))
		assert.Equal(t, 3, *v6PartialDate("--03-25", false, false).Month)
		assert.Nil(t, v6PartialDate("1980-03-25", true, false).Year)
		assert.Equal(t, 1980, *v6PartialDate("1980-03-25", false, true).Year)
		assert.Nil(t, v6PartialDate("1980-03-25", false, true).Month)
	})

	t.Run("value dates", func(t *testing.T) {
		date, ok := v6ValueDate("1980-03-25T12:00:00Z")
		assert.True(t, ok)
		assert.Equal(t, "1980-03-25", date)
		_, ok = v6ValueDate("nope")
		assert.False(t, ok)
		_, ok = v6ValueDate(nil)
		assert.False(t, ok)
		assert.Equal(t, "", v6MonthDay("1980"))
		assert.Equal(t, "03-25", v6MonthDay("1980-03-25"))
	})

	t.Run("reminder keys", func(t *testing.T) {
		assert.Equal(t, "s\x00f\x00", v6ReminderDateKey("s", "f", nil))
		assert.Equal(t, "s\x00f\x002", v6ReminderDateKey("s", "f", v6Ptr(2)))
	})

	t.Run("relationship tokens", func(t *testing.T) {
		cases := []struct {
			rt    monica.V6RelationshipType
			found bool
			token string
			lossy bool
		}{
			{monica.V6RelationshipType{}, false, "related_to", true},
			{monica.V6RelationshipType{Key: "parent_child"}, true, "parent_of", false},
			{monica.V6RelationshipType{Key: "sibling"}, true, "sibling_of", false},
			{monica.V6RelationshipType{Key: "spouse"}, true, "spouse_of", false},
			{monica.V6RelationshipType{Key: "partner"}, true, "partner_of", false},
			{monica.V6RelationshipType{Key: "fiance"}, true, "partner_of", true},
			{monica.V6RelationshipType{Key: "friend"}, true, "friend_of", false},
			{monica.V6RelationshipType{Key: "colleague"}, true, "coworker_of", false},
			{monica.V6RelationshipType{Key: "cousin"}, true, "related_to", true},
			{monica.V6RelationshipType{Key: "grandparent_grandchild"}, true, "related_to", true},
			{monica.V6RelationshipType{Key: "aunt_uncle_niece_nephew"}, true, "related_to", true},
			{monica.V6RelationshipType{Key: "custom"}, true, "related_to", true},
			{monica.V6RelationshipType{Key: "custom", Name: "Named"}, true, "related_to", true},
		}
		for _, tc := range cases {
			token, lossy := v6RelationshipToken(tc.rt, tc.found)
			assert.Equal(t, tc.token, token, tc.rt.Key)
			assert.Equal(t, tc.lossy, lossy, tc.rt.Key)
		}
	})

	t.Run("reminder recurrence", func(t *testing.T) {
		cases := []struct {
			cadence  string
			interval int
			want     string
			lossy    bool
		}{
			{"once", 0, "once", false},
			{"weekly", 1, "weekly", false},
			{"weekly", 2, "weekly", true},
			{"monthly", 0, "monthly", false},
			{"monthly", 3, "quarterly", false},
			{"monthly", 6, "six-months", false},
			{"monthly", 12, "monthly", true},
			{"yearly", 2, "yearly", true},
			{"daily", 1, "", false},
		}
		for _, tc := range cases {
			got, lossy := v6ReminderRecurrence(tc.cadence, tc.interval)
			assert.Equal(t, tc.want, got, tc.cadence)
			assert.Equal(t, tc.lossy, lossy, tc.cadence)
		}
	})

	t.Run("scalars and labels", func(t *testing.T) {
		assert.Equal(t, "x", v6ScalarString(" x "))
		assert.Equal(t, "1.5", v6ScalarString(1.5))
		assert.Equal(t, "true", v6ScalarString(true))
		assert.Equal(t, "", v6ScalarString(nil))
		assert.Equal(t, "", v6StringPtr(nil))
		assert.Equal(t, "x", v6StringPtr(v6Ptr(" x ")))
		assert.Equal(t, "First meeting", v6HumanizeKey("first_meeting"))
		assert.Equal(t, "", v6HumanizeKey(""))
		assert.Equal(t, "monica contact/x", v6Ref("contact", "x").String())

		assert.Equal(t, "Wording", v6ValueLabel(monica.V6FieldValue{LabelWording: v6Ptr("Wording")}))
		assert.Equal(t, "Label", v6ValueLabel(monica.V6FieldValue{Label: v6Ptr("Label")}))
		assert.Equal(t, "field", v6ValueLabel(monica.V6FieldValue{Field: "field"}))
		assert.Equal(t, "section", v6ValueLabel(monica.V6FieldValue{Section: "section"}))

		assert.Equal(t, "value", v6FirstListItem(monica.V6FieldValue{Value: "value"}))
		assert.Equal(t, "list", v6FirstListItem(monica.V6FieldValue{ListItems: []string{"list"}}))
		assert.Equal(t, "value", v6PreferenceValue(monica.V6FieldValue{Value: "value"}))
		assert.Equal(t, "a, b", v6PreferenceValue(monica.V6FieldValue{ListItems: []string{"a", "b"}}))
		assert.Equal(t, "", v6PreferenceValue(monica.V6FieldValue{}))

		assert.Equal(t, "male", v6Gender("Man"))
		assert.Equal(t, "female", v6Gender("Woman"))
		assert.Equal(t, "non_binary", v6Gender("non binary"))
		assert.Equal(t, "other", v6Gender("other"))
		assert.Equal(t, "custom", v6Gender("custom"))
	})
}

func TestMonicaV6AddressMapping(t *testing.T) {
	t.Parallel()
	plan := &ImportSourcePlan{}
	ref := v6Ref("contact", "c")

	assert.Nil(t, v6Address(monica.V6FieldValue{Value: "not a map"}, plan, ref))
	addr := v6Address(monica.V6FieldValue{
		Label: v6Ptr("Work"),
		Value: map[string]any{
			"street":       "1 Main St",
			"extended":     "Suite 2",
			"po_box":       "PO 9",
			"city":         "Scranton",
			"region":       "PA",
			"postal_code":  "18505",
			"country":      "United States",
			"country_code": "us",
		},
	}, plan, ref)
	require.NotNil(t, addr)
	assert.Equal(t, []string{"work"}, addr.Contexts)
	assert.Equal(t, "US", addr.CountryCode)
	assert.Contains(t, addr.Components, contactmodel.AddressComponent{Kind: "name", Value: "1 Main St, Suite 2"})
	assert.Len(t, plan.Report.Issues, 1)
	assert.Equal(t, ImportIssueCategoryLossy, plan.Report.Issues[0].Category)

	home := v6Address(monica.V6FieldValue{Label: v6Ptr("Personal"), Value: map[string]any{"extended": "Only"}}, plan, ref)
	require.NotNil(t, home)
	assert.Equal(t, []string{"private"}, home.Contexts)
	assert.Equal(t, "Only", home.Components[0].Value)

	other := v6Address(monica.V6FieldValue{Label: v6Ptr("Vacation"), Value: map[string]any{"city": "Paris"}}, plan, ref)
	require.NotNil(t, other)
	assert.Empty(t, other.Contexts)
}

func TestMonicaV6KitchenSinkMapping(t *testing.T) {
	t.Parallel()
	now := time.Date(2026, 8, 1, 0, 0, 0, 0, time.UTC)
	exp := &monica.V6Export{
		Version: "2.0-preview.1",
		Account: monica.V6Account{
			RelationshipTypes: []monica.V6RelationshipType{{UUID: "rt", Key: "friend", Name: "Friend", IsSymmetric: true}},
			Vaults: []monica.V6Vault{{
				UUID:  "v",
				Files: []monica.V6File{{UUID: "missing"}, {UUID: "file2", Data: "aGVsbG8="}},
				Contacts: []monica.V6Contact{
					{
						UUID:        "all",
						IsFavourite: true,
						IsArchived:  true,
						Nickname:    v6Ptr("Nick"),
						MaidenName:  v6Ptr("Maiden"),
						NameRepresentations: []monica.V6Name{{
							IsDisplay: true, Prefix: v6Ptr("Dr"), GivenName: v6Ptr("Ada"), AdditionalName: v6Ptr("Augusta"),
							FamilyName: v6Ptr("Lovelace"), Suffix: v6Ptr("Jr"), FormattedName: v6Ptr("Ada Lovelace"),
						}},
						AvatarFile: v6Ptr("missing"),
						Values: []monica.V6FieldValue{
							{Field: "email", Value: "ada@example.test", Label: v6Ptr("Work")},
							{Field: "phone", Value: "+15551212", LabelWording: v6Ptr("Home")},
							{Field: "website", Value: "https://ada.example.test"},
							{Field: "address", Label: v6Ptr("Work"), Value: map[string]any{"street": "1 Main", "extended": "Suite 2", "city": "London", "country_code": "GB"}},
							{Section: "s", Field: "birthday", Value: "1815-12-10"},
							{Field: "description", Value: "First"},
							{Field: "description", Value: "Second"},
							{Field: "job_role", Value: "Programmer"},
							{Field: "organisation", Value: "Analytical Engine Co"},
							{Field: "notes", Value: "Note one"},
							{Field: "note", Value: "Note two"},
							{Field: "gender", ListItems: []string{"Woman"}},
							{Field: "categories", ListItems: []string{"Office", ""}},
							{Field: "met_on", Value: "1840-01-01"},
							{Field: "met_where", Value: "A lecture"},
							{Field: "met_context", Value: "Introduced by a friend"},
							{Field: "languages_spoken", ListItems: []string{"English"}},
							{Field: "languages_to_use", ListItems: []string{"French"}},
							{Field: "hobbies", ListItems: []string{"Maths"}},
							{Field: "passions", Value: "Engines"},
							{Field: "shared_interests", Value: "Poetry"},
							{Field: "dietary_preferences", ListItems: []string{"Vegetarian"}},
							{Field: "favourite_dishes", Value: "Pie"},
							{Field: "favourite_drinks", Value: "Tea"},
							{Field: "allergies", ListItems: []string{"Pollen"}},
							{Field: "star_sign", Value: "Sagittarius"},
							{Field: "dietary_preferences"},
						},
					},
					{UUID: "no-name"},
					{UUID: "fallback", AvatarFile: v6Ptr("file2"), NameRepresentations: []monica.V6Name{{GivenName: v6Ptr("First")}}, Values: []monica.V6FieldValue{{Field: "categories", ListItems: []string{"Office"}}}},
				},
				Relationships: []monica.V6Relationship{
					{UUID: "r1", Type: nil, Contact: "all", OtherContact: "fallback", Status: "ended", EndedOn: v6Ptr("2020-01-01")},
					{UUID: "r2", Type: v6Ptr("rt"), Contact: "all", OtherContact: "no-name"},
					{UUID: "r3", Type: v6Ptr("rt"), Contact: "all", OtherContact: "missing"},
				},
				LifeEvents: []monica.V6LifeEvent{
					{UUID: "le1", Type: v6Ptr("first_meeting"), HappenedOn: "2020-01-01", DatePrecision: "month", Participants: []string{"all"}, Values: []monica.V6FieldValue{{Field: "dish", Value: "Pie"}}},
					{UUID: "le2", HappenedOn: "2020-01-01", Participants: []string{}},
					{UUID: "le3", Type: v6Ptr("meal"), Title: v6Ptr("Lunch"), HappenedOn: "2020-01-02", EndedOn: v6Ptr("2020-01-03"), Participants: []string{"all", "missing"}},
					{UUID: "le4", HappenedOn: "2020-01-04", Participants: []string{"all"}},
				},
				Reminders: []monica.V6Reminder{
					{UUID: "rm1", Record: "all", Name: "Inactive", Cadence: "yearly", IsActive: false},
					{UUID: "rm2", Record: "all", Name: "No date", Cadence: "yearly", IsActive: true},
					{UUID: "rm3", Record: "all", Name: "Unknown cadence", Cadence: "daily", StartsOn: v6Ptr("2026-09-01"), IsActive: true},
					{UUID: "rm4", Record: "all", Name: "Weekly", Cadence: "weekly", Interval: 2, StartsOn: v6Ptr("2026-09-01"), IsActive: true},
					{UUID: "rm5", Record: "all", Name: "Quarterly", Cadence: "monthly", Interval: 3, StartsOn: v6Ptr("2026-09-01"), IsActive: true},
					{UUID: "rm6", Record: "all", Name: "Six months", Cadence: "monthly", Interval: 6, StartsOn: v6Ptr("2026-09-01"), IsActive: true},
					{UUID: "rm7", Record: "all", Name: "Monthly", Cadence: "monthly", Interval: 12, StartsOn: v6Ptr("2026-09-01"), IsActive: true},
					{UUID: "rm8", Record: "all", Name: "Past", Cadence: "once", StartsOn: v6Ptr("2020-09-01"), IsActive: true},
					{UUID: "rm9", Record: "all", Name: "Birthday", Cadence: "yearly", Source: "field_value", Value: &monica.V6ReminderDate{Section: "s", Field: "birthday"}, IsActive: true},
					{UUID: "rm10", Record: "missing", Name: "Missing contact", Cadence: "yearly", StartsOn: v6Ptr("2026-09-01"), IsActive: true},
				},
				Groups: []monica.V6Group{
					{UUID: "g1", Name: "Empty"},
					{UUID: "g2", Name: "Full", Description: v6Ptr("Desc"), Members: []monica.V6Member{{Contact: "all", Role: v6Ptr("Chair"), JoinedOn: v6Ptr("2020-01-01")}, {Contact: "missing"}}, Notes: []monica.V6GroupNote{{Body: "Note"}}, Files: []string{"f"}, LifeEvents: []string{"le"}, Reminders: []monica.V6GroupReminder{{Name: "R"}}},
				},
				Entities: []monica.V6Entity{{UUID: "p1", Name: "Goat", EntityType: "animals"}},
			}},
		},
	}

	plan := MapMonicaV6Export(exp, now)
	require.NotEmpty(t, plan.Contacts)
	require.Len(t, plan.Tags, 1)
	assert.Equal(t, "Office", plan.Tags[0].Name)
	// The relationship to a missing contact is skipped, the custom type and
	// the ended row still produce edges.
	require.Len(t, plan.Relationships, 2)
	assert.Equal(t, "ended", plan.Relationships[0].Metadata["status"])
	// One life event has no participants, one is titled and ended.
	require.Len(t, plan.Activities, 3)
	assert.Equal(t, "First meeting", plan.Activities[0].Title)
	assert.Equal(t, "2020-01-03", plan.Activities[1].EndDate)
	assert.Equal(t, "Life event", plan.Activities[2].Title)
	// Reminders: inactive, no date and unknown cadence are dropped; past
	// one-time is skipped; the rest land.
	require.Len(t, plan.Reminders, 5)
	require.Len(t, plan.Circles, 2)
	require.Len(t, plan.Preferences, 4)

	assert.True(t, hasV6Issue(plan, "value.star_sign", ImportIssueCategoryUnsupported))
	assert.True(t, hasV6Issue(plan, "photo", ImportIssueCategoryTransformed))
	assert.True(t, hasV6Issue(plan, "relationship.type", ImportIssueCategoryTransformed))
	assert.True(t, hasV6Issue(plan, "life_event.field.dish", ImportIssueCategoryUnsupported))
	assert.True(t, hasV6Issue(plan, "group.notes", ImportIssueCategoryUnsupported))
	assert.True(t, hasV6Issue(plan, "group.details", ImportIssueCategoryUnsupported))
	assert.True(t, hasV6Issue(plan, "profile", ImportIssueCategoryUnsupported))
}

func hasV6Issue(plan *ImportSourcePlan, field, category string) bool {
	for _, issue := range plan.Report.Issues {
		if issue.Field == field && issue.Category == category {
			return true
		}
	}
	return false
}

func TestMonicaV6NilExport(t *testing.T) {
	t.Parallel()
	plan := MapMonicaV6Export(nil, time.Now())
	require.NotNil(t, plan)
	assert.Equal(t, "monica", plan.System)
	assert.Empty(t, plan.Contacts)
}
