package controllers

// Issue #3473: the flat CSV export is the user's own full-fidelity backup, so
// it must be re-importable. This round trip seeds the canonical TEST-02
// fixture, takes GET /api/v1/export, then drives the real wizard services
// (CreateCSVSession -> SuggestColumnMappings -> PreviewCSV -> Confirm) into a
// second user with the suggested mappings untouched.
//
// The CSV format is deliberately flat: one Email/Phone/Address column, plus a
// separate all-addresses text column and one column per custom-field label.
// That means some canonical data cannot survive a re-import. Rather than
// silently weakening the assertions, every such loss is named in
// csvRoundTripLossAllowlist with its reason, and the test asserts that the
// set of losses actually observed is exactly that allowlist — a new loss
// fails as a stale/unknown entry instead of hiding behind a loose assertion.

import (
	"encoding/csv"
	"net/http"
	"net/http/httptest"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"testing"

	"mycorrhizal/internal/canonicalfixture"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/rs/zerolog"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// csvRoundTripLossAllowlist names every field the flat CSV format cannot carry
// back through the wizard's suggested mappings. Each reason explains why, so a
// reviewer can tell a deliberate format limit from a regression. DATA-01's
// buckets classify the vCard/JSContact adapters, not this flat backup, so the
// CSV-specific losses are named here in the same spirit rather than implied.
var csvRoundTripLossAllowlist = map[string]string{
	"secondary-emails":     "the CSV export has one Email column (contact.Email, the primary); additional Card.Emails have no import target",
	"secondary-phones":     "the CSV export has one Phone column (contact.Phone, the primary); additional Card.Phones have no import target",
	"extra-addresses":      "the CSV export writes every address to the text-only Addresses column, but SuggestColumnMappings leaves it unmapped; only the formatted primary Address is importable",
	"address-structure":    "the import maps the formatted Address text into the Street component, so city/region/postal/country, labels, sensitivity, coordinates and time zone do not survive",
	"custom-fields":        "custom-field columns are exported by label, but SuggestColumnMappings has no DB access to resolve a label and the CSV confirm path has no promotion step (promotion is VCF/JSContact-only)",
	"food-preferences":     "the Food Preference column has no ImportableContactFields target",
	"email-phone-labels":   "imported multi-value entries get the default home/cell type; Card.Emails[].Label and per-entry metadata are not in the CSV",
	"address-without-text": "a country-code-only address has no formatted text for the flat Address column, so the CSV cannot carry it",
	"year-only-birthdays":  "the canonical fixture's year-only birthday (1935) has no valid CSV import shape (YYYY-MM-DD or --MM-DD) and is dropped with a warning",
}

var birthDateRe = regexp.MustCompile(`^(--|\d{4}-)\d{2}-\d{2}$`)

// csvExportContactRecord is one row of the CONTACTS section, keyed by header.
type csvExportContactRecord struct {
	id     uint
	fields map[string]string
}

// parseCSVContactSection reads the CONTACTS section out of GET /export's
// multi-section CSV. encoding/csv keeps quoted embedded newlines intact, and
// the section markers are single-field records, so a fields-per-record of -1
// distinguishes them without line splitting.
func parseCSVContactSection(t *testing.T, body string) ([]string, []csvExportContactRecord) {
	t.Helper()
	reader := csv.NewReader(strings.NewReader(body))
	reader.FieldsPerRecord = -1
	records, err := reader.ReadAll()
	require.NoError(t, err)

	start := -1
	for i, rec := range records {
		if len(rec) == 1 && strings.TrimSpace(rec[0]) == "=== CONTACTS ===" {
			start = i
			break
		}
	}
	require.NotEqual(t, -1, start, "export must contain a CONTACTS section")

	headers := records[start+1]
	rows := make([]csvExportContactRecord, 0, len(records))
	for _, rec := range records[start+2:] {
		if len(rec) == 1 && strings.HasPrefix(strings.TrimSpace(rec[0]), "===") {
			break
		}
		if len(rec) != len(headers) {
			break
		}
		fields := make(map[string]string, len(headers))
		for i, header := range headers {
			fields[header] = rec[i]
		}
		id, convErr := strconv.ParseUint(fields["ID"], 10, 64)
		require.NoError(t, convErr)
		rows = append(rows, csvExportContactRecord{id: uint(id), fields: fields})
	}
	return headers, rows
}

func csvContactNames(c models.Contact) string {
	return c.Firstname + "\x00" + c.Lastname
}

func csvStringSet(values []string) []string {
	out := append([]string(nil), values...)
	sort.Strings(out)
	return out
}

// csvUnneutralize is the test-side mirror of the importer's inverse of the
// export's formula marker, used to compare the exported birthday cell with the
// value the importer should produce.
func csvUnneutralize(value string) string {
	if len(value) < 2 || value[0] != '\'' {
		return value
	}
	rest := value[1:]
	restRunes := []rune(rest)
	if len(restRunes) > 0 && strings.ContainsRune("=+-@\t\r＝", restRunes[0]) {
		return rest
	}
	trimmed := strings.TrimLeft(rest, " \t")
	trimmedRunes := []rune(trimmed)
	if trimmed != "" && trimmed != rest && len(trimmedRunes) > 0 &&
		strings.ContainsRune("=+-@\t\r＝", trimmedRunes[0]) {
		return rest
	}
	return value
}

func csvTagNames(t *testing.T, db *gorm.DB, userID uint, vcardUID string) []string {
	t.Helper()
	var names []string
	require.NoError(t, db.Table("contact_tags").
		Joins("JOIN tags ON tags.id = contact_tags.tag_id").
		Where("contact_tags.user_id = ? AND contact_tags.contact_vcard_uid = ?", userID, vcardUID).
		Pluck("tags.name", &names).Error)
	return csvStringSet(names)
}

func csvCircleNames(t *testing.T, db *gorm.DB, userID uint, vcardUID string) []string {
	t.Helper()
	var names []string
	require.NoError(t, db.Table("circle_members").
		Joins("JOIN circles ON circles.id = circle_members.circle_id").
		Where("circle_members.user_id = ? AND circle_members.member_vcard_uid = ?", userID, vcardUID).
		Pluck("circles.name", &names).Error)
	return csvStringSet(names)
}

func csvFieldValueStrings(t *testing.T, db *gorm.DB, userID uint, vcardUID string) []string {
	t.Helper()
	var raw []models.FieldValue
	require.NoError(t, db.Where("user_id = ? AND entity_id = ?", userID, vcardUID).Find(&raw).Error)
	out := make([]string, 0, len(raw))
	for _, fv := range raw {
		out = append(out, string(fv.Value))
	}
	sort.Strings(out)
	return out
}

func csvHasFoodPreference(t *testing.T, db *gorm.DB, userID uint, vcardUID string) bool {
	t.Helper()
	var count int64
	require.NoError(t, db.Model(&models.Preference{}).
		Where("user_id = ? AND entity_id = ? AND category = ?", userID, vcardUID, models.PreferenceCategoryFood).
		Count(&count).Error)
	return count > 0
}

func TestCSVBackupRoundTrip(t *testing.T) {
	db := dbtest.New(t)
	closeTestDBAtTeardown(t, db)

	manifest, err := canonicalfixture.Read()
	require.NoError(t, err)
	ds, err := canonicalfixture.Populate(db, manifest)
	require.NoError(t, err)

	// The canonical fixture's whole-user export, exactly as the user downloads
	// it. A minimal router mirrors the production handler's dependencies.
	gin.SetMode(gin.ReleaseMode)
	exportRouter := gin.New()
	exportRouter.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", ds.User.ID)
		c.Next()
	})
	exportRouter.GET("/export", ExportData)

	w := httptest.NewRecorder()
	req, _ := http.NewRequest(http.MethodGet, "/export", nil)
	exportRouter.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	headers, exported := parseCSVContactSection(t, w.Body.String())
	require.NotEmpty(t, exported, "the canonical fixture must export at least one live contact")

	// Custom fields are exported as label columns; assert they are present so
	// the "custom-fields lost on import" loss below is not vacuous.
	labels := make(map[string]bool, len(headers))
	for _, h := range headers {
		labels[h] = true
	}
	for _, def := range ds.FieldDefinitions {
		assert.Truef(t, labels[def.Label], "custom field %q must be an exported CSV column", def.Label)
	}

	// A second, empty user receives the backup.
	recipient := models.User{Username: "csvroundtrip", Password: "password123!A", Email: "csvroundtrip@example.com"}
	require.NoError(t, db.Create(&recipient).Error)

	rows := make([][]string, 0, len(exported))
	for _, rec := range exported {
		row := make([]string, len(headers))
		for i, h := range headers {
			row[i] = rec.fields[h]
		}
		rows = append(rows, row)
	}

	mappings := services.SuggestColumnMappings(headers)
	sessionID := importSessions.CreateCSVSession(recipient.ID, headers, rows)
	preview, appErr := importSessions.PreviewCSV(db, recipient.ID, models.ImportPreviewRequest{
		SessionID: sessionID,
		Mappings:  mappings,
	})
	require.Nil(t, appErr, "preview with the suggested mappings must succeed")

	actions := make([]models.RowImportAction, 0, len(preview.Rows))
	for _, row := range preview.Rows {
		actions = append(actions, models.RowImportAction{RowIndex: row.RowIndex, Action: "add"})
	}
	log := zerolog.Nop()
	result, appErr := importSessions.Confirm(db, recipient.ID, models.ImportConfirmRequest{
		SessionID: sessionID,
		Actions:   actions,
	}, &log)
	require.Nil(t, appErr, "confirm with the suggested mappings must succeed")
	require.Equal(t, len(exported), result.Created, "every exported contact must be created; issues: %+v", result.Issues)
	require.Zero(t, result.Skipped)

	var importedContacts []models.Contact
	require.NoError(t, db.Where("user_id = ?", recipient.ID).Find(&importedContacts).Error)
	require.Len(t, importedContacts, len(exported))

	originalByID := make(map[uint]models.Contact, len(ds.Contacts))
	for _, c := range ds.Contacts {
		originalByID[c.ID] = c
	}
	importedByKey := make(map[string]models.Contact, len(importedContacts))
	for _, c := range importedContacts {
		importedByKey[csvContactNames(c)] = c
	}

	observedLosses := map[string]bool{}

	for _, rec := range exported {
		original, ok := originalByID[rec.id]
		require.Truef(t, ok, "exported contact ID %d must be a canonical fixture contact", rec.id)
		name := csvContactNames(original)
		imported, ok := importedByKey[name]
		require.Truef(t, ok, "contact %q (%d) must be re-imported", name, rec.id)

		// Names are the identity anchor: every exported contact keeps both.
		assert.Equal(t, original.Firstname, imported.Firstname, "first name for %q", name)
		assert.Equal(t, original.Lastname, imported.Lastname, "last name for %q", name)

		// Emails: the primary survives untouched. Any additional entries are a
		// known single-column loss, recorded per contact.
		if len(original.Emails) > 0 {
			require.NotEmpty(t, imported.Emails, "primary email for %q", name)
			assert.Equal(t, csvUnneutralize(rec.fields["Email"]), imported.Emails[0].Value, "primary email for %q", name)
			if len(original.Emails) > 1 {
				observedLosses["secondary-emails"] = true
				assert.Len(t, imported.Emails, 1, "only the primary email for %q", name)
			} else {
				assert.Len(t, imported.Emails, 1, "exactly the one email for %q", name)
			}
			if original.Emails[0].Type != imported.Emails[0].Type {
				observedLosses["email-phone-labels"] = true
			}
		} else {
			assert.Empty(t, imported.Emails, "no email for %q", name)
		}

		// Phones follow the same single-column rule.
		if len(original.Phones) > 0 {
			require.NotEmpty(t, imported.Phones, "primary phone for %q", name)
			assert.Equal(t, csvUnneutralize(rec.fields["Phone"]), imported.Phones[0].Value, "primary phone for %q", name)
			if len(original.Phones) > 1 {
				observedLosses["secondary-phones"] = true
				assert.Len(t, imported.Phones, 1, "only the primary phone for %q", name)
			} else {
				assert.Len(t, imported.Phones, 1, "exactly the one phone for %q", name)
			}
			if original.Phones[0].Type != imported.Phones[0].Type {
				observedLosses["email-phone-labels"] = true
			}
		} else {
			assert.Empty(t, imported.Phones, "no phone for %q", name)
		}

		// Addresses: the formatted primary text survives as the imported
		// Street, and the structured remainder is the named loss.
		if len(original.Addresses) > 0 {
			formatted := models.FormatAddress(original.Addresses[0])
			if formatted == "" {
				// A country-code-only address has no formatted text for the
				// flat Address column to carry.
				observedLosses["address-without-text"] = true
				assert.Empty(t, imported.Addresses, "no address text for %q", name)
			} else {
				observedLosses["address-structure"] = true
				require.Len(t, imported.Addresses, 1, "one flattened address for %q", name)
				assert.Equal(t, formatted, models.FormatAddress(imported.Addresses[0]),
					"the formatted primary address text for %q must survive", name)
				if len(original.Addresses) > 1 {
					observedLosses["extra-addresses"] = true
				}
			}
		} else {
			assert.Empty(t, imported.Addresses, "no address for %q", name)
		}

		// Birthday: the importer normalizes the exported cell; compare meaning,
		// not the raw string. A year-only birthday (`1935`) has no valid CSV
		// import shape and is dropped with a warning — a named loss. The export
		// also neutralizes a yearless `--MM-DD` as a formula leader; the
		// importer strips that marker, so compare the un-neutralized value.
		exportedBirthday := csvUnneutralize(rec.fields["Birthday"])
		if exportedBirthday == "" {
			assert.Empty(t, imported.Birthday, "birthday for %q", name)
		} else if birthDateRe.MatchString(exportedBirthday) {
			assert.Equal(t, services.NormalizeBirthday(exportedBirthday), imported.Birthday,
				"birthday for %q", name)
		} else {
			observedLosses["year-only-birthdays"] = true
			assert.Empty(t, imported.Birthday,
				"a year-only birthday cannot be re-imported for %q", name)
		}

		// Tags and circles are real entities, materialized from the columns.
		assert.Equal(t, csvTagNames(t, db, ds.User.ID, original.VCardUID),
			csvTagNames(t, db, recipient.ID, imported.VCardUID), "tags for %q", name)
		assert.Equal(t, csvCircleNames(t, db, ds.User.ID, original.VCardUID),
			csvCircleNames(t, db, recipient.ID, imported.VCardUID), "circles for %q", name)

		// Custom fields have no CSV import target. Pin both halves: the source
		// had values and the recipient has none, so the allowlist entry is
		// describing a real, observable loss.
		if len(csvFieldValueStrings(t, db, ds.User.ID, original.VCardUID)) > 0 {
			observedLosses["custom-fields"] = true
			assert.Empty(t, csvFieldValueStrings(t, db, recipient.ID, imported.VCardUID),
				"custom fields are a named CSV loss for %q", name)
		}

		if csvHasFoodPreference(t, db, ds.User.ID, original.VCardUID) {
			observedLosses["food-preferences"] = true
		}
	}

	// The allowlist is load-bearing in both directions: every loss this run
	// observed must be named, and every named entry must still be observed.
	for loss := range observedLosses {
		assert.Containsf(t, csvRoundTripLossAllowlist, loss, "unrecognized round-trip loss %q", loss)
	}
	for loss, reason := range csvRoundTripLossAllowlist {
		assert.Truef(t, observedLosses[loss], "allowlist entry %q (%s) no longer describes an observed loss", loss, reason)
	}
}
