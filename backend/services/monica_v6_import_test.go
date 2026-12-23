package services

import (
	"os"
	"testing"
	"time"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"mycorrhizal/monica"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

const monicaV6ExportRelPath = "testdata/monica-v6-fixture/export.json"

func loadMonicaV6Fixture(t *testing.T) *monica.V6Export {
	t.Helper()
	f, err := os.Open(findUp(t, monicaV6ExportRelPath))
	require.NoError(t, err)
	defer f.Close()
	exp, err := monica.LoadV6Export(f)
	require.NoError(t, err)
	return exp
}

// importMonicaV6Fixture drives the real mapper and engine into a migrated
// schema, the same way the classic fixture test does.
func importMonicaV6Fixture(t *testing.T, now time.Time) (*gorm.DB, models.User, *ImportReport, *ImportSourcePlan) {
	t.Helper()
	db := dbtest.New(t)
	user := createSourceImportUser(t, db)

	plan := MapMonicaV6Export(loadMonicaV6Fixture(t), now)
	report, err := ExecuteSourceImport(db, user.ID, plan)
	require.NoError(t, err)
	return db, user, report, plan
}

func TestMonicaV6Import_FixtureLandsInRealMigratedSchema(t *testing.T) {
	now := time.Date(2026, 8, 1, 0, 0, 0, 0, time.UTC)
	db, user, report, plan := importMonicaV6Fixture(t, now)

	// Me, Pam, Dwight and Cece import; the partial contact is skipped (and
	// anything pointing at it would be too).
	assert.Equal(t, 4, report.ContactsCreated)
	assert.Equal(t, "contact/contact-me", plan.SelfContact.ExternalID)

	var contacts []models.Contact
	require.NoError(t, db.Where("user_id = ?", user.ID).Find(&contacts).Error)
	require.Len(t, contacts, 4)
	byName := map[string]*models.Contact{}
	for i := range contacts {
		byName[contacts[i].Firstname] = &contacts[i]
	}

	pam := byName["Pam"]
	require.NotNil(t, pam)
	assert.Equal(t, "Beesly", pam.Lastname)
	assert.Equal(t, "Pammy", pam.Nickname)
	assert.Equal(t, "female", pam.Gender)
	assert.Equal(t, "1980-03-25", pam.Birthday)
	assert.Equal(t, "Receptionist", pam.JobTitle)
	assert.Equal(t, "Dunder Mifflin", pam.Organization)
	assert.True(t, pam.IsFavorite)
	assert.Contains(t, pam.ContactInformation, "Receptionist and artist")
	require.Len(t, pam.Emails, 1)
	assert.Equal(t, "pam@dundermifflin.test", pam.Emails[0].Value)
	require.Len(t, pam.Phones, 1)
	assert.Equal(t, "+15705551212", pam.Phones[0].Value)
	require.Len(t, pam.URLs, 1)
	assert.Equal(t, "https://pam.example.test", pam.URLs[0].Value)
	require.Len(t, pam.Addresses, 1)
	assert.Equal(t, "Scranton", pam.Addresses[0].City)
	require.Len(t, pam.Card.Addresses, 1)
	assert.Equal(t, "US", pam.Card.Addresses[0].CountryCode)
	require.Len(t, pam.Card.PersonalInfo, 1)
	assert.Equal(t, "hobby", pam.Card.PersonalInfo[0].Kind)
	assert.Equal(t, "Sketching", pam.Card.PersonalInfo[0].Value)
	require.Len(t, pam.Card.Media, 1)
	assert.Equal(t, "photo", pam.Card.Media[0].Kind)
	assert.Contains(t, pam.Card.Media[0].URI, "data:image/png;base64,")

	dwight := byName["Dwight"]
	require.NotNil(t, dwight)
	assert.True(t, dwight.Archived)
	assert.Equal(t, "--01-20", dwight.Birthday, "year-unknown birthday survives as a partial date")
	require.Len(t, dwight.Card.Notes, 1)
	assert.Equal(t, "Assistant to the regional manager.", dwight.Card.Notes[0].Note)
	assert.True(t, dwight.Card.IsDeceased(), "preview.3 is_deceased/deceased_on becomes the death anniversary")
	death := dwight.Card.DeathAnniversary()
	require.NotNil(t, death)
	require.NotNil(t, death.Date.Partial)
	assert.Equal(t, 2024, *death.Date.Partial.Year)
	assert.Equal(t, 2, *death.Date.Partial.Month)
	assert.Equal(t, 20, *death.Date.Partial.Day)

	// Categories become tags, one per label, with every holder.
	var tags []models.Tag
	require.NoError(t, db.Where("user_id = ?", user.ID).Find(&tags).Error)
	require.Len(t, tags, 1)
	assert.Equal(t, "Office", tags[0].Name)
	var tagLinks []models.ContactTag
	require.NoError(t, db.Where("user_id = ?", user.ID).Find(&tagLinks).Error)
	require.Len(t, tagLinks, 1)
	assert.Equal(t, pam.VCardUID, tagLinks[0].ContactVCardUID)

	// Food preference.
	var prefs []models.Preference
	require.NoError(t, db.Where("user_id = ?", user.ID).Find(&prefs).Error)
	require.Len(t, prefs, 1)
	assert.Equal(t, models.PreferenceCategoryFood, prefs[0].Category)
	assert.Equal(t, "Vegetarian", prefs[0].Value)

	// Relationship direction: contact_a holds role_a, so Michael -> Cece is
	// parent_of; the spouse pair is symmetric; a user-defined type falls back
	// to related_to without losing the edge.
	var edges []models.RelationshipEdge
	require.NoError(t, db.Where("user_id = ?", user.ID).Find(&edges).Error)
	byType := map[string][]models.RelationshipEdge{}
	for _, e := range edges {
		byType[e.Type] = append(byType[e.Type], e)
	}
	require.Len(t, byType["parent_of"], 1)
	assert.Equal(t, byName["Michael"].VCardUID, byType["parent_of"][0].SourceID)
	assert.Equal(t, byName["Cece"].VCardUID, byType["parent_of"][0].TargetID)
	require.NotNil(t, byType["parent_of"][0].StartDate, "the relationship period survives")
	assert.Equal(t, 2018, *byType["parent_of"][0].StartDate.Year)
	assert.Equal(t, 10, *byType["parent_of"][0].StartDate.Month)
	require.Len(t, byType["spouse_of"], 1)
	require.Len(t, byType["related_to"], 1)
	assert.Equal(t, "ended", byType["related_to"][0].Metadata["status"])
	assert.Equal(t, "A user-defined type with no neutral token.", byType["related_to"][0].Metadata["notes"])
	require.NotNil(t, byType["related_to"][0].EndDate)
	assert.Equal(t, 2020, *byType["related_to"][0].EndDate.Year)

	// Life event with both contact participants.
	var activities []models.Activity
	require.NoError(t, db.Where("user_id = ?", user.ID).Find(&activities).Error)
	require.Len(t, activities, 1)
	assert.Equal(t, "Lunch at Cugino's", activities[0].Title)
	assert.Equal(t, "Scranton", activities[0].Location)
	assert.Equal(t, "Pam and Dwight argued about the beet salad.", activities[0].Description)
	assert.Equal(t, "2025-04-30", activities[0].Date.Format("2006-01-02"))
	var activityContacts int64
	require.NoError(t, db.Table("activity_contacts").Where("activity_id = ?", activities[0].ID).Count(&activityContacts).Error)
	assert.EqualValues(t, 2, activityContacts)

	// Reminders: one manual, one read from Pam's birthday, and Dwight's
	// remembrance reminder from the preview.3 `remembrance_reminder` link.
	var reminders []models.Reminder
	require.NoError(t, db.Where("user_id = ?", user.ID).Find(&reminders).Error)
	require.Len(t, reminders, 3)
	remindersByMessage := map[string]models.Reminder{}
	for _, r := range reminders {
		remindersByMessage[r.Message] = r
	}
	remembrance, ok := remindersByMessage["Anniversary of Dwight Schrute's death"]
	require.True(t, ok, "the reminder row behind remembrance_reminder is imported")
	assert.Equal(t, "yearly", remembrance.Recurrence)
	birthday := remindersByMessage["Birthday"]
	assert.Equal(t, "yearly", birthday.Recurrence)
	assert.Equal(t, "2027-03-25", birthday.RemindAt.Format("2006-01-02"))
	require.NotNil(t, birthday.ReoccurFromCompletion)
	assert.False(t, *birthday.ReoccurFromCompletion)
	// The manual reminder's 09:00 is New York time (the reminder's own zone).
	manual := remindersByMessage["Ask about the art school application"]
	assert.Equal(t, "yearly", manual.Recurrence)
	assert.True(t, time.Date(2026, 9, 1, 13, 0, 0, 0, time.UTC).Equal(manual.RemindAt), manual.RemindAt.String())

	// A group becomes a circle with its current members only.
	var circles []models.Circle
	require.NoError(t, db.Where("user_id = ?", user.ID).Find(&circles).Error)
	require.Len(t, circles, 1)
	assert.Equal(t, "Party planning committee", circles[0].Name)
	var members []models.CircleMember
	require.NoError(t, db.Where("circle_id = ?", circles[0].ID).Find(&members).Error)
	require.Len(t, members, 1)
	assert.Equal(t, pam.VCardUID, members[0].MemberVCardUID)

	// The loss report names the profile, the custom template field, the
	// life-event field, the group details and the partial contact.
	var sawProfile, sawUnknownField, sawLifeEventField, sawPartial, sawGroupNotes bool
	var sawCalendarLoss, sawInPersonLoss, sawUserNotThere, sawRemembranceLoss bool
	for _, issue := range report.Issues {
		switch {
		case issue.Record == "monica profile/entity-goat" && issue.Category == ImportIssueCategoryUnsupported:
			sawProfile = true
		case issue.Field == "value.star_sign" && issue.Category == ImportIssueCategoryUnsupported:
			sawUnknownField = true
		case issue.Field == "life_event.field.dish":
			sawLifeEventField = true
		case issue.Record == "monica contact/contact-partial" && issue.Category == ImportIssueCategorySkipped:
			sawPartial = true
		case issue.Field == "group.notes":
			sawGroupNotes = true
		case issue.Record == "monica contact/contact-cece" && issue.Field == "value.birthday.calendar" && issue.Category == ImportIssueCategoryLossy:
			sawCalendarLoss = true
		case issue.Record == "monica life_event/life-lunch" && issue.Field == "is_in_person" && issue.Category == ImportIssueCategoryLossy:
			sawInPersonLoss = true
		case issue.Record == "monica life_event/life-lunch" && issue.Field == "user_was_there" && issue.Category == ImportIssueCategoryLossy:
			sawUserNotThere = true
		case issue.Record == "monica contact/contact-dwight" && issue.Field == "remembrance_reminder" && issue.Category == ImportIssueCategoryLossy:
			sawRemembranceLoss = true
		}
	}
	assert.True(t, sawProfile, "profile loss must be named")
	assert.True(t, sawUnknownField, "unknown template field must be named")
	assert.True(t, sawLifeEventField, "life-event field loss must be named")
	assert.True(t, sawPartial, "partial contact must be reported skipped")
	assert.True(t, sawGroupNotes, "group notes must be named")
	assert.True(t, sawCalendarLoss, "a non-Gregorian birthday must be named lossy")
	assert.True(t, sawInPersonLoss, "a life event's in-person flag must be named lossy")
	assert.True(t, sawUserNotThere, "a life event the user missed must be named lossy")
	assert.True(t, sawRemembranceLoss, "the remembrance_reminder pointer must be named lossy")
}

func TestMonicaV6Import_ReRunIsIdempotent(t *testing.T) {
	now := time.Date(2026, 8, 1, 0, 0, 0, 0, time.UTC)
	db, user, _, plan := importMonicaV6Fixture(t, now)

	second, err := ExecuteSourceImport(db, user.ID, plan)
	require.NoError(t, err)
	assert.Equal(t, 0, second.ContactsCreated)
	assert.Equal(t, 4, second.ContactsSkipped)
	assert.Equal(t, 0, second.RelationshipsCreated)
	assert.Equal(t, 0, second.ActivitiesCreated)
	assert.Equal(t, 0, second.RemindersCreated)

	var contacts []models.Contact
	require.NoError(t, db.Where("user_id = ?", user.ID).Find(&contacts).Error)
	require.Len(t, contacts, 4)
}

// TestMonicaV6Import_RelationshipDirectionPinned pins contact_a -> contact_b:
// the export's contact is role_a's holder, so a parent_child row is
// parent_of from contact to other_contact. Inverting it fails here.
func TestMonicaV6Import_RelationshipDirectionPinned(t *testing.T) {
	exp := &monica.V6Export{
		Version: "2.0-preview.1",
		Account: monica.V6Account{
			RelationshipTypes: []monica.V6RelationshipType{
				{UUID: "rt", Key: "parent_child", Name: "Parent / Child", IsSymmetric: false},
			},
			Vaults: []monica.V6Vault{{
				UUID: "v",
				Contacts: []monica.V6Contact{
					{UUID: "parent", NameRepresentations: []monica.V6Name{{IsDisplay: true, FormattedName: v6Ptr("Parent")}}},
					{UUID: "child", NameRepresentations: []monica.V6Name{{IsDisplay: true, FormattedName: v6Ptr("Child")}}},
				},
				Relationships: []monica.V6Relationship{{
					UUID: "r1", Type: v6Ptr("parent_child"), Contact: "parent", OtherContact: "child", Status: "current",
				}},
			}},
		},
	}
	plan := MapMonicaV6Export(exp, time.Now())
	require.Len(t, plan.Relationships, 1)
	assert.Equal(t, "contact/parent", plan.Relationships[0].Source.ExternalID)
	assert.Equal(t, "contact/child", plan.Relationships[0].Target.ExternalID)
	assert.Equal(t, "parent_of", plan.Relationships[0].Type)
}

func v6Ptr[T any](v T) *T { return &v }
