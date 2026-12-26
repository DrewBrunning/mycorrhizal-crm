package services

import (
	"bytes"
	"encoding/base64"
	"encoding/json"
	"image"
	"image/color"
	"image/png"
	"mime/multipart"
	"path/filepath"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/rs/zerolog"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func bundleTestUser(t *testing.T, db *gorm.DB, username string) models.User {
	t.Helper()
	user := models.User{Username: username, Password: "password123!A", Email: username + "@example.com"}
	require.NoError(t, db.Create(&user).Error)
	return user
}

// bundleSeed is the set of stable identifiers a seeded account exposes, so a
// test can assert scoping and compare round-trips.
type bundleSeed struct {
	Contacts []models.Contact
	// PhotoDir is the real temp profile-photo directory the seeded contact's
	// photo lives in; the exporter must be given it to embed the photo.
	PhotoDir string
}

// bundleTestPNG returns a small but real (decodable) PNG so the seeded profile
// photo goes through the real photostore pipeline.
func bundleTestPNG(t *testing.T) []byte {
	t.Helper()
	img := image.NewRGBA(image.Rect(0, 0, 64, 64))
	for x := 0; x < 64; x++ {
		for y := 0; y < 64; y++ {
			img.Set(x, y, color.RGBA{R: uint8(x * 4), G: uint8(y * 4), B: 128, A: 255})
		}
	}
	var buf bytes.Buffer
	require.NoError(t, png.Encode(&buf, img))
	return buf.Bytes()
}

// bundleRichRecord is a contact Record exercising every Card field family the
// neutral model has, plus Card-only data (SpeakToAs, PersonalInfo, Keywords,
// Passthrough) that has no flat-column home — exactly what CLAUDE.md backend
// trap #3 says a wrong read path silently drops (issue #1318).
func bundleRichRecord(marker string, photo []byte) *contactmodel.Record {
	one, two := 1, 2
	ts := &contactmodel.Timestamp{UTC: "2024-05-06T07:08:09Z"}
	card := contactmodel.Card{
		Kind:     "individual",
		Language: "en",
		ProdID:   "-//bundle-test//EN",
		Created:  ts,
		Updated:  ts,
		Name: &contactmodel.Name{
			Full: "Dr Ada Q " + marker + " Jr",
			Components: []contactmodel.NameComponent{
				{Kind: "title", Value: "Dr"},
				{Kind: "given", Value: "Ada" + marker},
				{Kind: "given2", Value: "Q"},
				{Kind: "surname", Value: marker},
				{Kind: "credential", Value: "Jr"},
			},
		},
		Nicknames:     []contactmodel.Nickname{{Name: "Countess"}},
		Organizations: []contactmodel.Organization{{ID: "org1", Name: "Analytical Engines", Units: []contactmodel.OrgUnit{{Name: "Research"}}}},
		Titles: []contactmodel.Title{
			{ID: "t1", Name: "Engineer", Kind: "title", OrganizationID: "org1"},
			{ID: "t2", Name: "Lead", Kind: "role", OrganizationID: "org1"},
		},
		Emails: []contactmodel.Email{
			{ID: "e1", Address: "ada@work.example", Contexts: []string{"work"}, Pref: &one},
			{ID: "e2", Address: "ada@home.example", Contexts: []string{"private"}, Pref: &two},
		},
		Phones: []contactmodel.Phone{
			{ID: "p1", Number: "+15550100", Features: []string{"cell"}, Pref: &one},
			{ID: "p2", Number: "+15550101", Features: []string{"voice"}, Contexts: []string{"work"}},
		},
		ImppAddresses:  []contactmodel.OnlineService{{ID: "i1", Service: "signal", URI: "signal:ada"}},
		SocialProfiles: []contactmodel.OnlineService{{ID: "s1", Service: "Mastodon", URI: "https://example.social/@ada", User: "ada"}},
		Addresses: []contactmodel.Address{{
			ID:       "a1",
			Contexts: []string{"private"},
			Components: []contactmodel.AddressComponent{
				{Kind: "number", Value: "12"}, {Kind: "name", Value: "Main St"},
				{Kind: "locality", Value: "Springfield"}, {Kind: "region", Value: "IL"},
				{Kind: "postcode", Value: "62701"}, {Kind: "country", Value: "USA"},
			},
			Pref: &one,
		}},
		Anniversaries: []contactmodel.Anniversary{
			{ID: "an1", Kind: "birth", Date: contactmodel.AnniversaryDate{Partial: &contactmodel.PartialDate{Year: bundleIntPtr(1815), Month: bundleIntPtr(12), Day: bundleIntPtr(10)}}},
			{ID: "an2", Kind: "wedding", Date: contactmodel.AnniversaryDate{Partial: &contactmodel.PartialDate{Month: bundleIntPtr(7), Day: bundleIntPtr(8)}}},
		},
		SpeakToAs: &contactmodel.SpeakToAs{
			GrammaticalGenders: []contactmodel.GrammaticalGender{{ID: "g1", Value: "feminine", Language: "de"}},
			Pronouns:           []contactmodel.Pronouns{{ID: "pr1", Pronouns: "she/her", Pref: &one}},
		},
		PersonalInfo: []contactmodel.PersonalInfo{{ID: "pi1", Kind: "hobby", Value: "chess", Level: "high"}},
		Notes:        []contactmodel.Note{{ID: "n1", Note: "card note " + marker, Created: ts}},
		Keywords:     []string{"vip", "math"},
		Media: []contactmodel.Resource{{
			ID: "m1", Kind: "photo", MediaType: "image/png",
			URI: "data:image/png;base64," + base64.StdEncoding.EncodeToString(photo),
		}},
		Calendars:           []contactmodel.Resource{{ID: "c1", URI: "https://cal.example/ada"}},
		FreeBusyURLs:        []contactmodel.Resource{{ID: "f1", URI: "https://cal.example/ada/fb"}},
		SchedulingAddresses: []contactmodel.Resource{{ID: "sa1", URI: "mailto:ada-sched@example.com"}},
		CryptoKeys:          []contactmodel.Resource{{ID: "k1", URI: "https://keys.example/ada.asc"}},
		Links:               []contactmodel.Resource{{ID: "l1", URI: "https://ada.example/", Label: "home"}},
		ContactURIs:         []contactmodel.Resource{{ID: "cu1", URI: "https://ada.example/contact"}},
		PreferredLanguages:  []contactmodel.LanguagePref{{ID: "lp1", Language: "en", Pref: &one}},
	}
	return &contactmodel.Record{
		Card: card,
		Envelope: contactmodel.CRMEnvelope{
			Kind:               "human",
			Circles:            []string{"inner"},
			HowWeMet:           "conference " + marker,
			WorkInformation:    "works on engines",
			ContactInformation: "prefers email",
			Gender:             "woman",
		},
		Passthrough: contactmodel.Passthrough{
			VCard: []contactmodel.JCardProp{{Name: "x-custom", Params: map[string]any{}, Type: "text", Value: json.RawMessage(`"custom-` + marker + `"`)}},
		},
	}
}

// seedFullAccount creates one of every user-authored entity the account bundle
// covers, all tagged with marker so scoping assertions can spot them.
func seedFullAccount(t *testing.T, db *gorm.DB, user models.User, marker string) bundleSeed {
	t.Helper()

	photoDir := t.TempDir()
	mkContact := func(given string) models.Contact {
		c := models.Contact{UserID: user.ID, Firstname: given, Lastname: marker}
		require.NoError(t, db.Create(&c).Error)
		require.NotEmpty(t, c.VCardUID)
		return c
	}
	// Ada is the fully populated contact: every Card family, Card-only data,
	// Passthrough and a real on-disk profile photo (issue #1318). Built through
	// ApplyRecordToContact, never a direct Card mutation (backend trap #2).
	ada := models.Contact{UserID: user.ID}
	models.ApplyRecordToContact(&ada, bundleRichRecord(marker, bundleTestPNG(t)), photoDir)
	require.NotEmpty(t, ada.Photo, "the seeded photo must be persisted to the flat columns")
	require.NoError(t, db.Create(&ada).Error)
	require.NotEmpty(t, ada.VCardUID)
	bob := mkContact("Bob" + marker)
	// Issue #1796: Bob's target closeness must survive the bundle round-trip
	// (ApplyRecordToContact never writes it, so the import sets it explicitly).
	require.NoError(t, db.Model(&bob).Update("target_closeness", "casual").Error)
	// Cy is archived and a favorite; the two flags have their own mapping lines.
	cy := models.Contact{UserID: user.ID, Firstname: "Cy" + marker, Lastname: marker, Archived: true, IsFavorite: true}
	require.NoError(t, db.Create(&cy).Error)

	// A private and a suggested relationship edge: the bundle must carry both.
	require.NoError(t, db.Create(&models.RelationshipEdge{
		UserID: user.ID, SourceID: bob.VCardUID, TargetID: ada.VCardUID,
		Type: "friend_of", Directional: false, Source: "user-confirmed",
		Confidence: 1, Status: models.RelationshipStatusConfirmed,
		Sensitivity: models.RelationshipSensitivityPrivate,
		Metadata:    map[string]interface{}{"since": "2001-01-01", "kind": "chosen"},
		StartDate:   &contactmodel.PartialDate{Year: bundleIntPtr(2001), Month: bundleIntPtr(1), Day: bundleIntPtr(1)},
		EndDate:     &contactmodel.PartialDate{Year: bundleIntPtr(2018), Month: bundleIntPtr(6)},
	}).Error)
	require.NoError(t, db.Create(&models.RelationshipEdge{
		UserID: user.ID, SourceID: ada.VCardUID, TargetID: bob.VCardUID,
		Type: "coworker_of", Directional: false, Source: "suggested",
		Confidence: 0.4, Status: models.RelationshipStatusSuggested,
		Sensitivity: models.RelationshipSensitivityNormal,
	}).Error)

	require.NoError(t, db.Create(&models.Note{
		UserID: user.ID, ContactID: &ada.ID, Content: "note-" + marker, Date: time.Now().UTC().Truncate(time.Second),
	}).Error)

	lifeEvent := models.LifeEvent{
		UserID: user.ID, EntityID: ada.VCardUID, Type: "new_job", Category: "career",
		Date:             &contactmodel.PartialDate{Year: bundleIntPtr(2020), Month: bundleIntPtr(3), Day: bundleIntPtr(1)},
		EndDate:          &contactmodel.PartialDate{Year: bundleIntPtr(2022), Month: bundleIntPtr(6)},
		RelatedEntityIDs: []string{bob.VCardUID},
		Remind:           true,
		Description:      "life-" + marker, Source: "user",
	}
	require.NoError(t, db.Create(&lifeEvent).Error)

	active := true
	obligation := models.OccasionObligation{
		UserID: user.ID, EntityID: ada.VCardUID, Kind: models.OccasionObligationKindCard,
		Label: "occasion-" + marker, LeadTimeDays: 7, Active: active,
		Sensitivity: models.RelationshipSensitivityNormal, LinkedLifeEventID: lifeEvent.ID,
	}
	require.NoError(t, db.Create(&obligation).Error)

	lastSent := time.Now().UTC().Truncate(time.Second).Add(-time.Hour)
	byMail, fromCompletion := true, false
	reminder := models.Reminder{
		UserID: user.ID, ContactID: &ada.ID, Message: "reminder-" + marker,
		RemindAt: time.Now().UTC().Truncate(time.Second), Recurrence: "weekly",
		ByMail: &byMail, ReoccurFromCompletion: &fromCompletion, Completed: true, LastSent: &lastSent,
		LifeEventID: &lifeEvent.ID, OccasionObligationID: &obligation.ID,
	}
	require.NoError(t, db.Create(&reminder).Error)

	require.NoError(t, db.Create(&models.ReminderCompletion{
		UserID: user.ID, ReminderID: &reminder.ID, ContactID: ada.ID,
		Message: "completion-" + marker, CompletedAt: time.Now().UTC().Truncate(time.Second),
	}).Error)

	activity := models.Activity{
		UserID: user.ID, Title: "activity-" + marker, Description: "desc", Location: "here",
		Date: time.Now().UTC().Truncate(time.Second), Type: "meeting",
	}
	// Issue #2006: the seeded activity is a multi-day one so the round-trip
	// comparisons cover end_date.
	activityEnd := utcDay(activity.Date).AddDate(0, 0, 3)
	activity.EndDate = &activityEnd
	require.NoError(t, db.Create(&activity).Error)
	require.NoError(t, db.Model(&activity).Association("Contacts").Replace(&[]models.Contact{bob, ada, cy}))

	require.NoError(t, db.Create(&models.Gift{
		UserID: user.ID, EntityID: ada.VCardUID, Status: models.GiftStatusIdea,
		Description: "gift-" + marker, ValueCents: 1234, Currency: "EUR",
		LifeEventID: lifeEvent.ID, ActivityID: &activity.ID,
	}).Error)

	require.NoError(t, db.Create(&models.Preference{
		UserID: user.ID, EntityID: ada.VCardUID, Category: models.PreferenceCategoryFood,
		Value: "pref-" + marker, Source: models.PreferenceSourceUser,
		Sensitivity: models.RelationshipSensitivitySecret,
	}).Error)

	require.NoError(t, db.Create(&models.ConversationAgenda{
		UserID: user.ID, EntityID: ada.VCardUID, Content: "agenda-" + marker, ActivityID: &activity.ID,
	}).Error)

	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: ada.VCardUID, TargetIntervalDays: 30,
		QualifyingTypes: []string{"meeting"},
	}).Error)

	require.NoError(t, db.Create(&models.DataDecayPolicy{
		UserID: user.ID, EntityID: ada.VCardUID, IntervalDays: 90, Active: active,
	}).Error)

	household := models.Household{UserID: user.ID, Name: "household-" + marker, Type: "family_unit"}
	require.NoError(t, db.Create(&household).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{
		HouseholdID: household.ID, UserID: user.ID, MemberVCardUID: ada.VCardUID, Role: "head",
	}).Error)

	circle := models.Circle{UserID: user.ID, Name: "circle-" + marker}
	require.NoError(t, db.Create(&circle).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: circle.ID, UserID: user.ID, MemberVCardUID: ada.VCardUID}).Error)

	tag := models.Tag{UserID: user.ID, Name: "tag-" + marker}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&models.ContactTag{TagID: tag.ID, UserID: user.ID, ContactVCardUID: ada.VCardUID}).Error)

	def := models.FieldDefinition{
		UserID: user.ID, Label: "Zodiac", Key: "zodiac_" + marker, Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeText, Projection: "internal-only", Sensitivity: models.RelationshipSensitivityNormal,
		Group: "Travel profile", // issue #1730: the group label must survive the bundle round-trip
	}
	require.NoError(t, db.Create(&def).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: def.ID, UserID: user.ID, EntityID: ada.VCardUID,
		Value: json.RawMessage(`"Pisces"`),
	}).Error)

	event := models.OccasionEvent{
		UserID: user.ID, Title: "event-" + marker, StartsAt: time.Now().UTC().Truncate(time.Second),
		Sensitivity: models.RelationshipSensitivityNormal,
	}
	require.NoError(t, db.Create(&event).Error)
	require.NoError(t, db.Create(&models.OccasionEventAttendee{
		UserID: user.ID, EventID: event.ID, EntityID: ada.VCardUID, RSVP: models.OccasionEventRSVPAccepted,
	}).Error)

	// Ada is also the account's "Me" (issue #1375): the bundle must name her, so
	// the round-trip covers the self-contact pointer.
	require.NoError(t, db.Model(&models.User{}).Where("id = ?", user.ID).
		Update("self_contact_vcard_uid", ada.VCardUID).Error)

	seedBundleEntities(t, db, user, ada, bob, marker)

	return bundleSeed{Contacts: []models.Contact{ada, bob, cy}, PhotoDir: photoDir}
}

func bundleIntPtr(v int) *int { return &v }

func bundlePlanJSON(t *testing.T, b *models.AccountBundle) string {
	t.Helper()
	out, err := json.Marshal(b.Plan)
	require.NoError(t, err)
	return string(out)
}

// TestBuildAccountBundle_ScopesAndIncludesEverything seeds two users and
// asserts the bundle contains exactly the owner's rows — including
// private/secret and suggested ones — and that its collections marshall as
// arrays, never absent (frontend trap #8).
func TestBuildAccountBundle_ScopesAndIncludesEverything(t *testing.T) {
	db := dbtest.New(t)
	owner := bundleTestUser(t, db, "bundle-owner")
	other := bundleTestUser(t, db, "bundle-other")
	seedFullAccount(t, db, owner, "OWNER")
	seedFullAccount(t, db, other, "OTHER")

	bundle, stats, err := BuildAccountBundle(db, owner.ID, "")
	require.NoError(t, err)
	assert.Equal(t, models.AccountBundleFormat, bundle.Format)
	assert.Equal(t, models.AccountBundleVersion, bundle.Version)
	assert.Equal(t, 3, stats.Contacts)

	raw, err := json.Marshal(bundle)
	require.NoError(t, err)
	var decoded map[string]json.RawMessage
	require.NoError(t, json.Unmarshal(raw, &decoded))
	var plan map[string]json.RawMessage
	require.NoError(t, json.Unmarshal(decoded["plan"], &plan))
	for _, key := range []string{
		"contacts", "relationships", "notes", "reminders", "reminder_completions",
		"activities", "life_events", "gifts", "preferences", "conversation_agenda",
		"cadence_policies", "data_decay_policies", "households", "circles", "tags",
		"custom_field_definitions", "custom_field_values", "occasions", "occasion_events",
	} {
		require.Contains(t, plan, key, "plan.%s must always be present", key)
		assert.NotEqual(t, "null", string(plan[key]), "plan.%s must be [] never null", key)
	}

	// Owner's marker appears; the other user's never does.
	body := string(raw)
	assert.Contains(t, body, "OWNER")
	assert.NotContains(t, body, "OTHER")

	// Full-fidelity: a private and a suggested edge are both present.
	var priv, suggested int
	for _, e := range bundle.Plan.Relationships {
		switch e.Sensitivity {
		case models.RelationshipSensitivityPrivate:
			priv++
		}
		if e.Status == models.RelationshipStatusSuggested {
			suggested++
		}
	}
	assert.Equal(t, 1, priv, "private relationship edges must be included")
	assert.Equal(t, 1, suggested, "suggested edges must be included")

	// One of every entity type is present.
	assert.Len(t, bundle.Plan.Contacts, 3)
	assert.Len(t, bundle.Plan.Notes, 1)
	assert.Len(t, bundle.Plan.Reminders, 1)
	assert.Len(t, bundle.Plan.ReminderCompletions, 1)
	assert.Len(t, bundle.Plan.Activities, 1)
	assert.Len(t, bundle.Plan.LifeEvents, 1)
	assert.Len(t, bundle.Plan.Gifts, 1)
	assert.Len(t, bundle.Plan.Preferences, 1)
	assert.Len(t, bundle.Plan.ConversationAgenda, 1)
	assert.Len(t, bundle.Plan.CadencePolicies, 1)
	assert.Len(t, bundle.Plan.DataDecayPolicies, 1)
	assert.Len(t, bundle.Plan.Households, 1)
	assert.Len(t, bundle.Plan.Circles, 1)
	assert.Len(t, bundle.Plan.Tags, 1)
	// The contact "Zodiac" definition plus the organisation-target one the
	// entity seed adds (issue #2300); the latter's value is in
	// entity_field_values, so custom_field_values stays 1.
	assert.Len(t, bundle.Plan.CustomFieldDefinitions, 2)
	assert.Equal(t, "Travel profile", bundle.Plan.CustomFieldDefinitions[0].Group)
	assert.Len(t, bundle.Plan.CustomFieldValues, 1)
	assert.Len(t, bundle.Plan.Occasions, 1)
	assert.Len(t, bundle.Plan.OccasionEvents, 1)
}

// TestAccountBundle_RoundTrip is the issue #1260 acceptance test: seed one of
// every entity for owner A, export, import into empty user B with all-add,
// re-export B, and assert the two plans are equal (stable IDs and all, modulo
// the timestamps/uint PKs the bundle never carries).
func TestAccountBundle_RoundTrip(t *testing.T) {
	// A bundle is imported into a *different instance* in production (a remote
	// server or a fresh local profile). UUID primary keys are globally unique,
	// so importing a bundle back into the same database would collide with the
	// source rows — the two databases model that reality.
	ownerDB := dbtest.New(t)
	targetDB := dbtest.New(t)
	owner := bundleTestUser(t, ownerDB, "bundle-rt-owner")
	target := bundleTestUser(t, targetDB, "bundle-rt-target")
	seed := seedFullAccount(t, ownerDB, owner, "RT")
	targetPhotoDir := useBundlePhotoDir(t)

	exported, stats, err := BuildAccountBundle(ownerDB, owner.ID, seed.PhotoDir)
	require.NoError(t, err)
	require.Equal(t, 1, stats.PhotosEmbedded, "the seeded photo must be embedded (issue #1318)")

	plan := MapAccountBundle(exported)
	report, _, err := ExecuteSourceImportWithActions(
		t.Context(), targetDB, target.ID, plan, map[string]SourceContactAction{}, nil)
	require.NoError(t, err)
	require.Empty(t, report.Issues, "a clean round-trip import must report no issues")
	require.Equal(t, 3, report.ContactsCreated)

	reexported, _, err := BuildAccountBundle(targetDB, target.ID, targetPhotoDir)
	require.NoError(t, err)

	// UUID primary keys are re-minted on import (issue #1355), so compare
	// ID-agnostically: equivalent rows with equivalent, resolving references.
	require.Equal(t, canonicalPlanJSON(t, exported), canonicalPlanJSON(t, reexported),
		"the re-exported bundle must equal the original plan")

	// Issue #2001: the edge period survives the round-trip (the canonical
	// plan comparison above would also catch a drop; this names the fields).
	var dated models.RelationshipEdge
	require.NoError(t, targetDB.Where("user_id = ? AND type = ?", target.ID, "friend_of").First(&dated).Error)
	require.NotNil(t, dated.StartDate)
	require.NotNil(t, dated.EndDate)
	assert.Equal(t, 2001, *dated.StartDate.Year)
	assert.Equal(t, 2018, *dated.EndDate.Year)
	assert.Equal(t, 6, *dated.EndDate.Month)
	assert.Nil(t, dated.EndDate.Day, "a partial end date must not gain a day")

	// Issue #1375: the self contact travels and lands as the destination's "Me".
	ada0 := seed.Contacts[0]
	require.Equal(t, ada0.VCardUID, exported.SelfContactUID)
	require.Equal(t, exported.SelfContactUID, reexported.SelfContactUID,
		"the re-exported bundle must name the same self contact")
	var targetUser models.User
	require.NoError(t, targetDB.First(&targetUser, target.ID).Error)
	require.NotNil(t, targetUser.SelfContactVCardUID)
	assert.Equal(t, ada0.VCardUID, *targetUser.SelfContactVCardUID)

	// Issue #1796: Bob's target closeness landed in the flat column.
	bob0 := seed.Contacts[1]
	var importedBob models.Contact
	require.NoError(t, targetDB.Where("user_id = ? AND vcard_uid = ?", target.ID, bob0.VCardUID).First(&importedBob).Error)
	require.NotNil(t, importedBob.TargetCloseness)
	assert.Equal(t, "casual", *importedBob.TargetCloseness)

	// Issue #1308: the embedded photo must land in the destination's own photo
	// directory and flat columns, not only as a data: entry in the stored Card.
	ada := seed.Contacts[0]
	var imported models.Contact
	require.NoError(t, targetDB.Where("user_id = ? AND vcard_uid = ?", target.ID, ada.VCardUID).First(&imported).Error)
	require.NotEmpty(t, imported.Photo, "contacts.photo must be set by the import")
	require.NotEmpty(t, imported.PhotoThumbnail, "contacts.photo_thumbnail must be set by the import")
	assert.FileExists(t, filepath.Join(targetPhotoDir, imported.Photo))

	// Backend trap #3 interaction: a later plain save of the imported contact
	// must not delete the photo.
	imported.Nickname = "saved-again"
	require.NoError(t, targetDB.Save(&imported).Error)
	var resaved models.Contact
	require.NoError(t, targetDB.First(&resaved, imported.ID).Error)
	require.NotEmpty(t, resaved.Photo)
	media := models.RecordForContact(&resaved, targetPhotoDir, targetDB).Card.Media
	require.Len(t, media, 1, "a plain save after import must keep the photo")
	assert.Equal(t, "photo", media[0].Kind)
}

// useBundlePhotoDir points models.DefaultPhotoDir (what the import engine and
// Contact.BeforeSave read) at a fresh temp directory for the test.
func useBundlePhotoDir(t *testing.T) string {
	t.Helper()
	dir := t.TempDir()
	orig := models.DefaultPhotoDir
	models.DefaultPhotoDir = dir
	t.Cleanup(func() { models.DefaultPhotoDir = orig })
	return dir
}

// TestAccountBundle_RoundTripDropsEntityType is the hand-verification the
// issue asks for: dropping one entity type from the import mapping makes the
// round-trip comparison fail. It proves the equal-plans assertion above is not
// vacuous.
func TestAccountBundle_RoundTripDropsEntityType(t *testing.T) {
	ownerDB := dbtest.New(t)
	targetDB := dbtest.New(t)
	owner := bundleTestUser(t, ownerDB, "bundle-drop-owner")
	target := bundleTestUser(t, targetDB, "bundle-drop-target")
	seedFullAccount(t, ownerDB, owner, "DROP")

	exported, _, err := BuildAccountBundle(ownerDB, owner.ID, "")
	require.NoError(t, err)

	plan := MapAccountBundle(exported)
	plan.LifeEvents = nil // simulate a mapper that forgot life events

	_, _, err = ExecuteSourceImportWithActions(t.Context(), targetDB, target.ID, plan, map[string]SourceContactAction{}, nil)
	require.NoError(t, err)

	reexported, _, err := BuildAccountBundle(targetDB, target.ID, "")
	require.NoError(t, err)

	assert.NotEqual(t, bundlePlanJSON(t, exported), bundlePlanJSON(t, reexported),
		"dropping life events from the mapping must change the re-exported plan")
}

// TestAccountBundle_ImportIsIdempotent re-runs the same import and asserts no
// new rows are produced (import_source_links ledger).
func TestAccountBundle_ImportIsIdempotent(t *testing.T) {
	ownerDB := dbtest.New(t)
	targetDB := dbtest.New(t)
	owner := bundleTestUser(t, ownerDB, "bundle-idem-owner")
	target := bundleTestUser(t, targetDB, "bundle-idem-target")
	seedFullAccount(t, ownerDB, owner, "IDEM")

	exported, _, err := BuildAccountBundle(ownerDB, owner.ID, "")
	require.NoError(t, err)
	plan := MapAccountBundle(exported)

	_, _, err = ExecuteSourceImportWithActions(t.Context(), targetDB, target.ID, plan, map[string]SourceContactAction{}, nil)
	require.NoError(t, err)
	first, _, err := BuildAccountBundle(targetDB, target.ID, "")
	require.NoError(t, err)

	// Re-run the exact same mapping.
	_, _, err = ExecuteSourceImportWithActions(t.Context(), targetDB, target.ID, MapAccountBundle(exported), map[string]SourceContactAction{}, nil)
	require.NoError(t, err)
	second, _, err := BuildAccountBundle(targetDB, target.ID, "")
	require.NoError(t, err)

	require.JSONEq(t, bundlePlanJSON(t, first), bundlePlanJSON(t, second),
		"re-running the same import must not create new rows")
}

// TestAccountBundle_ImportMergeAction covers the #1260 acceptance: a merge
// action on a contact whose vcard_uid already exists in the target follows the
// shared engine's existing merge semantics (rather than creating a duplicate).
func TestAccountBundle_ImportMergeAction(t *testing.T) {
	ownerDB := dbtest.New(t)
	targetDB := dbtest.New(t)
	owner := bundleTestUser(t, ownerDB, "bundle-merge-owner")
	target := bundleTestUser(t, targetDB, "bundle-merge-target")

	ada := models.Contact{UserID: owner.ID, Firstname: "Ada", Lastname: "Merge", HowWeMet: "at a conference"}
	require.NoError(t, ownerDB.Create(&ada).Error)
	bob := models.Contact{UserID: owner.ID, Firstname: "Bob", Lastname: "Merge"}
	require.NoError(t, ownerDB.Create(&bob).Error)

	// The target already holds a contact with Ada's stable UID, with an empty
	// HowWeMet the bundle should fill in.
	existing := models.Contact{UserID: target.ID, Firstname: "Ada", Lastname: "Merge", VCardUID: ada.VCardUID}
	require.NoError(t, targetDB.Create(&existing).Error)

	exported, _, err := BuildAccountBundle(ownerDB, owner.ID, "")
	require.NoError(t, err)
	plan := MapAccountBundle(exported)

	actions := map[string]SourceContactAction{
		"contact/" + ada.VCardUID: {Action: SourceActionMerge, MergeTargetUID: ada.VCardUID},
	}
	report, _, err := ExecuteSourceImportWithActions(t.Context(), targetDB, target.ID, plan, actions, nil)
	require.NoError(t, err)
	assert.Equal(t, 1, report.ContactsUpdated, "Ada must be merged, not duplicated")
	assert.Equal(t, 1, report.ContactsCreated, "Bob is still a new contact")

	var contacts []models.Contact
	require.NoError(t, targetDB.Where("user_id = ?", target.ID).Find(&contacts).Error)
	assert.Len(t, contacts, 2, "the merge must not create a duplicate Ada")
	var merged models.Contact
	require.NoError(t, targetDB.Where("user_id = ? AND vcard_uid = ?", target.ID, ada.VCardUID).First(&merged).Error)
	assert.Equal(t, "at a conference", merged.HowWeMet, "the merged contact takes the bundle's value")
}

// TestAccountBundle_UploadRejectsWrongVersion covers the version gate (#1260).
func TestAccountBundle_UploadRejectsWrongVersion(t *testing.T) {
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "bundle-ver")

	mgr := NewMycorrhizalImportManager()
	// A wrong-version bundle must be rejected before any session is created;
	// the check lives in Upload, which takes a multipart header. Exercise the
	// same guard through a minimal header.
	bundle := models.AccountBundle{Format: models.AccountBundleFormat, Version: 999}
	body, err := json.Marshal(bundle)
	require.NoError(t, err)

	header := bundleMultipartHeader(t, body)
	_, appErr := mgr.Upload(user.ID, header)
	require.NotNil(t, appErr, "an unsupported bundle version must be rejected")
	assert.Equal(t, 422, appErr.HTTPStatus)
	requireImportReason(t, appErr, apperrors.ReasonBundleVersionUnsupported, nil)
	assert.Empty(t, appErr.ReasonParams, "the unsupported-version reason takes no params")

	// Format mismatch likewise.
	body, err = json.Marshal(models.AccountBundle{Format: "not-a-bundle", Version: 1})
	require.NoError(t, err)
	_, appErr = mgr.Upload(user.ID, bundleMultipartHeader(t, body))
	require.NotNil(t, appErr)
	assert.Equal(t, 422, appErr.HTTPStatus)
	requireImportReason(t, appErr, apperrors.ReasonBundleNotBundle, nil)
}

// TestMycorrhizalImportManager_Lifecycle drives the session manager's own
// methods (upload → fetch → status → preview → confirm), covering the
// orchestration the controller handlers delegate to.
func TestMycorrhizalImportManager_Lifecycle(t *testing.T) {
	sourceDB := dbtest.New(t)
	targetDB := dbtest.New(t)
	owner := bundleTestUser(t, sourceDB, "mgr-owner")
	target := bundleTestUser(t, targetDB, "mgr-target")
	seedFullAccount(t, sourceDB, owner, "MGR")

	exported, _, err := BuildAccountBundle(sourceDB, owner.ID, "")
	require.NoError(t, err)
	data, err := json.Marshal(exported)
	require.NoError(t, err)

	mgr := NewMycorrhizalImportManager()
	log := zerolog.Nop()
	up, appErr := mgr.Upload(target.ID, bundleMultipartHeader(t, data))
	require.Nil(t, appErr)
	require.Equal(t, 1, mgr.CountActive(target.ID))

	require.Nil(t, mgr.StartFetch(targetDB, target.ID, models.MycorrhizalFetchRequest{SessionID: up.SessionID}, &log))
	waitForMycorrhizalPhase(t, mgr, target.ID, up.SessionID, models.SourceImportPhaseReady)

	preview, appErr := mgr.Preview(target.ID, up.SessionID)
	require.Nil(t, appErr)
	require.NotNil(t, preview)
	actions := make([]models.RowImportAction, len(preview.Rows))
	for i, row := range preview.Rows {
		actions[i] = models.RowImportAction{RowIndex: row.RowIndex, Action: "add"}
	}
	require.Nil(t, mgr.Confirm(targetDB, target.ID, models.SourceImportConfirmRequest{SessionID: up.SessionID, Actions: actions}, config.Config{}, &log))
	status := waitForMycorrhizalPhase(t, mgr, target.ID, up.SessionID, models.SourceImportPhaseDone)
	require.NotNil(t, status.Result)
	assert.Equal(t, 3, status.Result.Created)

	// A second manager session cancelled while still connecting is dropped.
	up2, appErr := mgr.Upload(target.ID, bundleMultipartHeader(t, data))
	require.Nil(t, appErr)
	require.Nil(t, mgr.Cancel(target.ID, up2.SessionID))
	_, appErr = mgr.Status(target.ID, up2.SessionID)
	require.NotNil(t, appErr, "a cancelled connecting session is dropped")
}

func waitForMycorrhizalPhase(t *testing.T, mgr *MycorrhizalImportManager, userID uint, sid, want string) *models.SourceImportStatus {
	t.Helper()
	for i := 0; i < 400; i++ {
		st, appErr := mgr.Status(userID, sid)
		require.Nil(t, appErr)
		if st.Phase == want {
			return st
		}
		if st.Phase == models.SourceImportPhaseFailed {
			t.Fatalf("session failed: %s", st.Error)
		}
		time.Sleep(5 * time.Millisecond)
	}
	t.Fatalf("timed out waiting for phase %q", want)
	return nil
}

// bundleMultipartHeader builds a real multipart.FileHeader for body, the way a
// router's FormFile would.
func bundleMultipartHeader(t *testing.T, body []byte) *multipart.FileHeader {
	t.Helper()
	var buf bytes.Buffer
	w := multipart.NewWriter(&buf)
	fw, err := w.CreateFormFile("file", "bundle.json")
	require.NoError(t, err)
	_, err = fw.Write(body)
	require.NoError(t, err)
	require.NoError(t, w.Close())

	r := multipart.NewReader(&buf, w.Boundary())
	form, err := r.ReadForm(int64(buf.Len()) + 1024)
	require.NoError(t, err)
	t.Cleanup(func() { _ = form.RemoveAll() })
	return form.File["file"][0]
}
