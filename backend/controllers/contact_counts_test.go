package controllers

import (
	"encoding/json"
	"fmt"
	"mycorrhizal/models"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func countsGET(t *testing.T, router *gin.Engine, query string) (int, map[string]any) {
	t.Helper()
	target := "/contacts/counts"
	if query != "" {
		target += "?" + query
	}
	req, _ := http.NewRequest(http.MethodGet, target, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	var body map[string]any
	_ = json.Unmarshal(w.Body.Bytes(), &body)
	return w.Code, body
}

func listGET(t *testing.T, router *gin.Engine, query string) (int, map[string]any) {
	t.Helper()
	target := "/contacts"
	if query != "" {
		target += "?" + query
	}
	req, _ := http.NewRequest(http.MethodGet, target, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	var body map[string]any
	_ = json.Unmarshal(w.Body.Bytes(), &body)
	return w.Code, body
}

func countsRouter(t *testing.T) (*gorm.DB, *gin.Engine) {
	t.Helper()
	db, router := setupRouter(t)
	router.GET("/contacts", GetContacts)
	router.GET("/contacts/counts", GetContactCounts)
	return db, router
}

// TestGetContactCounts_EqualsListTotals is the core acceptance check: for
// every base filter the three counts equal what GET /contacts?include_total=true
// returns with the same filter plus the pill's own predicate. The list handler
// and the counts handler share parseContactListFilters/applyContactListFilters,
// so a drift between them is a bug, not a second implementation.
func TestGetContactCounts_EqualsListTotals(t *testing.T) {
	db, router := countsRouter(t)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	circle := models.Circle{UserID: user.ID, Name: "Friends"}
	require.NoError(t, db.Create(&circle).Error)

	fav := models.Contact{
		UserID: user.ID, Firstname: "Fav", Email: "fav@example.com", IsFavorite: true,
		Addresses: []models.ContactAddress{{Type: "home", Street: "1 Secret St", Sensitivity: "secret"}},
	}
	phone := models.Contact{UserID: user.ID, Firstname: "Phone", Phone: "+15550100"}
	urlOnly := models.Contact{UserID: user.ID, Firstname: "Url", URLs: []models.ContactURL{{Type: "home", Value: "https://example.com"}}}
	empty := models.Contact{UserID: user.ID, Firstname: "Empty"}
	archived := models.Contact{UserID: user.ID, Firstname: "Archived", Email: "arch@example.com", Archived: true}
	privateOnly := models.Contact{
		UserID: user.ID, Firstname: "Private", Nickname: "private-search",
		Addresses: []models.ContactAddress{{Type: "home", Street: "2 Secret St", Sensitivity: "private"}},
	}
	for _, c := range []*models.Contact{&fav, &phone, &urlOnly, &empty, &archived, &privateOnly} {
		require.NoError(t, db.Create(c).Error)
	}
	require.NoError(t, db.Create(&models.CircleMember{
		CircleID: circle.ID, UserID: user.ID, MemberVCardUID: fav.VCardUID,
	}).Error)

	// Another user's rows are structurally identical; none may be counted.
	other := models.User{Username: "counts-other", Email: "counts-other@example.com", Password: "password123"}
	require.NoError(t, db.Create(&other).Error)
	otherCircle := models.Circle{UserID: other.ID, Name: "Friends"}
	require.NoError(t, db.Create(&otherCircle).Error)
	for i := 0; i < 7; i++ {
		c := models.Contact{
			UserID: other.ID, Firstname: fmt.Sprintf("Other%d", i),
			Email: fmt.Sprintf("other%d@example.com", i), IsFavorite: i < 3,
		}
		require.NoError(t, db.Create(&c).Error)
		if i == 0 {
			require.NoError(t, db.Create(&models.CircleMember{
				CircleID: otherCircle.ID, UserID: other.ID, MemberVCardUID: c.VCardUID,
			}).Error)
		}
	}

	cases := []struct {
		name     string
		query    string
		wantAll  int
		wantFav  int
		wantInfo int
	}{
		{name: "unfiltered", query: "", wantAll: 5, wantFav: 1, wantInfo: 3},
		{name: "search", query: "search=Fav", wantAll: 1, wantFav: 1, wantInfo: 1},
		{name: "q alias", query: "q=Fav", wantAll: 1, wantFav: 1, wantInfo: 1},
		{name: "search matches nickname on a private-address contact", query: "q=private-search", wantAll: 1, wantFav: 0, wantInfo: 0},
		{name: "circle", query: "circle=Friends", wantAll: 1, wantFav: 1, wantInfo: 1},
		{name: "archived only", query: "archived=true", wantAll: 1, wantFav: 0, wantInfo: 1},
		{name: "include archived", query: "include_archived=true", wantAll: 6, wantFav: 1, wantInfo: 4},
		{name: "archived plus circle excludes both", query: "archived=true&circle=Friends", wantAll: 0, wantFav: 0, wantInfo: 0},
		{name: "include_sensitive is the owner view", query: "include_sensitive=true", wantAll: 5, wantFav: 1, wantInfo: 3},
	}

	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			code, counts := countsGET(t, router, tc.query)
			require.Equal(t, http.StatusOK, code, counts)
			assert.Equal(t, float64(tc.wantAll), counts["all"], "all")
			assert.Equal(t, float64(tc.wantFav), counts["favorites"], "favorites")
			assert.Equal(t, float64(tc.wantInfo), counts["has_contact_info"], "has_contact_info")

			pills := map[string]string{
				"all":              "",
				"favorites":        "&favorites=true",
				"has_contact_info": "&has_contact_info=true",
			}
			for pill, extra := range pills {
				q := tc.query + extra
				if tc.query == "" {
					q = strings.TrimPrefix(extra, "&")
				}
				listCode, list := listGET(t, router, q+"&limit=1&include_total=true")
				require.Equal(t, http.StatusOK, listCode, list)
				assert.Equal(t, list["total"], counts[pill],
					"%s count must equal the list include_total for %q", pill, q)
			}
		})
	}
}

// TestGetContactCounts_InvalidParamsMatchList pins that the shared parser means
// a bad filter is the same 400 with the same error envelope on both routes.
func TestGetContactCounts_InvalidParamsMatchList(t *testing.T) {
	_, router := countsRouter(t)

	long := strings.Repeat("a", 501)
	for _, query := range []string{
		"has_contact_info=maybe",
		"search=" + url.QueryEscape(long),
		"q=" + url.QueryEscape(long),
	} {
		countsCode, counts := countsGET(t, router, query)
		listCode, list := listGET(t, router, query+"&limit=1&include_total=true")
		require.Equal(t, http.StatusBadRequest, countsCode, query)
		require.Equal(t, http.StatusBadRequest, listCode, query)
		// The envelope carries a wall-clock timestamp; two requests can straddle a
		// second boundary, so compare everything but that field.
		delete(list, "timestamp")
		delete(counts, "timestamp")
		assert.Equal(t, list, counts, "counts and list must reject %q identically", query)
	}
}
