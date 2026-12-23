package services

import (
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"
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
	assertV6KitchenSinkContact(t, plan)
	assertV6KitchenSinkRecords(t, plan)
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

func v6PlanContact(t *testing.T, plan *ImportSourcePlan, uuid string) MappedContact {
	t.Helper()
	for _, mc := range plan.Contacts {
		if mc.Ref.ExternalID == "contact/"+uuid {
			return mc
		}
	}
	t.Fatalf("contact %s not in plan", uuid)
	return MappedContact{}
}

// assertV6KitchenSinkContact pins every value the kitchen-sink contact
// carries, so dropping or misrouting any one of them fails here rather than
// only lowering an unasserted line count.
func assertV6KitchenSinkContact(t *testing.T, plan *ImportSourcePlan) {
	t.Helper()
	mc := v6PlanContact(t, plan, "all")
	assert.True(t, mc.Archived)
	assert.True(t, mc.Favorite)
	assert.Empty(t, plan.SelfContact.ExternalID, "no contact in this export is marked is_me")
	card := mc.Record.Card

	require.NotNil(t, card.Name)
	assert.Equal(t, "Ada Lovelace", card.Name.Full)
	assert.Equal(t, []contactmodel.NameComponent{
		{Kind: "title", Value: "Dr"},
		{Kind: "given", Value: "Ada"},
		{Kind: "given2", Value: "Augusta"},
		{Kind: "surname", Value: "Lovelace"},
		{Kind: "generation", Value: "Jr"},
		{Kind: "surname2", Value: "Maiden"},
	}, card.Name.Components)
	require.Len(t, card.Nicknames, 1)
	assert.Equal(t, "Nick", card.Nicknames[0].Name)

	require.Len(t, card.Emails, 1)
	assert.Equal(t, "ada@example.test", card.Emails[0].Address)
	assert.Equal(t, "Work", card.Emails[0].Label)
	require.Len(t, card.Phones, 1)
	assert.Equal(t, "+15551212", card.Phones[0].Number)
	assert.Equal(t, "Home", card.Phones[0].Label)
	require.Len(t, card.Links, 1)
	assert.Equal(t, "https://ada.example.test", card.Links[0].URI)

	require.Len(t, card.Addresses, 1)
	assert.Equal(t, []string{"work"}, card.Addresses[0].Contexts)
	assert.Equal(t, "GB", card.Addresses[0].CountryCode)

	require.Len(t, card.Anniversaries, 1)
	assert.Equal(t, "birth", card.Anniversaries[0].Kind)
	require.NotNil(t, card.Anniversaries[0].Date.Partial)
	assert.Equal(t, 1815, *card.Anniversaries[0].Date.Partial.Year)

	assert.Equal(t, "First\nSecond", mc.Record.Envelope.ContactInformation, "repeated descriptions are joined, not overwritten")
	require.Len(t, card.Titles, 1)
	assert.Equal(t, "Programmer", card.Titles[0].Name)
	require.Len(t, card.Organizations, 1)
	assert.Equal(t, "Analytical Engine Co", card.Organizations[0].Name)
	require.Len(t, card.Notes, 2)
	assert.Equal(t, "Note one", card.Notes[0].Note)
	assert.Equal(t, "Note two", card.Notes[1].Note)
	assert.Equal(t, "female", mc.Record.Envelope.Gender)
	assert.Equal(t, "Met on 1840-01-01 — A lecture — Introduced by a friend", mc.Record.Envelope.HowWeMet)

	langs := make([]string, 0, len(card.PreferredLanguages))
	for _, l := range card.PreferredLanguages {
		langs = append(langs, l.Language)
	}
	assert.Equal(t, []string{"English", "French"}, langs)
	assert.Equal(t, []contactmodel.PersonalInfo{
		{Kind: "hobby", Value: "Maths"},
		{Kind: "interest", Value: "Engines"},
		{Kind: "interest", Value: "Poetry"},
	}, card.PersonalInfo)
	assert.Empty(t, card.Media, "a missing avatar file is reported, not invented")

	fallback := v6PlanContact(t, plan, "fallback")
	require.Len(t, fallback.Record.Card.Media, 1)
	assert.Equal(t, "data:application/octet-stream;base64,aGVsbG8=", fallback.Record.Card.Media[0].URI)
}

// assertV6KitchenSinkRecords pins the non-contact records' values.
func assertV6KitchenSinkRecords(t *testing.T, plan *ImportSourcePlan) {
	t.Helper()
	prefs := map[string]MappedPreference{}
	for _, p := range plan.Preferences {
		prefs[p.Key] = p
	}
	require.Len(t, prefs, 4)
	assert.Equal(t, MappedPreference{Ref: SourceRef{System: "monica", ExternalID: "contact/all/value//dietary_preferences"}, Contact: v6Ref("contact", "all"), Category: models.PreferenceCategoryFood, Key: "dietary_preferences", Value: "Vegetarian"}, prefs["dietary_preferences"])
	assert.Equal(t, models.PreferenceCategoryFood, prefs["favourite_dishes"].Category)
	assert.Equal(t, "Pie", prefs["favourite_dishes"].Value)
	assert.Equal(t, models.PreferenceCategoryDrink, prefs["favourite_drinks"].Category)
	assert.Equal(t, "Tea", prefs["favourite_drinks"].Value)
	assert.Equal(t, models.PreferenceCategoryFood, prefs["allergies"].Category)
	assert.Equal(t, "Pollen", prefs["allergies"].Value)

	rels := map[string]MappedRelationship{}
	for _, r := range plan.Relationships {
		rels[r.Ref.ExternalID] = r
	}
	r1 := rels["relationship/r1"]
	assert.Equal(t, "related_to", r1.Type)
	assert.Equal(t, map[string]interface{}{"status": "ended"}, r1.Metadata)
	require.NotNil(t, r1.EndDate)
	assert.Equal(t, 2020, *r1.EndDate.Year)
	assert.Nil(t, r1.StartDate)
	assert.Equal(t, "friend_of", rels["relationship/r2"].Type)

	acts := map[string]MappedActivity{}
	for _, a := range plan.Activities {
		acts[a.Ref.ExternalID] = a
	}
	assert.Equal(t, "Lunch", acts["life_event/le3"].Title)
	assert.Equal(t, []SourceRef{v6Ref("contact", "all")}, acts["life_event/le3"].Contacts)

	reminders := map[string]MappedReminder{}
	for _, r := range plan.Reminders {
		reminders[r.Ref.ExternalID] = r
	}
	assert.Equal(t, "weekly", reminders["reminder/rm4"].Recurrence)
	assert.Equal(t, "quarterly", reminders["reminder/rm5"].Recurrence)
	assert.Equal(t, "six-months", reminders["reminder/rm6"].Recurrence)
	assert.Equal(t, "monthly", reminders["reminder/rm7"].Recurrence)
	birthday := reminders["reminder/rm9"]
	assert.Equal(t, "yearly", birthday.Recurrence)
	assert.Equal(t, "2026-12-10T00:00:00Z", birthday.RemindAt)
	require.NotNil(t, birthday.ReoccurFromCompletion)
	assert.False(t, *birthday.ReoccurFromCompletion, "a yearly reminder on the birthday recurs on the date, not from completion")
	require.NotNil(t, reminders["reminder/rm4"].ReoccurFromCompletion)
	assert.True(t, *reminders["reminder/rm4"].ReoccurFromCompletion)

	circles := map[string]MappedCircle{}
	for _, c := range plan.Circles {
		circles[c.Name] = c
	}
	assert.Equal(t, "Desc", circles["Full"].Description)
	assert.Equal(t, []SourceRef{v6Ref("contact", "all")}, circles["Full"].Members)
	assert.Empty(t, circles["Empty"].Members)
}

func v6SinglePersonExport(contact monica.V6Contact, vault func(*monica.V6Vault)) *monica.V6Export {
	if contact.UUID == "" {
		contact.UUID = "p"
	}
	if contact.NameRepresentations == nil {
		contact.NameRepresentations = []monica.V6Name{{IsDisplay: true, GivenName: v6Ptr("Pat")}}
	}
	v := monica.V6Vault{UUID: "v", Contacts: []monica.V6Contact{contact}}
	if vault != nil {
		vault(&v)
	}
	return &monica.V6Export{Version: "2.0-preview.1", Account: monica.V6Account{Vaults: []monica.V6Vault{v}}}
}

// TestMonicaV6ReminderTimeOfDayUsesItsTimezone: Monica stores a reminder's
// time of day in the reminder's own zone. 09:00 in New York is 13:00Z in
// September, not 09:00Z.
func TestMonicaV6ReminderTimeOfDayUsesItsTimezone(t *testing.T) {
	t.Parallel()
	now := time.Date(2026, 8, 1, 0, 0, 0, 0, time.UTC)
	reminder := func(id, timeOfDay, tz string) monica.V6Reminder {
		r := monica.V6Reminder{UUID: id, Record: "p", Name: id, Cadence: "yearly", Interval: 1, StartsOn: v6Ptr("2026-09-01"), IsActive: true}
		if timeOfDay != "" {
			r.TimeOfDay = v6Ptr(timeOfDay)
		}
		if tz != "" {
			r.Timezone = v6Ptr(tz)
		}
		return r
	}
	exp := v6SinglePersonExport(monica.V6Contact{}, func(v *monica.V6Vault) {
		v.Reminders = []monica.V6Reminder{
			reminder("zoned", "09:00:00", "America/New_York"),
			reminder("short", "09:30", "Europe/Berlin"),
			reminder("utc", "07:15:00", ""),
			reminder("bad-zone", "09:00:00", "Mars/Olympus_Mons"),
			reminder("bad-time", "9 o'clock", "America/New_York"),
		}
	})
	plan := MapMonicaV6Export(exp, now)
	at := map[string]time.Time{}
	for _, r := range plan.Reminders {
		parsed, err := time.Parse(time.RFC3339, r.RemindAt)
		require.NoError(t, err, r.RemindAt)
		at[r.Ref.ExternalID] = parsed
	}
	require.Len(t, at, 5)
	assert.True(t, time.Date(2026, 9, 1, 13, 0, 0, 0, time.UTC).Equal(at["reminder/zoned"]), at["reminder/zoned"])
	assert.True(t, time.Date(2026, 9, 1, 7, 30, 0, 0, time.UTC).Equal(at["reminder/short"]), at["reminder/short"])
	assert.True(t, time.Date(2026, 9, 1, 7, 15, 0, 0, time.UTC).Equal(at["reminder/utc"]), at["reminder/utc"])
	assert.True(t, time.Date(2026, 9, 1, 9, 0, 0, 0, time.UTC).Equal(at["reminder/bad-zone"]), at["reminder/bad-zone"])
	assert.True(t, hasV6IssueFor(plan, "monica reminder/bad-zone", "reminder.timezone", ImportIssueCategoryLossy), "an unknown zone is named, not silently read as UTC")
	assert.True(t, hasV6IssueFor(plan, "monica reminder/bad-time", "reminder.time_of_day", ImportIssueCategoryLossy), "an unreadable time of day is named, not silently dropped")
}

// TestMonicaV6NonDisplayNamesAreNamedLosses: the mapping doc promises that
// transliterated and phonetic name representations are named in the loss
// report.
func TestMonicaV6NonDisplayNamesAreNamedLosses(t *testing.T) {
	t.Parallel()
	exp := v6SinglePersonExport(monica.V6Contact{NameRepresentations: []monica.V6Name{
		{IsDisplay: true, Kind: "written", GivenName: v6Ptr("Yuki")},
		{Kind: "phonetic", GivenName: v6Ptr("ユキ")},
	}}, nil)
	plan := MapMonicaV6Export(exp, time.Now())
	assert.True(t, hasV6IssueFor(plan, "monica contact/p", "name_representations", ImportIssueCategoryLossy))

	single := MapMonicaV6Export(v6SinglePersonExport(monica.V6Contact{}, nil), time.Now())
	assert.False(t, hasV6IssueFor(single, "monica contact/p", "name_representations", ImportIssueCategoryLossy), "one representation loses nothing")
}

func TestMonicaV6GroupDatesAreNamedLosses(t *testing.T) {
	t.Parallel()
	exp := v6SinglePersonExport(monica.V6Contact{}, func(v *monica.V6Vault) {
		v.Groups = []monica.V6Group{
			{UUID: "dated", Name: "Dated", StartedOn: v6Ptr("2005-01-01"), Members: []monica.V6Member{{Contact: "p"}}},
			{UUID: "plain", Name: "Plain", Members: []monica.V6Member{{Contact: "p"}}},
		}
	})
	plan := MapMonicaV6Export(exp, time.Now())
	assert.True(t, hasV6IssueFor(plan, "monica group/dated", "group.dates", ImportIssueCategoryUnsupported))
	assert.False(t, hasV6IssueFor(plan, "monica group/plain", "group.dates", ImportIssueCategoryUnsupported))
}

// TestMonicaV6RepeatedPreferenceRowsKeepDistinctRefs: two rows of the same
// template field are two preferences; sharing a ref would make the engine
// treat the second as a re-run of the first.
func TestMonicaV6RepeatedPreferenceRowsKeepDistinctRefs(t *testing.T) {
	t.Parallel()
	exp := v6SinglePersonExport(monica.V6Contact{Values: []monica.V6FieldValue{
		{Section: "food", Field: "allergies", Row: v6Ptr(0), Value: "Peanuts"},
		{Section: "food", Field: "allergies", Row: v6Ptr(1), Value: "Shellfish"},
	}}, nil)
	plan := MapMonicaV6Export(exp, time.Now())
	require.Len(t, plan.Preferences, 2)
	assert.NotEqual(t, plan.Preferences[0].Ref, plan.Preferences[1].Ref)
}

// TestMonicaV6PartialContactMessageIsAccurate: a partial contact is skipped
// and so is everything that points at it; the report must not claim the
// relationship carries it.
func TestMonicaV6PartialContactMessageIsAccurate(t *testing.T) {
	t.Parallel()
	exp := v6SinglePersonExport(monica.V6Contact{}, func(v *monica.V6Vault) {
		v.Contacts = append(v.Contacts, monica.V6Contact{UUID: "stub", IsPartial: true})
		v.Relationships = []monica.V6Relationship{{UUID: "r", Contact: "p", OtherContact: "stub"}}
	})
	plan := MapMonicaV6Export(exp, time.Now())
	assert.Empty(t, plan.Relationships)
	for _, issue := range plan.Report.Issues {
		if issue.Record == "monica contact/stub" {
			assert.NotContains(t, issue.Message, "carries it")
		}
	}
	assert.True(t, hasV6IssueFor(plan, "monica relationship/r", "relationship", ImportIssueCategorySkipped))
}

func hasV6IssueFor(plan *ImportSourcePlan, record, field, category string) bool {
	for _, issue := range plan.Report.Issues {
		if issue.Record == record && issue.Field == field && issue.Category == category {
			return true
		}
	}
	return false
}

// TestMonicaV6DeceasedContactMapsToDeathAnniversary: preview.3 exports a
// contact's deceased flag and date on the contact instead of a template
// value. A date becomes the death anniversary (the neutral model's deceased
// state); a bare marker with no date is named, as the classic mapper does.
func TestMonicaV6DeceasedContactMapsToDeathAnniversary(t *testing.T) {
	t.Parallel()
	cases := []struct {
		name string
		date *monica.V6DeathDate
		want contactmodel.PartialDate
	}{
		{
			name: "full date",
			date: &monica.V6DeathDate{Day: v6Ptr(20), Month: v6Ptr(1), Year: v6Ptr(2024)},
			want: contactmodel.PartialDate{Year: v6Ptr(2024), Month: v6Ptr(1), Day: v6Ptr(20)},
		},
		{
			name: "year unknown",
			date: &monica.V6DeathDate{Day: v6Ptr(20), Month: v6Ptr(1)},
			want: contactmodel.PartialDate{Month: v6Ptr(1), Day: v6Ptr(20)},
		},
		{
			name: "month unknown",
			date: &monica.V6DeathDate{Year: v6Ptr(2024)},
			want: contactmodel.PartialDate{Year: v6Ptr(2024)},
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			plan := MapMonicaV6Export(v6SinglePersonExport(monica.V6Contact{
				IsDeceased: true,
				DeceasedOn: tc.date,
				Values: []monica.V6FieldValue{
					{Section: "general", Field: "birthday", Value: "1950-05-06"},
				},
			}, nil), time.Now())
			mc := v6PlanContact(t, plan, "p")
			death := mc.Record.Card.DeathAnniversary()
			require.NotNil(t, death)
			assert.Equal(t, contactmodel.AnniversaryKindDeath, death.Kind)
			require.NotNil(t, death.Date.Partial)
			assert.Equal(t, tc.want.Year, death.Date.Partial.Year)
			assert.Equal(t, tc.want.Month, death.Date.Partial.Month)
			assert.Equal(t, tc.want.Day, death.Date.Partial.Day)
			assert.False(t, hasV6IssueFor(plan, "monica contact/p", "is_deceased", ImportIssueCategoryTransformed))
		})
	}

	for _, tc := range []struct {
		name string
		date *monica.V6DeathDate
	}{
		{"null date", nil},
		{"unknown parts", &monica.V6DeathDate{}},
	} {
		t.Run("bare marker "+tc.name, func(t *testing.T) {
			plan := MapMonicaV6Export(v6SinglePersonExport(monica.V6Contact{IsDeceased: true, DeceasedOn: tc.date}, nil), time.Now())
			mc := v6PlanContact(t, plan, "p")
			assert.Nil(t, mc.Record.Card.DeathAnniversary())
			assert.True(t, hasV6IssueFor(plan, "monica contact/p", "is_deceased", ImportIssueCategoryTransformed))
		})
	}

	alive := MapMonicaV6Export(v6SinglePersonExport(monica.V6Contact{}, nil), time.Now())
	assert.Nil(t, v6PlanContact(t, alive, "p").Record.Card.DeathAnniversary())
	assert.False(t, hasV6IssueFor(alive, "monica contact/p", "is_deceased", ImportIssueCategoryTransformed))
}

// TestMonicaV6RemembranceReminderPointerIsNamedLoss: the pointer marks which
// reminder is the death-anniversary reminder. The reminder row itself imports
// or skips through reminders[], but the designation has no neutral home.
func TestMonicaV6RemembranceReminderPointerIsNamedLoss(t *testing.T) {
	t.Parallel()
	exp := v6SinglePersonExport(monica.V6Contact{
		IsDeceased:          true,
		DeceasedOn:          &monica.V6DeathDate{Day: v6Ptr(20), Month: v6Ptr(2), Year: v6Ptr(2024)},
		RemembranceReminder: v6Ptr("rem"),
	}, nil)
	plan := MapMonicaV6Export(exp, time.Now())
	assert.True(t, hasV6IssueFor(plan, "monica contact/p", "remembrance_reminder", ImportIssueCategoryLossy))
	assert.False(t, hasV6IssueFor(MapMonicaV6Export(v6SinglePersonExport(monica.V6Contact{}, nil), time.Now()),
		"monica contact/p", "remembrance_reminder", ImportIssueCategoryLossy), "no pointer loses nothing")
}

// TestMonicaV6NonGregorianDateIsNamedLossy: the account export converts a
// non-Gregorian recurring date into a Gregorian value_date, so importing it
// as a Gregorian anniversary is useful but changes its yearly recurrence.
// That must be named, never silent.
func TestMonicaV6NonGregorianDateIsNamedLossy(t *testing.T) {
	t.Parallel()
	exp := v6SinglePersonExport(monica.V6Contact{Values: []monica.V6FieldValue{{
		Section: "general", Field: "birthday", Value: "1980-03-25",
		Calendar:     "hebrew",
		CalendarDate: &monica.V6CalendarDate{Year: v6Ptr(5740), Month: v6Ptr(7), Day: v6Ptr(8)},
	}}}, nil)
	plan := MapMonicaV6Export(exp, time.Now())
	mc := v6PlanContact(t, plan, "p")
	require.Len(t, mc.Record.Card.Anniversaries, 1)
	assert.Equal(t, "birth", mc.Record.Card.Anniversaries[0].Kind)
	assert.True(t, hasV6IssueFor(plan, "monica contact/p", "value.birthday.calendar", ImportIssueCategoryLossy))
	for _, issue := range plan.Report.Issues {
		if issue.Field == "value.birthday.calendar" {
			assert.Contains(t, issue.Message, "hebrew")
		}
	}

	for _, calendar := range []string{"", "gregorian"} {
		plain := MapMonicaV6Export(v6SinglePersonExport(monica.V6Contact{Values: []monica.V6FieldValue{{
			Section: "general", Field: "birthday", Value: "1980-03-25", Calendar: calendar,
		}}}, nil), time.Now())
		assert.False(t, hasV6IssueFor(plain, "monica contact/p", "value.birthday.calendar", ImportIssueCategoryLossy), calendar)
	}
}

// TestMonicaV6LifeEventFlagsAreNamedLosses: preview.3 exports whether the
// user was there and whether the event was in person. The neutral Activity
// carries neither, so the dropped facts must be named.
func TestMonicaV6LifeEventFlagsAreNamedLosses(t *testing.T) {
	t.Parallel()
	exp := v6SinglePersonExport(monica.V6Contact{}, func(v *monica.V6Vault) {
		v.LifeEvents = []monica.V6LifeEvent{
			{UUID: "lossy", HappenedOn: "2025-04-30", Participants: []string{"p"}, UserWasThere: v6Ptr(false), IsInPerson: v6Ptr(true)},
			{UUID: "remote", HappenedOn: "2025-04-30", Participants: []string{"p"}, UserWasThere: v6Ptr(true), IsInPerson: v6Ptr(false)},
			{UUID: "plain", HappenedOn: "2025-04-30", Participants: []string{"p"}, UserWasThere: v6Ptr(true)},
		}
	})
	plan := MapMonicaV6Export(exp, time.Now())
	assert.True(t, hasV6IssueFor(plan, "monica life_event/lossy", "user_was_there", ImportIssueCategoryLossy))
	assert.True(t, hasV6IssueFor(plan, "monica life_event/lossy", "is_in_person", ImportIssueCategoryLossy))
	assert.False(t, hasV6IssueFor(plan, "monica life_event/remote", "user_was_there", ImportIssueCategoryLossy))
	assert.True(t, hasV6IssueFor(plan, "monica life_event/remote", "is_in_person", ImportIssueCategoryLossy))
	assert.False(t, hasV6IssueFor(plan, "monica life_event/plain", "user_was_there", ImportIssueCategoryLossy))
	assert.False(t, hasV6IssueFor(plan, "monica life_event/plain", "is_in_person", ImportIssueCategoryLossy))
}

// TestMonicaV6InactiveReminderReasonIsReported: preview.3 gives an inactive
// reminder a machine reason; the skipped report should name it.
func TestMonicaV6InactiveReminderReasonIsReported(t *testing.T) {
	t.Parallel()
	exp := v6SinglePersonExport(monica.V6Contact{}, func(v *monica.V6Vault) {
		v.Reminders = []monica.V6Reminder{{
			UUID: "r", Record: "p", Name: "Birthday", Cadence: "yearly",
			IsActive: false, InactiveReason: v6Ptr("contact_deceased"),
		}}
	})
	plan := MapMonicaV6Export(exp, time.Now())
	assert.True(t, hasV6IssueFor(plan, "monica reminder/r", "reminder", ImportIssueCategorySkipped))
	for _, issue := range plan.Report.Issues {
		if issue.Record == "monica reminder/r" {
			assert.Contains(t, issue.Message, "contact_deceased")
		}
	}
}
