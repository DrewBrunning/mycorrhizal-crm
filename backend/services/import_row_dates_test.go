package services

import (
	"context"
	"strings"
	"testing"

	"mycorrhizal/contactmodel"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #2720 (option A): the review step can repair or clear a row's birthday
// and anniversary in place, using the importer's own parsing and validation.

var dateRowHeaders = []string{"First", "Last", "Birthday", "Anniversary"}

var dateRowMappings = []models.ColumnMapping{
	{CSVColumn: "First", ContactField: "firstname"},
	{CSVColumn: "Last", ContactField: "lastname"},
	{CSVColumn: "Birthday", ContactField: "birthday"},
	{CSVColumn: "Anniversary", ContactField: "anniversary"},
}

func newDateRowFixture(t *testing.T, rows [][]string) *errorRowFixture {
	t.Helper()
	db := dbtest.New(t)
	user := newImportHistoryUser(t, db, "date-rows")
	m := NewImportSessionManager()
	id := m.CreateCSVSession(user.ID, dateRowHeaders, rows)
	prev, appErr := m.PreviewCSV(db, user.ID, models.ImportPreviewRequest{SessionID: id, Mappings: dateRowMappings})
	require.Nil(t, appErr)
	return &errorRowFixture{m: m, db: db, id: id, uid: user.ID, prev: prev}
}

func (f *errorRowFixture) confirmReq(edits []models.ImportRowEdit) (*models.ImportResult, error) {
	res, appErr := f.m.Confirm(f.db, f.uid, models.ImportConfirmRequest{
		SessionID: f.id, Actions: []models.RowImportAction{{RowIndex: 0, Action: "add"}}, RowEdits: edits,
	}, testImportLogger())
	if appErr != nil {
		return nil, appErr
	}
	return res, nil
}

func TestConfirm_DateEditRepairsInvalidBirthday(t *testing.T) {
	f := newDateRowFixture(t, [][]string{{"Ada", "Lovelace", "notadate", ""}})
	require.NotEmpty(t, dateWarnings(f.prev.Rows[0]))

	res, err := f.confirmReq([]models.ImportRowEdit{{RowIndex: 0, Birthday: strp("1815-12-10")}})
	require.NoError(t, err)
	assert.Equal(t, 1, res.Created)
	assert.Empty(t, res.Issues, "a fixed date reports no warning")
	cs := f.contacts(t)
	require.Len(t, cs, 1)
	assert.Equal(t, "1815-12-10", cs[0].Birthday)
}

func TestConfirm_DateEditNormalizesLegacyFormat(t *testing.T) {
	f := newDateRowFixture(t, [][]string{{"Ada", "Lovelace", "notadate", "nope"}})
	res, err := f.confirmReq([]models.ImportRowEdit{{RowIndex: 0, Birthday: strp("10.12.1815"), Anniversary: strp("--06-01")}})
	require.NoError(t, err)
	assert.Empty(t, res.Issues)
	cs := f.contacts(t)
	require.Len(t, cs, 1)
	assert.Equal(t, "1815-12-10", cs[0].Birthday)
	assert.Equal(t, "--06-01", cs[0].Anniversary)
}

func TestConfirm_DateEditInvalidIsAFieldErrorAndImportsNothing(t *testing.T) {
	f := newDateRowFixture(t, [][]string{{"Ada", "Lovelace", "notadate", ""}})
	for _, bad := range []string{"1991-02-30", "tomorrow", "1991-13-01"} {
		_, err := f.confirmReq([]models.ImportRowEdit{{RowIndex: 0, Birthday: strp(bad)}})
		require.Error(t, err, bad)
		var ae *apperrors.AppError
		require.ErrorAs(t, err, &ae, bad)
		assert.Equal(t, "row_edits[0].birthday", ae.Details["field"], bad)
		assert.Equal(t, 400, ae.HTTPStatus, bad)
	}
	assert.Empty(t, f.contacts(t))
	// The session is unconsumed: a corrected retry succeeds.
	res, err := f.confirmReq([]models.ImportRowEdit{{RowIndex: 0, Birthday: strp("1991-02-28")}})
	require.NoError(t, err)
	assert.Equal(t, 1, res.Created)
}

func TestConfirm_DateEditEmptyClearsAndSilencesWarning(t *testing.T) {
	f := newDateRowFixture(t, [][]string{{"Ada", "Lovelace", "notadate", "2001-05-05"}})
	res, err := f.confirmReq([]models.ImportRowEdit{{RowIndex: 0, Birthday: strp(""), Anniversary: strp("")}})
	require.NoError(t, err)
	assert.Empty(t, res.Issues)
	cs := f.contacts(t)
	require.Len(t, cs, 1)
	assert.Empty(t, cs[0].Birthday)
	assert.Empty(t, cs[0].Anniversary, "an explicit empty clears even a valid date")
}

func TestConfirm_UnfixedDateStaysOptionC(t *testing.T) {
	f := newDateRowFixture(t, [][]string{{"Ada", "Lovelace", "notadate", ""}})
	res, err := f.confirmReq(nil)
	require.NoError(t, err)
	assert.Equal(t, 1, res.Created)
	require.Len(t, res.Issues, 1)
	assert.Equal(t, "warning", res.Issues[0].Status)
	// Fixing only the anniversary leaves the birthday warning in place.
	f2 := newDateRowFixture(t, [][]string{{"Ada", "Lovelace", "notadate", ""}})
	res, err = f2.confirmReq([]models.ImportRowEdit{{RowIndex: 0, Anniversary: strp("2001-05-05")}})
	require.NoError(t, err)
	require.Len(t, res.Issues, 1)
	assert.Equal(t, "birthday", res.Issues[0].Concept)
}

func TestConfirm_DateEditOnErrorRowAlongsideNameFix(t *testing.T) {
	f := newDateRowFixture(t, [][]string{{"", "", "notadate", ""}})
	res, err := f.confirmReq([]models.ImportRowEdit{{RowIndex: 0, Firstname: strp("Ada"), Birthday: strp("1815-12-10")}})
	require.NoError(t, err)
	assert.Equal(t, 1, res.Created)
	cs := f.contacts(t)
	require.Len(t, cs, 1)
	assert.Equal(t, "1815-12-10", cs[0].Birthday)
}

func TestConfirmVCF_DateEditRepairsBirthdayInCard(t *testing.T) {
	db := dbtest.New(t)
	user := newImportHistoryUser(t, db, "vcf-date-rows")
	m := NewImportSessionManager()
	vcf := "BEGIN:VCARD\r\nVERSION:4.0\r\nFN:Ada Lovelace\r\nN:Lovelace;Ada;;;\r\nBDAY:notadate\r\nANNIVERSARY:20010505\r\nEND:VCARD\r\n"
	contacts, previews, _, err := ParseVCF(strings.NewReader(vcf), db, user.ID)
	require.NoError(t, err)
	require.NotEmpty(t, dateWarnings(previews[0]))
	id := m.CreateVCFSession(user.ID, contacts, previews)

	// Invalid edit: field error, nothing imported, session still usable.
	_, appErr := m.ConfirmVCF(context.Background(), db, user.ID, models.ImportConfirmRequest{
		SessionID: id, Actions: []models.RowImportAction{{RowIndex: 0, Action: "add"}},
		RowEdits: []models.ImportRowEdit{{RowIndex: 0, Birthday: strp("1991-02-30")}},
	}, testImportConfig(t), testImportLogger())
	require.NotNil(t, appErr)

	res, appErr := m.ConfirmVCF(context.Background(), db, user.ID, models.ImportConfirmRequest{
		SessionID: id, Actions: []models.RowImportAction{{RowIndex: 0, Action: "add"}},
		RowEdits: []models.ImportRowEdit{{RowIndex: 0, Birthday: strp("1815-12-10"), Anniversary: strp("")}},
	}, testImportConfig(t), testImportLogger())
	require.Nil(t, appErr)
	assert.Equal(t, 1, res.Created)
	assert.Empty(t, res.Issues)
	var got models.Contact
	require.NoError(t, db.Where("user_id = ?", user.ID).First(&got).Error)
	assert.Equal(t, "1815-12-10", got.Birthday)
	assert.Empty(t, got.Anniversary)
	var births, weddings int
	for _, a := range got.Card.Anniversaries {
		switch a.Kind {
		case "birth":
			births++
		case "wedding":
			weddings++
		}
	}
	assert.Equal(t, 1, births)
	assert.Zero(t, weddings)
}

func TestConfirmRecords_DateEditRepairsBirthday(t *testing.T) {
	db := dbtest.New(t)
	user := newImportHistoryUser(t, db, "rec-date-rows")
	m := NewImportSessionManager()
	c := &models.Contact{Firstname: "Ada"}
	prev := models.ImportRowPreview{RowIndex: 0, ParsedContact: map[string]interface{}{"firstname": "Ada"}, SuggestedAction: "add",
		Diagnostics: []contactmodel.Diagnostic{importDateWarning("birthday")}}
	id := m.CreateRecordsSession(user.ID, []VCFContactData{{Contact: c}}, []models.ImportRowPreview{prev})
	res, appErr := m.ConfirmVCF(context.Background(), db, user.ID, models.ImportConfirmRequest{
		SessionID: id, Actions: []models.RowImportAction{{RowIndex: 0, Action: "add"}},
		RowEdits: []models.ImportRowEdit{{RowIndex: 0, Birthday: strp("--02-29")}},
	}, testImportConfig(t), testImportLogger())
	require.Nil(t, appErr)
	assert.Equal(t, 1, res.Created)
	assert.Empty(t, res.Issues)
	var got models.Contact
	require.NoError(t, db.Where("user_id = ?", user.ID).First(&got).Error)
	assert.Equal(t, "--02-29", got.Birthday)
	assert.Empty(t, c.Birthday, "the session's stored contact is not mutated")
}

// An "update" (merge) of a duplicate also carries the repaired date.
func TestConfirm_DateEditAppliesToMergeIntoExisting(t *testing.T) {
	db := dbtest.New(t)
	user := newImportHistoryUser(t, db, "date-merge")
	existing := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace", Email: "ada@example.com"}
	require.NoError(t, db.Create(&existing).Error)

	m := NewImportSessionManager()
	headers := []string{"First", "Last", "Email", "Birthday"}
	id := m.CreateCSVSession(user.ID, headers, [][]string{{"Ada", "Lovelace", "ada@example.com", "notadate"}})
	prev, appErr := m.PreviewCSV(db, user.ID, models.ImportPreviewRequest{SessionID: id, Mappings: []models.ColumnMapping{
		{CSVColumn: "First", ContactField: "firstname"}, {CSVColumn: "Last", ContactField: "lastname"},
		{CSVColumn: "Email", ContactField: "email"}, {CSVColumn: "Birthday", ContactField: "birthday"},
	}})
	require.Nil(t, appErr)
	require.NotNil(t, prev.Rows[0].DuplicateMatch)

	res, appErr := m.Confirm(db, user.ID, models.ImportConfirmRequest{
		SessionID: id, Actions: []models.RowImportAction{{RowIndex: 0, Action: "update"}},
		RowEdits: []models.ImportRowEdit{{RowIndex: 0, Birthday: strp("1815-12-10")}},
	}, testImportLogger())
	require.Nil(t, appErr)
	assert.Equal(t, 1, res.Updated)
	assert.Empty(t, res.Issues)
	var got models.Contact
	require.NoError(t, db.First(&got, existing.ID).Error)
	assert.Equal(t, "1815-12-10", got.Birthday)
}

func TestConfirmVCF_DateEditAppliesToMergeIntoExisting(t *testing.T) {
	db := dbtest.New(t)
	user := newImportHistoryUser(t, db, "vcf-date-merge")
	existing := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "Lovelace", Email: "ada@example.com"}
	require.NoError(t, db.Create(&existing).Error)
	vcf := "BEGIN:VCARD\r\nVERSION:4.0\r\nFN:Ada Lovelace\r\nN:Lovelace;Ada;;;\r\nEMAIL:ada@example.com\r\nBDAY:notadate\r\nEND:VCARD\r\n"
	contacts, previews, _, err := ParseVCF(strings.NewReader(vcf), db, user.ID)
	require.NoError(t, err)
	require.NotNil(t, previews[0].DuplicateMatch)
	m := NewImportSessionManager()
	id := m.CreateVCFSession(user.ID, contacts, previews)
	res, appErr := m.ConfirmVCF(context.Background(), db, user.ID, models.ImportConfirmRequest{
		SessionID: id, Actions: []models.RowImportAction{{RowIndex: 0, Action: "update"}},
		RowEdits: []models.ImportRowEdit{{RowIndex: 0, Birthday: strp("1815-12-10")}},
	}, testImportConfig(t), testImportLogger())
	require.Nil(t, appErr)
	assert.Equal(t, 1, res.Updated)
	assert.Empty(t, res.Issues)
	var got models.Contact
	require.NoError(t, db.First(&got, existing.ID).Error)
	assert.Equal(t, "1815-12-10", got.Birthday)
}
