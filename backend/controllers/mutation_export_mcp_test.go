package controllers

// Edges of the CSV backup and the MCP read tools, written to raise the
// controllers-export-csv and controllers-mcp mutation floors (issue #4596).

import (
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestExportData_ContactlessRowsFlagsAndFoodPreferences(t *testing.T) {
	db, router := setupRouter(t)
	var user models.User
	require.NoError(t, db.Where("username = ?", "tester").First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Byron"}
	require.NoError(t, db.Create(&contact).Error)
	at := time.Date(2026, 11, 7, 12, 0, 0, 0, time.UTC)
	yes, no := true, false

	require.NoError(t, db.Create(&models.Note{UserID: user.ID, Content: "loose note", Date: at}).Error)
	require.NoError(t, db.Create(&models.Note{UserID: user.ID, ContactID: &contact.ID, Content: "linked note", Date: at}).Error)
	require.NoError(t, db.Create(&models.Reminder{UserID: user.ID, ContactID: &contact.ID, Message: "linked reminder",
		RemindAt: at, ByMail: &yes, ReoccurFromCompletion: &no}).Error)
	require.NoError(t, db.Create(&models.Reminder{UserID: user.ID, ContactID: &contact.ID, Message: "plain reminder",
		RemindAt: at, ByMail: &no, ReoccurFromCompletion: &yes}).Error)
	require.NoError(t, db.Create(&models.Preference{UserID: user.ID, EntityID: contact.VCardUID,
		Category: models.PreferenceCategoryFood, Key: "like", Value: "Olives"}).Error)
	require.NoError(t, db.Create(&models.Preference{UserID: user.ID, EntityID: contact.VCardUID,
		Category: "music", Key: "like", Value: "Harpsichord"}).Error)

	router.GET("/export", ExportData)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/export", nil))
	require.Equal(t, http.StatusOK, w.Code)
	body := w.Body.String()

	line := func(marker string) string {
		for _, l := range strings.Split(body, "\n") {
			if strings.Contains(l, marker) {
				return l
			}
		}
		t.Fatalf("no line containing %q", marker)
		return ""
	}
	assert.Contains(t, line("loose note"), ",,,loose note,")
	assert.Contains(t, line("linked note"), "Ada Byron")
	assert.Contains(t, line("linked reminder"), "Ada Byron")
	assert.Contains(t, line("linked reminder"), ",true,false,false,")
	assert.Contains(t, line("plain reminder"), ",false,true,false,")

	contacts := body[:strings.Index(body, "=== NOTES")]
	assert.Contains(t, contacts, "Olives", "food preferences have a column on the contact row")
	row := ""
	for _, l := range strings.Split(contacts, "\n") {
		if strings.Contains(l, "Olives") {
			row = l
			break
		}
	}
	assert.NotContains(t, row, "Harpsichord", "other categories are not in the food column")
}

func TestMCP_SearchTermOfExactlyTheMaximumIsAccepted(t *testing.T) {
	f := newMCPFixture(t)
	res := f.call(t, f.alice.ID, "search_contacts", map[string]any{"query": strings.Repeat("a", services.MaxSearchTermLen)})
	assert.False(t, res.isError, res.text)
}

func TestMCP_EmptyTimelineIsAnEmptyList(t *testing.T) {
	f := newMCPFixture(t)
	contact := seedMCPContacts(t, f.db, f.alice.ID, 1, "Tl")[0]
	res := f.call(t, f.alice.ID, "list_timeline", map[string]any{"contact_id": contact.ID})
	require.False(t, res.isError, res.text)
	assert.Equal(t, []any{}, res.structured["items"])
}

func TestMCP_ListContactsExactPageHasNoCursor(t *testing.T) {
	f := newMCPFixture(t)
	seedMCPContacts(t, f.db, f.alice.ID, 3, "Pg")
	res := f.call(t, f.alice.ID, "list_contacts", map[string]any{"limit": 3})
	require.False(t, res.isError, res.text)
	assert.Len(t, res.structured["contacts"], 3)
	assert.Empty(t, res.structured["next_cursor"])
}
