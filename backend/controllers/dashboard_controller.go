package controllers

import (
	"mycorrhizal/models"
	"mycorrhizal/services"
	"net/http"
	"strings"
	"time"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// GetDashboard returns the M3 "today/overview" composite
// (M3): upcoming
// birthdays, a handful of random contacts, the user's favorites (issue
// #173), upcoming reminders (with the contact's display name embedded,
// N+1-free), and overdue cadences — the five blocks the web DashboardPage
// used to fire separately (plus a per-reminder contact fetch), and the
// single call the Android client's
// three background pollers (ReminderNotificationWorker, CadenceCheckWorker,
// BirthdayCheckWorker) can share.
//
// Read-only, no writes, no cache — a pure aggregation of the same
// per-user-scoped queries the individual endpoints already run, following
// the N2 briefing composite's pattern (briefing_controller.go).
func GetDashboard(c *gin.Context) {
	// Bound to the request context (issue #1791): a disconnected or timed-out
	// client must stop the aggregation, not leave it burning CPU.
	db := requestDB(c)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	now, ok := viewerNow(c)
	if !ok {
		return
	}

	birthdays, err := services.GetUpcomingBirthdaysWithOptions(db, userID, now, birthdayOptions(c))
	if err != nil {
		abortQueryFailure(c, "Failed to retrieve upcoming birthdays", err)
		return
	}

	randomContacts, err := fetchRandomContacts(db, userID, now)
	if err != nil {
		abortQueryFailure(c, "Failed to retrieve contacts", err)
		return
	}

	favoriteContacts, err := fetchFavoriteContacts(db, userID)
	if err != nil {
		abortQueryFailure(c, "Failed to retrieve favorite contacts", err)
		return
	}

	reminders, err := services.GetUpcomingReminders(db, userID, now)
	if err != nil {
		abortQueryFailure(c, "Failed to retrieve reminders", err)
		return
	}
	remindersTotal := len(reminders)
	reminders = capDashboardSection(reminders)
	dashboardReminders := attachReminderContactNames(db, userID, reminders)

	overdue, err := services.ListOverdueCadences(db, userID, cadenceNow(c))
	if err != nil {
		abortQueryFailure(c, "Failed to compute overdue cadences", err)
		return
	}
	overdueTotal := len(overdue)
	overdue = capDashboardSection(overdue)

	reachOutSuggestions, err := services.ListReachOutSuggestions(db, userID)
	if err != nil {
		abortQueryFailure(c, "Failed to load reach-out suggestions", err)
		return
	}
	reachOutTotal := len(reachOutSuggestions)
	reachOutSuggestions = capDashboardSection(reachOutSuggestions)

	syncConflicts, err := services.ListContactSyncConflicts(db, userID)
	if err != nil {
		abortQueryFailure(c, "Failed to load sync conflicts", err)
		return
	}
	syncConflictsTotal := len(syncConflicts)
	syncConflicts = capDashboardSection(syncConflicts)

	dataDecayOverdue, err := services.ListOverdueDataDecayPolicies(db, userID, now)
	if err != nil {
		abortQueryFailure(c, "Failed to compute overdue data decay policies", err)
		return
	}
	dataDecayTotal := len(dataDecayOverdue)
	dataDecayOverdue = capDashboardSection(dataDecayOverdue)

	birthdaysTotal := len(birthdays)
	birthdays = capDashboardSection(birthdays)

	summary, err := fetchDashboardSummaryCounts(db, userID, now)
	if err != nil {
		abortQueryFailure(c, "Failed to count dashboard summary", err)
		return
	}

	resp := models.DashboardResponse{
		Birthdays:                 birthdays,
		RandomContacts:            randomContacts,
		UpcomingReminders:         dashboardReminders,
		Overdue:                   toDashboardOverdueCadences(overdue),
		Favorites:                 favoriteContacts,
		ReachOutSuggestions:       reachOutSuggestions,
		ContactSyncConflicts:      syncConflicts,
		DataDecayOverdue:          toDashboardOverdueDataDecay(dataDecayOverdue),
		BirthdaysTotal:            birthdaysTotal,
		UpcomingRemindersTotal:    remindersTotal,
		OverdueTotal:              overdueTotal,
		ReachOutSuggestionsTotal:  reachOutTotal,
		ContactSyncConflictsTotal: syncConflictsTotal,
		DataDecayOverdueTotal:     dataDecayTotal,
		ContactsTotal:             summary.contacts,
		FavoritesTotal:            summary.favorites,
		RemindersDueWeekTotal:     summary.remindersDueWeek,
	}
	normalizeDashboardSlices(&resp)

	c.JSON(http.StatusOK, resp)
}

type dashboardSummaryCounts struct {
	contacts, favorites, remindersDueWeek int
}

// fetchDashboardSummaryCounts backs the summary strip (issue #3254). All three
// counts are scoped by user_id. Contacts carry no row-level sensitivity (it is
// per address/field), so "non-archived" is exactly the contacts list's default
// total. The reminder window runs from the start of the viewer's today through
// the end of day 7 (exclusive start of day 8), in the zone of `now`.
func fetchDashboardSummaryCounts(db *gorm.DB, userID uint, now time.Time) (dashboardSummaryCounts, error) {
	var out dashboardSummaryCounts
	var due int64
	// One aggregate query for both contact counts keeps the composite inside
	// its query budget (TestGetDashboard_QueryCountIsBounded).
	var counts struct{ Contacts, Favorites int64 }
	if err := db.Model(&models.Contact{}).
		Select("COUNT(*) AS contacts, COALESCE(SUM(CASE WHEN is_favorite THEN 1 ELSE 0 END), 0) AS favorites").
		Where("user_id = ? AND archived = ?", userID, false).
		Scan(&counts).Error; err != nil {
		return out, err
	}
	start := time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, now.Location())
	end := start.AddDate(0, 0, 8)
	if err := db.Model(&models.Reminder{}).
		Where("user_id = ? AND completed = ? AND remind_at >= ? AND remind_at < ?", userID, false, start, end).
		Count(&due).Error; err != nil {
		return out, err
	}
	return dashboardSummaryCounts{int(counts.Contacts), int(counts.Favorites), int(due)}, nil
}

// DashboardSectionLimit caps every list block of the dashboard composite
// (issue #1791). The blocks are each "what needs attention", not "everything
// there is": an account with thousands of overdue cadences or pending
// suggestions made the dashboard ship -- and the page render -- ~15k DOM
// nodes. The response carries each block's pre-cap `*_total` so a client can
// say "showing 25 of N" and point at the full list endpoint.
const DashboardSectionLimit = 25

// capDashboardSection truncates a dashboard block to DashboardSectionLimit,
// keeping the service's own ordering (most overdue / newest / soonest first),
// so the cap keeps the most urgent rows.
func capDashboardSection[T any](items []T) []T {
	if len(items) > DashboardSectionLimit {
		return items[:DashboardSectionLimit]
	}
	return items
}

// fetchRandomContacts mirrors GetContactsRandom's query exactly
// (contact_controller.go) — same field selection, same archived filter, same
// RANDOM() ordering — so the dashboard composite's block is identical to
// what GET /contacts/random returns today. Issue #1761 adds the relationship
// signal (last interaction / cadence due) the "Stay in Touch" card renders as
// its reason subtitle, derived in the same bulk query shape as the cadence
// view rather than one query per contact.
func fetchRandomContacts(db *gorm.DB, userID uint, now time.Time) ([]models.DashboardRandomContact, error) {
	selectedFields := []string{"ID", "firstname", "lastname", "nickname", "circles", "photo_thumbnail", "vcard_uid"}

	var contacts []models.Contact
	query := services.ExcludeSelfContact(
		db.Model(&models.Contact{}).Where("user_id = ?", userID).Where("archived = ?", false),
		userID,
	).
		Select(selectedFields).
		Order("RANDOM()").
		Limit(5)

	if err := query.Find(&contacts).Error; err != nil {
		return nil, err
	}

	relationships, err := services.ContactRelationships(db, userID, contacts, now)
	if err != nil {
		return nil, err
	}

	responses := make([]models.DashboardRandomContact, len(contacts))
	for i, contact := range contacts {
		rel := relationships[contact.VCardUID]
		response := models.DashboardRandomContact{
			ContactResponse: models.ContactResponse{
				Contact:        contact,
				PhotoThumbnail: contact.PhotoThumbnail,
			},
		}
		response.Relationship = models.DashboardContactRelationship{
			HasCadence:               rel.HasCadence,
			DaysSinceLastInteraction: rel.DaysSinceLastInteraction,
			DaysUntilDue:             rel.DaysUntilDue,
		}
		responses[i] = response
	}
	return responses, nil
}

// fetchFavoriteContacts returns up to limit non-archived favorites, ordered
// by name — the dashboard's quick-access favorites block (issue #173). Same
// field selection shape as fetchRandomContacts so the two blocks render
// identically; is_favorite is included in the projection so the flag is
// actually true on the wire (not GORM's zero-value false).
func fetchFavoriteContacts(db *gorm.DB, userID uint) ([]models.ContactResponse, error) {
	const limit = 10
	selectedFields := []string{"ID", "firstname", "lastname", "nickname", "circles", "photo_thumbnail", "is_favorite"}

	var contacts []models.Contact
	query := db.Model(&models.Contact{}).Where("user_id = ?", userID).
		Where("archived = ?", false).
		Where("is_favorite = ?", true).
		Select(selectedFields).
		Order("sort_name ASC, id ASC").
		Limit(limit)

	if err := query.Find(&contacts).Error; err != nil {
		return nil, err
	}

	responses := make([]models.ContactResponse, len(contacts))
	for i, contact := range contacts {
		responses[i] = models.ContactResponse{
			Contact:        contact,
			PhotoThumbnail: contact.PhotoThumbnail,
		}
	}
	return responses, nil
}

// attachReminderContactNames batch-resolves each reminder's contact display
// name in one query (design decision 2: nickname-preferred, falling back to
// firstname+lastname — the exact rule DashboardPage.tsx's getContactName
// used client-side). Deliberately separate from
// services.loadReminderContactNames (notification_service.go), which has no
// nickname preference — that helper serves push/email body text, a
// different, already-shipped convention this endpoint must not perturb.
func attachReminderContactNames(db *gorm.DB, userID uint, reminders []models.Reminder) []models.DashboardReminder {
	contactIDs := make([]uint, 0, len(reminders))
	for _, r := range reminders {
		if r.ContactID != nil {
			contactIDs = append(contactIDs, *r.ContactID)
		}
	}

	nameByID := make(map[uint]string, len(contactIDs))
	if len(contactIDs) > 0 {
		var contacts []models.Contact
		if err := db.Where("user_id = ? AND id IN ?", userID, contactIDs).Find(&contacts).Error; err == nil {
			for _, c := range contacts {
				name := strings.TrimSpace(c.Firstname + " " + c.Lastname)
				if c.Nickname != "" {
					name = strings.TrimSpace(c.Nickname + " " + c.Lastname)
				}
				nameByID[c.ID] = name
			}
		}
	}

	result := make([]models.DashboardReminder, len(reminders))
	for i, r := range reminders {
		result[i] = models.DashboardReminder{Reminder: r}
		if r.ContactID != nil {
			result[i].ContactName = nameByID[*r.ContactID]
		}
	}
	return result
}

// toDashboardOverdueCadences converts services.OverdueCadence to the
// models-local mirror DashboardResponse's wire shape uses (see
// models.DashboardOverdueCadence's doc comment for why).
func toDashboardOverdueCadences(overdue []services.OverdueCadence) []models.DashboardOverdueCadence {
	result := make([]models.DashboardOverdueCadence, len(overdue))
	for i, o := range overdue {
		result[i] = models.DashboardOverdueCadence{
			Policy: o.Policy,
			Health: models.BriefingCadenceHealth{
				HasQualifyingInteraction: o.Health.HasQualifyingInteraction,
				LastInteraction:          o.Health.LastInteraction,
				NextDue:                  o.Health.NextDue,
				OverdueBy:                o.Health.OverdueBy,
				Ambient:                  o.Health.Ambient,
				AmbientReason:            o.Health.AmbientReason,
			},
			ContactID:      o.ContactID,
			ContactName:    o.ContactName,
			PhotoThumbnail: o.PhotoThumbnail,
		}
	}
	return result
}

// toDashboardOverdueDataDecay converts services.OverdueDataDecayPolicy to
// the models-local mirror DashboardResponse's wire shape uses (see
// models.DashboardOverdueDataDecay's doc comment for why). Mirrors
// toDashboardOverdueCadences.
func toDashboardOverdueDataDecay(overdue []services.OverdueDataDecayPolicy) []models.DashboardOverdueDataDecay {
	result := make([]models.DashboardOverdueDataDecay, len(overdue))
	for i, o := range overdue {
		result[i] = models.DashboardOverdueDataDecay{
			Policy: o.Policy,
			Health: models.DataDecayHealth{
				NextDue:   o.Health.NextDue,
				OverdueBy: o.Health.OverdueBy,
			},
			ContactID:      o.ContactID,
			ContactName:    o.ContactName,
			PhotoThumbnail: o.PhotoThumbnail,
		}
	}
	return result
}

// normalizeDashboardSlices replaces every nil block with an empty slice so
// the response always serializes as `[]`, never `null`/absent — the same
// normalizeBriefingSlices discipline briefing_controller.go documents
// (CLAUDE.md frontend trap 8).
func normalizeDashboardSlices(resp *models.DashboardResponse) {
	if resp.Birthdays == nil {
		resp.Birthdays = []models.Birthday{}
	}
	if resp.RandomContacts == nil {
		resp.RandomContacts = []models.DashboardRandomContact{}
	}
	if resp.UpcomingReminders == nil {
		resp.UpcomingReminders = []models.DashboardReminder{}
	}
	if resp.Overdue == nil {
		resp.Overdue = []models.DashboardOverdueCadence{}
	}
	if resp.Favorites == nil {
		resp.Favorites = []models.ContactResponse{}
	}
	if resp.ReachOutSuggestions == nil {
		resp.ReachOutSuggestions = []models.ReachOutSuggestionResponse{}
	}
	if resp.ContactSyncConflicts == nil {
		resp.ContactSyncConflicts = []models.ContactSyncConflictResponse{}
	}
	if resp.DataDecayOverdue == nil {
		resp.DataDecayOverdue = []models.DashboardOverdueDataDecay{}
	}
}
