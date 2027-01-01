package controllers

import (
	"encoding/json"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// dashboardTestNow pins the dashboard handler's clock for date-sensitive
// fixtures (birthdays, reminders, cadence/data-decay windows).
var dashboardTestNow = time.Date(2026, time.June, 15, 12, 0, 0, 0, time.UTC)

// TestGetDashboard_EmptyBlocksSerializeAsArrays pins the M3 composite's most
// likely regression: every collection block must serialize as `[]`, never
// `null`/absent, on a brand-new account with no data (CLAUDE.md frontend
// trap 8 — the exact bug that broke the N2 prep view once already). Assert
// on the raw JSON, since decoding into the Go struct makes "absent" and `[]`
// indistinguishable.
func TestGetDashboard_EmptyBlocksSerializeAsArrays(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/dashboard", GetDashboard)
	_ = db

	req, _ := http.NewRequest("GET", "/dashboard", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)

	var raw map[string]json.RawMessage
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &raw))

	for _, key := range []string{"birthdays", "random_contacts", "upcoming_reminders", "overdue", "favorites", "reach_out_suggestions", "contact_sync_conflicts", "data_decay_overdue"} {
		block, present := raw[key]
		require.Truef(t, present, "block %q must be present in the response even when empty", key)
		assert.JSONEqf(t, "[]", string(block), "block %q must serialize as an empty array, not null", key)
	}
}

// TestGetDashboard_PopulatedComposesAllBlocks seeds one of each block's
// source data and asserts the composite surfaces it, including a reminder's
// contact_name resolving without a second fetch (design decision 2).
func TestGetDashboard_PopulatedComposesAllBlocks(t *testing.T) {
	db, router := setupRouterWithClock(t, dashboardTestNow)
	router.GET("/dashboard", GetDashboard)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	// A contact with a birthday 3 days out, so it lands in both the
	// birthdays block and (via its reminder) the reminders block.
	birthday := dashboardTestNow.AddDate(0, 0, 3)
	contact := models.Contact{
		UserID: user.ID, Firstname: "Nick", Lastname: "Name", Nickname: "Nicky",
		Birthday: birthday.Format("2006-01-02"),
	}
	require.NoError(t, db.Create(&contact).Error)

	reminder := models.Reminder{
		UserID: user.ID, ContactID: &contact.ID, Message: "Call about the trip",
		RemindAt: dashboardTestNow.AddDate(0, 0, 1), Recurrence: "once",
	}
	require.NoError(t, db.Create(&reminder).Error)

	// Overdue cadence: last qualifying interaction ~40 days ago, 30-day
	// interval (mirrors TestGetOverdueCadences's setup in
	// cadence_controller_test.go).
	oldActivity := models.Activity{
		UserID: user.ID, Title: "Last call", Date: dashboardTestNow.AddDate(0, 0, -40),
		Type: models.InteractionTypeCall, Contacts: []models.Contact{contact},
	}
	require.NoError(t, db.Create(&oldActivity).Error)
	require.NoError(t, db.Create(&models.CadencePolicy{UserID: user.ID, EntityID: contact.VCardUID, TargetIntervalDays: 30}).Error)

	// Overdue data decay policy (issue #352): created 40 days ago, 30-day
	// interval, never verified -- the baseline is created_at.
	decayPolicy := models.DataDecayPolicy{UserID: user.ID, EntityID: contact.VCardUID, IntervalDays: 30, Active: true}
	require.NoError(t, db.Create(&decayPolicy).Error)
	require.NoError(t, db.Model(&decayPolicy).UpdateColumn("created_at", dashboardTestNow.AddDate(0, 0, -40)).Error)

	req, _ := http.NewRequest("GET", "/dashboard", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)

	var resp models.DashboardResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))

	require.Len(t, resp.Birthdays, 1)
	assert.Equal(t, contact.ID, resp.Birthdays[0].ContactID)

	require.Len(t, resp.UpcomingReminders, 1)
	assert.Equal(t, "Nicky Name", resp.UpcomingReminders[0].ContactName)
	assert.Equal(t, "Call about the trip", resp.UpcomingReminders[0].Message)

	require.Len(t, resp.Overdue, 1)
	assert.Equal(t, contact.VCardUID, resp.Overdue[0].Policy.EntityID)
	assert.Equal(t, contact.ID, resp.Overdue[0].ContactID)

	require.Len(t, resp.DataDecayOverdue, 1)
	assert.Equal(t, contact.VCardUID, resp.DataDecayOverdue[0].Policy.EntityID)
	assert.Equal(t, contact.ID, resp.DataDecayOverdue[0].ContactID)
	assert.True(t, resp.DataDecayOverdue[0].Health.OverdueBy > 0)
}

// TestGetDashboard_SyncConflictsBlock seeds a pending CardDAV sync conflict
// (issue #395) and asserts the composite surfaces it, enriched with the
// contact's name.
func TestGetDashboard_SyncConflictsBlock(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/dashboard", GetDashboard)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	contact := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace"}
	require.NoError(t, db.Create(&contact).Error)
	sub := models.ContactSubscription{UserID: user.ID, Name: "Work", URL: "https://example.com/dav/"}
	require.NoError(t, db.Create(&sub).Error)
	require.NoError(t, db.Create(&models.ContactSyncConflict{
		UserID: user.ID, SubscriptionID: sub.ID, ContactID: contact.ID,
		Field: models.SyncConflictFieldPhone, LocalValue: `[{"value":"555-0100"}]`, RemoteValue: "[]",
		Status: models.SyncConflictStatusPending,
	}).Error)

	req, _ := http.NewRequest("GET", "/dashboard", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)

	var resp models.DashboardResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	require.Len(t, resp.ContactSyncConflicts, 1)
	assert.Equal(t, contact.ID, resp.ContactSyncConflicts[0].ContactID)
	assert.Equal(t, "Ada Lovelace", resp.ContactSyncConflicts[0].ContactName)
	assert.Equal(t, models.SyncConflictFieldPhone, resp.ContactSyncConflicts[0].Field)
}

// TestGetDashboard_ScopedToUser confirms every block is scoped by the
// requesting user (CLAUDE.md trap 5) — a second user's data must never
// appear.
func TestGetDashboard_ScopedToUser(t *testing.T) {
	db, router := setupRouterWithClock(t, dashboardTestNow)
	router.GET("/dashboard", GetDashboard)

	otherUser := models.User{Username: "other-dash", Password: "x", Email: "other-dash@example.com"}
	require.NoError(t, db.Create(&otherUser).Error)

	birthday := dashboardTestNow.AddDate(0, 0, 3)
	othersContact := models.Contact{UserID: otherUser.ID, Firstname: "Not", Lastname: "Yours", Birthday: birthday.Format("2006-01-02")}
	require.NoError(t, db.Create(&othersContact).Error)
	othersReminder := models.Reminder{
		UserID: otherUser.ID, ContactID: &othersContact.ID, Message: "Not yours either",
		RemindAt: dashboardTestNow.AddDate(0, 0, 1), Recurrence: "once",
	}
	require.NoError(t, db.Create(&othersReminder).Error)

	req, _ := http.NewRequest("GET", "/dashboard", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)

	var resp models.DashboardResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))

	assert.Empty(t, resp.Birthdays)
	assert.Empty(t, resp.UpcomingReminders)
	assert.Empty(t, resp.RandomContacts)
	assert.Empty(t, resp.Favorites)
}

// TestGetDashboard_FavoritesBlock seeds favorites (live and archived) and
// plain contacts, and asserts the favorites block surfaces exactly the live
// favorites in name order — and that non-favorites and archived favorites
// never leak in (issue #173).
func TestGetDashboard_FavoritesBlock(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/dashboard", GetDashboard)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	zebra := models.Contact{UserID: user.ID, Firstname: "Zebra", IsFavorite: true}
	alpha := models.Contact{UserID: user.ID, Firstname: "Alpha", IsFavorite: true}
	plain := models.Contact{UserID: user.ID, Firstname: "Plain"}
	archivedFav := models.Contact{UserID: user.ID, Firstname: "Arch", IsFavorite: true, Archived: true}
	require.NoError(t, db.Create(&zebra).Error)
	require.NoError(t, db.Create(&alpha).Error)
	require.NoError(t, db.Create(&plain).Error)
	require.NoError(t, db.Create(&archivedFav).Error)

	// Another user's favorite must not leak in (CLAUDE.md trap 5).
	other := models.User{Username: "other-dash-fav", Password: "x", Email: "other-dash-fav@example.com"}
	require.NoError(t, db.Create(&other).Error)
	require.NoError(t, db.Create(&models.Contact{UserID: other.ID, Firstname: "Theirs", IsFavorite: true}).Error)

	req, _ := http.NewRequest("GET", "/dashboard", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)

	var resp models.DashboardResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))

	require.Len(t, resp.Favorites, 2, "only the caller's live favorites")
	assert.Equal(t, "Alpha", resp.Favorites[0].Firstname, "favorites must be name-ordered")
	assert.Equal(t, "Zebra", resp.Favorites[1].Firstname)
	assert.True(t, resp.Favorites[0].IsFavorite, "the wire flag must be true for a favorite")
}

// TestGetDashboard_DataDecayQueryFails fault-injects (dbtest.HideTable) a
// failure in services.ListOverdueDataDecayPolicies -- the last of the
// composite's eight per-block queries -- and pins that GetDashboard aborts
// with a 500 rather than silently dropping the block, mirroring the error
// contract every other block already gets from apperrors.AbortWithError.
func TestGetDashboard_DataDecayQueryFails(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test (or its test config) legitimately logs: Request error")
	db, router := setupRouter(t)
	router.GET("/dashboard", GetDashboard)

	dbtest.HideTable(t, db, "data_decay_policies")

	req, _ := http.NewRequest("GET", "/dashboard", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), "overdue data decay")
}

// Issue #1791: every list block is capped server-side and reports its
// uncapped size, so the page's DOM stays bounded however much is due.
func TestGetDashboard_CapsListBlocksAndReportsTotals(t *testing.T) {
	db, router := setupRouterWithClock(t, dashboardTestNow)
	router.GET("/dashboard", GetDashboard)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	contact := models.Contact{UserID: user.ID, Firstname: "Cap"}
	require.NoError(t, db.Create(&contact).Error)
	total := DashboardSectionLimit + 7
	for i := 0; i < total; i++ {
		require.NoError(t, db.Create(&models.Reminder{
			UserID: user.ID, ContactID: &contact.ID, Message: "due", Recurrence: "once", RemindAt: dashboardTestNow.Add(time.Duration(i+1) * time.Hour),
		}).Error)
	}

	req, _ := http.NewRequest("GET", "/dashboard", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var resp models.DashboardResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Len(t, resp.UpcomingReminders, DashboardSectionLimit)
	assert.Equal(t, total, resp.UpcomingRemindersTotal)
	// The cap keeps the service ordering: soonest first.
	assert.True(t, resp.UpcomingReminders[0].RemindAt.Before(resp.UpcomingReminders[1].RemindAt))
	// Untruncated blocks report their true size.
	assert.Equal(t, 0, resp.OverdueTotal)
	assert.Equal(t, 0, resp.BirthdaysTotal)
}

func TestCapDashboardSection(t *testing.T) {
	assert.Len(t, capDashboardSection(make([]int, DashboardSectionLimit)), DashboardSectionLimit)
	assert.Len(t, capDashboardSection(make([]int, DashboardSectionLimit+1)), DashboardSectionLimit)
	assert.Empty(t, capDashboardSection([]int(nil)))
}

// TestGetDashboard_RandomContactsCarryRelationshipReason pins issue #1761's
// wire contract for the Stay in Touch cards: each random contact carries the
// day-count signal the client renders as its reason subtitle, derived from
// the same cadence computation as the cadence view. The day counts are
// computed against the injected clock, and an absent value (no policy / no
// interaction) is omitted rather than serialized as a misleading 0.
func TestGetDashboard_RandomContactsCarryRelationshipReason(t *testing.T) {
	instant := time.Date(2026, 1, 31, 12, 0, 0, 0, time.UTC)
	setTimeNow(t, instant)

	db, _ := setupRouter(t)
	userID := seedUserID(t, db)

	// Overdue: last interaction Dec 15, 30-day interval -> due Jan 14 (17 days ago).
	due := models.Contact{UserID: userID, Firstname: "Due", Lastname: "Cadence"}
	require.NoError(t, db.Create(&due).Error)
	require.NoError(t, db.Create(&models.Activity{
		UserID: userID, Title: "Last call", Date: time.Date(2025, 12, 15, 10, 0, 0, 0, time.UTC),
		Type: models.InteractionTypeCall, Contacts: []models.Contact{due},
	}).Error)
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: userID, EntityID: due.VCardUID, TargetIntervalDays: 30,
	}).Error)

	// No policy, but a qualifying interaction 10 days ago.
	recent := models.Contact{UserID: userID, Firstname: "Recent", Lastname: "Talk"}
	require.NoError(t, db.Create(&recent).Error)
	require.NoError(t, db.Create(&models.Activity{
		UserID: userID, Title: "Dinner", Date: time.Date(2026, 1, 21, 10, 0, 0, 0, time.UTC),
		Type: models.InteractionTypeMeal, Contacts: []models.Contact{recent},
	}).Error)

	router := zoneRouter(t, db, "UTC")
	router.GET("/dashboard", GetDashboard)

	req, _ := http.NewRequest("GET", "/dashboard", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	var resp models.DashboardResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	require.Len(t, resp.RandomContacts, 2)

	byName := map[string]models.DashboardRandomContact{}
	for _, c := range resp.RandomContacts {
		byName[c.Firstname] = c
	}

	dueRel := byName["Due"].Relationship
	assert.True(t, dueRel.HasCadence)
	require.NotNil(t, dueRel.DaysSinceLastInteraction)
	assert.Equal(t, 47, *dueRel.DaysSinceLastInteraction)
	require.NotNil(t, dueRel.DaysUntilDue)
	assert.Equal(t, -17, *dueRel.DaysUntilDue, "overdue is a negative days-until-due")

	recentRel := byName["Recent"].Relationship
	assert.False(t, recentRel.HasCadence)
	require.NotNil(t, recentRel.DaysSinceLastInteraction)
	assert.Equal(t, 10, *recentRel.DaysSinceLastInteraction)
	assert.Nil(t, recentRel.DaysUntilDue)

	// Raw-JSON pin for the optional field's shape: absent, not null, when no
	// policy anchors a due date. Decoding into the struct cannot tell them apart.
	var raw struct {
		RandomContacts []struct {
			Firstname    string         `json:"firstname"`
			Relationship map[string]any `json:"relationship"`
		} `json:"random_contacts"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &raw))
	for _, c := range raw.RandomContacts {
		if c.Firstname != "Recent" {
			continue
		}
		require.NotNil(t, c.Relationship, "relationship must be present on every random contact")
		_, present := c.Relationship["days_until_due"]
		assert.False(t, present, "days_until_due must be omitted when absent, not serialized as 0/null")
	}
}

// TestGetDashboard_RandomContactReasonQueryFails pins that a failure deriving
// the random contacts' relationship reason aborts the composite instead of
// rendering cards with a fabricated "no interactions" subtitle.
func TestGetDashboard_RandomContactReasonQueryFails(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test logs the missing-table query error")
	db, router := setupRouter(t)
	router.GET("/dashboard", GetDashboard)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	require.NoError(t, db.Create(&models.Contact{UserID: user.ID, Firstname: "Reason"}).Error)

	dbtest.HideTable(t, db, "cadence_policies")

	req, _ := http.NewRequest("GET", "/dashboard", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	require.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
	assert.Contains(t, w.Body.String(), "Failed to retrieve contacts")
}

// Issue #1793: a brand-new account's dashboard told the user to stay in touch
// with themselves. The self contact is excluded from every people-shaped block
// the dashboard composes.
func TestGetDashboard_ExcludesSelfContact(t *testing.T) {
	db, router := setupRouterWithClock(t, dashboardTestNow)
	router.GET("/dashboard", GetDashboard)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	self := models.Contact{UserID: user.ID, Firstname: "Me"}
	require.NoError(t, db.Create(&self).Error)
	require.NoError(t, db.Model(&user).Update("self_contact_vcard_uid", self.VCardUID).Error)

	// Make the self contact overdue on every block that could surface it.
	oldActivity := models.Activity{
		UserID: user.ID, Title: "Old self note", Date: dashboardTestNow.AddDate(0, 0, -40),
		Type: models.InteractionTypeCall, Contacts: []models.Contact{self},
	}
	require.NoError(t, db.Create(&oldActivity).Error)
	require.NoError(t, db.Create(&models.CadencePolicy{
		UserID: user.ID, EntityID: self.VCardUID, TargetIntervalDays: 30,
	}).Error)
	require.NoError(t, db.Create(&models.ReachOutSuggestion{
		UserID: user.ID, ContactVCardUID: self.VCardUID, Kind: models.ReachOutKindOrganization,
		OldValue: "Old", NewValue: "New", AuditEventID: 1, Status: models.ReachOutStatusPending,
	}).Error)

	req, _ := http.NewRequest("GET", "/dashboard", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)

	var resp models.DashboardResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.Empty(t, resp.RandomContacts, "self contact must not be a random Stay in Touch row")
	assert.Empty(t, resp.Overdue, "self contact must not have an overdue cadence")
	assert.Empty(t, resp.ReachOutSuggestions, "self contact must not have a reach-out suggestion")
	assert.Zero(t, resp.OverdueTotal)
	assert.Zero(t, resp.ReachOutSuggestionsTotal)
}
