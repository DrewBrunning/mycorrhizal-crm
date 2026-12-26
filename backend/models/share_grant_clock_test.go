package models

import (
	"testing"
	"time"

	"mycorrhizal/internal/dbtest"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4074: markShareGrantReconfirm has no request context, so it uses the
// process-level share-grant clock wired to services.Now by the server. Pin it
// to a fake instant and assert the stored updated_at comes from it, not from
// raw time.Now().

func TestMarkShareGrantReconfirm_UsesInstalledClock(t *testing.T) {
	db := dbtest.New(t)
	owner := User{Username: "grant-clock-owner", Email: "grant-clock-owner@example.com", Password: "x"}
	recipient := User{Username: "grant-clock-rcpt", Email: "grant-clock-rcpt@example.com", Password: "x"}
	require.NoError(t, db.Create(&owner).Error)
	require.NoError(t, db.Create(&recipient).Error)

	grant := ShareGrant{
		FromUserID: owner.ID, ToUserID: recipient.ID,
		EntityType: ShareGrantEntityContact, EntityID: "uid-clock",
		Sections: []string{SectionAddresses}, Status: ShareGrantStatusActive,
	}
	require.NoError(t, db.Create(&grant).Error)

	t0 := time.Date(2031, 2, 3, 4, 5, 6, 0, time.UTC)
	restore := InstallShareGrantClock(func() time.Time { return t0 })
	defer restore()

	require.NoError(t, markShareGrantReconfirm(db, owner.ID, "uid-clock", SectionAddresses))

	var stored ShareGrant
	require.NoError(t, db.First(&stored, "id = ?", grant.ID).Error)
	assert.Equal(t, []string{SectionAddresses}, stored.ReconfirmSections)
	assert.True(t, stored.UpdatedAt.Equal(t0), "updated_at = %v, want installed clock %v", stored.UpdatedAt, t0)
	assert.EqualValues(t, 2, stored.Revision)
}

func TestInstallShareGrantClock_RestoresPreviousAndAcceptsNil(t *testing.T) {
	t0 := time.Date(2031, 2, 3, 4, 5, 6, 0, time.UTC)
	t1 := time.Date(2032, 7, 8, 9, 10, 11, 0, time.UTC)

	restoreOuter := InstallShareGrantClock(func() time.Time { return t0 })
	defer restoreOuter()
	restoreInner := InstallShareGrantClock(func() time.Time { return t1 })

	assert.True(t, shareGrantClockNow().Equal(t1))
	restoreInner()
	assert.True(t, shareGrantClockNow().Equal(t0), "inner restore must put the previous clock back")

	restoreNil := InstallShareGrantClock(nil)
	defer restoreNil()
	before := time.Now().Add(-time.Second)
	got := shareGrantClockNow()
	after := time.Now().Add(time.Second)
	assert.False(t, got.Before(before) || got.After(after), "nil install must fall back to the wall clock, got %v", got)
}
