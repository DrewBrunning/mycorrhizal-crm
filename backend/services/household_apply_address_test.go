package services

import (
	"context"
	"errors"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/dbfault"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func applyAddressFixture(t *testing.T) (*gorm.DB, models.User, models.Household, contactmodel.Address) {
	t.Helper()
	db := setupHouseholdServiceTestDB(t)
	user := createHouseholdTestUser(t, db)
	flat := models.ContactAddress{Type: "home", Street: "1 Main St", City: "Springfield", Region: "IL", Postal: "62704", Country: "USA"}
	addr := models.AddressFromContactAddress(flat)
	hh := models.Household{UserID: user.ID, Name: "Home", Type: models.HouseholdTypeFamilyUnit, Address: &addr}
	require.NoError(t, db.Create(&hh).Error)
	return db, user, hh, addr
}

func addMemberWith(t *testing.T, db *gorm.DB, hh models.Household, user models.User, c models.Contact, role, since, until string) models.HouseholdMember {
	t.Helper()
	m := models.HouseholdMember{
		HouseholdID: hh.ID, UserID: user.ID, MemberVCardUID: c.VCardUID,
		Role: role, Since: since, Until: until,
	}
	require.NoError(t, db.Create(&m).Error)
	return m
}

func contactWithAddresses(t *testing.T, db *gorm.DB, userID uint, name string, addrs ...models.ContactAddress) models.Contact {
	t.Helper()
	c := models.Contact{UserID: userID, Firstname: name}
	if len(addrs) > 0 {
		c.Addresses = addrs
	}
	require.NoError(t, db.Create(&c).Error)
	return c
}

func applyHouseholdAddress(t *testing.T, db *gorm.DB, userID uint, householdID string, in models.ApplyHouseholdAddressInput) (*models.ApplyHouseholdAddressResponse, error) {
	t.Helper()
	if !in.DryRun && len(in.MemberRevisions) == 0 {
		previewIn := in
		previewIn.DryRun = true
		preview, err := ApplyHouseholdAddress(context.Background(), db, config.Config{}, userID, householdID, previewIn)
		if err != nil {
			return nil, err
		}
		revisions := make(map[string]string, len(preview.Members))
		for _, m := range preview.Members {
			revisions[m.MemberVCardUID] = m.Revision
		}
		in.MemberRevisions = revisions
	}
	return ApplyHouseholdAddress(context.Background(), db, config.Config{}, userID, householdID, in)
}

func memberResult(t *testing.T, resp *models.ApplyHouseholdAddressResponse, uid string) models.ApplyHouseholdAddressMember {
	t.Helper()
	for _, m := range resp.Members {
		if m.MemberVCardUID == uid {
			return m
		}
	}
	t.Fatalf("no member result for %s in %+v", uid, resp.Members)
	return models.ApplyHouseholdAddressMember{}
}

func updateAuditCount(t *testing.T, db *gorm.DB, uid string) int64 {
	t.Helper()
	var n int64
	require.NoError(t, db.Model(&models.AuditEvent{}).
		Where("entity_type = ? AND entity_id = ? AND operation = ?", models.AuditEntityContact, uid, models.AuditOpUpdate).
		Count(&n).Error)
	return n
}

func TestApplyHouseholdAddress_FillEmptyAddsHomeAddress(t *testing.T) {
	db, user, hh, addr := applyAddressFixture(t)
	member := contactWithAddresses(t, db, user.ID, "Alice",
		models.ContactAddress{Type: "work", Street: "9 Office Way", City: "Springfield"})
	addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "")

	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{})
	require.NoError(t, err)
	assert.False(t, resp.DryRun)
	assert.Equal(t, "fill_empty", resp.Mode)
	assert.False(t, resp.SensitiveSource.Triggered)
	res := memberResult(t, resp, member.VCardUID)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, res.Outcome)
	assert.NotEmpty(t, res.Revision)
	assert.Empty(t, res.ReasonCode)

	var stored models.Contact
	require.NoError(t, db.First(&stored, member.ID).Error)
	require.Len(t, stored.Addresses, 2, "work address must survive and a home address is appended")
	assert.Equal(t, "work", stored.Addresses[0].Type)
	home := stored.Addresses[1]
	assert.Equal(t, "home", home.Type)
	assert.Equal(t, addr.Contexts[0], "home")
	assert.Equal(t, "1 Main St", home.Street)
	assert.Equal(t, "Springfield", home.City)
	assert.Empty(t, home.Sensitivity)
	assert.Empty(t, home.Coordinates)
	assert.NotEmpty(t, home.ID, "deriveDenormalized must mint an ID")
	assert.NotEqual(t, member.ETag, stored.ETag)
	assert.Equal(t, stored.ETag, res.Revision)

	// The neutral Card and the CardDAV sync projection carry the new address.
	require.Len(t, stored.Card.Addresses, 2)
	assert.Equal(t, home.ID, stored.Card.Addresses[1].ID)
	syncRecord := models.RecordForContactForSync(&stored, "", db)
	require.Len(t, syncRecord.Card.Addresses, 2)
	assert.Equal(t, "home", models.RecordForContact(&stored, "", nil).Card.Addresses[1].Contexts[0])

	// Exactly one update audit event, carrying the provenance detail.
	assert.EqualValues(t, 1, updateAuditCount(t, db, member.VCardUID))
	var ev models.AuditEvent
	require.NoError(t, db.Where("entity_type = ? AND entity_id = ? AND operation = ?", models.AuditEntityContact, member.VCardUID, models.AuditOpUpdate).First(&ev).Error)
	assert.Contains(t, ev.BeforeSnapshot, "household_apply_address")
	assert.Contains(t, ev.BeforeSnapshot, hh.ID)
}

func TestApplyHouseholdAddress_FillEmptySkipsMemberWithOtherHome(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	other := models.ContactAddress{Type: "HOME", Street: "77 Other Rd", City: "Shelbyville", Region: "IL", Postal: "62565", Country: "USA"}
	member := contactWithAddresses(t, db, user.ID, "Bob", other)
	addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "")

	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{Mode: "fill_empty"})
	require.NoError(t, err)
	res := memberResult(t, resp, member.VCardUID)
	assert.Equal(t, models.HouseholdApplyOutcomeSkippedHasHome, res.Outcome)
	assert.Equal(t, member.ETag, res.Revision)

	var stored models.Contact
	require.NoError(t, db.First(&stored, member.ID).Error)
	assert.Equal(t, member.ETag, stored.ETag)
	assert.Equal(t, member.Revision, stored.Revision)
	require.Len(t, stored.Addresses, 1)
	assert.Equal(t, "HOME", stored.Addresses[0].Type)
	assert.Equal(t, "77 Other Rd", stored.Addresses[0].Street)
	assert.Equal(t, "Shelbyville", stored.Addresses[0].City)
	assert.NotEmpty(t, stored.Addresses[0].ID)
	assert.Zero(t, updateAuditCount(t, db, member.VCardUID))
}

func TestApplyHouseholdAddress_ReplaceHomeTouchesOnlyFirstHome(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	firstHome := models.ContactAddress{ID: "home-1", Type: "home", Street: "10 Old Rd", City: "Oldtown", Coordinates: "geo:40.0,-90.0", Sensitivity: "private"}
	work := models.ContactAddress{ID: "work-1", Type: "work", Street: "9 Office Way", City: "Springfield", Coordinates: "geo:39.8,-89.6"}
	secondHome := models.ContactAddress{ID: "home-2", Type: "Home", Street: "11 Old Rd", City: "Oldtown"}
	member := contactWithAddresses(t, db, user.ID, "Carol", firstHome, work, secondHome)
	addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "")

	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{Mode: "replace_home"})
	require.NoError(t, err)
	res := memberResult(t, resp, member.VCardUID)
	assert.Equal(t, models.HouseholdApplyOutcomeReplaced, res.Outcome)
	require.NotNil(t, res.PreviousAddress)
	assert.Equal(t, "10 Old Rd", res.PreviousAddress.Components[0].Value)
	assert.Equal(t, "home-1", res.PreviousAddress.ID)

	var stored models.Contact
	require.NoError(t, db.First(&stored, member.ID).Error)
	require.Len(t, stored.Addresses, 3)
	assert.Equal(t, "home-1", stored.Addresses[0].ID, "the replaced entry keeps its ID")
	assert.Equal(t, "home", stored.Addresses[0].Type)
	assert.Equal(t, "1 Main St", stored.Addresses[0].Street)
	assert.Equal(t, "Springfield", stored.Addresses[0].City)
	assert.Empty(t, stored.Addresses[0].Coordinates)
	assert.Empty(t, stored.Addresses[0].Sensitivity)
	assert.Equal(t, work, stored.Addresses[1], "work address untouched")
	assert.Equal(t, secondHome, stored.Addresses[2], "second home address untouched")
	assert.Equal(t, stored.ETag, res.Revision)
	assert.EqualValues(t, 1, updateAuditCount(t, db, member.VCardUID))
}

func TestApplyHouseholdAddress_UnchangedWhenAddressAlreadyPresent(t *testing.T) {
	db, user, hh, addr := applyAddressFixture(t)
	// Same normalized key (casing/punctuation differences), and not typed home:
	// the table's "an address with the household's key exists" row wins.
	existing := models.ContactAddress{ID: "existing-1", Type: "work", Street: "1 main st.", City: "SPRINGFIELD", Region: "IL", Postal: "62704", Country: "usa"}
	member := contactWithAddresses(t, db, user.ID, "Dana", existing)
	addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "")
	assert.NotEmpty(t, addr.Contexts)

	for _, mode := range []string{"fill_empty", "replace_home"} {
		resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{Mode: mode})
		require.NoError(t, err)
		res := memberResult(t, resp, member.VCardUID)
		assert.Equal(t, models.HouseholdApplyOutcomeUnchanged, res.Outcome, mode)
		assert.Equal(t, member.ETag, res.Revision, mode)
	}
	var stored models.Contact
	require.NoError(t, db.First(&stored, member.ID).Error)
	assert.Equal(t, member.Revision, stored.Revision)
	assert.Equal(t, member.ETag, stored.ETag)
	require.Len(t, stored.Addresses, 1)
	assert.Equal(t, existing, stored.Addresses[0])
	assert.Zero(t, updateAuditCount(t, db, member.VCardUID))
}

func TestApplyHouseholdAddress_ReplaceHomeAddsWhenNoHome(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	member := contactWithAddresses(t, db, user.ID, "Eli",
		models.ContactAddress{Type: "work", Street: "9 Office Way", City: "Springfield"})
	addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "")

	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{Mode: "replace_home"})
	require.NoError(t, err)
	res := memberResult(t, resp, member.VCardUID)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, res.Outcome)
	assert.Nil(t, res.PreviousAddress)

	var stored models.Contact
	require.NoError(t, db.First(&stored, member.ID).Error)
	require.Len(t, stored.Addresses, 2)
	assert.Equal(t, "home", stored.Addresses[1].Type)
}

func TestApplyHouseholdAddress_SensitiveSourceGate(t *testing.T) {
	t.Run("dry run reports the trigger and writes nothing", func(t *testing.T) {
		db, user, hh, _ := applyAddressFixture(t)
		flat := models.ContactAddress{Type: "home", Street: "1 Main St", City: "Springfield", Region: "IL", Postal: "62704", Country: "USA", Sensitivity: "secret"}
		member := contactWithAddresses(t, db, user.ID, "Secret Sam", flat)
		addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "")

		resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{DryRun: true, Mode: "replace_home"})
		require.NoError(t, err)
		assert.True(t, resp.DryRun)
		assert.True(t, resp.SensitiveSource.Triggered)
		assert.Equal(t, []string{member.VCardUID}, resp.SensitiveSource.MemberVCardUIDs)
		res := memberResult(t, resp, member.VCardUID)
		assert.Equal(t, models.HouseholdApplyOutcomeUnchanged, res.Outcome)

		var stored models.Contact
		require.NoError(t, db.First(&stored, member.ID).Error)
		assert.Equal(t, member.ETag, stored.ETag)
		assert.Equal(t, member.Revision, stored.Revision)
		assert.Equal(t, "secret", stored.Addresses[0].Sensitivity)
		assert.Zero(t, updateAuditCount(t, db, member.VCardUID))
	})

	t.Run("apply refuses without acknowledgement", func(t *testing.T) {
		db, user, hh, _ := applyAddressFixture(t)
		flat := models.ContactAddress{Type: "home", Street: "1 Main St", City: "Springfield", Region: "IL", Postal: "62704", Country: "USA", Sensitivity: "private"}
		member := contactWithAddresses(t, db, user.ID, "Private Pat", flat)
		addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "")

		_, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{Mode: "replace_home"})
		var appErr *apperrors.AppError
		require.ErrorAs(t, err, &appErr)
		assert.Equal(t, apperrors.ErrCodeConflict, appErr.Code)
		assert.Equal(t, string(apperrors.ReasonHouseholdAddressSensitiveSource), appErr.ReasonCode)
		assert.Equal(t, []string{member.VCardUID}, appErr.Details["member_vcard_uids"])

		var stored models.Contact
		require.NoError(t, db.First(&stored, member.ID).Error)
		assert.Equal(t, member.ETag, stored.ETag)
		assert.Zero(t, updateAuditCount(t, db, member.VCardUID))
	})

	t.Run("a non-target member still triggers the gate", func(t *testing.T) {
		db, user, hh, _ := applyAddressFixture(t)
		flat := models.ContactAddress{Type: "home", Street: "1 Main St", City: "Springfield", Region: "IL", Postal: "62704", Country: "USA", Sensitivity: "secret"}
		member := contactWithAddresses(t, db, user.ID, "Former Fiona", flat)
		addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "2000-01-01")
		target := contactWithAddresses(t, db, user.ID, "Target Tom")
		addMemberWith(t, db, hh, user, target, models.HouseholdRoleAdult, "", "")

		_, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{})
		var appErr *apperrors.AppError
		require.ErrorAs(t, err, &appErr)
		assert.Equal(t, string(apperrors.ReasonHouseholdAddressSensitiveSource), appErr.ReasonCode)
		assert.Equal(t, []string{member.VCardUID}, appErr.Details["member_vcard_uids"])
	})

	t.Run("acknowledging applies the other targets and keeps the trigger in the report", func(t *testing.T) {
		db, user, hh, _ := applyAddressFixture(t)
		flat := models.ContactAddress{Type: "home", Street: "1 Main St", City: "Springfield", Region: "IL", Postal: "62704", Country: "USA", Sensitivity: "secret", Coordinates: "geo:1,2"}
		source := contactWithAddresses(t, db, user.ID, "Secret Sam", flat)
		addMemberWith(t, db, hh, user, source, models.HouseholdRoleAdult, "", "")
		target := contactWithAddresses(t, db, user.ID, "Normal Nancy")
		addMemberWith(t, db, hh, user, target, models.HouseholdRoleAdult, "", "")

		resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{
			Mode: "replace_home", AcknowledgeSensitive: true,
		})
		require.NoError(t, err)
		assert.True(t, resp.SensitiveSource.Triggered)
		assert.Equal(t, []string{source.VCardUID}, resp.SensitiveSource.MemberVCardUIDs)
		assert.Equal(t, models.HouseholdApplyOutcomeUnchanged, memberResult(t, resp, source.VCardUID).Outcome)
		assert.Equal(t, models.HouseholdApplyOutcomeAdded, memberResult(t, resp, target.VCardUID).Outcome)

		var storedSource, storedTarget models.Contact
		require.NoError(t, db.First(&storedSource, source.ID).Error)
		require.NoError(t, db.First(&storedTarget, target.ID).Error)
		assert.Equal(t, "secret", storedSource.Addresses[0].Sensitivity, "the sensitive source address is left untouched")
		require.Len(t, storedTarget.Addresses, 1)
		assert.Empty(t, storedTarget.Addresses[0].Sensitivity)
		assert.Empty(t, storedTarget.Addresses[0].Coordinates)
		assert.Equal(t, "1 Main St", storedTarget.Addresses[0].Street)
	})
}

func TestApplyHouseholdAddress_NonTargetOutcomes(t *testing.T) {
	restore := SetClock(clock.NewFake(time.Date(2026, 12, 21, 12, 0, 0, 0, time.UTC)))
	defer restore()

	db, user, hh, _ := applyAddressFixture(t)
	former := contactWithAddresses(t, db, user.ID, "Former")
	addMemberWith(t, db, hh, user, former, models.HouseholdRoleAdult, "", "2026-01-01")
	future := contactWithAddresses(t, db, user.ID, "Future")
	addMemberWith(t, db, hh, user, future, models.HouseholdRoleAdult, "2027-01-01", "")
	unparseable := contactWithAddresses(t, db, user.ID, "Mystery")
	addMemberWith(t, db, hh, user, unparseable, models.HouseholdRoleAdult, "someday", "")
	pet := contactWithAddresses(t, db, user.ID, "Fluffy")
	addMemberWith(t, db, hh, user, pet, models.HouseholdRolePet, "", "")
	current := contactWithAddresses(t, db, user.ID, "Current")
	addMemberWith(t, db, hh, user, current, models.HouseholdRoleAdult, "2020-01-01", "2026-12")

	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{DryRun: true})
	require.NoError(t, err)
	assert.Len(t, resp.Members, 5)
	for _, c := range []models.Contact{former, future, unparseable} {
		assert.Equal(t, models.HouseholdApplyOutcomeSkippedNotCurrent, memberResult(t, resp, c.VCardUID).Outcome)
	}
	assert.Equal(t, models.HouseholdApplyOutcomeSkippedPet, memberResult(t, resp, pet.VCardUID).Outcome)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, memberResult(t, resp, current.VCardUID).Outcome)
}

func TestApplyHouseholdAddress_DryRunWritesNothing(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	member := contactWithAddresses(t, db, user.ID, "Alice")
	addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "")

	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{DryRun: true})
	require.NoError(t, err)
	assert.True(t, resp.DryRun)
	res := memberResult(t, resp, member.VCardUID)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, res.Outcome)
	assert.Equal(t, member.ETag, res.Revision, "preview returns the contact's current ETag")

	var stored models.Contact
	require.NoError(t, db.First(&stored, member.ID).Error)
	assert.Equal(t, member.Revision, stored.Revision)
	assert.Equal(t, member.ETag, stored.ETag)
	assert.Empty(t, stored.Addresses)
	assert.Zero(t, updateAuditCount(t, db, member.VCardUID))
}

func TestApplyHouseholdAddress_MissingAddressAndOwnership(t *testing.T) {
	db := setupHouseholdServiceTestDB(t)
	user := createHouseholdTestUser(t, db)
	hh := models.Household{UserID: user.ID, Name: "No address", Type: models.HouseholdTypeOther}
	require.NoError(t, db.Create(&hh).Error)

	_, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{})
	var appErr *apperrors.AppError
	require.ErrorAs(t, err, &appErr)
	assert.Equal(t, apperrors.ErrCodeConflict, appErr.Code)
	assert.Equal(t, string(apperrors.ReasonHouseholdAddressMissing), appErr.ReasonCode)

	// A household whose address has no postal content is also missing.
	addr := models.AddressFromContactAddress(models.ContactAddress{})
	hh.Address = &addr
	require.NoError(t, db.Save(&hh).Error)
	_, err = applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{})
	require.ErrorAs(t, err, &appErr)
	assert.Equal(t, string(apperrors.ReasonHouseholdAddressMissing), appErr.ReasonCode)

	// Another user's household is not found.
	other := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&other).Error)
	owned := models.Household{UserID: user.ID, Name: "Has address", Type: models.HouseholdTypeOther, Address: &addr}
	require.NoError(t, db.Create(&owned).Error)
	// Give it real content.
	real := models.AddressFromContactAddress(models.ContactAddress{Street: "1 Main St", City: "Springfield"})
	owned.Address = &real
	require.NoError(t, db.Save(&owned).Error)

	_, err = applyHouseholdAddress(t, db, other.ID, owned.ID, models.ApplyHouseholdAddressInput{})
	require.ErrorAs(t, err, &appErr)
	assert.Equal(t, apperrors.ErrCodeNotFound, appErr.Code)
}

func TestApplyHouseholdAddress_MemberFilterNarrowsAndIgnoresNonMembers(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	alice := contactWithAddresses(t, db, user.ID, "Alice")
	bob := contactWithAddresses(t, db, user.ID, "Bob")
	addMemberWith(t, db, hh, user, alice, models.HouseholdRoleAdult, "", "")
	addMemberWith(t, db, hh, user, bob, models.HouseholdRoleAdult, "", "")
	stranger := contactWithAddresses(t, db, user.ID, "Stranger")

	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{
		MemberVCardUIDs: []string{alice.VCardUID, stranger.VCardUID, "11111111-1111-4111-8111-111111111111"},
	})
	require.NoError(t, err)
	require.Len(t, resp.Members, 1)
	assert.Equal(t, alice.VCardUID, resp.Members[0].MemberVCardUID)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, resp.Members[0].Outcome)

	var reloadedAlice, reloadedBob, reloadedStranger models.Contact
	require.NoError(t, db.First(&reloadedAlice, alice.ID).Error)
	require.NoError(t, db.First(&reloadedBob, bob.ID).Error)
	require.NoError(t, db.First(&reloadedStranger, stranger.ID).Error)
	assert.Len(t, reloadedAlice.Addresses, 1)
	assert.Empty(t, reloadedBob.Addresses, "filtered-out member must not be written")
	assert.Empty(t, reloadedStranger.Addresses)
}

func TestApplyHouseholdAddress_StaleRevisionSkipsOnlyThatContact(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	stale := contactWithAddresses(t, db, user.ID, "Stale")
	fresh := contactWithAddresses(t, db, user.ID, "Fresh")
	addMemberWith(t, db, hh, user, stale, models.HouseholdRoleAdult, "", "")
	addMemberWith(t, db, hh, user, fresh, models.HouseholdRoleAdult, "", "")

	// Force the planning read of this contact to carry a revision that is
	// already stale by the time the write path re-loads it: bump the row after
	// the first contacts query has completed.
	fired := false
	require.NoError(t, db.Callback().Query().After("gorm:query").Register("test:stale_household_apply", func(tx *gorm.DB) {
		if fired || tx.Statement == nil || tx.Statement.Dest == nil {
			return
		}
		dest, ok := tx.Statement.Dest.(*[]models.Contact)
		if !ok || len(*dest) == 0 {
			return
		}
		fired = true
		res := db.Exec("UPDATE contacts SET revision = revision + 1 WHERE id = ?", stale.ID)
		require.NoError(t, res.Error)
		require.EqualValues(t, 1, res.RowsAffected)
	}))
	defer func() { _ = db.Callback().Query().Remove("test:stale_household_apply") }()

	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{
		MemberRevisions: map[string]string{
			stale.VCardUID: stale.ETag,
			fresh.VCardUID: fresh.ETag,
		},
	})
	require.NoError(t, err)
	assert.Equal(t, models.HouseholdApplyOutcomeSkippedStale, memberResult(t, resp, stale.VCardUID).Outcome)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, memberResult(t, resp, fresh.VCardUID).Outcome)

	var storedStale, storedFresh models.Contact
	require.NoError(t, db.First(&storedStale, stale.ID).Error)
	require.NoError(t, db.First(&storedFresh, fresh.ID).Error)
	assert.Empty(t, storedStale.Addresses, "stale contact must not be written")
	assert.Len(t, storedFresh.Addresses, 1, "other contacts still apply")
}

func previewRevisions(resp *models.ApplyHouseholdAddressResponse) map[string]string {
	revisions := make(map[string]string, len(resp.Members))
	for _, m := range resp.Members {
		revisions[m.MemberVCardUID] = m.Revision
	}
	return revisions
}

func TestApplyHouseholdAddress_ConfirmWithPreviewRevisionsWrites(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	added := contactWithAddresses(t, db, user.ID, "Alice")
	replaced := contactWithAddresses(t, db, user.ID, "Bob",
		models.ContactAddress{Type: "home", Street: "9 Old Rd", City: "Oldtown"})
	addMemberWith(t, db, hh, user, added, models.HouseholdRoleAdult, "", "")
	addMemberWith(t, db, hh, user, replaced, models.HouseholdRoleAdult, "", "")

	preview, err := ApplyHouseholdAddress(context.Background(), db, config.Config{}, user.ID, hh.ID, models.ApplyHouseholdAddressInput{
		Mode: "replace_home", DryRun: true,
	})
	require.NoError(t, err)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, memberResult(t, preview, added.VCardUID).Outcome)
	assert.Equal(t, models.HouseholdApplyOutcomeReplaced, memberResult(t, preview, replaced.VCardUID).Outcome)

	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{
		Mode:            "replace_home",
		MemberRevisions: previewRevisions(preview),
	})
	require.NoError(t, err)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, memberResult(t, resp, added.VCardUID).Outcome)
	assert.Equal(t, models.HouseholdApplyOutcomeReplaced, memberResult(t, resp, replaced.VCardUID).Outcome)

	var storedAdded, storedReplaced models.Contact
	require.NoError(t, db.First(&storedAdded, added.ID).Error)
	require.NoError(t, db.First(&storedReplaced, replaced.ID).Error)
	require.Len(t, storedAdded.Addresses, 1)
	assert.Equal(t, "1 Main St", storedAdded.Addresses[0].Street)
	require.Len(t, storedReplaced.Addresses, 1)
	assert.Equal(t, "1 Main St", storedReplaced.Addresses[0].Street)
	assert.NotEqual(t, added.Revision, storedAdded.Revision)
	assert.NotEqual(t, replaced.Revision, storedReplaced.Revision)
}

func TestApplyHouseholdAddress_NoRevisionsWritesNothing(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	added := contactWithAddresses(t, db, user.ID, "Alice")
	replaced := contactWithAddresses(t, db, user.ID, "Bob",
		models.ContactAddress{Type: "home", Street: "9 Old Rd", City: "Oldtown"})
	addMemberWith(t, db, hh, user, added, models.HouseholdRoleAdult, "", "")
	addMemberWith(t, db, hh, user, replaced, models.HouseholdRoleAdult, "", "")

	preview, err := ApplyHouseholdAddress(context.Background(), db, config.Config{}, user.ID, hh.ID, models.ApplyHouseholdAddressInput{
		Mode: "replace_home", DryRun: true,
	})
	require.NoError(t, err)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, memberResult(t, preview, added.VCardUID).Outcome)
	assert.Equal(t, models.HouseholdApplyOutcomeReplaced, memberResult(t, preview, replaced.VCardUID).Outcome)

	// Call the service directly: the helper would synthesize a preview first.
	resp, err := ApplyHouseholdAddress(context.Background(), db, config.Config{}, user.ID, hh.ID, models.ApplyHouseholdAddressInput{
		Mode: "replace_home",
	})
	require.NoError(t, err)
	assert.Equal(t, models.HouseholdApplyOutcomeSkippedStale, memberResult(t, resp, added.VCardUID).Outcome)
	assert.Equal(t, models.HouseholdApplyOutcomeSkippedStale, memberResult(t, resp, replaced.VCardUID).Outcome)
	assert.Equal(t, added.ETag, memberResult(t, resp, added.VCardUID).Revision)
	assert.Equal(t, replaced.ETag, memberResult(t, resp, replaced.VCardUID).Revision)

	var storedAdded, storedReplaced models.Contact
	require.NoError(t, db.First(&storedAdded, added.ID).Error)
	require.NoError(t, db.First(&storedReplaced, replaced.ID).Error)
	assert.Equal(t, added.Revision, storedAdded.Revision)
	assert.Equal(t, added.ETag, storedAdded.ETag)
	assert.Empty(t, storedAdded.Addresses)
	assert.Equal(t, replaced.Revision, storedReplaced.Revision)
	assert.Equal(t, replaced.ETag, storedReplaced.ETag)
	require.Len(t, storedReplaced.Addresses, 1)
	assert.Equal(t, "9 Old Rd", storedReplaced.Addresses[0].Street)
	assert.Zero(t, updateAuditCount(t, db, added.VCardUID))
	assert.Zero(t, updateAuditCount(t, db, replaced.VCardUID))
}

func TestApplyHouseholdAddress_MemberJoinedAfterPreviewIsSkippedStale(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	alice := contactWithAddresses(t, db, user.ID, "Alice")
	bob := contactWithAddresses(t, db, user.ID, "Bob")
	addMemberWith(t, db, hh, user, alice, models.HouseholdRoleAdult, "", "")
	addMemberWith(t, db, hh, user, bob, models.HouseholdRoleAdult, "", "")

	preview, err := ApplyHouseholdAddress(context.Background(), db, config.Config{}, user.ID, hh.ID, models.ApplyHouseholdAddressInput{DryRun: true})
	require.NoError(t, err)
	revisions := previewRevisions(preview)

	charlie := contactWithAddresses(t, db, user.ID, "Charlie")
	addMemberWith(t, db, hh, user, charlie, models.HouseholdRoleAdult, "", "")
	assert.NotContains(t, revisions, charlie.VCardUID)

	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{
		MemberRevisions: revisions,
	})
	require.NoError(t, err)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, memberResult(t, resp, alice.VCardUID).Outcome)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, memberResult(t, resp, bob.VCardUID).Outcome)
	assert.Equal(t, models.HouseholdApplyOutcomeSkippedStale, memberResult(t, resp, charlie.VCardUID).Outcome)

	var storedCharlie models.Contact
	require.NoError(t, db.First(&storedCharlie, charlie.ID).Error)
	assert.Equal(t, charlie.Revision, storedCharlie.Revision)
	assert.Equal(t, charlie.ETag, storedCharlie.ETag)
	assert.Empty(t, storedCharlie.Addresses)
	assert.Zero(t, updateAuditCount(t, db, charlie.VCardUID))
}

func TestApplyHouseholdAddress_AlreadyUpToDateNeedsNoRevision(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	existing := models.ContactAddress{ID: "existing-1", Type: "work", Street: "1 main st.", City: "SPRINGFIELD", Region: "IL", Postal: "62704", Country: "usa"}
	member := contactWithAddresses(t, db, user.ID, "Dana", existing)
	addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "")

	for name, revisions := range map[string]map[string]string{
		"with entry":    {member.VCardUID: member.ETag},
		"without entry": nil,
	} {
		t.Run(name, func(t *testing.T) {
			resp, err := ApplyHouseholdAddress(context.Background(), db, config.Config{}, user.ID, hh.ID, models.ApplyHouseholdAddressInput{
				Mode: "replace_home", MemberRevisions: revisions,
			})
			require.NoError(t, err)
			res := memberResult(t, resp, member.VCardUID)
			assert.Equal(t, models.HouseholdApplyOutcomeUnchanged, res.Outcome)
			assert.Equal(t, member.ETag, res.Revision)
		})
	}

	var stored models.Contact
	require.NoError(t, db.First(&stored, member.ID).Error)
	assert.Equal(t, member.Revision, stored.Revision)
	assert.Equal(t, member.ETag, stored.ETag)
	require.Len(t, stored.Addresses, 1)
	assert.Equal(t, existing, stored.Addresses[0])
	assert.Zero(t, updateAuditCount(t, db, member.VCardUID))
}

func TestApplyHouseholdAddress_UnknownRevisionUIDIsIgnored(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	member := contactWithAddresses(t, db, user.ID, "Alice")
	addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "")

	preview, err := ApplyHouseholdAddress(context.Background(), db, config.Config{}, user.ID, hh.ID, models.ApplyHouseholdAddressInput{DryRun: true})
	require.NoError(t, err)
	revisions := previewRevisions(preview)
	revisions["11111111-1111-4111-8111-111111111111"] = "not-a-member-revision"

	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{MemberRevisions: revisions})
	require.NoError(t, err)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, memberResult(t, resp, member.VCardUID).Outcome)
	assert.Len(t, resp.Members, 1)

	var stored models.Contact
	require.NoError(t, db.First(&stored, member.ID).Error)
	require.Len(t, stored.Addresses, 1)
	assert.Equal(t, "1 Main St", stored.Addresses[0].Street)
}

func TestApplyHouseholdAddress_DryRunIgnoresMemberRevisions(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	member := contactWithAddresses(t, db, user.ID, "Alice",
		models.ContactAddress{Type: "home", Street: "9 Old Rd", City: "Oldtown"})
	addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "")

	withoutMap, err := ApplyHouseholdAddress(context.Background(), db, config.Config{}, user.ID, hh.ID, models.ApplyHouseholdAddressInput{
		Mode: "replace_home", DryRun: true,
	})
	require.NoError(t, err)
	withWrongMap, err := ApplyHouseholdAddress(context.Background(), db, config.Config{}, user.ID, hh.ID, models.ApplyHouseholdAddressInput{
		Mode:            "replace_home",
		DryRun:          true,
		MemberRevisions: map[string]string{member.VCardUID: "wrong-revision"},
	})
	require.NoError(t, err)
	assert.Equal(t, withoutMap, withWrongMap)

	var stored models.Contact
	require.NoError(t, db.First(&stored, member.ID).Error)
	assert.Equal(t, member.Revision, stored.Revision)
	assert.Equal(t, member.ETag, stored.ETag)
	require.Len(t, stored.Addresses, 1)
	assert.Equal(t, "9 Old Rd", stored.Addresses[0].Street)
	assert.Zero(t, updateAuditCount(t, db, member.VCardUID))
}

func TestApplyHouseholdAddress_InvalidMode(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	_, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{Mode: "bogus"})
	var appErr *apperrors.AppError
	require.ErrorAs(t, err, &appErr)
	assert.Equal(t, apperrors.ErrCodeInvalidInput, appErr.Code)
	assert.True(t, errors.Is(err, err) && strings.Contains(appErr.Message, "mode"))
}

func TestApplyHouseholdAddress_PartialFailureIsReportedPerMember(t *testing.T) {
	db := dbtest.New(t, dbtest.WithFaults())
	user := createHouseholdTestUser(t, db)
	flat := models.ContactAddress{Type: "home", Street: "1 Main St", City: "Springfield", Region: "IL", Postal: "62704", Country: "USA"}
	addr := models.AddressFromContactAddress(flat)
	hh := models.Household{UserID: user.ID, Name: "Home", Type: models.HouseholdTypeFamilyUnit, Address: &addr}
	require.NoError(t, db.Create(&hh).Error)
	first := contactWithAddresses(t, db, user.ID, "First")
	second := contactWithAddresses(t, db, user.ID, "Second")
	addMemberWith(t, db, hh, user, first, models.HouseholdRoleAdult, "", "")
	addMemberWith(t, db, hh, user, second, models.HouseholdRoleAdult, "", "")

	dbfault.For(db).FailMatching("update", "contacts")
	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{})
	require.NoError(t, err)
	require.Len(t, resp.Members, 2)
	failedRes := resp.Members[0]
	assert.Equal(t, models.HouseholdApplyOutcomeFailed, failedRes.Outcome)
	assert.NotEmpty(t, failedRes.ReasonCode, "a failed member reports its reason_code")
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, resp.Members[1].Outcome)

	var storedFirst, storedSecond models.Contact
	require.NoError(t, db.First(&storedFirst, first.ID).Error)
	require.NoError(t, db.First(&storedSecond, second.ID).Error)
	assert.Empty(t, storedFirst.Addresses, "the failed contact is not written")
	assert.Len(t, storedSecond.Addresses, 1, "a failure on one contact does not roll back the others")
	assert.EqualValues(t, 1, updateAuditCount(t, db, second.VCardUID))
	assert.Zero(t, updateAuditCount(t, db, first.VCardUID))
}

func TestApplyHouseholdAddress_SecretExistingAddressStaysWithheld(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	secretWork := models.ContactAddress{Type: "work", Street: "9 Hidden Way", City: "Elsewhere", Sensitivity: "secret"}
	member := contactWithAddresses(t, db, user.ID, "Private Pat", secretWork)
	addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "")

	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{})
	require.NoError(t, err)
	assert.False(t, resp.SensitiveSource.Triggered, "an unrelated secret address is not a sensitive source")
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, memberResult(t, resp, member.VCardUID).Outcome)

	var stored models.Contact
	require.NoError(t, db.First(&stored, member.ID).Error)
	require.Len(t, stored.Addresses, 2)
	syncRecord := models.RecordForContactForSync(&stored, "", db)
	require.Len(t, syncRecord.Card.Addresses, 1, "the secret existing address remains withheld from CardDAV")
	assert.Equal(t, "home", models.RecordForContact(&stored, "", nil).Card.Addresses[1].Contexts[0])
	shareRecord := models.RecordForContactFiltered(&stored, "", db, &models.FieldSelection{Sections: map[string]bool{"addresses": true}})
	require.Len(t, shareRecord.Card.Addresses, 1, "the secret existing address remains withheld from shares")
}

func TestApplyHouseholdAddress_QueryErrorsSurfaceAsDatabaseErrors(t *testing.T) {
	db := dbtest.New(t, dbtest.WithFaults())
	user := createHouseholdTestUser(t, db)
	flat := models.ContactAddress{Type: "home", Street: "1 Main St", City: "Springfield", Region: "IL", Postal: "62704", Country: "USA"}
	addr := models.AddressFromContactAddress(flat)
	hh := models.Household{UserID: user.ID, Name: "Home", Type: models.HouseholdTypeFamilyUnit, Address: &addr}
	require.NoError(t, db.Create(&hh).Error)
	member := contactWithAddresses(t, db, user.ID, "Alice")
	addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "")

	inj := dbfault.For(db)
	for _, table := range []string{"households", "household_members", "contacts"} {
		inj.FailMatching("query", table)
		_, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{})
		var appErr *apperrors.AppError
		require.ErrorAs(t, err, &appErr, table)
		assert.Equal(t, apperrors.ErrCodeDatabase, appErr.Code, table)
		inj.Disarm()
	}
}

func TestApplyHouseholdAddress_TrashedContactIsSkipped(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	trashed := contactWithAddresses(t, db, user.ID, "Gone")
	addMemberWith(t, db, hh, user, trashed, models.HouseholdRoleAdult, "", "")
	require.NoError(t, db.Delete(&trashed).Error)

	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{})
	require.NoError(t, err)
	res := memberResult(t, resp, trashed.VCardUID)
	assert.Equal(t, models.HouseholdApplyOutcomeSkippedNotCurrent, res.Outcome)
	assert.Empty(t, res.Revision)
	assert.Zero(t, updateAuditCount(t, db, trashed.VCardUID))
}

// Issue #4588: "today" for a membership is the REMINDER_TIMEZONE date
// (ADR 0015), not the server process's own.
func TestApplyHouseholdAddress_CurrentMembershipUsesReminderTimezone(t *testing.T) {
	// 31 December in Chicago, already 1 January in UTC.
	defer SetClock(clock.NewFake(time.Date(2027, 1, 1, 3, 0, 0, 0, time.UTC)))()
	db, user, hh, _ := applyAddressFixture(t)
	lastDay := contactWithAddresses(t, db, user.ID, "Alice")
	addMemberWith(t, db, hh, user, lastDay, models.HouseholdRoleAdult, "", "2026-12-31")
	notYet := contactWithAddresses(t, db, user.ID, "Bob")
	addMemberWith(t, db, hh, user, notYet, models.HouseholdRoleAdult, "2027-01-01", "")

	resp, err := ApplyHouseholdAddress(context.Background(), db, config.Config{ReminderTimezone: "America/Chicago"},
		user.ID, hh.ID, models.ApplyHouseholdAddressInput{DryRun: true})
	require.NoError(t, err)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, memberResult(t, resp, lastDay.VCardUID).Outcome)
	assert.Equal(t, models.HouseholdApplyOutcomeSkippedNotCurrent, memberResult(t, resp, notYet.VCardUID).Outcome)
}
