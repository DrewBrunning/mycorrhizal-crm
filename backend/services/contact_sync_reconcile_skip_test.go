package services

import (
	"testing"

	"github.com/emersion/go-vcard"
	"github.com/emersion/go-webdav/carddav"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"

	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"
)

// The sync-reconcile mutation scope (issue #3669) needs these reconcile arms
// exercised: a remote card that cannot be re-encoded is skipped and counted,
// not fatal, and a deleted href whose contact was already hard-removed
// only drops the stale link.

func TestReconcileContactSyncSkipsCardsItCannotEncode(t *testing.T) {
	db := setupContactSyncTestDB(t)
	logtest.AllowWarnings(t, "the skipped card is logged: Failed to re-encode synced vCard")
	cfg := contactSyncTestConfig()
	user := createContactSyncTestUser(t, db)
	sub := newContactTestSubscription(t, db, cfg, user.ID, "https://example.com/addressbooks/test/", "", "")

	// No VERSION property: go-vcard's encoder refuses the card.
	noVersion := carddav.AddressObject{Path: "/addressbooks/test/noversion.vcf", ETag: `"e1"`,
		Card: vcard.Card{vcard.FieldFormattedName: {{Value: "No Version"}}}}
	good := carddav.AddressObject{Path: "/addressbooks/test/ok.vcf", ETag: `"e2"`,
		Card: testCard(t, "ok-uid", "Okay", "Person", "ok@example.com")}

	stats, err := reconcileContactSync(db, sub, []carddav.AddressObject{noVersion, good}, nil, false, "")
	require.NoError(t, err, "one unencodable card must not abort the batch")
	assert.Equal(t, ContactSyncStats{Created: 1, Skipped: 1}, stats)
}

func TestReconcileContactSyncDeletedHrefWithHardRemovedContactDropsLink(t *testing.T) {
	db := setupContactSyncTestDB(t)
	cfg := contactSyncTestConfig()
	user := createContactSyncTestUser(t, db)
	sub := newContactTestSubscription(t, db, cfg, user.ID, "https://example.com/addressbooks/test/", "", "")

	href := "/addressbooks/test/gone.vcf"
	obj := carddav.AddressObject{Path: href, ETag: `"e1"`, Card: testCard(t, "gone-uid", "Gone", "Soon", "gone@example.com")}
	_, err := reconcileContactSync(db, sub, []carddav.AddressObject{obj}, nil, false, "")
	require.NoError(t, err)

	var link models.ContactSyncLink
	require.NoError(t, db.Where("subscription_id = ? AND href = ?", sub.ID, href).First(&link).Error)
	// An admin tool hard-removed the contact, leaving the link behind.
	require.NoError(t, db.Unscoped().Delete(&models.Contact{}, link.ContactID).Error)

	stats, err := reconcileContactSync(db, sub, nil, []string{href}, false, "")
	require.NoError(t, err)
	assert.Equal(t, ContactSyncStats{}, stats, "nothing to archive: the contact is already gone")
	var remaining int64
	require.NoError(t, db.Model(&models.ContactSyncLink{}).Where("subscription_id = ? AND href = ?", sub.ID, href).Count(&remaining).Error)
	assert.Zero(t, remaining, "the stale link must be dropped")
}
