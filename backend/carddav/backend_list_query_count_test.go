package carddav

import (
	"context"
	"fmt"
	"path/filepath"
	"testing"

	"mycorrhizal/database"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	webdavcarddav "github.com/emersion/go-webdav/carddav"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// TestListAddressObjects_QueryCountIsBounded pins issue #3309: listing an
// address book must not issue a fresh projection query per contact. The
// per-contact path runs five projection queries for each card; the batched
// path loads them once for the whole chunk, so doubling the contact count
// inside one chunk must not change the statement count.
func TestListAddressObjects_QueryCountIsBounded(t *testing.T) {
	const firstBatch = 12

	dbPath := filepath.Join(t.TempDir(), "carddav-list-count.db")
	db := dbtest.NewAt(t, dbPath)
	user := models.User{Username: "dav-count", Password: "password123!A", Email: "dav-count@example.com"}
	require.NoError(t, db.Create(&user).Error)

	seed := func(start, n int) {
		contacts := make([]models.Contact, 0, n)
		for i := start; i < start+n; i++ {
			contacts = append(contacts, models.Contact{
				UserID: user.ID, Firstname: fmt.Sprintf("Person%d", i), Lastname: "Example",
			})
		}
		require.NoError(t, db.CreateInBatches(contacts, 100).Error)
	}
	seed(0, firstBatch)

	photoDir := t.TempDir()
	counter := database.NewQueryCounter()
	countDB := db.Session(&gorm.Session{Logger: counter, NewDB: true})
	backend := NewBackend(countDB, photoDir)
	ctx := ContextWithUser(context.Background(), user.ID, "dav-count", countDB, photoDir, "")
	const addressBook = "/carddav/addressbooks/dav-count/contacts/"

	run := func() int64 {
		t.Helper()
		counter.Reset()
		_, err := backend.ListAddressObjects(ctx, addressBook, &webdavcarddav.AddressDataRequest{AllProp: true})
		require.NoError(t, err)
		return counter.Count()
	}

	first := run()

	// Grow the address book well past the first size, still inside one
	// projection chunk (400), and re-run the same listing.
	seed(firstBatch, firstBatch*3)
	second := run()

	t.Logf("listing %d contacts issued %d queries; %d contacts issued %d", firstBatch, first, firstBatch*4, second)
	assert.Equal(t, first, second, "the listing must not issue one projection query per contact")
	assert.Less(t, second, int64(firstBatch*4), "the batched listing must be cheaper than one query per contact")
}
