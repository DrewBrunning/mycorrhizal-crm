package carddav

import (
	"bytes"
	"context"
	"strings"
	"testing"

	"mycorrhizal/models"

	"github.com/emersion/go-vcard"
	webdavcarddav "github.com/emersion/go-webdav/carddav"
	"github.com/stretchr/testify/require"
)

// Issue #3439: a yearless birthday must survive a vCard 3.0 GET -> PUT loop
// with iOS, which reads --MM-DD as year 2 and writes 0002-01-24 back.
func TestCardDAV_YearlessBirthdayRoundTripsThroughAppleForm(t *testing.T) {
	backend, db := newTestBackend(t)
	ctx := ContextWithUser(context.Background(), 1, "tester", db, backend.photoDir, "text/vcard;version=3.0")
	const uid = "yearless-bday"
	path := "/carddav/addressbooks/tester/contacts/" + uid + ".vcf"

	// iOS creates the card in Apple's yearless form.
	put := "BEGIN:VCARD\r\nVERSION:3.0\r\nUID:" + uid + "\r\nFN:Ada Lovelace\r\nN:Lovelace;Ada;;;\r\n" +
		"BDAY;X-APPLE-OMIT-YEAR=1604:1604-11-24\r\nEND:VCARD\r\n"
	_, err := backend.PutAddressObject(ctx, path, mustParseVCard(t, put), nil)
	require.NoError(t, err)

	var stored models.Contact
	require.NoError(t, db.Where("vcard_uid = ?", uid).First(&stored).Error)
	require.Len(t, stored.Card.Anniversaries, 1)
	p := stored.Card.Anniversaries[0].Date.Partial
	require.NotNil(t, p)
	require.Nil(t, p.Year, "the placeholder year must not be stored")
	require.Equal(t, 11, *p.Month)
	require.Equal(t, 24, *p.Day)

	// GET serves Apple's form, not the plain --11-24 iOS misreads.
	obj, err := backend.GetAddressObject(ctx, path, nil)
	require.NoError(t, err)
	var buf bytes.Buffer
	require.NoError(t, vcard.NewEncoder(&buf).Encode(obj.Card))
	require.Contains(t, buf.String(), "BDAY;X-APPLE-OMIT-YEAR=1604:1604-11-24")
	require.False(t, strings.Contains(buf.String(), "BDAY:--11-24"))

	// PUT the served card straight back (the client's sync loop): a no-op, so the
	// ETag does not move and the birthday stays yearless.
	before := stored.ETag
	_, err = backend.PutAddressObject(ctx, path, obj.Card,
		&webdavcarddav.PutAddressObjectOptions{})
	require.NoError(t, err)
	require.NoError(t, db.Where("vcard_uid = ?", uid).First(&stored).Error)
	require.Equal(t, before, stored.ETag, "an echo of the served card must not bump the ETag")
	require.Nil(t, stored.Card.Anniversaries[0].Date.Partial.Year)
}
