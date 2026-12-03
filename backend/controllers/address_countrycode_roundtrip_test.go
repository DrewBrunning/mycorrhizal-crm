package controllers

// Issue #3202: the web and Android address editors write `country` as free
// text. A REST PUT replaces the whole card, so an editor that does not echo an
// address's `countryCode` (vCard CC parameter) back drops it on the next save.
// The fix lives in the clients (they echo the code unchanged); these tests pin
// both halves of that contract on the REST, vCard-export and JSContact-export
// surfaces:
//   - the backend does NOT merge a missing countryCode (documented, so the
//     client echo is load-bearing, not redundant);
//   - a web-shaped edit that touches only the city and echoes countryCode
//     keeps "GB" everywhere.

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"
)

// putAddresses PUTs a card whose only content is the given address JSON
// (a web-shaped write) over a contact seeded with a GB-coded address, then
// returns a GET helper and the contact id.
func putAddresses(t *testing.T, addressesJSON string) (get func(path string) string, id int) {
	t.Helper()
	db, router := setupRouter(t)
	router.PUT("/contacts/:id", withValidated(func() any { return &models.ContactRecordInput{} }), UpdateContact)
	router.GET("/contacts/:id", GetContact)
	registerVCFRoute(router, "")
	registerJSContactRoute(router, "")

	var user models.User
	require.NoError(t, db.First(&user).Error)
	record := &contactmodel.Record{Card: contactmodel.Card{
		Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}}},
		Addresses: []contactmodel.Address{{
			ID:          "addr-gb",
			Components:  []contactmodel.AddressComponent{{Kind: "locality", Value: "London"}, {Kind: "country", Value: "United Kingdom"}},
			CountryCode: "GB",
		}},
	}}
	c := models.Contact{UserID: user.ID}
	models.ApplyRecordToContact(&c, record, "")
	require.NoError(t, db.Create(&c).Error)

	body := `{"card":{"name":{"components":[{"kind":"given","value":"Ada"}]},"addresses":` + addressesJSON + `}}`
	req, _ := http.NewRequest(http.MethodPut, "/contacts/"+strconv.Itoa(int(c.ID)), bytes.NewBufferString(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	get = func(path string) string {
		t.Helper()
		r, _ := http.NewRequest(http.MethodGet, path, nil)
		rec := httptest.NewRecorder()
		router.ServeHTTP(rec, r)
		require.Equal(t, http.StatusOK, rec.Code, "%s: %s", path, rec.Body.String())
		return rec.Body.String()
	}
	return get, int(c.ID)
}

func restAddressCountryCode(t *testing.T, body string) string {
	t.Helper()
	var resp models.ContactRecordResponse
	require.NoError(t, json.Unmarshal([]byte(body), &resp))
	require.Len(t, resp.Card.Addresses, 1)
	return resp.Card.Addresses[0].CountryCode
}

// A web-style edit that touches only the city and echoes countryCode unchanged
// keeps GB on REST, the vCard export and the JSContact export.
func TestAddressEdit_EchoedCountryCodeSurvivesOnEverySurface(t *testing.T) {
	get, id := putAddresses(t, `[{"id":"addr-gb","components":[{"kind":"locality","value":"Manchester"},{"kind":"country","value":"United Kingdom"}],"countryCode":"GB"}]`)

	rest := get("/contacts/" + strconv.Itoa(id))
	assert.Equal(t, "GB", restAddressCountryCode(t, rest), "REST detail")
	assert.Contains(t, rest, "Manchester", "the edit itself must apply")

	assert.Contains(t, get("/export/vcf"), "CC=GB", "vCard export must carry the CC parameter")
	assert.Contains(t, get("/export/jscontact"), `"countryCode":"GB"`, "JSContact export must carry countryCode")
}

// The backend replaces the card wholesale and does not merge a missing
// countryCode from the stored address, so a client that forgets to echo it
// loses it. This pins why the web/Android echo is required.
func TestAddressEdit_OmittedCountryCodeIsDroppedByWholeCardReplace(t *testing.T) {
	get, id := putAddresses(t, `[{"id":"addr-gb","components":[{"kind":"locality","value":"Manchester"},{"kind":"country","value":"United Kingdom"}]}]`)

	assert.Empty(t, restAddressCountryCode(t, get("/contacts/"+strconv.Itoa(id))))
}
