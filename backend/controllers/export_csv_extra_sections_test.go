package controllers

// Issue #3501 (parent #3463): the CSV backup's extra sections were only ever
// asserted by substring, so a mutation could change a cell's value or its
// column while the test still found the value somewhere in the file. These
// tests parse each section as real CSV, assert the header order, and assert
// the exact cell for every field the parent's survivor list names:
//
//   - Gift and ConversationAgenda ActivityID;
//   - ReminderCompletion ReminderID;
//   - personal-info meta Confidence, Last Confirmed and List As;
//   - a year-less period ("--03-15");
//   - the dangling-entity fallback (Contact ID and Contact Name both carry the
//     raw EntityID when no contact resolves it).
//
// The CSV is the owner's full-fidelity backup (issue #861), so a silently
// blank or shifted cell is data loss with no outward symptom.

import (
	"encoding/csv"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// csvExtraSectionRows returns the parsed rows of one "=== NAME ===" section,
// marker line excluded.
func csvExtraSectionRows(t *testing.T, body, marker string) [][]string {
	t.Helper()
	start := strings.Index(body, marker+"\n")
	require.GreaterOrEqual(t, start, 0, "section %s missing", marker)
	section := body[start+len(marker)+1:]
	if end := strings.Index(section, "\n=== "); end >= 0 {
		section = section[:end]
	}
	reader := csv.NewReader(strings.NewReader(section))
	reader.FieldsPerRecord = -1
	rows, err := reader.ReadAll()
	require.NoError(t, err)
	return rows
}

// csvExtraRowByKey returns the row whose keyColumn equals keyValue, as a
// header->cell map. It fails if the column or row is missing so a renamed
// header can never make the lookup silently skip an assertion.
func csvExtraRowByKey(t *testing.T, rows [][]string, keyColumn, keyValue string) map[string]string {
	t.Helper()
	require.NotEmpty(t, rows, "section must contain a header row")
	columns := make(map[string]int, len(rows[0]))
	for i, header := range rows[0] {
		columns[header] = i
	}
	keyIndex, ok := columns[keyColumn]
	require.True(t, ok, "section has no %q column: %v", keyColumn, rows[0])
	for _, row := range rows[1:] {
		if row[keyIndex] != keyValue {
			continue
		}
		cells := make(map[string]string, len(columns))
		for header, i := range columns {
			if i < len(row) {
				cells[header] = row[i]
			}
		}
		return cells
	}
	require.FailNow(t, "row not found", "no row with %s=%q in %v", keyColumn, keyValue, rows)
	return nil
}

func TestExportData_ExtraSectionsExactCells(t *testing.T) {
	db, router := setupRouter(t)
	router.GET("/export", ExportData)

	var user models.User
	require.NoError(t, db.First(&user).Error)

	ada := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace"}
	require.NoError(t, db.Create(&ada).Error)

	// Personal info lives on the Card, its CRM metadata on the envelope; seed
	// both through the real persist path so BeforeSave derives the columns.
	listAs := 3
	confidence := 0.8
	lastConfirmed := time.Date(2024, 2, 29, 13, 45, 6, 0, time.UTC)
	personalInfoContact := models.Contact{UserID: user.ID}
	models.ApplyRecordToContact(&personalInfoContact, &contactmodel.Record{
		Card: contactmodel.Card{
			Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Grace"}}},
			PersonalInfo: []contactmodel.PersonalInfo{{
				ID:     "pi-1",
				Kind:   "hobby",
				Value:  "Rock climbing",
				Level:  "high",
				ListAs: &listAs,
				Label:  "Outdoors",
			}},
		},
		Envelope: contactmodel.CRMEnvelope{PersonalInfoMeta: map[string]contactmodel.PersonalInfoMeta{
			"pi-1": {
				Favorite:      true,
				Notes:         "started this year",
				Source:        "conversation",
				Confidence:    &confidence,
				LastConfirmed: &lastConfirmed,
				Sensitivity:   models.RelationshipSensitivityPrivate,
			},
		}},
	}, "")
	require.NoError(t, db.Create(&personalInfoContact).Error)

	// A year-less period: month+day start, full end. The CSV is the only
	// export that carries ADR 0025 periods, so this is the sole surface where
	// the "--MM-DD" degradation is observable.
	periodContact := models.Contact{UserID: user.ID}
	models.ApplyRecordToContact(&periodContact, &contactmodel.Record{
		Card: contactmodel.Card{
			Name:      &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Perry"}}},
			Addresses: []contactmodel.Address{{ID: "addr-1", Full: "1 Main St"}},
		},
		Envelope: contactmodel.CRMEnvelope{Periods: []contactmodel.EntryPeriod{{
			Kind:    contactmodel.PeriodKindAddress,
			EntryID: "addr-1",
			Range: contactmodel.TemporalRange{
				Start: &contactmodel.PartialDate{Month: ptrInt(3), Day: ptrInt(15)},
				End:   &contactmodel.PartialDate{Year: ptrInt(2024), Month: ptrInt(4), Day: ptrInt(20)},
			},
		}}},
	}, "")
	require.NoError(t, db.Create(&periodContact).Error)

	giftDate := time.Date(2024, 12, 25, 0, 0, 0, 0, time.UTC)
	giftActivityID := uint(42)
	gift := models.Gift{
		UserID:      user.ID,
		EntityID:    ada.VCardUID,
		Status:      models.GiftStatusGiven,
		Occasion:    "Christmas",
		Description: "Mechanical keyboard",
		URL:         "https://example.com/keyboard",
		Notes:       "quiet switches",
		Date:        &giftDate,
		ValueCents:  8999,
		Currency:    "USD",
		LifeEventID: "11111111-1111-4111-8111-111111111111",
		ActivityID:  &giftActivityID,
	}
	require.NoError(t, db.Create(&gift).Error)

	danglingEntityID := "22222222-2222-4222-8222-222222222222"
	danglingGift := models.Gift{
		UserID:      user.ID,
		EntityID:    danglingEntityID,
		Status:      models.GiftStatusIdea,
		Description: "Dangling gift",
	}
	require.NoError(t, db.Create(&danglingGift).Error)

	discussedAt := time.Date(2024, 5, 1, 8, 30, 0, 0, time.UTC)
	agendaActivityID := uint(43)
	agenda := models.ConversationAgenda{
		UserID:       user.ID,
		EntityID:     ada.VCardUID,
		Content:      "Ask about the new job",
		ReferenceURL: "https://example.com/job-posting",
		DiscussedAt:  &discussedAt,
		ActivityID:   &agendaActivityID,
	}
	require.NoError(t, db.Create(&agenda).Error)

	completedAt := time.Date(2024, 8, 1, 9, 0, 0, 0, time.UTC)
	reminderID := uint(44)
	completion := models.ReminderCompletion{
		UserID:      user.ID,
		ReminderID:  &reminderID,
		ContactID:   ada.ID,
		Message:     "Sent a birthday card",
		CompletedAt: completedAt,
	}
	require.NoError(t, db.Create(&completion).Error)

	req, _ := http.NewRequest(http.MethodGet, "/export", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)
	body := w.Body.String()

	gifts := csvExtraSectionRows(t, body, "=== GIFTS ===")
	agendaRows := csvExtraSectionRows(t, body, "=== CONVERSATION_AGENDA ===")
	completions := csvExtraSectionRows(t, body, "=== REMINDER_COMPLETIONS ===")
	personalInfo := csvExtraSectionRows(t, body, "=== PERSONAL_INFO ===")
	contacts := csvExtraSectionRows(t, body, "=== CONTACTS ===")

	t.Run("header order", func(t *testing.T) {
		assert.Equal(t, []string{
			"ID", "Contact ID", "Contact Name", "Status", "Occasion", "Description",
			"URL", "Notes", "Date", "Value Cents", "Currency", "Life Event ID",
			"Activity ID", "Created At", "Updated At",
		}, gifts[0])
		assert.Equal(t, []string{
			"ID", "Contact ID", "Contact Name", "Content", "Reference URL",
			"Discussed At", "Activity ID", "Created At", "Updated At",
		}, agendaRows[0])
		assert.Equal(t, []string{
			"ID", "Reminder ID", "Contact ID", "Contact Name", "Message",
			"Completed At", "Created At", "Updated At",
		}, completions[0])
		assert.Equal(t, []string{
			"ID", "Contact ID", "Contact Name", "Kind", "Value", "Level",
			"Favorite", "Notes", "Source", "Confidence", "Last Confirmed",
			"Sensitivity", "List As", "Label",
		}, personalInfo[0])
		assert.Equal(t, []string{
			"ID", "Contact ID", "Contact Name", "Type", "Category", "Date",
			"End Date", "Description", "Source", "Related Contact Names",
			"Remind", "Created At", "Updated At",
		}, csvExtraSectionRows(t, body, "=== LIFE_EVENTS ===")[0])
		assert.Equal(t, []string{
			"ID", "Contact ID", "Contact Name", "Target Interval Days",
			"Qualifying Types", "Created At", "Updated At",
		}, csvExtraSectionRows(t, body, "=== CADENCE_POLICIES ===")[0])
		assert.Equal(t, []string{
			"ID", "Contact ID", "Contact Name", "Category", "Key", "Value",
			"Notes", "Source", "Confidence", "Last Confirmed", "Sensitivity",
			"Created At", "Updated At",
		}, csvExtraSectionRows(t, body, "=== PREFERENCES ===")[0])
	})

	t.Run("gift activity id", func(t *testing.T) {
		row := csvExtraRowByKey(t, gifts, "Description", gift.Description)
		assert.Equal(t, "42", row["Activity ID"])
		assert.Equal(t, fmt.Sprintf("%d", ada.ID), row["Contact ID"])
		assert.Equal(t, "Ada Lovelace", row["Contact Name"])
		assert.Equal(t, "8999", row["Value Cents"])
		assert.Equal(t, "USD", row["Currency"])
		assert.Equal(t, gift.LifeEventID, row["Life Event ID"])
		assert.Equal(t, giftDate.Format(time.RFC3339), row["Date"])
	})

	t.Run("conversation agenda activity id", func(t *testing.T) {
		row := csvExtraRowByKey(t, agendaRows, "Content", agenda.Content)
		assert.Equal(t, "43", row["Activity ID"])
		assert.Equal(t, discussedAt.Format(time.RFC3339), row["Discussed At"])
		assert.Equal(t, "https://example.com/job-posting", row["Reference URL"])
	})

	t.Run("reminder completion reminder id", func(t *testing.T) {
		row := csvExtraRowByKey(t, completions, "Message", completion.Message)
		assert.Equal(t, "44", row["Reminder ID"])
		assert.Equal(t, fmt.Sprintf("%d", ada.ID), row["Contact ID"])
		assert.Equal(t, "Ada Lovelace", row["Contact Name"])
		assert.Equal(t, completedAt.Format(time.RFC3339), row["Completed At"])
	})

	t.Run("personal info meta", func(t *testing.T) {
		row := csvExtraRowByKey(t, personalInfo, "ID", "pi-1")
		assert.Equal(t, "0.8", row["Confidence"])
		assert.Equal(t, lastConfirmed.Format(time.RFC3339), row["Last Confirmed"])
		assert.Equal(t, "3", row["List As"])
		assert.Equal(t, "private", row["Sensitivity"])
		assert.Equal(t, "Outdoors", row["Label"])
		assert.Equal(t, "true", row["Favorite"])
	})

	t.Run("year-less period", func(t *testing.T) {
		row := csvExtraRowByKey(t, contacts, "Firstname", "Perry")
		assert.Equal(t, "address:addr-1:--03-15..2024-04-20", row["Periods"])
	})

	t.Run("dangling entity fallback", func(t *testing.T) {
		row := csvExtraRowByKey(t, gifts, "Description", danglingGift.Description)
		assert.Equal(t, danglingEntityID, row["Contact ID"],
			"a dangling EntityID must round-trip in the Contact ID cell")
		assert.Equal(t, danglingEntityID, row["Contact Name"],
			"a dangling EntityID must round-trip in the Contact Name cell")
	})
}

func ptrInt(v int) *int { return &v }
