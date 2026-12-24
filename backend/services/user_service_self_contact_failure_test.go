package services

import (
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// A failed "Me" contact insert must abort the whole transaction: no pointer
// written, error surfaced — the orphan-avoidance contract in EnsureSelfContact.
func TestEnsureSelfContact_ContactCreateFailureLeavesUserUnpointed(t *testing.T) {
	t.Parallel()
	db := dbtest.New(t)
	user := models.User{Username: "selfless", Password: "password123!A", Email: "selfless@example.com"}
	require.NoError(t, db.Create(&user).Error)

	dbtest.HideTable(t, db, "contacts")
	require.ErrorContains(t, EnsureSelfContact(db, &user), "no such table: contacts",
		"the create failure must abort the transaction rather than be swallowed")
	assert.Nil(t, user.SelfContactVCardUID)

	var reloaded models.User
	require.NoError(t, db.First(&reloaded, user.ID).Error)
	assert.Nil(t, reloaded.SelfContactVCardUID)
}

// Issue #3987 (TC8): the contact, the pointer and the self_contact_initialized
// flag are one transaction. Whichever user write fails, nothing is left behind,
// and a later call still creates exactly one self contact.
func TestEnsureSelfContact_UserWriteFailureLeavesNothingHalfDone(t *testing.T) {
	t.Parallel()
	for _, column := range []string{"self_contact_vcard_uid", "self_contact_initialized"} {
		t.Run(column, func(t *testing.T) {
			t.Parallel()
			db := dbtest.New(t)
			user := models.User{Username: "selfless", Password: "password123!A", Email: "selfless@example.com"}
			require.NoError(t, db.Create(&user).Error)
			require.NoError(t, db.Exec("CREATE TRIGGER block_user_write BEFORE UPDATE OF "+column+
				" ON users BEGIN SELECT RAISE(ABORT, 'blocked'); END").Error)

			require.ErrorContains(t, EnsureSelfContact(db, &user), "blocked")

			assert.Zero(t, selfInitContacts(t, db, user.ID), "the contact insert rolled back")
			assert.Empty(t, selfInitPointer(t, db, user.ID))
			assert.False(t, selfInitFlag(t, db, user.ID))

			require.NoError(t, db.Exec("DROP TRIGGER block_user_write").Error)
			ensureFresh(t, db, user.ID)
			assert.NotEmpty(t, selfInitPointer(t, db, user.ID))
			assert.EqualValues(t, 1, selfInitContacts(t, db, user.ID))
			assert.True(t, selfInitFlag(t, db, user.ID))
		})
	}
}
