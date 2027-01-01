package models_test

import (
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4587: a failed read on either side of the bracket is reported, so the
// caller rolls the link type change back.
func TestLinkTypeProjectionSnapshot_ReportsLookupFailures(t *testing.T) {
	t.Run("link types", func(t *testing.T) {
		db := dbtest.New(t)
		dbtest.HideTable(t, db, "link_field_types")
		_, err := models.SnapshotLinkTypeProjection(db, 1)
		assert.Error(t, err)
	})
	t.Run("contacts after the change", func(t *testing.T) {
		db := dbtest.New(t)
		u := models.User{Username: "lt-snap", Password: "password123", Email: "lt-snap@example.com"}
		require.NoError(t, db.Create(&u).Error)
		c := models.Contact{UserID: u.ID, Firstname: "Ada"}
		require.NoError(t, db.Create(&c).Error)
		rec := models.RecordForContact(&c, "", nil)
		rec.Card.ImppAddresses = []contactmodel.OnlineService{{Service: "Signal", User: "ada"}}
		models.ApplyRecordToContact(&c, rec, "")
		require.NoError(t, db.Save(&c).Error)
		snap, err := models.SnapshotLinkTypeProjection(db, u.ID)
		require.NoError(t, err)

		dbtest.HideTable(t, db, "contacts")
		assert.Error(t, snap.BumpChanged(db))
	})
}
