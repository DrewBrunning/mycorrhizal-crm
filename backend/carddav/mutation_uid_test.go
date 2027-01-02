package carddav

// A card with no UID takes it from the resource path (issue #4596, carddav-backend
// floor).

import (
	"context"
	"testing"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestPutAddressObject_NewContactTakesThePathUID(t *testing.T) {
	backend, db := newTestBackend(t)
	user := models.User{Username: "tester", Password: "password123!A", Email: "uid@example.com"}
	require.NoError(t, db.Create(&user).Error)
	ctx := ContextWithUser(context.Background(), user.ID, user.Username, db, backend.photoDir, "")

	_, err := backend.PutAddressObject(ctx, "/carddav/addressbooks/tester/contacts/from-path.vcf",
		mustParseVCard(t, "BEGIN:VCARD\r\nVERSION:4.0\r\nFN:No Uid\r\nEND:VCARD\r\n"), nil)
	require.NoError(t, err)

	var contact models.Contact
	require.NoError(t, db.Where("user_id = ?", user.ID).First(&contact).Error)
	assert.Equal(t, "from-path", contact.VCardUID)
}
