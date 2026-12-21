package controllers

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/middleware"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func registerApplyAddressRoute(router *gin.Engine) {
	router.POST("/households/:id/apply-address", middleware.ValidateJSONMiddleware(&models.ApplyHouseholdAddressInput{}), ApplyHouseholdAddress)
}

func applyAddressReq(t *testing.T, router http.Handler, householdID, body string) *httptest.ResponseRecorder {
	t.Helper()
	req, _ := http.NewRequest("POST", "/households/"+householdID+"/apply-address", bytes.NewBufferString(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	return w
}

func applyTestHousehold(t *testing.T, db *gorm.DB, userID uint) models.Household {
	t.Helper()
	addr := models.AddressFromContactAddress(models.ContactAddress{
		Street: "1 Main St", City: "Springfield", Region: "IL", Postal: "62704", Country: "USA",
	})
	hh := models.Household{UserID: userID, Name: "Home", Type: models.HouseholdTypeFamilyUnit, Address: &addr}
	require.NoError(t, db.Create(&hh).Error)
	return hh
}

func applyTestContact(t *testing.T, db *gorm.DB, userID uint, name string, addrs ...models.ContactAddress) models.Contact {
	t.Helper()
	c := models.Contact{UserID: userID, Firstname: name}
	if len(addrs) > 0 {
		c.Addresses = addrs
	}
	require.NoError(t, db.Create(&c).Error)
	return c
}

func applyTestMember(t *testing.T, db *gorm.DB, hh models.Household, userID uint, c models.Contact, role string) {
	t.Helper()
	require.NoError(t, db.Create(&models.HouseholdMember{
		HouseholdID: hh.ID, UserID: userID, MemberVCardUID: c.VCardUID, Role: role,
	}).Error)
}

func decodeApplyResponse(t *testing.T, w *httptest.ResponseRecorder) models.ApplyHouseholdAddressResponse {
	t.Helper()
	var resp models.ApplyHouseholdAddressResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp), w.Body.String())
	return resp
}

func TestApplyHouseholdAddress_HTTP_FillEmptyAddsAndBumpsETag(t *testing.T) {
	db, router := setupRouter(t)
	registerApplyAddressRoute(router)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	hh := applyTestHousehold(t, db, user.ID)
	member := applyTestContact(t, db, user.ID, "Alice")
	applyTestMember(t, db, hh, user.ID, member, models.HouseholdRoleAdult)

	w := applyAddressReq(t, router, hh.ID, `{}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	resp := decodeApplyResponse(t, w)
	assert.False(t, resp.DryRun)
	assert.Equal(t, "fill_empty", resp.Mode)
	assert.False(t, resp.SensitiveSource.Triggered)
	assert.Equal(t, []string{}, resp.SensitiveSource.MemberVCardUIDs, "empty arrays must be [] not null")
	require.Len(t, resp.Members, 1)
	res := resp.Members[0]
	assert.Equal(t, member.VCardUID, res.MemberVCardUID)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, res.Outcome)
	assert.Empty(t, res.ReasonCode)

	var stored models.Contact
	require.NoError(t, db.First(&stored, member.ID).Error)
	assert.NotEqual(t, member.ETag, stored.ETag)
	assert.Equal(t, stored.ETag, res.Revision, "revision is the contact ETag")
	require.Len(t, stored.Addresses, 1)
	assert.Equal(t, "home", stored.Addresses[0].Type)
	assert.Equal(t, "1 Main St", stored.Addresses[0].Street)

	var auditCount int64
	require.NoError(t, db.Model(&models.AuditEvent{}).
		Where("entity_type = ? AND entity_id = ? AND operation = ?", models.AuditEntityContact, member.VCardUID, models.AuditOpUpdate).
		Count(&auditCount).Error)
	assert.EqualValues(t, 1, auditCount)
}

func TestApplyHouseholdAddress_HTTP_SensitiveSourceAndDryRun(t *testing.T) {
	db, router := setupRouter(t)
	registerApplyAddressRoute(router)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	hh := applyTestHousehold(t, db, user.ID)
	member := applyTestContact(t, db, user.ID, "Secret Sam", models.ContactAddress{
		Type: "home", Street: "1 Main St", City: "Springfield", Region: "IL", Postal: "62704", Country: "USA", Sensitivity: "secret",
	})
	applyTestMember(t, db, hh, user.ID, member, models.HouseholdRoleAdult)
	target := applyTestContact(t, db, user.ID, "Normal Nancy")
	applyTestMember(t, db, hh, user.ID, target, models.HouseholdRoleAdult)

	// Dry-run succeeds and reports the trigger.
	dry := applyAddressReq(t, router, hh.ID, `{"dry_run":true,"mode":"replace_home"}`)
	require.Equal(t, http.StatusOK, dry.Code, dry.Body.String())
	dryResp := decodeApplyResponse(t, dry)
	assert.True(t, dryResp.DryRun)
	assert.True(t, dryResp.SensitiveSource.Triggered)
	assert.Equal(t, []string{member.VCardUID}, dryResp.SensitiveSource.MemberVCardUIDs)
	assert.Equal(t, models.HouseholdApplyOutcomeUnchanged, dryResp.Members[0].Outcome)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, dryResp.Members[1].Outcome)

	// Real call without acknowledgement refuses with 409 and the trigger list.
	blocked := applyAddressReq(t, router, hh.ID, `{"mode":"replace_home"}`)
	require.Equal(t, http.StatusConflict, blocked.Code, blocked.Body.String())
	var errBody struct {
		Error struct {
			Code       string         `json:"code"`
			ReasonCode string         `json:"reason_code"`
			Details    map[string]any `json:"details"`
		} `json:"error"`
	}
	require.NoError(t, json.Unmarshal(blocked.Body.Bytes(), &errBody))
	assert.Equal(t, "CONFLICT", errBody.Error.Code)
	assert.Equal(t, "household_address_sensitive_source", errBody.Error.ReasonCode)
	assert.Equal(t, []any{member.VCardUID}, errBody.Error.Details["member_vcard_uids"])

	var stored models.Contact
	require.NoError(t, db.First(&stored, member.ID).Error)
	assert.Equal(t, member.ETag, stored.ETag)

	// Acknowledged call applies to the other target; the sensitive source
	// address is unchanged.
	acked := applyAddressReq(t, router, hh.ID, `{"mode":"replace_home","acknowledge_sensitive":true}`)
	require.Equal(t, http.StatusOK, acked.Code, acked.Body.String())
	ackResp := decodeApplyResponse(t, acked)
	assert.True(t, ackResp.SensitiveSource.Triggered)
	assert.Equal(t, models.HouseholdApplyOutcomeUnchanged, ackResp.Members[0].Outcome)
	assert.Equal(t, models.HouseholdApplyOutcomeAdded, ackResp.Members[1].Outcome)
	require.NoError(t, db.First(&stored, member.ID).Error)
	assert.Equal(t, "secret", stored.Addresses[0].Sensitivity)
	var storedTarget models.Contact
	require.NoError(t, db.First(&storedTarget, target.ID).Error)
	require.Len(t, storedTarget.Addresses, 1)
	assert.Empty(t, storedTarget.Addresses[0].Sensitivity)
}

func TestApplyHouseholdAddress_HTTP_MissingAddressIsConflict(t *testing.T) {
	db, router := setupRouter(t)
	registerApplyAddressRoute(router)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	hh := models.Household{UserID: user.ID, Name: "No address", Type: models.HouseholdTypeOther}
	require.NoError(t, db.Create(&hh).Error)

	w := applyAddressReq(t, router, hh.ID, `{}`)
	require.Equal(t, http.StatusConflict, w.Code, w.Body.String())
	var body struct {
		Error struct {
			ReasonCode string `json:"reason_code"`
		} `json:"error"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	assert.Equal(t, "household_address_missing", body.Error.ReasonCode)
}

func TestApplyHouseholdAddress_HTTP_OwnershipAndFilter(t *testing.T) {
	db, router := setupRouter(t)
	registerApplyAddressRoute(router)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	hh := applyTestHousehold(t, db, user.ID)
	alice := applyTestContact(t, db, user.ID, "Alice")
	bob := applyTestContact(t, db, user.ID, "Bob")
	applyTestMember(t, db, hh, user.ID, alice, models.HouseholdRoleAdult)
	applyTestMember(t, db, hh, user.ID, bob, models.HouseholdRoleAdult)

	// Another user's household is 404 (indistinguishable from unknown).
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	theirs := applyTestHousehold(t, db, otherUser.ID)
	foreign := applyAddressReq(t, router, theirs.ID, `{}`)
	assert.Equal(t, http.StatusNotFound, foreign.Code)
	unknown := applyAddressReq(t, router, "00000000-0000-4000-8000-000000000000", `{}`)
	assert.Equal(t, http.StatusNotFound, unknown.Code)

	// member_vcard_uids narrows to Alice; Bob and a non-member are untouched.
	stranger := applyTestContact(t, db, user.ID, "Stranger")
	body, _ := json.Marshal(map[string]any{"member_vcard_uids": []string{alice.VCardUID, stranger.VCardUID}})
	w := applyAddressReq(t, router, hh.ID, string(body))
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	resp := decodeApplyResponse(t, w)
	require.Len(t, resp.Members, 1)
	assert.Equal(t, alice.VCardUID, resp.Members[0].MemberVCardUID)

	var a, b, s models.Contact
	require.NoError(t, db.First(&a, alice.ID).Error)
	require.NoError(t, db.First(&b, bob.ID).Error)
	require.NoError(t, db.First(&s, stranger.ID).Error)
	assert.Len(t, a.Addresses, 1)
	assert.Empty(t, b.Addresses)
	assert.Empty(t, s.Addresses)

	// Invalid mode is rejected by the DTO validator.
	bad := applyAddressReq(t, router, hh.ID, `{"mode":"bogus"}`)
	assert.Equal(t, http.StatusBadRequest, bad.Code, bad.Body.String())
}

func TestApplyHouseholdAddress_HTTP_StoreModeIsNormalSensitivity(t *testing.T) {
	db, router := setupRouter(t)
	registerApplyAddressRoute(router)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	hhAddr := models.AddressFromContactAddress(models.ContactAddress{
		Street: "1 Main St", City: "Springfield", Country: "USA",
		Coordinates: "geo:1,2", Sensitivity: "secret",
	})
	// The household address's own map fields are ignored: the copied address is
	// always normal and un-geocoded.
	hh := models.Household{UserID: user.ID, Name: "Home", Type: models.HouseholdTypeFamilyUnit, Address: &hhAddr}
	require.NoError(t, db.Create(&hh).Error)
	member := applyTestContact(t, db, user.ID, "Alice")
	applyTestMember(t, db, hh, user.ID, member, models.HouseholdRoleAdult)

	w := applyAddressReq(t, router, hh.ID, `{}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var stored models.Contact
	require.NoError(t, db.First(&stored, member.ID).Error)
	require.Len(t, stored.Addresses, 1)
	assert.Equal(t, "home", stored.Addresses[0].Type)
	assert.Empty(t, stored.Addresses[0].Sensitivity)
	assert.Empty(t, stored.Addresses[0].Coordinates)
}

// Guard against an accidental nil pointer in the previous-address response.
func TestApplyHouseholdAddress_HTTP_PreviousAddressShape(t *testing.T) {
	db, router := setupRouter(t)
	registerApplyAddressRoute(router)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	hh := applyTestHousehold(t, db, user.ID)
	member := applyTestContact(t, db, user.ID, "Alice", models.ContactAddress{
		Type: "home", Street: "Old Rd", City: "Oldtown",
	})
	applyTestMember(t, db, hh, user.ID, member, models.HouseholdRoleAdult)

	w := applyAddressReq(t, router, hh.ID, `{"mode":"replace_home","dry_run":true}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var raw struct {
		Members []struct {
			PreviousAddress *contactmodel.Address `json:"previous_address"`
		} `json:"members"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &raw))
	require.Len(t, raw.Members, 1)
	require.NotNil(t, raw.Members[0].PreviousAddress)
	assert.Equal(t, "Old Rd", raw.Members[0].PreviousAddress.Components[0].Value)
}
