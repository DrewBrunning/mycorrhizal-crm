package controllers

import (
	"encoding/json"
	"mycorrhizal/models"
	"mycorrhizal/services"
	"net/http"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

var dataDecayTestNow = time.Date(2026, time.June, 15, 12, 0, 0, 0, time.UTC)

func TestCreateDataDecayPolicy(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/data-decay-policies", withValidated(func() any { return &models.DataDecayPolicyInput{} }), CreateDataDecayPolicy)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	w := doCadenceJSON(t, router, "POST", "/data-decay-policies", models.DataDecayPolicyInput{
		EntityID: contact.VCardUID, IntervalDays: 365,
	})
	assert.Equal(t, http.StatusCreated, w.Code, w.Body.String())

	var resp struct {
		DataDecayPolicy dataDecayPolicyWithHealth `json:"data_decay_policy"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.NotEmpty(t, resp.DataDecayPolicy.ID)
	assert.Equal(t, 365, resp.DataDecayPolicy.IntervalDays)
	assert.True(t, resp.DataDecayPolicy.Active, "created without an explicit active flag must default to true")
	assert.Nil(t, resp.DataDecayPolicy.LastVerifiedAt)
	// A freshly created policy is anchored on CreatedAt, so it is never
	// immediately overdue.
	assert.Zero(t, resp.DataDecayPolicy.Health.OverdueBy)
}

func TestCreateDataDecayPolicyExplicitInactive(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/data-decay-policies", withValidated(func() any { return &models.DataDecayPolicyInput{} }), CreateDataDecayPolicy)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)

	inactive := false
	w := doCadenceJSON(t, router, "POST", "/data-decay-policies", models.DataDecayPolicyInput{
		EntityID: contact.VCardUID, IntervalDays: 365, Active: &inactive,
	})
	assert.Equal(t, http.StatusCreated, w.Code, w.Body.String())

	var reloaded models.DataDecayPolicy
	require.NoError(t, db.First(&reloaded, "entity_id = ?", contact.VCardUID).Error)
	assert.False(t, reloaded.Active, "an explicit active:false must survive creation")
}

func TestCreateDataDecayPolicyRejectsDuplicate(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/data-decay-policies", withValidated(func() any { return &models.DataDecayPolicyInput{} }), CreateDataDecayPolicy)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	require.NoError(t, db.Create(&models.DataDecayPolicy{UserID: user.ID, EntityID: contact.VCardUID, IntervalDays: 365, Active: true}).Error)

	w := doCadenceJSON(t, router, "POST", "/data-decay-policies", models.DataDecayPolicyInput{
		EntityID: contact.VCardUID, IntervalDays: 180,
	})
	alAssertError(t, w, http.StatusConflict, "ALREADY_EXISTS", "")
	var n int64
	require.NoError(t, db.Model(&models.DataDecayPolicy{}).Count(&n).Error)
	assert.EqualValues(t, 1, n, "a rejected duplicate must not add a policy")
}

func TestCreateDataDecayPolicyRejectsForeignContact(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/data-decay-policies", withValidated(func() any { return &models.DataDecayPolicyInput{} }), CreateDataDecayPolicy)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&othersContact).Error)

	w := doCadenceJSON(t, router, "POST", "/data-decay-policies", models.DataDecayPolicyInput{
		EntityID: othersContact.VCardUID, IntervalDays: 365,
	})
	assert.Equal(t, http.StatusNotFound, w.Code, w.Body.String())
}

func TestGetDataDecayPolicyNotFound(t *testing.T) {
	_, router := setupRouter(t)
	router.GET("/data-decay-policies/:id", GetDataDecayPolicy)

	w := doCadenceJSON(t, router, "GET", "/data-decay-policies/does-not-exist", nil)
	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")
}

func TestGetDataDecayPolicyScopedToOwner(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/data-decay-policies/:id", GetDataDecayPolicy)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	contact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&contact).Error)
	policy := models.DataDecayPolicy{UserID: otherUser.ID, EntityID: contact.VCardUID, IntervalDays: 365, Active: true}
	require.NoError(t, db.Create(&policy).Error)

	w := doCadenceJSON(t, router, "GET", "/data-decay-policies/"+policy.ID, nil)
	assert.Equal(t, http.StatusNotFound, w.Code, "a policy owned by another user must not be readable")
}

func TestListDataDecayPoliciesByEntity(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/data-decay-policies", ListDataDecayPolicies)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&alice).Error)
	require.NoError(t, db.Create(&bob).Error)
	require.NoError(t, db.Create(&models.DataDecayPolicy{UserID: user.ID, EntityID: alice.VCardUID, IntervalDays: 365, Active: true}).Error)
	require.NoError(t, db.Create(&models.DataDecayPolicy{UserID: user.ID, EntityID: bob.VCardUID, IntervalDays: 180, Active: true}).Error)

	w := doCadenceJSON(t, router, "GET", "/data-decay-policies?entity_id="+alice.VCardUID, nil)
	assert.Equal(t, http.StatusOK, w.Code)

	var resp struct {
		DataDecayPolicies []dataDecayPolicyWithHealth `json:"data_decay_policies"`
		Total             int64                       `json:"total"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	require.Len(t, resp.DataDecayPolicies, 1)
	assert.Equal(t, alice.VCardUID, resp.DataDecayPolicies[0].EntityID)
	assert.EqualValues(t, 1, resp.Total)
}

func TestListDataDecayPoliciesScopedToUser(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/data-decay-policies", ListDataDecayPolicies)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	otherContact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&otherContact).Error)
	require.NoError(t, db.Create(&models.DataDecayPolicy{UserID: otherUser.ID, EntityID: otherContact.VCardUID, IntervalDays: 365, Active: true}).Error)

	w := doCadenceJSON(t, router, "GET", "/data-decay-policies", nil)
	assert.Equal(t, http.StatusOK, w.Code)

	var resp struct {
		DataDecayPolicies []dataDecayPolicyWithHealth `json:"data_decay_policies"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Empty(t, resp.DataDecayPolicies, "another user's policy must never leak into this user's list")
}

func TestUpdateDataDecayPolicy(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/data-decay-policies/:id", withValidated(func() any { return &models.DataDecayPolicyInput{} }), UpdateDataDecayPolicy)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	policy := models.DataDecayPolicy{UserID: user.ID, EntityID: contact.VCardUID, IntervalDays: 365, Active: true}
	require.NoError(t, db.Create(&policy).Error)

	inactive := false
	w := doCadenceJSON(t, router, "PUT", "/data-decay-policies/"+policy.ID, models.DataDecayPolicyInput{
		EntityID: contact.VCardUID, IntervalDays: 90, Active: &inactive,
	})
	assert.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var reloaded models.DataDecayPolicy
	require.NoError(t, db.First(&reloaded, "id = ?", policy.ID).Error)
	assert.Equal(t, 90, reloaded.IntervalDays)
	assert.False(t, reloaded.Active)
}

func TestUpdateDataDecayPolicyDoesNotTouchLastVerifiedAt(t *testing.T) {
	db, router := setupRouterWithClock(t, dataDecayTestNow)
	router.PUT("/data-decay-policies/:id", withValidated(func() any { return &models.DataDecayPolicyInput{} }), UpdateDataDecayPolicy)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	verifiedAt := dataDecayTestNow.AddDate(0, 0, -10)
	policy := models.DataDecayPolicy{UserID: user.ID, EntityID: contact.VCardUID, IntervalDays: 365, Active: true, LastVerifiedAt: &verifiedAt}
	require.NoError(t, db.Create(&policy).Error)

	w := doCadenceJSON(t, router, "PUT", "/data-decay-policies/"+policy.ID, models.DataDecayPolicyInput{
		EntityID: contact.VCardUID, IntervalDays: 90,
	})
	assert.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var reloaded models.DataDecayPolicy
	require.NoError(t, db.First(&reloaded, "id = ?", policy.ID).Error)
	require.NotNil(t, reloaded.LastVerifiedAt)
	assert.WithinDuration(t, verifiedAt, *reloaded.LastVerifiedAt, time.Second, "a plain update must never touch last_verified_at")
}

func TestUpdateDataDecayPolicyScopedToOwner(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/data-decay-policies/:id", withValidated(func() any { return &models.DataDecayPolicyInput{} }), UpdateDataDecayPolicy)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	// The intruder's own contact so the payload passes the per-contact
	// ownership check — only the policy's own user_id scoping can reject it.
	ownContact := models.Contact{UserID: user.ID, Firstname: "Mine"}
	require.NoError(t, db.Create(&ownContact).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	contact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&contact).Error)
	policy := models.DataDecayPolicy{UserID: otherUser.ID, EntityID: contact.VCardUID, IntervalDays: 365, Active: true}
	require.NoError(t, db.Create(&policy).Error)

	var before models.DataDecayPolicy
	require.NoError(t, db.First(&before, "id = ?", policy.ID).Error)

	w := doCadenceJSON(t, router, "PUT", "/data-decay-policies/"+policy.ID, models.DataDecayPolicyInput{
		EntityID: ownContact.VCardUID, IntervalDays: 90,
	})
	alAssertError(t, w, http.StatusNotFound, "NOT_FOUND", "")

	var after models.DataDecayPolicy
	require.NoError(t, db.Unscoped().First(&after, "id = ?", before.ID).Error)
	assert.Equal(t, before, after, "a rejected cross-user update must not change the data decay policy")
	assert.Equal(t, contact.VCardUID, after.EntityID)
	assert.Equal(t, 365, after.IntervalDays)
	assert.True(t, after.Active)
	assert.Equal(t, otherUser.ID, after.UserID)
}

func TestUpdateDataDecayPolicyRejectsEntityChangeToExisting(t *testing.T) {
	db, router := setupRouter(t)
	router.PUT("/data-decay-policies/:id", withValidated(func() any { return &models.DataDecayPolicyInput{} }), UpdateDataDecayPolicy)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	alice := models.Contact{UserID: user.ID, Firstname: "Alice"}
	bob := models.Contact{UserID: user.ID, Firstname: "Bob"}
	require.NoError(t, db.Create(&alice).Error)
	require.NoError(t, db.Create(&bob).Error)

	require.NoError(t, db.Create(&models.DataDecayPolicy{UserID: user.ID, EntityID: alice.VCardUID, IntervalDays: 365, Active: true}).Error)
	policyB := models.DataDecayPolicy{UserID: user.ID, EntityID: bob.VCardUID, IntervalDays: 180, Active: true}
	require.NoError(t, db.Create(&policyB).Error)

	w := doCadenceJSON(t, router, "PUT", "/data-decay-policies/"+policyB.ID, models.DataDecayPolicyInput{
		EntityID: alice.VCardUID, IntervalDays: 90,
	})
	alAssertError(t, w, http.StatusConflict, "ALREADY_EXISTS", "")
	var after models.DataDecayPolicy
	require.NoError(t, db.First(&after, "id = ?", policyB.ID).Error)
	assert.Equal(t, bob.VCardUID, after.EntityID, "a rejected update must not retarget the policy")
	assert.Equal(t, 180, after.IntervalDays, "a rejected update must not change the interval")
}

func TestDeleteDataDecayPolicySoftDeletesAndAllowsRecreate(t *testing.T) {
	db, router := setupRouter(t)
	router.DELETE("/data-decay-policies/:id", DeleteDataDecayPolicy)
	router.POST("/data-decay-policies", withValidated(func() any { return &models.DataDecayPolicyInput{} }), CreateDataDecayPolicy)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	policy := models.DataDecayPolicy{UserID: user.ID, EntityID: contact.VCardUID, IntervalDays: 365, Active: true}
	require.NoError(t, db.Create(&policy).Error)

	w := doCadenceJSON(t, router, "DELETE", "/data-decay-policies/"+policy.ID, nil)
	assert.Equal(t, http.StatusOK, w.Code)

	var count int64
	require.NoError(t, db.Model(&models.DataDecayPolicy{}).Where("id = ?", policy.ID).Count(&count).Error)
	assert.Zero(t, count)
	var unscoped int64
	require.NoError(t, db.Unscoped().Model(&models.DataDecayPolicy{}).Where("id = ?", policy.ID).Count(&unscoped).Error)
	assert.EqualValues(t, 1, unscoped, "DataDecayPolicy must soft-delete (user-authored content, T26)")

	recreate := doCadenceJSON(t, router, "POST", "/data-decay-policies", models.DataDecayPolicyInput{
		EntityID: contact.VCardUID, IntervalDays: 180,
	})
	assert.Equal(t, http.StatusCreated, recreate.Code, recreate.Body.String())
}

func TestVerifyDataDecayPolicyStampsLastVerifiedAt(t *testing.T) {
	db, router := setupRouterWithClock(t, dataDecayTestNow)
	router.POST("/data-decay-policies/:id/verify", VerifyDataDecayPolicy)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Alice"}
	require.NoError(t, db.Create(&contact).Error)
	// Overdue from the start: created "long ago" with a short interval.
	policy := models.DataDecayPolicy{UserID: user.ID, EntityID: contact.VCardUID, IntervalDays: 1, Active: true}
	require.NoError(t, db.Create(&policy).Error)
	db.Model(&policy).UpdateColumn("created_at", dataDecayTestNow.AddDate(0, 0, -30))

	before := dataDecayTestNow
	w := doCadenceJSON(t, router, "POST", "/data-decay-policies/"+policy.ID+"/verify", nil)
	assert.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var resp dataDecayPolicyWithHealth
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	require.NotNil(t, resp.LastVerifiedAt)
	assert.True(t, !resp.LastVerifiedAt.Before(before), "last_verified_at must be stamped to (about) now")
	assert.Zero(t, resp.Health.OverdueBy, "verifying resets the health baseline, so it is no longer overdue")

	var reloaded models.DataDecayPolicy
	require.NoError(t, db.First(&reloaded, "id = ?", policy.ID).Error)
	require.NotNil(t, reloaded.LastVerifiedAt)
}

func TestVerifyDataDecayPolicyScopedToOwner(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/data-decay-policies/:id/verify", VerifyDataDecayPolicy)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	otherUser := models.User{Username: "other", Password: "x", Email: "other@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)
	contact := models.Contact{UserID: otherUser.ID, Firstname: "Not Yours"}
	require.NoError(t, db.Create(&contact).Error)
	policy := models.DataDecayPolicy{UserID: otherUser.ID, EntityID: contact.VCardUID, IntervalDays: 365, Active: true}
	require.NoError(t, db.Create(&policy).Error)

	w := doCadenceJSON(t, router, "POST", "/data-decay-policies/"+policy.ID+"/verify", nil)
	assert.Equal(t, http.StatusNotFound, w.Code, "verifying another user's policy must 404")

	var reloaded models.DataDecayPolicy
	require.NoError(t, db.First(&reloaded, "id = ?", policy.ID).Error)
	assert.Nil(t, reloaded.LastVerifiedAt, "the foreign policy must be untouched")
}

func TestGetOverdueDataDecayPolicies(t *testing.T) {
	db, router := setupRouterWithClock(t, dataDecayTestNow)
	router.GET("/data-decay-policies/overdue", GetOverdueDataDecayPolicies)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	overdueContact := models.Contact{UserID: user.ID, Firstname: "Stale"}
	require.NoError(t, db.Create(&overdueContact).Error)
	overduePolicy := models.DataDecayPolicy{UserID: user.ID, EntityID: overdueContact.VCardUID, IntervalDays: 30, Active: true}
	require.NoError(t, db.Create(&overduePolicy).Error)
	overdueVerified := dataDecayTestNow.AddDate(0, 0, -40)
	db.Model(&overduePolicy).UpdateColumn("last_verified_at", overdueVerified)

	freshContact := models.Contact{UserID: user.ID, Firstname: "Fresh"}
	require.NoError(t, db.Create(&freshContact).Error)
	freshPolicy := models.DataDecayPolicy{UserID: user.ID, EntityID: freshContact.VCardUID, IntervalDays: 30, Active: true}
	require.NoError(t, db.Create(&freshPolicy).Error)
	freshVerified := dataDecayTestNow.AddDate(0, 0, -1)
	db.Model(&freshPolicy).UpdateColumn("last_verified_at", freshVerified)

	w := doCadenceJSON(t, router, "GET", "/data-decay-policies/overdue", nil)
	assert.Equal(t, http.StatusOK, w.Code)

	var resp struct {
		Overdue []services.OverdueDataDecayPolicy `json:"overdue"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	require.Len(t, resp.Overdue, 1, "only the truly overdue policy appears")
	assert.Equal(t, overdueContact.VCardUID, resp.Overdue[0].Policy.EntityID)
	assert.Equal(t, overdueContact.ID, resp.Overdue[0].ContactID)
	assert.Equal(t, "Stale", resp.Overdue[0].ContactName)
	assert.True(t, resp.Overdue[0].Health.OverdueBy > 0)
}

func TestGetOverdueDataDecayPoliciesEmptyIsNullSafe(t *testing.T) {
	_, router := setupRouter(t)
	router.GET("/data-decay-policies/overdue", GetOverdueDataDecayPolicies)

	w := doCadenceJSON(t, router, "GET", "/data-decay-policies/overdue", nil)
	assert.Equal(t, http.StatusOK, w.Code)
	assert.Contains(t, w.Body.String(), `"overdue":[]`, "an empty overdue list must serialize as [] not null (frontend crash guard)")
}
