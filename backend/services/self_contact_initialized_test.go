package services

import (
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #3987: users.self_contact_initialized means "this account has had a self
// contact, or has chosen to have none". Every write of the pointer sets it, and
// EnsureSelfContact does nothing once it is set. Read by SQL: it is internal
// bookkeeping, and the pointer tests below care about the stored value.

func selfInitFlag(t *testing.T, db *gorm.DB, userID uint) bool {
	t.Helper()
	var flag bool
	require.NoError(t, db.Raw("SELECT self_contact_initialized FROM users WHERE id = ?", userID).Row().Scan(&flag))
	return flag
}

func setSelfInitFlag(t *testing.T, db *gorm.DB, userID uint, value bool) {
	t.Helper()
	require.NoError(t, db.Exec("UPDATE users SET self_contact_initialized = ? WHERE id = ?", value, userID).Error)
}

// selfInitPointer returns the stored pointer, "" when it is NULL.
func selfInitPointer(t *testing.T, db *gorm.DB, userID uint) string {
	t.Helper()
	var user models.User
	require.NoError(t, db.First(&user, userID).Error)
	if user.SelfContactVCardUID == nil {
		return ""
	}
	return *user.SelfContactVCardUID
}

// ensureFresh is what GET /users/me does: load the user, then ensure.
func ensureFresh(t *testing.T, db *gorm.DB, userID uint) {
	t.Helper()
	var user models.User
	require.NoError(t, db.First(&user, userID).Error)
	require.NoError(t, EnsureSelfContact(db, &user))
}

// selfInitContacts counts the user's contact rows, trashed ones included.
func selfInitContacts(t *testing.T, db *gorm.DB, userID uint) int64 {
	t.Helper()
	return count(t, db, true, &models.Contact{}, "user_id = ?", userID)
}

func TestSelfContactInitialized_EnsureDoesNothingOnceSet(t *testing.T) {
	db, user := selfApplyFixture(t)
	setSelfInitFlag(t, db, user.ID, true)

	ensureFresh(t, db, user.ID)

	assert.Empty(t, selfInitPointer(t, db, user.ID))
	assert.Zero(t, selfInitContacts(t, db, user.ID))
}

// "At most once per account" also holds when the caller's copy of the user is
// out of date: two GET /users/me at the same time both load an empty pointer,
// and a clear or a mark can land between a read and its ensure.
func TestSelfContactInitialized_EnsureWithStaleUser(t *testing.T) {
	t.Run("another call already created it", func(t *testing.T) {
		db, user := selfApplyFixture(t)
		stale := user
		ensureFresh(t, db, user.ID)
		created := selfInitPointer(t, db, user.ID)
		require.NotEmpty(t, created)

		require.NoError(t, EnsureSelfContact(db, &stale))

		assert.Equal(t, created, selfInitPointer(t, db, user.ID))
		assert.EqualValues(t, 1, selfInitContacts(t, db, user.ID))
	})
	t.Run("cleared in between", func(t *testing.T) {
		db, user := selfApplyFixture(t)
		stale := user
		require.NoError(t, ApplySelfContact(db, user.ID, ""))

		require.NoError(t, EnsureSelfContact(db, &stale))

		assert.Empty(t, selfInitPointer(t, db, user.ID))
		assert.Zero(t, selfInitContacts(t, db, user.ID))
	})
	t.Run("another contact marked in between", func(t *testing.T) {
		db, user := selfApplyFixture(t)
		stale := user
		bob := selfApplyContact(t, db, user.ID, "Bob", false)
		require.NoError(t, ApplySelfContact(db, user.ID, bob.VCardUID))

		require.NoError(t, EnsureSelfContact(db, &stale))

		assert.Equal(t, bob.VCardUID, selfInitPointer(t, db, user.ID))
		assert.EqualValues(t, 1, selfInitContacts(t, db, user.ID))
	})
}

func TestSelfContactInitialized_ApplySetsFlag(t *testing.T) {
	for name, mark := range map[string]bool{"marking": true, "clearing": false} {
		t.Run(name, func(t *testing.T) {
			db, user := selfApplyFixture(t)
			other := bundleTestUser(t, db, "bystander")
			uid := ""
			if mark {
				uid = selfApplyContact(t, db, user.ID, "A", false).VCardUID
			}
			require.False(t, selfInitFlag(t, db, user.ID), "a new row starts uninitialized")

			require.NoError(t, ApplySelfContact(db, user.ID, uid))

			assert.True(t, selfInitFlag(t, db, user.ID))
			assert.False(t, selfInitFlag(t, db, other.ID))
			assert.Equal(t, uid, selfInitPointer(t, db, user.ID))
		})
	}
}

// A clear whose flag cannot be written must not half happen: a cleared pointer
// without the flag is exactly the bug.
func TestSelfContactInitialized_ClearIsAllOrNothing(t *testing.T) {
	db, user := selfApplyFixture(t)
	a := selfApplyContact(t, db, user.ID, "A", false)
	require.NoError(t, ApplySelfContact(db, user.ID, a.VCardUID))
	setSelfInitFlag(t, db, user.ID, false)
	require.NoError(t, db.Exec(`CREATE TRIGGER block_flag BEFORE UPDATE OF self_contact_initialized ON users
		BEGIN SELECT RAISE(ABORT, 'blocked'); END`).Error)

	require.ErrorContains(t, db.Transaction(func(tx *gorm.DB) error {
		return ApplySelfContact(tx, user.ID, "")
	}), "blocked")

	assert.Equal(t, a.VCardUID, selfInitPointer(t, db, user.ID))
	var got models.Contact
	require.NoError(t, db.First(&got, a.ID).Error)
	assert.True(t, got.Ambient)
}

func TestSelfContactInitialized_DeleteSetsFlagOnlyForTheSelfContact(t *testing.T) {
	f := newCascadeFixture(t)
	other := bundleTestUser(t, f.db, "bystander")

	require.NoError(t, DeleteContact(f.db, f.other, f.userID, trashNow))
	assert.False(t, selfInitFlag(t, f.db, f.userID), "deleting an ordinary contact is not a choice")

	setSelfContact(t, f.db, f.userID, f.contact.VCardUID)
	setSelfInitFlag(t, f.db, f.userID, false)
	require.NoError(t, DeleteContact(f.db, f.contact, f.userID, trashNow))
	assert.True(t, selfInitFlag(t, f.db, f.userID))
	assert.False(t, selfInitFlag(t, f.db, other.ID))
}

// TC5.
func TestSelfContactInitialized_RestoreMakesDeletedSelfContactMeAgain(t *testing.T) {
	f := newCascadeFixture(t)
	setSelfContact(t, f.db, f.userID, f.contact.VCardUID)
	before := selfInitContacts(t, f.db, f.userID)
	require.NoError(t, DeleteContact(f.db, f.contact, f.userID, trashNow))
	ensureFresh(t, f.db, f.userID)

	_, err := RestoreContact(f.db, f.userID, f.contact.ID, trashNow.Add(time.Hour))
	require.NoError(t, err)

	assert.Equal(t, f.contact.VCardUID, selfInitPointer(t, f.db, f.userID))
	assert.Equal(t, before, selfInitContacts(t, f.db, f.userID))
	assert.True(t, selfInitFlag(t, f.db, f.userID))
}

// The user marked someone else while the old self contact was in the trash.
func TestSelfContactInitialized_RestoreKeepsNewerChoice(t *testing.T) {
	f := newCascadeFixture(t)
	setSelfContact(t, f.db, f.userID, f.contact.VCardUID)
	before := selfInitContacts(t, f.db, f.userID)
	require.NoError(t, DeleteContact(f.db, f.contact, f.userID, trashNow))
	ensureFresh(t, f.db, f.userID)
	require.NoError(t, ApplySelfContact(f.db, f.userID, f.other.VCardUID))

	_, err := RestoreContact(f.db, f.userID, f.contact.ID, trashNow.Add(time.Hour))
	require.NoError(t, err)

	assert.Equal(t, f.other.VCardUID, selfInitPointer(t, f.db, f.userID))
	assert.Equal(t, before, selfInitContacts(t, f.db, f.userID))
}

// Cleared first, then deleted: the contact was not the self contact when it went
// to the trash, so restoring it must not undo the clear.
func TestSelfContactInitialized_RestoreAfterClearStaysCleared(t *testing.T) {
	f := newCascadeFixture(t)
	setSelfContact(t, f.db, f.userID, f.contact.VCardUID)
	before := selfInitContacts(t, f.db, f.userID)
	require.NoError(t, ApplySelfContact(f.db, f.userID, ""))
	require.NoError(t, DeleteContact(f.db, f.contact, f.userID, trashNow))

	_, err := RestoreContact(f.db, f.userID, f.contact.ID, trashNow.Add(time.Hour))
	require.NoError(t, err)
	ensureFresh(t, f.db, f.userID)

	assert.Empty(t, selfInitPointer(t, f.db, f.userID))
	assert.Equal(t, before, selfInitContacts(t, f.db, f.userID))
}

// A self contact trashed before the upgrade leaves an empty pointer, which the
// migration keeps as "unknown". Restoring it writes the pointer, so it sets the
// flag; restoring any other contact does not.
func TestSelfContactInitialized_RestoreSetsFlagOnlyForTheSelfContact(t *testing.T) {
	for name, wasSelf := range map[string]bool{"self contact": true, "ordinary contact": false} {
		t.Run(name, func(t *testing.T) {
			f := newCascadeFixture(t)
			other := bundleTestUser(t, f.db, "bystander")
			if wasSelf {
				setSelfContact(t, f.db, f.userID, f.contact.VCardUID)
			}
			require.NoError(t, DeleteContact(f.db, f.contact, f.userID, trashNow))
			setSelfInitFlag(t, f.db, f.userID, false)

			_, err := RestoreContact(f.db, f.userID, f.contact.ID, trashNow.Add(time.Hour))
			require.NoError(t, err)

			assert.Equal(t, wasSelf, selfInitFlag(t, f.db, f.userID))
			assert.False(t, selfInitFlag(t, f.db, other.ID))
		})
	}
}

func TestSelfContactInitialized_MergeSetsFlagOnlyForTheSelfContact(t *testing.T) {
	for name, wasSelf := range map[string]bool{"self contact merged away": true, "ordinary contacts": false} {
		t.Run(name, func(t *testing.T) {
			db, userID := newMergeDB(t)
			other := bundleTestUser(t, db, "bystander")
			keeper := makeMergeContact(t, db, userID, "Keeper")
			loser := makeMergeContact(t, db, userID, "Loser")
			want := ""
			if wasSelf {
				setSelfContact(t, db, userID, loser.VCardUID)
				want = keeper.VCardUID
			}
			setSelfInitFlag(t, db, userID, false)

			_, err := RepointContactAssociations(db, userID, keeper, loser, nil, map[string]string{})
			require.NoError(t, err)

			assert.Equal(t, want, selfInitPointer(t, db, userID))
			assert.Equal(t, wasSelf, selfInitFlag(t, db, userID))
			assert.False(t, selfInitFlag(t, db, other.ID))
		})
	}
}

// importSelfBundle imports a three-contact account bundle whose self contact is
// Ada into userID, and returns Ada's uid. actions builds the per-contact choices
// from that uid; keepSelf false drops the bundle's self contact marker.
func importSelfBundle(t *testing.T, db *gorm.DB, userID uint, actions func(selfUID string) map[string]SourceContactAction, keepSelf bool) string {
	t.Helper()
	srcDB := dbtest.New(t)
	owner := bundleTestUser(t, srcDB, "init-src")
	seed := seedFullAccount(t, srcDB, owner, "INIT")
	exported, _, err := BuildAccountBundle(srcDB, owner.ID, seed.PhotoDir)
	require.NoError(t, err)
	ada := seed.Contacts[0].VCardUID
	require.Equal(t, ada, exported.SelfContactUID)
	if !keepSelf {
		exported.SelfContactUID = ""
	}
	useBundlePhotoDir(t)
	var acts map[string]SourceContactAction
	if actions != nil {
		acts = actions(ada)
	}
	_, _, err = ExecuteSourceImportWithActions(t.Context(), db, userID, MapAccountBundle(exported), acts, nil)
	require.NoError(t, err)
	return ada
}

// Importing a bundle that names a self contact is the user marking one, also
// when the account had none or had cleared it.
func TestSelfContactInitialized_ImportMarkingASelfContact(t *testing.T) {
	for name, cleared := range map[string]bool{"account that never had one": false, "account that cleared": true} {
		t.Run(name, func(t *testing.T) {
			db, user := selfApplyFixture(t)
			other := bundleTestUser(t, db, "bystander")
			if cleared {
				require.NoError(t, ApplySelfContact(db, user.ID, ""))
				ensureFresh(t, db, user.ID)
			}

			ada := importSelfBundle(t, db, user.ID, nil, true)

			assert.Equal(t, ada, selfInitPointer(t, db, user.ID))
			assert.True(t, selfInitFlag(t, db, user.ID))
			assert.False(t, selfInitFlag(t, db, other.ID))
			ensureFresh(t, db, user.ID)
			assert.EqualValues(t, 3, selfInitContacts(t, db, user.ID), "the bundle's three contacts only")

			require.NoError(t, ApplySelfContact(db, user.ID, ""))
			ensureFresh(t, db, user.ID)
			assert.Empty(t, selfInitPointer(t, db, user.ID))
			assert.EqualValues(t, 3, selfInitContacts(t, db, user.ID))
		})
	}
}

// An import that marks nobody leaves the user's choice as it was.
func TestSelfContactInitialized_ImportWithoutSelfContactChangesNothing(t *testing.T) {
	skipSelf := func(uid string) map[string]SourceContactAction {
		return map[string]SourceContactAction{"contact/" + uid: {Action: SourceActionSkip}}
	}
	for name, tc := range map[string]struct {
		actions  func(string) map[string]SourceContactAction
		keepSelf bool
		imported int64
	}{
		"bundle names none":    {nil, false, 3},
		"self row is unticked": {skipSelf, true, 2},
	} {
		t.Run(name, func(t *testing.T) {
			db, cleared := selfApplyFixture(t)
			legacy := bundleTestUser(t, db, "legacy")
			require.NoError(t, ApplySelfContact(db, cleared.ID, ""))

			importSelfBundle(t, db, cleared.ID, tc.actions, tc.keepSelf)
			ensureFresh(t, db, cleared.ID)
			assert.Empty(t, selfInitPointer(t, db, cleared.ID))
			assert.Equal(t, tc.imported, selfInitContacts(t, db, cleared.ID))

			importSelfBundle(t, db, legacy.ID, tc.actions, tc.keepSelf)
			assert.False(t, selfInitFlag(t, db, legacy.ID))
			ensureFresh(t, db, legacy.ID)
			assert.NotEmpty(t, selfInitPointer(t, db, legacy.ID), "still owed its one automatic contact")
			assert.Equal(t, tc.imported+1, selfInitContacts(t, db, legacy.ID))
		})
	}
}

// TC7, the OIDC path.
func TestSelfContactInitialized_OIDCAccount(t *testing.T) {
	db := setupUserDB(t)
	claims := &OIDCClaims{Subject: "sub-1", Provider: "https://idp.example.com", Email: "ada@example.com", EmailVerified: true}
	cfg := &config.Config{OIDC: config.OIDCConfig{AllowAutoProvision: true}}
	user, err := FindOrProvisionUser(db, claims, cfg)
	require.NoError(t, err)

	assert.NotEmpty(t, selfInitPointer(t, db, user.ID))
	assert.EqualValues(t, 1, selfInitContacts(t, db, user.ID))
	assert.True(t, selfInitFlag(t, db, user.ID))

	// Signing in again after a clear does not bring one back.
	require.NoError(t, ApplySelfContact(db, user.ID, ""))
	again, err := FindOrProvisionUser(db, claims, cfg)
	require.NoError(t, err)
	require.Equal(t, user.ID, again.ID)
	ensureFresh(t, db, user.ID)
	assert.Empty(t, selfInitPointer(t, db, user.ID))
	assert.EqualValues(t, 1, selfInitContacts(t, db, user.ID))
}
