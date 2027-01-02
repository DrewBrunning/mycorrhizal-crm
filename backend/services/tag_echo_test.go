package services

import (
	"context"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4586: a read of the owner's record carries the contact's tag names as
// Card.Keywords (projectTags), and a read-modify-write of that record must not
// store them, or they outlive the tag.

func tagContact(t *testing.T, db *gorm.DB, userID uint, uid, name string) {
	t.Helper()
	tag := models.Tag{UserID: userID, Name: name}
	require.NoError(t, db.Create(&tag).Error)
	require.NoError(t, db.Create(&models.ContactTag{TagID: tag.ID, UserID: userID, ContactVCardUID: uid}).Error)
}

func seedTaggedContact(t *testing.T, db *gorm.DB, ownKeywords ...string) (models.User, models.Contact) {
	t.Helper()
	u := models.User{Username: "tag-echo", Password: "password123", Email: "tag-echo@example.com"}
	require.NoError(t, db.Create(&u).Error)
	c := models.Contact{UserID: u.ID, Firstname: "Ada"}
	require.NoError(t, db.Create(&c).Error)
	if len(ownKeywords) > 0 {
		rec := models.RecordForContact(&c, "", nil)
		rec.Card.Keywords = ownKeywords
		models.ApplyRecordToContact(&c, rec, "")
		require.NoError(t, db.Save(&c).Error)
	}
	tagContact(t, db, u.ID, c.VCardUID, "climbing")
	return u, c
}

func storedKeywords(t *testing.T, db *gorm.DB, id uint) []string {
	t.Helper()
	var c models.Contact
	require.NoError(t, db.First(&c, id).Error)
	return c.Card.Keywords
}

// putBack sends the contact's own record back through the full-overwrite update.
func putBack(t *testing.T, db *gorm.DB, u models.User, c models.Contact, edit func(*contactmodel.Record)) {
	t.Helper()
	read := models.RecordForContact(&c, "", db)
	require.Contains(t, read.Card.Keywords, "climbing", "precondition: the owner read carries the projection")
	if edit != nil {
		edit(read)
	}
	_, appErr := UpdateContactFromRecord(context.Background(), db, config.Config{}, u.ID, c.ID, "",
		models.ContactRecordInput{Card: read.Card, CRM: read.Envelope, Passthrough: read.Passthrough}, ContactUpdateOptions{})
	require.Nil(t, appErr)
}

func TestUpdateContactFromRecord_EchoedTagIsNotStored(t *testing.T) {
	db := dbtest.New(t)
	u, c := seedTaggedContact(t, db)
	putBack(t, db, u, c, nil)
	assert.Empty(t, storedKeywords(t, db, c.ID))
}

func TestUpdateContactFromRecord_KeepsOwnAndClientAddedKeywords(t *testing.T) {
	db := dbtest.New(t)
	u, c := seedTaggedContact(t, db, "climbing")
	putBack(t, db, u, c, func(r *contactmodel.Record) {
		r.Card.Keywords = append(r.Card.Keywords, "sailing")
	})
	assert.Equal(t, []string{"climbing", "sailing"}, storedKeywords(t, db, c.ID))
}

// Another user's tag on the same UID is not this contact's projection.
func TestUpdateContactFromRecord_TagEchoIsScopedByUser(t *testing.T) {
	db := dbtest.New(t)
	u, c := seedTaggedContact(t, db)
	other := models.User{Username: "tag-other", Password: "password123", Email: "tag-other@example.com"}
	require.NoError(t, db.Create(&other).Error)
	tagContact(t, db, other.ID, c.VCardUID, "sailing")
	putBack(t, db, u, c, func(r *contactmodel.Record) {
		r.Card.Keywords = append(r.Card.Keywords, "sailing")
	})
	assert.Equal(t, []string{"sailing"}, storedKeywords(t, db, c.ID))
}

func TestUpdateContactFromRecord_AbortsWhenATagLookupFails(t *testing.T) {
	for _, table := range []string{"contact_tags", "tags"} {
		t.Run(table, func(t *testing.T) {
			db := dbtest.New(t)
			u, c := seedTaggedContact(t, db)
			read := models.RecordForContact(&c, "", db)
			dbtest.HideTable(t, db, table)

			_, appErr := UpdateContactFromRecord(context.Background(), db, config.Config{}, u.ID, c.ID, "",
				models.ContactRecordInput{Card: read.Card, CRM: read.Envelope}, ContactUpdateOptions{})
			require.NotNil(t, appErr, "a failed %s lookup must abort the write", table)
		})
	}
}

func TestSyncWeddingFromLifeEvent_DoesNotStoreProjectedTags(t *testing.T) {
	db := dbtest.New(t)
	u, c := seedTaggedContact(t, db)
	require.NoError(t, SyncWeddingFromLifeEvent(db, u.ID, c.VCardUID, partialDate(2009, 8, 16)))
	assert.Empty(t, storedKeywords(t, db, c.ID))
}

func TestApplyHouseholdAddress_DoesNotStoreProjectedTags(t *testing.T) {
	db, user, hh, _ := applyAddressFixture(t)
	member := contactWithAddresses(t, db, user.ID, "Alice")
	addMemberWith(t, db, hh, user, member, models.HouseholdRoleAdult, "", "")
	tagContact(t, db, user.ID, member.VCardUID, "climbing")

	resp, err := applyHouseholdAddress(t, db, user.ID, hh.ID, models.ApplyHouseholdAddressInput{})
	require.NoError(t, err)
	require.Equal(t, models.HouseholdApplyOutcomeAdded, memberResult(t, resp, member.VCardUID).Outcome)
	assert.Empty(t, storedKeywords(t, db, member.ID))
}
