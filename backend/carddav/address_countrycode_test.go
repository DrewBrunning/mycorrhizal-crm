package carddav

// Issue #3202: an address's countryCode (vCard CC parameter) must be served on
// the CardDAV surface after a web-style edit that touched only the city. The
// card is persisted exactly as the REST PUT leaves it (see
// controllers/address_countrycode_roundtrip_test.go for the REST half).

import (
	"context"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"
)

func TestCardDAV_GetAddressObject_ServesCountryCodeAfterCityEdit(t *testing.T) {
	backend, db := newTestBackend(t)
	record := &contactmodel.Record{Card: contactmodel.Card{
		UID:  "cc-3202",
		Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}}},
		Addresses: []contactmodel.Address{{
			ID:          "addr-gb",
			Components:  []contactmodel.AddressComponent{{Kind: "locality", Value: "Manchester"}, {Kind: "country", Value: "United Kingdom"}},
			CountryCode: "GB",
		}},
	}}
	contact := models.Contact{UserID: 1}
	models.ApplyRecordToContact(&contact, record, "")
	require.NoError(t, db.Create(&contact).Error)

	ctx := ContextWithUser(context.Background(), 1, "tester", backend.db, backend.photoDir, "")
	obj, err := backend.GetAddressObject(ctx, "/carddav/addressbooks/tester/contacts/"+contact.VCardUID+".vcf", nil)
	require.NoError(t, err)

	adrs := obj.Card["ADR"]
	require.Len(t, adrs, 1)
	assert.Equal(t, "GB", adrs[0].Params.Get("CC"))
}
