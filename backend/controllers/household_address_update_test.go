package controllers

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func householdWithAddress(t *testing.T, userID uint) models.Household {
	t.Helper()
	return models.Household{
		UserID:  userID,
		Name:    "Old name",
		Type:    models.HouseholdTypeFamilyUnit,
		Address: &contactmodel.Address{Full: "1 Main St, Springfield"},
	}
}

func putHousehold(t *testing.T, router http.Handler, id, body string) *httptest.ResponseRecorder {
	t.Helper()
	req, _ := http.NewRequest("PUT", "/households/"+id, bytes.NewBufferString(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	return w
}

// #3163: a rename (body without an "address" key) must keep the stored address.
func TestUpdateHouseholdWithoutAddressKeyKeepsAddress(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	h := householdWithAddress(t, user.ID)
	require.NoError(t, db.Create(&h).Error)

	w := putHousehold(t, router, h.ID, `{"name":"New name","type":"roommates"}`)
	require.Equal(t, http.StatusOK, w.Code)

	var reloaded models.Household
	require.NoError(t, db.First(&reloaded, "id = ?", h.ID).Error)
	assert.Equal(t, "New name", reloaded.Name)
	require.NotNil(t, reloaded.Address, "rename must not erase the address")
	assert.Equal(t, "1 Main St, Springfield", reloaded.Address.Full)
}

func TestUpdateHouseholdExplicitNullClearsAddress(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	h := householdWithAddress(t, user.ID)
	require.NoError(t, db.Create(&h).Error)

	w := putHousehold(t, router, h.ID, `{"name":"Old name","type":"family_unit","address":null}`)
	require.Equal(t, http.StatusOK, w.Code)

	var reloaded models.Household
	require.NoError(t, db.First(&reloaded, "id = ?", h.ID).Error)
	assert.Nil(t, reloaded.Address)
}

func TestUpdateHouseholdAddressReplaces(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	h := householdWithAddress(t, user.ID)
	require.NoError(t, db.Create(&h).Error)

	w := putHousehold(t, router, h.ID, `{"name":"Old name","type":"family_unit","address":{"full":"9 Elm Rd"}}`)
	require.Equal(t, http.StatusOK, w.Code)

	var reloaded models.Household
	require.NoError(t, db.First(&reloaded, "id = ?", h.ID).Error)
	require.NotNil(t, reloaded.Address)
	assert.Equal(t, "9 Elm Rd", reloaded.Address.Full)
}

func TestListHouseholdsFiltersByMember(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	member := createHouseholdTestContact(t, db, user.ID, "Alice", "")
	other := createHouseholdTestContact(t, db, user.ID, "Bob", "")

	mine := models.Household{UserID: user.ID, Name: "Mine", Type: models.HouseholdTypeFamilyUnit}
	notMine := models.Household{UserID: user.ID, Name: "Not Alice", Type: models.HouseholdTypeOther}
	require.NoError(t, db.Create(&mine).Error)
	require.NoError(t, db.Create(&notMine).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: mine.ID, UserID: user.ID, MemberVCardUID: member.VCardUID}).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: mine.ID, UserID: user.ID, MemberVCardUID: other.VCardUID}).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: notMine.ID, UserID: user.ID, MemberVCardUID: other.VCardUID}).Error)

	get := func(q string) map[string]any {
		req, _ := http.NewRequest("GET", "/households?"+q, nil)
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		require.Equal(t, http.StatusOK, w.Code)
		var body map[string]any
		require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
		return body
	}

	body := get("member_vcard_uid=" + member.VCardUID + "&include_members=true")
	hs := body["households"].([]any)
	require.Len(t, hs, 1)
	assert.Equal(t, mine.ID, hs[0].(map[string]any)["id"])
	assert.EqualValues(t, 1, body["total"])
	// Co-members are still returned in full, not just the filtered member.
	assert.Len(t, body["members"], 2)

	empty := get("member_vcard_uid=00000000-0000-4000-8000-000000000000")
	assert.Len(t, empty["households"], 0)
	assert.EqualValues(t, 0, empty["total"])
}

// Ownership: another user's household containing the same UID is not returned.
func TestListHouseholdsMemberFilterIgnoresAnotherUsersHouseholds(t *testing.T) {
	db, router := setupRouter(t)
	registerHouseholdRoutes(t, router)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other-filter", Password: "x", Email: "other-filter@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	theirs := models.Household{UserID: otherUser.ID, Name: "Theirs", Type: models.HouseholdTypeOther}
	require.NoError(t, db.Create(&theirs).Error)
	const uid = "11111111-1111-4111-8111-111111111111"
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: theirs.ID, UserID: otherUser.ID, MemberVCardUID: uid}).Error)

	req, _ := http.NewRequest("GET", "/households?member_vcard_uid="+uid+"&include_members=true", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)
	var body map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	assert.Len(t, body["households"], 0)
	assert.EqualValues(t, 0, body["total"])
}
