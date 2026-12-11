package controllers

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func newBirthdayFilterRouter(db *gorm.DB, userID uint) *gin.Engine {
	gin.SetMode(gin.TestMode)
	r := gin.New()
	// Pinned just before the June birthdays the list test seeds.
	withClock(r, clock.NewFake(time.Date(2026, 6, 10, 12, 0, 0, 0, time.UTC)))
	r.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", userID)
		c.Next()
	})
	r.GET("/users/me/birthday-filter", GetBirthdayFilter)
	r.PUT("/users/me/birthday-filter", middleware.ValidateJSONMiddleware(&models.BirthdayFilterInput{}), PutBirthdayFilter)
	r.GET("/contacts/birthdays", GetUpcomingBirthdays)
	return r
}

func TestBirthdayFilterEndpoints(t *testing.T) {
	db := dbtest.New(t)
	owner := models.User{Username: "bf-owner", Password: "password123!A", Email: "bf-owner@example.com"}
	other := models.User{Username: "bf-other", Password: "password123!A", Email: "bf-other@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	require.NoError(t, db.Create(&other).Error)
	mine := models.Circle{UserID: owner.ID, Name: "Mine"}
	theirs := models.Circle{UserID: other.ID, Name: "Theirs"}
	require.NoError(t, db.Create(&mine).Error)
	require.NoError(t, db.Create(&theirs).Error)

	r := newBirthdayFilterRouter(db, owner.ID)
	decode := func(w *httptest.ResponseRecorder) models.BirthdayFilterResponse {
		var resp models.BirthdayFilterResponse
		require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
		return resp
	}

	t.Run("default is all with an empty circle list", func(t *testing.T) {
		w := cardDAVSyncScopeDo(t, r, http.MethodGet, "/users/me/birthday-filter", nil)
		require.Equal(t, http.StatusOK, w.Code)
		assert.JSONEq(t, `{"mode":"all","circle_ids":[]}`, w.Body.String(), "circle_ids must be [] not absent (frontend trap #8)")
	})
	t.Run("PUT include then GET round-trips", func(t *testing.T) {
		w := cardDAVSyncScopeDo(t, r, http.MethodPut, "/users/me/birthday-filter",
			models.BirthdayFilterInput{Mode: "include", CircleIDs: []string{mine.ID}})
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		assert.Equal(t, models.BirthdayFilterResponse{Mode: "include", CircleIDs: []string{mine.ID}}, decode(w))
		got := cardDAVSyncScopeDo(t, r, http.MethodGet, "/users/me/birthday-filter", nil)
		assert.Equal(t, models.BirthdayFilterResponse{Mode: "include", CircleIDs: []string{mine.ID}}, decode(got))
	})
	t.Run("PUT all clears the selection", func(t *testing.T) {
		w := cardDAVSyncScopeDo(t, r, http.MethodPut, "/users/me/birthday-filter",
			models.BirthdayFilterInput{Mode: "all", CircleIDs: []string{}})
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		var flagged int64
		require.NoError(t, db.Model(&models.Circle{}).Where("birthday_filter = ?", true).Count(&flagged).Error)
		assert.Zero(t, flagged)
	})
	t.Run("validation", func(t *testing.T) {
		cases := map[string]models.BirthdayFilterInput{
			"include needs a circle":            {Mode: "include", CircleIDs: []string{}},
			"exclude needs a circle":            {Mode: "exclude", CircleIDs: []string{}},
			"all rejects circles":               {Mode: "all", CircleIDs: []string{mine.ID}},
			"another user's circle is rejected": {Mode: "include", CircleIDs: []string{theirs.ID}},
			"unknown circle is rejected":        {Mode: "include", CircleIDs: []string{"3f2c1f9e-3b0c-4a41-8a43-0c2a3c9d9a11"}},
			"unknown mode is rejected":          {Mode: "some", CircleIDs: []string{}},
		}
		for name, in := range cases {
			w := cardDAVSyncScopeDo(t, r, http.MethodPut, "/users/me/birthday-filter", in)
			assert.Equal(t, http.StatusBadRequest, w.Code, name+": "+w.Body.String())
		}
		var other models.Circle
		require.NoError(t, db.First(&other, "id = ?", theirs.ID).Error)
		assert.False(t, other.BirthdayFilter, "a rejected request never flags another user's circle")
	})
}

// TestBirthdayFilter_ListEndpointAgreesWithTheFilter pins that GET
// /contacts/birthdays (and so the dashboard, email and webhook that share
// services.GetUpcomingBirthdays) honours the saved filter.
func TestBirthdayFilter_ListEndpointAgreesWithTheFilter(t *testing.T) {
	db := dbtest.New(t)
	owner := models.User{Username: "bf-list", Password: "password123!A", Email: "bf-list@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	kids := models.Circle{UserID: owner.ID, Name: "Friends' kids"}
	require.NoError(t, db.Create(&kids).Error)
	kid := models.Contact{UserID: owner.ID, Firstname: "Kid", Birthday: "2015-06-12"}
	adult := models.Contact{UserID: owner.ID, Firstname: "Adult", Birthday: "1980-06-12"}
	require.NoError(t, db.Create(&kid).Error)
	require.NoError(t, db.Create(&adult).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: kids.ID, UserID: owner.ID, MemberVCardUID: kid.VCardUID}).Error)

	r := newBirthdayFilterRouter(db, owner.ID)
	names := func() []string {
		w := cardDAVSyncScopeDo(t, r, http.MethodGet, "/contacts/birthdays", nil)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		var got struct {
			Birthdays []models.Birthday `json:"birthdays"`
		}
		require.NoError(t, json.Unmarshal(w.Body.Bytes(), &got))
		out := []string{}
		for _, b := range got.Birthdays {
			out = append(out, b.Name)
		}
		return out
	}
	assert.ElementsMatch(t, []string{"Kid", "Adult"}, names())
	w := cardDAVSyncScopeDo(t, r, http.MethodPut, "/users/me/birthday-filter",
		models.BirthdayFilterInput{Mode: "exclude", CircleIDs: []string{kids.ID}})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Equal(t, []string{"Adult"}, names(), "the kid keeps the birthday on the card but is no longer listed")
	var card models.Contact
	require.NoError(t, db.First(&card, kid.ID).Error)
	assert.Equal(t, "2015-06-12", card.Birthday)
}

func TestBirthdayFilterEndpoints_StorageFailuresAre500(t *testing.T) {
	db := dbtest.New(t)
	owner := models.User{Username: "bf-fail", Password: "password123!A", Email: "bf-fail@example.com"}
	require.NoError(t, db.Create(&owner).Error)
	circle := models.Circle{UserID: owner.ID, Name: "Mine"}
	require.NoError(t, db.Create(&circle).Error)
	r := newBirthdayFilterRouter(db, owner.ID)

	// Writing the mode (a users update) fails after the circle flags were set,
	// so the whole replace rolls back.
	dbtest.HideTable(t, db, "users")
	w := cardDAVSyncScopeDo(t, r, http.MethodPut, "/users/me/birthday-filter",
		models.BirthdayFilterInput{Mode: "include", CircleIDs: []string{circle.ID}})
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	w = cardDAVSyncScopeDo(t, r, http.MethodGet, "/users/me/birthday-filter", nil)
	assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())

	db2 := dbtest.New(t)
	owner2 := models.User{Username: "bf-fail2", Password: "password123!A", Email: "bf-fail2@example.com"}
	require.NoError(t, db2.Create(&owner2).Error)
	dbtest.HideTable(t, db2, "circles")
	r2 := newBirthdayFilterRouter(db2, owner2.ID)
	w = cardDAVSyncScopeDo(t, r2, http.MethodPut, "/users/me/birthday-filter",
		models.BirthdayFilterInput{Mode: "include", CircleIDs: []string{"3f2c1f9e-3b0c-4a41-8a43-0c2a3c9d9a11"}})
	assert.Equal(t, http.StatusInternalServerError, w.Code, "a failing ownership lookup is a 500, not a 400")
}

func TestBirthdayFilterEndpoints_RejectUnauthenticatedAndUnvalidatedRequests(t *testing.T) {
	db := dbtest.New(t)
	gin.SetMode(gin.TestMode)
	r := gin.New()
	r.Use(func(c *gin.Context) { c.Set("db", db); c.Next() }) // no userID: not signed in
	r.GET("/f", GetBirthdayFilter)
	r.PUT("/f", PutBirthdayFilter)
	for _, method := range []string{http.MethodGet, http.MethodPut} {
		w := cardDAVSyncScopeDo(t, r, method, "/f", nil)
		assert.Equal(t, http.StatusUnauthorized, w.Code, method)
	}

	// A signed-in PUT that skipped the validation middleware has no validated
	// body to read; the handler refuses rather than saving an empty filter.
	r2 := gin.New()
	r2.Use(func(c *gin.Context) { c.Set("db", db); c.Set("userID", uint(1)); c.Next() })
	r2.PUT("/f", PutBirthdayFilter)
	w := cardDAVSyncScopeDo(t, r2, http.MethodPut, "/f", models.BirthdayFilterInput{Mode: "all"})
	assert.GreaterOrEqual(t, w.Code, 400)
}
