package services

import (
	"testing"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// #3836: the one-shot backfill that re-derives contacts.sort_name for rows
// written before the key folded diacritics.

func TestFoldContactSortNames_RebuildsLegacyKeysAndOrdersAccentedNames(t *testing.T) {
	db := newSearchDB(t)
	user := newUnicodeUser(t, db, "sortfold")

	names := []string{"Zed", "Ågren", "Adams", "Östberg", "Nilsson"}
	ids := map[string]uint{}
	for _, ln := range names {
		c := models.Contact{UserID: user.ID, Firstname: "X", Lastname: ln}
		require.NoError(t, db.Create(&c).Error)
		ids[ln] = c.ID
		// Reproduce the pre-fold stored key: plain unicode lowercase.
		require.NoError(t, db.Exec(`UPDATE contacts SET sort_name = ? WHERE id = ?`,
			map[string]string{"Zed": "zed", "Ågren": "ågren", "Adams": "adams", "Östberg": "östberg", "Nilsson": "nilsson"}[ln],
			c.ID).Error)
	}
	// A soft-deleted row is someone's undo button: it must be rebuilt too.
	require.NoError(t, db.Delete(&models.Contact{}, ids["Ågren"]).Error)

	stats, err := FoldContactSortNames(db)
	require.NoError(t, err)
	assert.False(t, stats.AlreadyDone)
	assert.Equal(t, int64(5), stats.ContactsScanned)
	assert.Equal(t, int64(2), stats.ContactsUpdated, "only the two accented keys were stale")

	var order []string
	require.NoError(t, db.Raw(
		`SELECT lastname FROM contacts WHERE user_id = ? ORDER BY sort_name, id`, user.ID).Scan(&order).Error)
	assert.Equal(t, []string{"Adams", "Ågren", "Nilsson", "Östberg", "Zed"}, order)

	// Data preserved: displayed names are untouched, row count unchanged.
	var agren models.Contact
	require.NoError(t, db.Unscoped().First(&agren, ids["Ågren"]).Error)
	assert.Equal(t, "Ågren", agren.Lastname)
	assert.Equal(t, "agren", agren.SortName)
	assert.Equal(t, int64(5), countContacts(t, db))

	// INV-A5 parity: the derived-column rebuild finds nothing left to fix.
	rb, err := RebuildDerivedContactColumns(t.Context(), db)
	require.NoError(t, err)
	assert.Equal(t, int64(0), rb.ContactsUpdated)
}

func TestFoldContactSortNames_IsLedgeredAndIdempotent(t *testing.T) {
	db := newSearchDB(t)
	user := newUnicodeUser(t, db, "sortfold2")
	c := models.Contact{UserID: user.ID, Firstname: "X", Lastname: "Ågren"}
	require.NoError(t, db.Create(&c).Error)
	require.NoError(t, db.Exec(`UPDATE contacts SET sort_name = 'ågren' WHERE id = ?`, c.ID).Error)

	first, err := FoldContactSortNames(db)
	require.NoError(t, err)
	assert.Equal(t, int64(1), first.ContactsUpdated)

	second, err := FoldContactSortNames(db)
	require.NoError(t, err)
	assert.True(t, second.AlreadyDone, "completed ledger row short-circuits later boots")
	assert.Equal(t, int64(0), second.ContactsScanned)

	// Nil db is a no-op, matching the other startup backfills.
	nilStats, err := FoldContactSortNames(nil)
	require.NoError(t, err)
	assert.Equal(t, int64(0), nilStats.ContactsScanned)
}

func TestFoldContactSortNames_PagesAcrossBoundary(t *testing.T) {
	db := newSearchDB(t)
	user := newUnicodeUser(t, db, "sortfold3")
	n := sortNameFoldPageSize + 5
	for i := 0; i < n; i++ {
		require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "X", Lastname: "Élan"}).Error)
	}
	require.NoError(t, db.Exec(`UPDATE contacts SET sort_name = 'élan'`).Error)

	stats, err := FoldContactSortNames(db)
	require.NoError(t, err)
	assert.Equal(t, int64(n), stats.ContactsScanned)
	assert.Equal(t, int64(n), stats.ContactsUpdated)
}

func TestFoldContactSortNames_ErrorPaths(t *testing.T) {
	t.Run("ledger table missing", func(t *testing.T) {
		db := newSearchDB(t)
		dbtest.HideTable(t, db, "data_backfills")
		_, err := FoldContactSortNames(db)
		require.ErrorContains(t, err, "read ledger")
	})
	t.Run("contacts table missing", func(t *testing.T) {
		db := newSearchDB(t)
		dbtest.HideTable(t, db, "contacts")
		_, err := FoldContactSortNames(db)
		require.ErrorContains(t, err, "load page")
	})
	t.Run("write fails", func(t *testing.T) {
		db := newSearchDB(t)
		user := newUnicodeUser(t, db, "sortfold4")
		c := models.Contact{UserID: user.ID, Firstname: "X", Lastname: "Ågren"}
		require.NoError(t, db.Create(&c).Error)
		require.NoError(t, db.Exec(`UPDATE contacts SET sort_name = 'ågren'`).Error)
		require.NoError(t, db.Exec(`CREATE TRIGGER no_write BEFORE UPDATE ON contacts
			BEGIN SELECT RAISE(ABORT, 'read only'); END`).Error)
		_, err := FoldContactSortNames(db)
		require.ErrorContains(t, err, "write id=")
	})
	t.Run("completion cannot be recorded", func(t *testing.T) {
		db := newSearchDB(t)
		require.NoError(t, db.Exec(`CREATE TRIGGER no_ledger BEFORE INSERT ON data_backfills
			BEGIN SELECT RAISE(ABORT, 'ledger closed'); END`).Error)
		_, err := FoldContactSortNames(db)
		require.ErrorContains(t, err, "record completion")
	})
}

// Drift in columns other than sort_name is the derived-column rebuild's job,
// not this job's: it must leave those columns alone.
func TestFoldContactSortNames_IgnoresOtherDrift(t *testing.T) {
	db := newSearchDB(t)
	user := newUnicodeUser(t, db, "sortfold5")
	c := models.Contact{UserID: user.ID, Firstname: "X", Lastname: "Adams", Email: "a@example.com"}
	require.NoError(t, db.Create(&c).Error)
	require.NoError(t, db.Exec(`UPDATE contacts SET fn = 'stale' WHERE id = ?`, c.ID).Error)

	stats, err := FoldContactSortNames(db)
	require.NoError(t, err)
	assert.Equal(t, int64(0), stats.ContactsUpdated)
	var fn string
	require.NoError(t, db.Raw(`SELECT fn FROM contacts WHERE id = ?`, c.ID).Scan(&fn).Error)
	assert.Equal(t, "stale", fn)
}
