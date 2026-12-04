package controllers

// Issue #3206: the per-account favourite-countries list (ISO 3166-1 alpha-2,
// display-only: it orders a country picker and changes no stored address).
// Real migrated schema (trap #1); two users prove every read and write is
// scoped by user_id (trap #5).

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

type favCountriesEnv struct {
	db     *gorm.DB
	router *gin.Engine
	a, b   models.User
}

func newFavCountriesEnv(t *testing.T) favCountriesEnv {
	t.Helper()
	db, router := setupRouter(t)
	var a models.User
	require.NoError(t, db.First(&a).Error)
	b := models.User{Username: "other", Password: "password123", Email: "other@example.com"}
	require.NoError(t, db.Create(&b).Error)

	// "X-Test-User" lets one router act as either account.
	asUser := func(c *gin.Context) {
		if id, err := strconv.Atoi(c.GetHeader("X-Test-User")); err == nil {
			c.Set("userID", uint(id))
		}
	}
	router.GET("/users/favorite-countries", asUser, GetFavoriteCountries)
	router.PATCH("/users/favorite-countries", asUser, withValidated(func() any { return &models.FavoriteCountriesInput{} }), UpdateFavoriteCountries)
	router.GET("/users/me", asUser, GetCurrentUser)
	return favCountriesEnv{db: db, router: router, a: a, b: b}
}

func (e favCountriesEnv) do(t *testing.T, u models.User, method, body string) *httptest.ResponseRecorder {
	t.Helper()
	req := rawRequest(method, "/users/favorite-countries", body, "")
	req.Header.Set("X-Test-User", strconv.Itoa(int(u.ID)))
	w := httptest.NewRecorder()
	e.router.ServeHTTP(w, req)
	return w
}

// favRaw decodes the raw JSON so a nil slice rendered as null is caught.
func favRaw(t *testing.T, w *httptest.ResponseRecorder) any {
	t.Helper()
	var m map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &m), w.Body.String())
	v, present := m["favorite_countries"]
	require.True(t, present, "favorite_countries key must be present: %s", w.Body.String())
	return v
}

func TestFavoriteCountries_DefaultsToEmptyArrayNotNull(t *testing.T) {
	e := newFavCountriesEnv(t)
	w := e.do(t, e.a, "GET", "")
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Equal(t, []any{}, favRaw(t, w), "an account that never chose has an empty list, not null")
}

func TestFavoriteCountries_RoundTripPreservesOrder(t *testing.T) {
	e := newFavCountriesEnv(t)
	w := e.do(t, e.a, "PATCH", `{"favorite_countries":["JP","US","BR"]}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Equal(t, []any{"JP", "US", "BR"}, favRaw(t, w))

	assert.Equal(t, []any{"JP", "US", "BR"}, favRaw(t, e.do(t, e.a, "GET", "")), "order is the user's, not sorted")

	// /users/me carries it too, so clients get it with the session bootstrap.
	req := rawRequest("GET", "/users/me", "", "")
	req.Header.Set("X-Test-User", strconv.Itoa(int(e.a.ID)))
	me := httptest.NewRecorder()
	e.router.ServeHTTP(me, req)
	require.Equal(t, http.StatusOK, me.Code, me.Body.String())
	assert.Equal(t, []any{"JP", "US", "BR"}, favRaw(t, me))
}

func TestFavoriteCountries_EmptyListClears(t *testing.T) {
	e := newFavCountriesEnv(t)
	require.Equal(t, http.StatusOK, e.do(t, e.a, "PATCH", `{"favorite_countries":["FR"]}`).Code)
	w := e.do(t, e.a, "PATCH", `{"favorite_countries":[]}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Equal(t, []any{}, favRaw(t, w))
	assert.Equal(t, []any{}, favRaw(t, e.do(t, e.a, "GET", "")))
}

func TestFavoriteCountries_Validation(t *testing.T) {
	twentyOne := make([]string, 0, 21)
	for _, c := range strings.Fields("AD AE AF AG AI AL AM AO AQ AR AS AT AU AW AX AZ BA BB BD BE BF") {
		twentyOne = append(twentyOne, `"`+c+`"`)
	}
	twenty := strings.Join(twentyOne[:20], ",")

	cases := []struct {
		name, body string
		status     int
		reason     string
	}{
		{"unknown code", `{"favorite_countries":["US","XX"]}`, 400, "validation_invalid"},
		{"user-assigned code", `{"favorite_countries":["XK"]}`, 400, "validation_invalid"},
		{"lower case", `{"favorite_countries":["us"]}`, 400, "validation_invalid"},
		{"three letters", `{"favorite_countries":["USA"]}`, 400, "validation_invalid"},
		{"empty string", `{"favorite_countries":[""]}`, 400, "validation_invalid"},
		{"duplicate", `{"favorite_countries":["US","FR","US"]}`, 400, "validation_invalid"},
		{"21 codes", `{"favorite_countries":[` + strings.Join(twentyOne, ",") + `]}`, 400, "validation_max"},
		{"absent field is not a clear", `{}`, 400, "validation_missing_field"},
		{"null is not a clear", `{"favorite_countries":null}`, 400, "validation_missing_field"},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			e := newFavCountriesEnv(t)
			require.Equal(t, http.StatusOK, e.do(t, e.a, "PATCH", `{"favorite_countries":["DE"]}`).Code)
			requireReason(t, e.do(t, e.a, "PATCH", c.body), c.status, c.reason)
			assert.Equal(t, []any{"DE"}, favRaw(t, e.do(t, e.a, "GET", "")), "a rejected write changes nothing")
		})
	}

	t.Run("exactly 20 is accepted", func(t *testing.T) {
		e := newFavCountriesEnv(t)
		w := e.do(t, e.a, "PATCH", `{"favorite_countries":[`+twenty+`]}`)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())
		assert.Len(t, favRaw(t, w), 20)
	})
}

// Ownership: a write by one account never reads or writes another's list, and
// the write leaves every other account column alone.
func TestFavoriteCountries_ScopedByUserID(t *testing.T) {
	e := newFavCountriesEnv(t)
	require.Equal(t, http.StatusOK, e.do(t, e.a, "PATCH", `{"favorite_countries":["JP"]}`).Code)
	require.Equal(t, http.StatusOK, e.do(t, e.b, "PATCH", `{"favorite_countries":["BR","IN"]}`).Code)

	assert.Equal(t, []any{"JP"}, favRaw(t, e.do(t, e.a, "GET", "")))
	assert.Equal(t, []any{"BR", "IN"}, favRaw(t, e.do(t, e.b, "GET", "")))

	// Clearing A's list leaves B's untouched.
	require.Equal(t, http.StatusOK, e.do(t, e.a, "PATCH", `{"favorite_countries":[]}`).Code)
	assert.Equal(t, []any{"BR", "IN"}, favRaw(t, e.do(t, e.b, "GET", "")))

	var a models.User
	require.NoError(t, e.db.First(&a, e.a.ID).Error)
	assert.Equal(t, e.a.Password, a.Password, "a column-scoped write never rewrites the password hash")
	assert.Equal(t, e.a.Language, a.Language)
}

func TestFavoriteCountries_NoSignedInUser(t *testing.T) {
	_, router := setupRouter(t)
	router.Use(func(c *gin.Context) { c.Set("userID", "not-a-number"); c.Next() })
	router.GET("/anon", GetFavoriteCountries)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, rawRequest("GET", "/anon", "", ""))
	assert.Equal(t, http.StatusUnauthorized, w.Code)
}

// Error paths: a failing database is a 500 on both verbs (and a rejected
// write is not reported as success); an unvalidated body never reaches the
// handler's logic.
func TestFavoriteCountries_DatabaseFailureIs500(t *testing.T) {
	e := newFavCountriesEnv(t)
	logtest.AllowWarnings(t, "the path under test legitimately logs a database error")
	dbtest.HideTable(t, e.db, "users")
	assert.Equal(t, http.StatusInternalServerError, e.do(t, e.a, "GET", "").Code)
	assert.Equal(t, http.StatusInternalServerError, e.do(t, e.a, "PATCH", `{"favorite_countries":["US"]}`).Code)
}

func TestFavoriteCountries_PatchWithoutValidatedBodyIsRejected(t *testing.T) {
	_, router := setupRouter(t)
	router.PATCH("/raw", UpdateFavoriteCountries) // validation middleware not installed
	w := httptest.NewRecorder()
	router.ServeHTTP(w, rawRequest("PATCH", "/raw", `{"favorite_countries":["US"]}`, ""))
	assert.GreaterOrEqual(t, w.Code, 400)
}

func TestFavoriteCountries_PatchWithoutSignedInUser(t *testing.T) {
	_, router := setupRouter(t)
	router.Use(func(c *gin.Context) { c.Set("userID", "not-a-number"); c.Next() })
	router.PATCH("/anon", withValidated(func() any { return &models.FavoriteCountriesInput{} }), UpdateFavoriteCountries)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, rawRequest("PATCH", "/anon", `{"favorite_countries":[]}`, ""))
	assert.Equal(t, http.StatusUnauthorized, w.Code)
}
