package services

import (
	"bytes"
	"context"
	"encoding/json"
	"fmt"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/imaging"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/rs/zerolog"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4337 (ADR 0053 decision 2 item 3): importing again fills in what is
// missing on a contact that already moved, and never overwrites the contact.

// rerunPlan is one contact plus whatever graph rows the test adds.
func rerunPlan(contacts ...string) *ImportSourcePlan {
	plan := &ImportSourcePlan{System: "test"}
	for _, id := range contacts {
		plan.Contacts = append(plan.Contacts, MappedContact{Ref: ref("contact/" + id), Record: minimalRecord("Ada"+id, "Lovelace")})
	}
	return plan
}

func rerunNote(id, contact, content string) MappedNote {
	return MappedNote{Ref: ref("note/" + id), Contact: ref("contact/" + contact), Content: content, Date: "2023-01-01T00:00:00Z"}
}

func runPlan(t *testing.T, db *gorm.DB, userID uint, plan *ImportSourcePlan, actions map[string]SourceContactAction) *ImportReport {
	t.Helper()
	report, _, err := ExecuteSourceImportWithActions(t.Context(), db, userID, plan, actions, nil)
	require.NoError(t, err)
	return report
}

func onlyContact(t *testing.T, db *gorm.DB, userID uint) models.Contact {
	t.Helper()
	var contacts []models.Contact
	require.NoError(t, db.Where("user_id = ?", userID).Find(&contacts).Error)
	require.Len(t, contacts, 1)
	return contacts[0]
}

func hasIssue(report *ImportReport, record, category string) bool {
	for _, iss := range report.Issues {
		if iss.Record == record && iss.Category == category {
			return true
		}
	}
	return false
}

func TestImportRerun_AddsNewRowsToAContactThatAlreadyMoved(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	first := rerunPlan("1")
	first.Notes = []MappedNote{rerunNote("1", "1", "first")}
	runPlan(t, db, user.ID, first, nil)
	contact := onlyContact(t, db, user.ID)

	second := rerunPlan("1")
	second.Notes = []MappedNote{rerunNote("1", "1", "first"), rerunNote("2", "1", "added later")}
	second.Preferences = []MappedPreference{{Ref: ref("pref/1"), Contact: ref("contact/1"), Category: models.PreferenceCategoryFood, Value: "oysters"}}
	report := runPlan(t, db, user.ID, second, nil)

	assert.Equal(t, 0, report.ContactsCreated)
	assert.Equal(t, 1, report.ContactsSkipped, "the contact itself still counts as already imported")
	assert.Equal(t, 1, report.NotesCreated)
	var notes []models.Note
	require.NoError(t, db.Where("user_id = ? AND contact_id = ?", user.ID, contact.ID).Order("id").Find(&notes).Error)
	require.Len(t, notes, 2)
	assert.Equal(t, "added later", notes[1].Content)
	var pref models.Preference
	require.NoError(t, db.Where("user_id = ?", user.ID).First(&pref).Error)
	assert.Equal(t, contact.VCardUID, pref.EntityID)
}

func TestImportRerun_NeverChangesTheContact(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	runPlan(t, db, user.ID, rerunPlan("1"), nil)
	contact := onlyContact(t, db, user.ID)
	require.NoError(t, db.Model(&contact).Updates(map[string]any{"firstname": "Renamed", "archived": false, "is_favorite": false}).Error)
	before := onlyContact(t, db, user.ID)

	again := rerunPlan("1")
	again.Contacts[0].Favorite, again.Contacts[0].Archived = true, true
	again.Contacts[0].FieldOverrides = map[string]string{"birthday": models.FieldStateHide}
	again.Notes = []MappedNote{rerunNote("1", "1", "new")}
	report := runPlan(t, db, user.ID, again, nil)
	require.Equal(t, 1, report.NotesCreated)

	after := onlyContact(t, db, user.ID)
	assert.Equal(t, before, after, "a re-run leaves the destination's contact row alone")
	var overrides int64
	require.NoError(t, db.Model(&models.ContactFieldOverride{}).Where("user_id = ?", user.ID).Count(&overrides).Error)
	assert.Zero(t, overrides)
}

func TestImportRerun_DoesNotReviveADeletedContact(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	runPlan(t, db, user.ID, rerunPlan("1"), nil)
	contact := onlyContact(t, db, user.ID)
	require.NoError(t, db.Delete(&contact).Error)

	again := rerunPlan("1")
	again.Notes = []MappedNote{rerunNote("1", "1", "new")}
	report := runPlan(t, db, user.ID, again, nil)

	var live int64
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ?", user.ID).Count(&live).Error)
	assert.Zero(t, live)
	assert.Zero(t, report.NotesCreated)
	assert.True(t, hasIssue(report, ref("note/1").String(), ImportIssueCategoryUnsupported), "%+v", report.Issues)
}

func TestImportRerun_HonoursSkip(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	runPlan(t, db, user.ID, rerunPlan("1"), nil)

	again := rerunPlan("1")
	again.Notes = []MappedNote{rerunNote("1", "1", "new")}
	report := runPlan(t, db, user.ID, again, map[string]SourceContactAction{"contact/1": {Action: SourceActionSkip}})

	assert.Zero(t, report.NotesCreated, "a contact the user excluded takes its new rows with it")
	assert.Equal(t, 1, report.ContactsSkipped)
}

// A first run that merged into an existing contact recorded that contact's UID,
// which is not the source's; new rows must follow the ledger.
func TestImportRerun_FollowsTheContactItWasMergedInto(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	existing := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Existing"}
	require.NoError(t, db.Create(&existing).Error)
	runPlan(t, db, user.ID, rerunPlan("1"), map[string]SourceContactAction{"contact/1": {Action: SourceActionMerge, MergeTargetUID: existing.VCardUID}})

	again := rerunPlan("1")
	again.Notes = []MappedNote{rerunNote("9", "1", "after the merge")}
	report := runPlan(t, db, user.ID, again, nil)

	require.Equal(t, 1, report.NotesCreated, "%+v", report.Issues)
	var note models.Note
	require.NoError(t, db.Where("user_id = ? AND content = ?", user.ID, "after the merge").First(&note).Error)
	assert.Equal(t, existing.ID, *note.ContactID)
}

func TestImportRerun_NewRowsLinkToRowsFromAnEarlierRun(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	event := MappedLifeEvent{Ref: ref("life_event/e1"), ID: "e1", Contact: ref("contact/1"), Type: "moved", Category: "home", Description: "moved"}
	occasion := MappedOccasion{Ref: ref("occasion/o1"), ID: "o1", Contact: ref("contact/1"), Kind: "card", Label: "Xmas", Active: true, Sensitivity: "normal"}
	def := MappedFieldDefinition{Ref: ref("field_definition/d1"), ID: "d1", Label: "Zodiac", Key: "zodiac", Target: models.FieldDefinitionTargetContact, Type: models.FieldTypeText, Projection: "internal-only", Sensitivity: "normal"}
	base := func() *ImportSourcePlan {
		plan := rerunPlan("1")
		plan.LifeEvents = []MappedLifeEvent{event}
		plan.Occasions = []MappedOccasion{occasion}
		plan.FieldDefinitions = []MappedFieldDefinition{def}
		return plan
	}
	report := runPlan(t, db, user.ID, base(), nil)
	require.Empty(t, report.Issues)
	var ev models.LifeEvent
	require.NoError(t, db.Where("user_id = ?", user.ID).First(&ev).Error)
	var oc models.OccasionObligation
	require.NoError(t, db.Where("user_id = ?", user.ID).First(&oc).Error)
	var fd models.FieldDefinition
	require.NoError(t, db.Where("user_id = ?", user.ID).First(&fd).Error)

	again := base()
	again.Gifts = []MappedGift{{Ref: ref("gift/1"), Contact: ref("contact/1"), Status: models.GiftStatusIdea, Description: "lamp", LifeEventID: "e1"}}
	again.Reminders = []MappedReminder{{Ref: ref("reminder/1"), Contact: ref("contact/1"), Message: "card", RemindAt: "2030-01-01T00:00:00Z", Recurrence: "once", OccasionObligationID: "o1"}}
	again.CustomFields = []MappedCustomField{{Ref: ref("field_value/1"), Contact: ref("contact/1"), RawValue: json.RawMessage(`"Pisces"`), FieldDefinitionID: "d1"}}
	report = runPlan(t, db, user.ID, again, nil)

	var gift models.Gift
	require.NoError(t, db.Where("user_id = ?", user.ID).First(&gift).Error, "%+v", report.Issues)
	assert.Equal(t, ev.ID, gift.LifeEventID)
	var rem models.Reminder
	require.NoError(t, db.Where("user_id = ?", user.ID).First(&rem).Error, "%+v", report.Issues)
	require.NotNil(t, rem.OccasionObligationID)
	assert.Equal(t, oc.ID, *rem.OccasionObligationID)
	var fv models.FieldValue
	require.NoError(t, db.Where("user_id = ?", user.ID).First(&fv).Error, "%+v", report.Issues)
	assert.Equal(t, fd.ID, fv.FieldDefinitionID)

	// A linked row the user has since deleted must not be linked to.
	require.NoError(t, db.Delete(&ev).Error)
	third := base()
	third.Gifts = []MappedGift{{Ref: ref("gift/2"), Contact: ref("contact/1"), Status: models.GiftStatusIdea, Description: "vase", LifeEventID: "e1"}}
	runPlan(t, db, user.ID, third, nil)
	var vase models.Gift
	require.NoError(t, db.Where("user_id = ? AND description = ?", user.ID, "vase").First(&vase).Error)
	assert.Empty(t, vase.LifeEventID)
}

// The documented limit of a repeated import (issues #4337 and #4443,
// docs/settings.md): it does not add new members to a circle, household or tag
// that already arrived, and so never brings back a member the user removed.
// Every other new row still lands.
func TestImportRerun_DoesNotAddMembersToAGroupThatAlreadyArrived(t *testing.T) {
	db := setupSourceImportTestDB(t)
	user := createSourceImportUser(t, db)
	// groups adds one circle, household and tag, all named name, to plan.
	groups := func(plan *ImportSourcePlan, name string, contacts ...string) {
		circle := MappedCircle{Ref: ref("circle/" + name), Name: name}
		household := MappedHousehold{Ref: ref("household/" + name), Name: name, Type: models.HouseholdTypeFamilyUnit}
		tag := MappedTag{Ref: ref("tag/" + name), Name: name}
		for _, id := range contacts {
			contact := ref("contact/" + id)
			circle.Members = append(circle.Members, contact)
			household.Members = append(household.Members, MappedHouseholdMember{Contact: contact})
			tag.Contacts = append(tag.Contacts, contact)
		}
		plan.Circles = append(plan.Circles, circle)
		plan.Households = append(plan.Households, household)
		plan.Tags = append(plan.Tags, tag)
	}
	// members returns the first names in the circle, household and tag named name.
	members := func(name string) map[string][]string {
		out := map[string][]string{}
		for kind, query := range map[string]string{
			"circle": `SELECT c.firstname FROM circle_members m JOIN circles g ON g.id = m.circle_id
				JOIN contacts c ON c.vcard_uid = m.member_vcard_uid WHERE g.name = ? AND m.user_id = ? ORDER BY 1`,
			"household": `SELECT c.firstname FROM household_members m JOIN households g ON g.id = m.household_id
				JOIN contacts c ON c.vcard_uid = m.member_vcard_uid WHERE g.name = ? AND m.user_id = ? ORDER BY 1`,
			"tag": `SELECT c.firstname FROM contact_tags m JOIN tags g ON g.id = m.tag_id
				JOIN contacts c ON c.vcard_uid = m.contact_vcard_uid WHERE g.name = ? AND m.user_id = ? ORDER BY 1`,
		} {
			var names []string
			require.NoError(t, db.Raw(query, name, user.ID).Scan(&names).Error)
			out[kind] = names
		}
		return out
	}
	all := func(names ...string) map[string][]string {
		return map[string][]string{"circle": names, "household": names, "tag": names}
	}

	first := rerunPlan("1", "2")
	groups(first, "Old", "1", "2")
	require.Empty(t, runPlan(t, db, user.ID, first, nil).Issues)
	require.Equal(t, all("Ada1", "Ada2"), members("Old"))

	// The user takes contact 2 out of every group on the destination.
	var removed models.Contact
	require.NoError(t, db.Where("user_id = ? AND firstname = ?", user.ID, "Ada2").First(&removed).Error)
	require.NoError(t, db.Where("member_vcard_uid = ?", removed.VCardUID).Delete(&models.CircleMember{}).Error)
	require.NoError(t, db.Where("member_vcard_uid = ?", removed.VCardUID).Delete(&models.HouseholdMember{}).Error)
	require.NoError(t, db.Where("contact_vcard_uid = ?", removed.VCardUID).Delete(&models.ContactTag{}).Error)
	require.Equal(t, all("Ada1"), members("Old"))

	again := rerunPlan("1", "2", "3")
	groups(again, "Old", "1", "2", "3")
	groups(again, "New", "1", "3")
	report := runPlan(t, db, user.ID, again, nil)

	assert.Equal(t, all("Ada1"), members("Old"), "a group that already arrived is left as it is")
	assert.Equal(t, all("Ada1", "Ada3"), members("New"), "a new group takes both earlier and new contacts")
	assert.Equal(t, 1, report.ContactsCreated)
	assert.Equal(t, 1, report.CirclesCreated)
	assert.Equal(t, 1, report.HouseholdsCreated)
	assert.Equal(t, 1, report.TagsCreated)
	for _, group := range []string{"circle/Old", "household/Old", "tag/Old"} {
		assert.True(t, hasIssue(report, ref(group).String(), ImportIssueCategorySkipped), "%s is reported as already imported: %+v", group, report.Issues)
	}
}

func TestImportRerun_NeverResolvesToAnotherUsersRows(t *testing.T) {
	db := setupSourceImportTestDB(t)
	first := createSourceImportUser(t, db)
	runPlan(t, db, first.ID, rerunPlan("1"), nil)
	theirs := onlyContact(t, db, first.ID)

	// The second user's ledger points at the first user's contact, which only a
	// damaged or forged ledger could do.
	second := models.User{Username: "rerun-2", Password: "password123!A", Email: "rerun-2@example.com"}
	require.NoError(t, db.Create(&second).Error)
	require.NoError(t, db.Create(&models.ImportSourceLink{
		UserID: second.ID, System: "test", ExternalID: "contact/1",
		EntityKind: models.ImportSourceLinkKindContact, EntityUID: theirs.VCardUID,
	}).Error)

	again := rerunPlan("1")
	again.Notes = []MappedNote{rerunNote("1", "1", "stray")}
	report := runPlan(t, db, second.ID, again, nil)

	assert.Zero(t, report.NotesCreated)
	var notes int64
	require.NoError(t, db.Model(&models.Note{}).Where("contact_id = ?", theirs.ID).Count(&notes).Error)
	assert.Zero(t, notes)
}

// A re-run of a large account resolves its contacts in bulk.
func TestImportRerun_ResolvesContactsInBulk(t *testing.T) {
	selects := func(n int) int {
		db := dbtest.New(t)
		user := createSourceImportUser(t, db)
		ids := make([]string, n)
		for i := range ids {
			ids[i] = fmt.Sprint(i)
		}
		runPlan(t, db, user.ID, rerunPlan(ids...), nil)

		count := 0
		require.NoError(t, db.Callback().Query().After("gorm:query").Register("test:count_contacts", func(tx *gorm.DB) {
			if tx.Statement.Table == "contacts" {
				count++
			}
		}))
		runPlan(t, db, user.ID, rerunPlan(ids...), nil)
		return count
	}
	assert.Equal(t, selects(2), selects(60))
}

// --- gallery images: they land after the transaction commits ---------------

type rerunImages struct {
	src     bundleImageFixture
	raw     []byte
	destDB  *gorm.DB
	dest    models.User
	cfg     config.Config
	manager *MycorrhizalImportManager
}

func newRerunImages(t *testing.T) rerunImages {
	t.Helper()
	useFakeClock(t, svcT0)
	src := newBundleImageFixture(t)
	contactImg, _, _ := src.uploadAll(t)
	require.NoError(t, src.db.Model(&models.Contact{}).Where("id = ?", src.contact.ID).Update("main_image_id", contactImg.ID).Error)
	bundle, _, err := BuildAccountBundleWithImages(src.db, src.user.ID, t.TempDir(), BundleImageExport{Store: src.store(), MaxBundleBytes: MaxMycorrhizalBundleSize})
	require.NoError(t, err)
	raw, err := json.Marshal(bundle)
	require.NoError(t, err)
	destDB := dbtest.New(t)
	return rerunImages{
		src: src, raw: raw, destDB: destDB, dest: bundleTestUser(t, destDB, "rerun-images"),
		cfg:     config.Config{ImagesDir: t.TempDir(), ProfilePhotoDir: t.TempDir(), ImageMaxPixels: 50_000_000, ImageMaxUploadMB: 20, ImageMaxPerNote: 10, ImageMaxPerActivity: 10, ImageMaxPerContact: 50},
		manager: NewMycorrhizalImportManager(),
	}
}

func (r rerunImages) run(t *testing.T, cfg config.Config) {
	t.Helper()
	log := zerolog.Nop()
	up, appErr := r.manager.Upload(r.dest.ID, bundleMultipartHeader(t, r.raw))
	require.Nil(t, appErr)
	require.Nil(t, r.manager.StartFetch(r.destDB, r.dest.ID, models.MycorrhizalFetchRequest{SessionID: up.SessionID}, &log))
	waitForMycorrhizalPhase(t, r.manager, r.dest.ID, up.SessionID, models.SourceImportPhaseReady)
	pv, appErr := r.manager.Preview(r.dest.ID, up.SessionID)
	require.Nil(t, appErr)
	actions := make([]models.RowImportAction, len(pv.Rows))
	for i, row := range pv.Rows {
		actions[i] = models.RowImportAction{RowIndex: row.RowIndex, Action: row.SuggestedAction}
	}
	require.Nil(t, r.manager.Confirm(r.destDB, r.dest.ID, models.SourceImportConfirmRequest{SessionID: up.SessionID, Actions: actions}, cfg, &log))
	waitForMycorrhizalPhase(t, r.manager, r.dest.ID, up.SessionID, models.SourceImportPhaseDone)
	require.Nil(t, r.manager.Cancel(r.dest.ID, up.SessionID))
}

func TestImportRerun_BringsImagesAnInterruptedRunMissed(t *testing.T) {
	r := newRerunImages(t)
	// No images directory: the entities commit and the image pass does nothing,
	// which is the state a server stopped in between leaves behind.
	noImages := r.cfg
	noImages.ImagesDir = ""
	r.run(t, noImages)
	var n int64
	require.NoError(t, r.destDB.Model(&models.ContactImage{}).Count(&n).Error)
	require.Zero(t, n)

	r.run(t, r.cfg)

	var img models.ContactImage
	require.NoError(t, r.destDB.Where("user_id = ?", r.dest.ID).First(&img).Error)
	assert.Equal(t, r.src.contact.VCardUID, img.ContactVCardUID)
	contact := onlyContact(t, r.destDB, r.dest.ID)
	require.NotNil(t, contact.MainImageID, "a contact with no main image still gets the bundle's")
	assert.Equal(t, img.ID, *contact.MainImageID)
}

func TestImportRerun_KeepsTheMainImageChosenOnTheDestination(t *testing.T) {
	r := newRerunImages(t)
	r.run(t, r.cfg)
	contact := onlyContact(t, r.destDB, r.dest.ID)
	own, err := ContactImageService(r.destDB, imaging.Store{Dir: r.cfg.ImagesDir}, 10, 50_000_000, 20<<20, UserQuota{}).
		Upload(context.Background(), r.dest.ID, OwnerRef{ID: contact.ID, UID: contact.VCardUID}, bytes.NewReader(imageTestJPEGVariant(t, 9)))
	require.NoError(t, err)
	require.NoError(t, r.destDB.Model(&models.Contact{}).Where("id = ?", contact.ID).Update("main_image_id", own.ID).Error)
	before := onlyContact(t, r.destDB, r.dest.ID)

	r.run(t, r.cfg)

	assert.Equal(t, before, onlyContact(t, r.destDB, r.dest.ID))
	var n int64
	require.NoError(t, r.destDB.Model(&models.ContactImage{}).Where("user_id = ?", r.dest.ID).Count(&n).Error)
	assert.EqualValues(t, 2, n, "no image is duplicated")
}
