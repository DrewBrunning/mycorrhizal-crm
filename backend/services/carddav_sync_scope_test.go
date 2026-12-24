package services

import (
	"fmt"
	"sort"
	"strings"
	"testing"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

type scopeFixture struct {
	db    *gorm.DB
	owner models.User
	other models.User
	a     models.Circle
	b     models.Circle
	c1    models.Contact
	c2    models.Contact
	c3    models.Contact
}

func newScopeFixture(t *testing.T) *scopeFixture {
	t.Helper()
	db := dbtest.New(t)
	owner := models.User{Username: "scope-svc-owner", Password: "password123!A", Email: "scope-svc-owner@example.com"}
	other := models.User{Username: "scope-svc-other", Password: "password123!A", Email: "scope-svc-other@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	require.NoError(t, db.Create(&other).Error)

	a := models.Circle{UserID: owner.ID, Name: "A"}
	b := models.Circle{UserID: owner.ID, Name: "B"}
	otherCircle := models.Circle{UserID: other.ID, Name: "Theirs"}
	require.NoError(t, db.Create(&a).Error)
	require.NoError(t, db.Create(&b).Error)
	require.NoError(t, db.Create(&otherCircle).Error)

	c1 := models.Contact{UserID: owner.ID, Firstname: "One"}
	c2 := models.Contact{UserID: owner.ID, Firstname: "Two"}
	c3 := models.Contact{UserID: owner.ID, Firstname: "Three"}
	require.NoError(t, db.Create(&c1).Error)
	require.NoError(t, db.Create(&c2).Error)
	require.NoError(t, db.Create(&c3).Error)

	require.NoError(t, db.Create(&models.CircleMember{CircleID: a.ID, UserID: owner.ID, MemberVCardUID: c1.VCardUID}).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: a.ID, UserID: owner.ID, MemberVCardUID: c2.VCardUID}).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: b.ID, UserID: owner.ID, MemberVCardUID: c2.VCardUID}).Error)

	return &scopeFixture{db: db, owner: owner, other: other, a: a, b: b, c1: c1, c2: c2, c3: c3}
}

func TestLoadCardDAVSyncScope_DefaultAndStored(t *testing.T) {
	f := newScopeFixture(t)

	scope, ids, err := LoadCardDAVSyncScope(f.db, f.owner.ID)
	require.NoError(t, err)
	assert.Equal(t, models.CardDAVSyncScopeModeAll, scope.Mode)
	assert.NotNil(t, ids)
	assert.Empty(t, ids)

	_, err = ReplaceCardDAVSyncScope(f.db, f.owner.ID, CardDAVSyncScopeSelection{
		Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.a.ID}, DefaultCircleID: &f.a.ID,
	})
	require.NoError(t, err)

	scope, ids, err = LoadCardDAVSyncScope(f.db, f.owner.ID)
	require.NoError(t, err)
	assert.Equal(t, models.CardDAVSyncScopeModeInclude, scope.Mode)
	require.NotNil(t, scope.DefaultCircleID)
	assert.Equal(t, f.a.ID, *scope.DefaultCircleID)
	assert.Equal(t, []string{f.a.ID}, ids)
}

func TestLoadCardDAVSyncScope_Errors(t *testing.T) {
	f := newScopeFixture(t)

	dbtest.HideTable(t, f.db, "carddav_sync_scopes")
	_, _, err := LoadCardDAVSyncScope(f.db, f.owner.ID)
	require.Error(t, err)
}

func TestLoadCardDAVSyncScope_CircleListError(t *testing.T) {
	f := newScopeFixture(t)
	_, err := ReplaceCardDAVSyncScope(f.db, f.owner.ID, CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeAll})
	require.NoError(t, err)
	dbtest.HideTable(t, f.db, "carddav_sync_scope_circles")

	_, _, err = LoadCardDAVSyncScope(f.db, f.owner.ID)
	require.Error(t, err)
}

func TestCardDAVSyncScopeSelectionFrom_CopiesIDs(t *testing.T) {
	ids := []string{"b", "a"}
	sel := CardDAVSyncScopeSelectionFrom(models.CardDAVSyncScope{Mode: models.CardDAVSyncScopeModeExclude}, ids)
	assert.Equal(t, models.CardDAVSyncScopeModeExclude, sel.Mode)
	assert.Equal(t, []string{"b", "a"}, sel.CircleIDs)
	ids[0] = "changed"
	assert.Equal(t, []string{"b", "a"}, sel.CircleIDs, "selection must not alias the caller's slice")
}

func TestValidateCardDAVSyncScope_AllModes(t *testing.T) {
	f := newScopeFixture(t)

	sel, appErr := ValidateCardDAVSyncScope(f.db, f.owner.ID, models.CardDAVSyncScopeInput{Mode: models.CardDAVSyncScopeModeAll})
	require.Nil(t, appErr)
	assert.Equal(t, models.CardDAVSyncScopeModeAll, sel.Mode)
	assert.Empty(t, sel.CircleIDs)

	sel, appErr = ValidateCardDAVSyncScope(f.db, f.owner.ID, models.CardDAVSyncScopeInput{
		Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.b.ID, f.a.ID, f.a.ID}, DefaultCircleID: &f.a.ID,
	})
	require.Nil(t, appErr)
	wantIDs := []string{f.a.ID, f.b.ID}
	sort.Strings(wantIDs)
	assert.Equal(t, wantIDs, sel.CircleIDs, "ids are deduplicated and sorted")

	sel, appErr = ValidateCardDAVSyncScope(f.db, f.owner.ID, models.CardDAVSyncScopeInput{
		Mode: models.CardDAVSyncScopeModeExclude, CircleIDs: []string{f.b.ID}, DefaultCircleID: &f.a.ID,
	})
	require.Nil(t, appErr)
	assert.Equal(t, f.a.ID, *sel.DefaultCircleID)

	sel, appErr = ValidateCardDAVSyncScope(f.db, f.owner.ID, models.CardDAVSyncScopeInput{
		Mode: models.CardDAVSyncScopeModeExclude, CircleIDs: []string{f.b.ID},
	})
	require.Nil(t, appErr)
	assert.Nil(t, sel.DefaultCircleID)
}

func TestValidateCardDAVSyncScope_Rejections(t *testing.T) {
	f := newScopeFixture(t)
	otherCircle := models.Circle{UserID: f.other.ID, Name: "Other"}
	require.NoError(t, f.db.Create(&otherCircle).Error)
	missing := "00000000-0000-4000-8000-000000000000"

	cases := map[string]models.CardDAVSyncScopeInput{
		"all with circles":         {Mode: "all", CircleIDs: []string{f.a.ID}},
		"all with default":         {Mode: "all", DefaultCircleID: &f.a.ID},
		"include empty":            {Mode: "include"},
		"include no default":       {Mode: "include", CircleIDs: []string{f.a.ID}},
		"include default not in":   {Mode: "include", CircleIDs: []string{f.a.ID}, DefaultCircleID: &f.b.ID},
		"exclude empty":            {Mode: "exclude"},
		"exclude default excluded": {Mode: "exclude", CircleIDs: []string{f.a.ID}, DefaultCircleID: &f.a.ID},
		"unknown mode":             {Mode: "some"},
		"unknown circle":           {Mode: "include", CircleIDs: []string{missing}, DefaultCircleID: &missing},
		"other user's circle":      {Mode: "include", CircleIDs: []string{otherCircle.ID}, DefaultCircleID: &otherCircle.ID},
	}
	for name, input := range cases {
		t.Run(name, func(t *testing.T) {
			_, appErr := ValidateCardDAVSyncScope(f.db, f.owner.ID, input)
			require.NotNil(t, appErr)
			assert.Equal(t, string(apperrors.ReasonIntegrationRequestInvalid), appErr.ReasonCode)
		})
	}
}

func TestValidateCardDAVSyncScope_DatabaseError(t *testing.T) {
	f := newScopeFixture(t)
	dbtest.HideTable(t, f.db, "circles")

	_, appErr := ValidateCardDAVSyncScope(f.db, f.owner.ID, models.CardDAVSyncScopeInput{
		Mode: "include", CircleIDs: []string{f.a.ID}, DefaultCircleID: &f.a.ID,
	})
	require.NotNil(t, appErr)
	assert.Equal(t, string(apperrors.ReasonCommonDatabaseError), appErr.ReasonCode)
}

func TestReplaceCardDAVSyncScope_ReplacesAndPreservesCreatedAt(t *testing.T) {
	f := newScopeFixture(t)
	first, err := ReplaceCardDAVSyncScope(f.db, f.owner.ID, CardDAVSyncScopeSelection{
		Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.a.ID, f.b.ID}, DefaultCircleID: &f.a.ID,
	})
	require.NoError(t, err)
	require.False(t, first.CreatedAt.IsZero())

	second, err := ReplaceCardDAVSyncScope(f.db, f.owner.ID, CardDAVSyncScopeSelection{
		Mode: models.CardDAVSyncScopeModeExclude, CircleIDs: []string{f.b.ID},
	})
	require.NoError(t, err)
	assert.Equal(t, first.CreatedAt, second.CreatedAt)
	assert.Equal(t, models.CardDAVSyncScopeModeExclude, second.Mode)
	assert.Nil(t, second.DefaultCircleID)

	var rows []models.CardDAVSyncScopeCircle
	require.NoError(t, f.db.Where("user_id = ?", f.owner.ID).Find(&rows).Error)
	require.Len(t, rows, 1)
	assert.Equal(t, f.b.ID, rows[0].CircleID)
}

func TestReplaceCardDAVSyncScope_Errors(t *testing.T) {
	f := newScopeFixture(t)
	dbtest.HideTable(t, f.db, "carddav_sync_scope_circles")

	_, err := ReplaceCardDAVSyncScope(f.db, f.owner.ID, CardDAVSyncScopeSelection{
		Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.a.ID}, DefaultCircleID: &f.a.ID,
	})
	require.Error(t, err)
}

func TestReplaceCardDAVSyncScope_CircleInsertError(t *testing.T) {
	f := newScopeFixture(t)
	_, err := ReplaceCardDAVSyncScope(f.db, f.owner.ID, CardDAVSyncScopeSelection{
		Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{"00000000-0000-4000-8000-000000000000"},
	})
	require.Error(t, err)

	var count int64
	require.NoError(t, f.db.Model(&models.CardDAVSyncScope{}).Where("user_id = ?", f.owner.ID).Count(&count).Error)
	assert.Zero(t, count, "the transaction rolls back with the failed join row")
}

func TestCardDAVSyncScopeCounts_AllModes(t *testing.T) {
	f := newScopeFixture(t)

	in, total, err := CardDAVSyncScopeCounts(f.db, f.owner.ID, CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeAll})
	require.NoError(t, err)
	assert.Equal(t, 3, in)
	assert.Equal(t, 3, total)

	in, total, err = CardDAVSyncScopeCounts(f.db, f.owner.ID, CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.a.ID}})
	require.NoError(t, err)
	assert.Equal(t, 2, in)
	assert.Equal(t, 3, total)

	in, total, err = CardDAVSyncScopeCounts(f.db, f.owner.ID, CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeInclude})
	require.NoError(t, err)
	assert.Equal(t, 0, in)
	assert.Equal(t, 3, total)

	in, total, err = CardDAVSyncScopeCounts(f.db, f.owner.ID, CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeExclude, CircleIDs: []string{f.b.ID}})
	require.NoError(t, err)
	assert.Equal(t, 2, in)
	assert.Equal(t, 3, total)

	in, total, err = CardDAVSyncScopeCounts(f.db, f.owner.ID, CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeExclude})
	require.NoError(t, err)
	assert.Equal(t, 3, in)
	assert.Equal(t, 3, total)
}

func TestCardDAVSyncScopeCounts_Errors(t *testing.T) {
	f := newScopeFixture(t)
	dbtest.HideTable(t, f.db, "contacts")

	_, _, err := CardDAVSyncScopeCounts(f.db, f.owner.ID, CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeAll})
	require.Error(t, err)
}

func TestCardDAVSyncScopeCounts_IncludeAndExcludeQueryErrors(t *testing.T) {
	f := newScopeFixture(t)
	dbtest.HideTable(t, f.db, "circle_members")

	_, _, err := CardDAVSyncScopeCounts(f.db, f.owner.ID, CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.a.ID}})
	require.Error(t, err)

	_, _, err = CardDAVSyncScopeCounts(f.db, f.owner.ID, CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeExclude, CircleIDs: []string{f.a.ID}})
	require.Error(t, err)
}

func TestCardDAVSyncScopeWarnings(t *testing.T) {
	assert.Empty(t, CardDAVSyncScopeWarnings(CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeAll}))
	assert.Len(t, CardDAVSyncScopeWarnings(CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeInclude}), 1)
	assert.Equal(t, models.CardDAVSyncScopeWarningEmpty, CardDAVSyncScopeWarnings(CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeInclude})[0].Code)

	w := CardDAVSyncScopeWarnings(CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{"c"}})
	require.Len(t, w, 1)
	assert.Equal(t, models.CardDAVSyncScopeWarningDefaultMissing, w[0].Code)

	w = CardDAVSyncScopeWarnings(CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeExclude, CircleIDs: []string{"c"}})
	assert.Empty(t, w)
	assert.Empty(t, CardDAVSyncScopeWarnings(CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeExclude, CircleIDs: []string{"c"}, DefaultCircleID: ptr("d")}))
	w = CardDAVSyncScopeWarnings(CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeExclude})
	require.Len(t, w, 1)
	assert.Equal(t, models.CardDAVSyncScopeWarningExclusionEmpty, w[0].Code)
}

func TestApplyCardDAVSyncScope_AllModes(t *testing.T) {
	f := newScopeFixture(t)

	count := func() int64 {
		var n int64
		require.NoError(t, ApplyCardDAVSyncScope(f.db.Model(&models.Contact{}).Where("user_id = ?", f.owner.ID)).Count(&n).Error)
		return n
	}

	assert.EqualValues(t, 3, count())

	_, err := ReplaceCardDAVSyncScope(f.db, f.owner.ID, CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.a.ID}, DefaultCircleID: &f.a.ID})
	require.NoError(t, err)
	assert.EqualValues(t, 2, count())

	_, err = ReplaceCardDAVSyncScope(f.db, f.owner.ID, CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeExclude, CircleIDs: []string{f.b.ID}})
	require.NoError(t, err)
	assert.EqualValues(t, 2, count())
}

func TestContactInCardDAVSyncScope(t *testing.T) {
	f := newScopeFixture(t)
	_, err := ReplaceCardDAVSyncScope(f.db, f.owner.ID, CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.a.ID}, DefaultCircleID: &f.a.ID})
	require.NoError(t, err)

	in, err := ContactInCardDAVSyncScope(f.db, f.owner.ID, f.c1)
	require.NoError(t, err)
	assert.True(t, in)

	in, err = ContactInCardDAVSyncScope(f.db, f.owner.ID, f.c3)
	require.NoError(t, err)
	assert.False(t, in)

	dbtest.HideTable(t, f.db, "contacts")
	_, err = ContactInCardDAVSyncScope(f.db, f.owner.ID, f.c1)
	require.Error(t, err)
}

// Issue #2315 item 3: the settings preview count and the CardDAV listing must
// share one scope predicate, so "N contacts will sync" can never disagree with
// what CardDAV serves.
func TestCardDAVSyncScopeCounts_MatchesCardDAVListing(t *testing.T) {
	listing := func(f *scopeFixture) int {
		var n int64
		require.NoError(t, ApplyCardDAVSyncScope(f.db.Model(&models.Contact{}).Where("user_id = ?", f.owner.ID)).Count(&n).Error)
		return int(n)
	}
	selections := func(f *scopeFixture) map[string]CardDAVSyncScopeSelection {
		return map[string]CardDAVSyncScopeSelection{
			"all":                 {Mode: models.CardDAVSyncScopeModeAll},
			"include":             {Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.a.ID}, DefaultCircleID: &f.a.ID},
			"include two circles": {Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.a.ID, f.b.ID}, DefaultCircleID: &f.a.ID},
			"exclude":             {Mode: models.CardDAVSyncScopeModeExclude, CircleIDs: []string{f.b.ID}},
			"exclude two circles": {Mode: models.CardDAVSyncScopeModeExclude, CircleIDs: []string{f.a.ID, f.b.ID}},
		}
	}

	f := newScopeFixture(t)
	for name, sel := range selections(f) {
		t.Run(name, func(t *testing.T) {
			_, err := ReplaceCardDAVSyncScope(f.db, f.owner.ID, sel)
			require.NoError(t, err)
			in, total, err := CardDAVSyncScopeCounts(f.db, f.owner.ID, sel)
			require.NoError(t, err)
			assert.Equal(t, 3, total)
			assert.Equal(t, listing(f), in, "preview must equal the CardDAV listing")
		})
	}

	// The read path re-joins circles on user_id (backend trap #5), so a scope
	// row that names another user's circle never matches. The preview must
	// apply the same rule.
	t.Run("foreign circle in the selection", func(t *testing.T) {
		f := newScopeFixture(t)
		var foreign models.Circle
		require.NoError(t, f.db.Where("user_id = ?", f.other.ID).First(&foreign).Error)
		require.NoError(t, f.db.Create(&models.CircleMember{CircleID: foreign.ID, UserID: f.owner.ID, MemberVCardUID: f.c3.VCardUID}).Error)
		for _, mode := range []string{models.CardDAVSyncScopeModeInclude, models.CardDAVSyncScopeModeExclude} {
			sel := CardDAVSyncScopeSelection{Mode: mode, CircleIDs: []string{foreign.ID}}
			// Bypass validation: this is the corrupt row a future write path could leave.
			require.NoError(t, f.db.Exec("DELETE FROM carddav_sync_scope_circles WHERE user_id = ?", f.owner.ID).Error)
			require.NoError(t, f.db.Exec("DELETE FROM carddav_sync_scopes WHERE user_id = ?", f.owner.ID).Error)
			require.NoError(t, f.db.Create(&models.CardDAVSyncScope{UserID: f.owner.ID, Mode: mode}).Error)
			require.NoError(t, f.db.Create(&models.CardDAVSyncScopeCircle{UserID: f.owner.ID, CircleID: foreign.ID}).Error)
			in, _, err := CardDAVSyncScopeCounts(f.db, f.owner.ID, sel)
			require.NoError(t, err)
			assert.Equal(t, listing(f), in, "mode %s", mode)
		}
	})
}

// TC2: contacts present in both circles are not removed.
func TestCardDAVSyncScopeRemovedCount_SharedContacts(t *testing.T) {
	db := dbtest.New(t)
	owner := models.User{Username: "removed-shared", Password: "password123!A", Email: "removed-shared@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	family := models.Circle{UserID: owner.ID, Name: "Family"}
	work := models.Circle{UserID: owner.ID, Name: "Work"}
	require.NoError(t, db.Create(&family).Error)
	require.NoError(t, db.Create(&work).Error)
	for i := 0; i < 12; i++ {
		c := models.Contact{UserID: owner.ID, Firstname: fmt.Sprintf("shared-%d", i)}
		require.NoError(t, db.Create(&c).Error)
		require.NoError(t, db.Create(&models.CircleMember{CircleID: family.ID, UserID: owner.ID, MemberVCardUID: c.VCardUID}).Error)
		if i < 5 {
			require.NoError(t, db.Create(&models.CircleMember{CircleID: work.ID, UserID: owner.ID, MemberVCardUID: c.VCardUID}).Error)
		}
	}
	_, err := ReplaceCardDAVSyncScope(db, owner.ID, CardDAVSyncScopeSelection{
		Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{family.ID}, DefaultCircleID: &family.ID,
	})
	require.NoError(t, err)

	removed, err := CardDAVSyncScopeRemovedCount(db, owner.ID, CardDAVSyncScopeSelection{
		Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{work.ID}, DefaultCircleID: &work.ID,
	})
	require.NoError(t, err)
	assert.Equal(t, 7, removed)
}

// TC3: widening the scope removes nothing.
func TestCardDAVSyncScopeRemovedCount_WideningRemovesNothing(t *testing.T) {
	f := newScopeFixture(t)
	_, err := ReplaceCardDAVSyncScope(f.db, f.owner.ID, CardDAVSyncScopeSelection{
		Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.a.ID}, DefaultCircleID: &f.a.ID,
	})
	require.NoError(t, err)

	for name, proposed := range map[string]CardDAVSyncScopeSelection{
		"include two circles": {
			Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.a.ID, f.b.ID}, DefaultCircleID: &f.a.ID,
		},
		"all": {Mode: models.CardDAVSyncScopeModeAll},
	} {
		t.Run(name, func(t *testing.T) {
			removed, err := CardDAVSyncScopeRemovedCount(f.db, f.owner.ID, proposed)
			require.NoError(t, err)
			assert.Zero(t, removed)
		})
	}
}

// TC5: for every stored/proposed mode pair, removed_count equals the contacts
// the CardDAV read path serves before saving and no longer serves after.
func TestCardDAVSyncScopeRemovedCount_EveryModeTransition(t *testing.T) {
	f := newScopeFixture(t)
	selections := map[string]CardDAVSyncScopeSelection{
		"all": {Mode: models.CardDAVSyncScopeModeAll},
		"include": {
			Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.a.ID}, DefaultCircleID: &f.a.ID,
		},
		"exclude": {
			Mode: models.CardDAVSyncScopeModeExclude, CircleIDs: []string{f.a.ID},
		},
	}
	listingUIDs := func() map[string]bool {
		var uids []string
		require.NoError(t, ApplyCardDAVSyncScope(
			f.db.Model(&models.Contact{}).Where("user_id = ?", f.owner.ID),
		).Pluck("vcard_uid", &uids).Error)
		out := make(map[string]bool, len(uids))
		for _, uid := range uids {
			out[uid] = true
		}
		return out
	}

	for storedName, stored := range selections {
		for proposedName, proposed := range selections {
			t.Run(storedName+" to "+proposedName, func(t *testing.T) {
				_, err := ReplaceCardDAVSyncScope(f.db, f.owner.ID, stored)
				require.NoError(t, err)
				removed, err := CardDAVSyncScopeRemovedCount(f.db, f.owner.ID, proposed)
				require.NoError(t, err)

				before := listingUIDs()
				_, err = ReplaceCardDAVSyncScope(f.db, f.owner.ID, proposed)
				require.NoError(t, err)
				after := listingUIDs()

				expected := 0
				for uid := range before {
					if !after[uid] {
						expected++
					}
				}
				assert.Equal(t, expected, removed)
			})
		}
	}
}

// TC6: previewing the stored scope removes nothing.
func TestCardDAVSyncScopeRemovedCount_UnchangedScope(t *testing.T) {
	f := newScopeFixture(t)
	sel := CardDAVSyncScopeSelection{
		Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.a.ID}, DefaultCircleID: &f.a.ID,
	}
	_, err := ReplaceCardDAVSyncScope(f.db, f.owner.ID, sel)
	require.NoError(t, err)

	removed, err := CardDAVSyncScopeRemovedCount(f.db, f.owner.ID, sel)
	require.NoError(t, err)
	assert.Zero(t, removed)
}

// TC7: a soft-deleted contact is not counted.
func TestCardDAVSyncScopeRemovedCount_ExcludesDeletedContacts(t *testing.T) {
	f := newScopeFixture(t)
	deleted := models.Contact{UserID: f.owner.ID, Firstname: "Deleted"}
	require.NoError(t, f.db.Create(&deleted).Error)
	require.NoError(t, f.db.Create(&models.CircleMember{
		CircleID: f.a.ID, UserID: f.owner.ID, MemberVCardUID: deleted.VCardUID,
	}).Error)
	require.NoError(t, f.db.Delete(&deleted).Error)

	_, err := ReplaceCardDAVSyncScope(f.db, f.owner.ID, CardDAVSyncScopeSelection{
		Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.a.ID}, DefaultCircleID: &f.a.ID,
	})
	require.NoError(t, err)
	removed, err := CardDAVSyncScopeRemovedCount(f.db, f.owner.ID, CardDAVSyncScopeSelection{
		Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.b.ID}, DefaultCircleID: &f.b.ID,
	})
	require.NoError(t, err)
	assert.Equal(t, 1, removed, "only live c1 leaves; deleted contacts are excluded")
}

func TestCardDAVSyncScopeRemovedCount_Errors(t *testing.T) {
	f := newScopeFixture(t)
	dbtest.HideTable(t, f.db, "carddav_sync_scope_circles")

	_, err := CardDAVSyncScopeRemovedCount(f.db, f.owner.ID, CardDAVSyncScopeSelection{Mode: models.CardDAVSyncScopeModeAll})
	require.Error(t, err)
}

// The stored-scope membership subquery must look rows up by
// (circle_id, member_vcard_uid). Driven by idx_circle_members_user_id it reads
// every one of the user's memberships once per contact, which is quadratic in
// the number of contacts (PR #4012 review). The plan is checked for the SQL the
// services actually run, so no wall-clock timing is involved.
func TestCardDAVSyncScope_MembershipLookupDoesNotScanByUser(t *testing.T) {
	f := newScopeFixture(t)

	type statement struct {
		sql  string
		vars []any
	}
	var captured []statement
	require.NoError(t, f.db.Callback().Query().After("gorm:query").Register("test:capture_scope_sql", func(tx *gorm.DB) {
		if sql := tx.Statement.SQL.String(); strings.Contains(sql, "circle_members") {
			captured = append(captured, statement{sql: sql, vars: append([]any{}, tx.Statement.Vars...)})
		}
	}))

	queries := map[string]func() error{
		"listing": func() error {
			var contacts []models.Contact
			return ApplyCardDAVSyncScope(f.db.Where("user_id = ?", f.owner.ID)).Find(&contacts).Error
		},
		"single contact": func() error {
			_, err := ContactInCardDAVSyncScope(f.db, f.owner.ID, f.c1)
			return err
		},
		"preview counts": func() error {
			_, _, err := CardDAVSyncScopeCounts(f.db, f.owner.ID, CardDAVSyncScopeSelection{
				Mode: models.CardDAVSyncScopeModeInclude, CircleIDs: []string{f.b.ID},
			})
			return err
		},
		"removed count": func() error {
			_, err := CardDAVSyncScopeRemovedCount(f.db, f.owner.ID, CardDAVSyncScopeSelection{
				Mode: models.CardDAVSyncScopeModeExclude, CircleIDs: []string{f.b.ID},
			})
			return err
		},
	}

	for name, run := range queries {
		t.Run(name, func(t *testing.T) {
			captured = nil
			require.NoError(t, run())
			require.Len(t, captured, 1)

			var plan []struct {
				Detail string `gorm:"column:detail"`
			}
			require.NoError(t, f.db.Raw("EXPLAIN QUERY PLAN "+captured[0].sql, captured[0].vars...).Scan(&plan).Error)
			var details []string
			for _, row := range plan {
				details = append(details, row.Detail)
			}
			joined := strings.Join(details, "\n")
			require.Contains(t, joined, "SEARCH cm ", "the membership lookup is in the plan")
			assert.NotContains(t, joined, "idx_circle_members_user_id")
		})
	}
}

// Every mode returns exactly these contacts, both from the CardDAV listing and
// from the single-contact check. Rows naming the owner's contact from another
// user's side (their membership, or their circle) never count.
func TestCardDAVSyncScope_ModeResults(t *testing.T) {
	f := newScopeFixture(t)
	var theirs models.Circle
	require.NoError(t, f.db.Where("user_id = ?", f.other.ID).First(&theirs).Error)
	require.NoError(t, f.db.Create(&models.CircleMember{CircleID: theirs.ID, UserID: f.other.ID, MemberVCardUID: f.c3.VCardUID}).Error)
	require.NoError(t, f.db.Create(&models.CircleMember{CircleID: f.a.ID, UserID: f.other.ID, MemberVCardUID: f.c3.VCardUID}).Error)

	cases := []struct {
		name    string
		mode    string
		circles []string
		want    []uint
	}{
		{"all", models.CardDAVSyncScopeModeAll, nil, []uint{f.c1.ID, f.c2.ID, f.c3.ID}},
		{"include A", models.CardDAVSyncScopeModeInclude, []string{f.a.ID}, []uint{f.c1.ID, f.c2.ID}},
		{"include B", models.CardDAVSyncScopeModeInclude, []string{f.b.ID}, []uint{f.c2.ID}},
		{"include A and B", models.CardDAVSyncScopeModeInclude, []string{f.a.ID, f.b.ID}, []uint{f.c1.ID, f.c2.ID}},
		{"exclude A", models.CardDAVSyncScopeModeExclude, []string{f.a.ID}, []uint{f.c3.ID}},
		{"exclude B", models.CardDAVSyncScopeModeExclude, []string{f.b.ID}, []uint{f.c1.ID, f.c3.ID}},
		{"exclude A and B", models.CardDAVSyncScopeModeExclude, []string{f.a.ID, f.b.ID}, []uint{f.c3.ID}},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			_, err := ReplaceCardDAVSyncScope(f.db, f.owner.ID, CardDAVSyncScopeSelection{Mode: tc.mode, CircleIDs: tc.circles})
			require.NoError(t, err)

			var listed []uint
			require.NoError(t, ApplyCardDAVSyncScope(f.db.Model(&models.Contact{}).Where("user_id = ?", f.owner.ID)).
				Order("id").Pluck("id", &listed).Error)
			assert.Equal(t, tc.want, listed)

			var single []uint
			for _, c := range []models.Contact{f.c1, f.c2, f.c3} {
				in, err := ContactInCardDAVSyncScope(f.db, f.owner.ID, c)
				require.NoError(t, err)
				if in {
					single = append(single, c.ID)
				}
			}
			assert.Equal(t, tc.want, single)
		})
	}
}
