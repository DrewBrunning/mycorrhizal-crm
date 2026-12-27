package services

import (
	"encoding/json"
	"fmt"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/rs/zerolog"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4336 (ADR 0053 decision 2): whatever a bundle could not carry, and
// whatever this server does not understand in it, is named in the loss report.
// Before it, both were dropped with an empty report.

const lossContactUID = "aaaaaaaa-1111-4111-8111-111111111111"

func lossReportBundle(contactName string) *models.AccountBundle {
	card := contactmodel.Card{UID: lossContactUID}
	if contactName != "" {
		card.Name = &contactmodel.Name{Full: contactName}
	}
	return &models.AccountBundle{
		Format:  models.AccountBundleFormat,
		Version: models.AccountBundleVersion,
		Plan: models.AccountBundlePlan{
			Contacts: []models.AccountBundleContact{{UID: lossContactUID, Card: card}},
		},
	}
}

func lossAttachment(name string) models.AccountBundleAttachment {
	return models.AccountBundleAttachment{ContactVCardUID: lossContactUID, OriginalName: name}
}

func TestMapAccountBundle_ReportsWhatTheBundleLeftOut(t *testing.T) {
	b := lossReportBundle("Dana Scully")
	b.Plan.Contacts[0].PhotoOmitted = true
	b.Attachments = []models.AccountBundleAttachment{lossAttachment("will.pdf"), lossAttachment("lease.pdf")}
	b.Omitted = models.AccountBundleOmissions{Attachments: true, PhotosOmitted: 1, ImagesOmitted: 7}

	assert.ElementsMatch(t, []ImportIssue{
		{Record: "Dana Scully", Field: "attachment", Category: ImportIssueCategoryUnsupported, Message: `the file "will.pdf" is not part of the bundle and was not moved`},
		{Record: "Dana Scully", Field: "attachment", Category: ImportIssueCategoryUnsupported, Message: `the file "lease.pdf" is not part of the bundle and was not moved`},
		{Record: "Dana Scully", Field: "photo", Category: ImportIssueCategoryUnsupported, Message: "the profile photo is too large for the bundle and was not moved"},
		{Record: "images", Field: "images", Category: ImportIssueCategoryUnsupported, Message: "7 gallery images did not fit in the bundle and were not moved"},
	}, MapAccountBundle(b).Report.Issues)
}

// Omitted.Attachments is true on every version-1 bundle, so on its own it is
// not a loss: only a listed attachment is.
func TestMapAccountBundle_NothingLeftOutReportsNothing(t *testing.T) {
	b := lossReportBundle("Dana Scully")
	b.Omitted = models.AccountBundleOmissions{Attachments: true}

	assert.Empty(t, MapAccountBundle(b).Report.Issues)
}

func TestMapAccountBundle_LossRecordFallsBackToTheContactRef(t *testing.T) {
	b := lossReportBundle("")
	orphan := lossAttachment("orphan.pdf")
	orphan.ContactVCardUID = "bbbbbbbb-2222-4222-8222-222222222222"
	b.Attachments = []models.AccountBundleAttachment{lossAttachment("a.pdf"), orphan}

	issues := MapAccountBundle(b).Report.Issues
	require.Len(t, issues, 2)
	assert.Equal(t, bundleContactRef(lossContactUID).String(), issues[0].Record, "a contact with no name")
	assert.Equal(t, bundleContactRef(orphan.ContactVCardUID).String(), issues[1].Record, "a contact the bundle does not carry")
}

func TestMapAccountBundle_AttachmentIssuesAreCapped(t *testing.T) {
	for _, tc := range []struct {
		attachments, issues int
		last                string
	}{
		{200, 200, `the file "f199.pdf" is not part of the bundle and was not moved`},
		{201, 201, "1 more files were not moved"},
		{250, 201, "50 more files were not moved"},
	} {
		t.Run(fmt.Sprint(tc.attachments), func(t *testing.T) {
			b := lossReportBundle("Dana Scully")
			for i := range tc.attachments {
				b.Attachments = append(b.Attachments, lossAttachment(fmt.Sprintf("f%d.pdf", i)))
			}
			issues := MapAccountBundle(b).Report.Issues
			require.Len(t, issues, tc.issues)
			assert.Equal(t, tc.last, issues[len(issues)-1].Message)
			assert.Equal(t, "attachment", issues[len(issues)-1].Field)
			if tc.attachments > 200 {
				assert.Equal(t, "attachment", issues[len(issues)-1].Record)
			}
		})
	}
}

// Two files with the same name on one contact are two losses; the report must
// not merge them into one.
func TestMapAccountBundle_SameNamedFilesAreCountedSeparately(t *testing.T) {
	b := lossReportBundle("Dana Scully")
	b.Attachments = []models.AccountBundleAttachment{lossAttachment("scan.pdf"), lossAttachment("scan.pdf")}

	assert.Len(t, MapAccountBundle(b).Report.Issues, 2)
}

// previewLossReport uploads raw bundle JSON through the session manager and
// returns the preview's loss report, then proves the import still goes through.
// (The finished import's own issue list holds only skipped and failed rows,
// issue #2463, so the review step is where a loss is named.)
func previewLossReport(t *testing.T, body []byte) []models.SourceImportIssue {
	t.Helper()
	db := dbtest.New(t)
	user := bundleTestUser(t, db, "loss-report")
	mgr := NewMycorrhizalImportManager()
	log := zerolog.Nop()

	up, appErr := mgr.Upload(user.ID, bundleMultipartHeader(t, body))
	require.Nil(t, appErr, "unknown content must never refuse the bundle")
	require.Nil(t, mgr.StartFetch(db, user.ID, models.MycorrhizalFetchRequest{SessionID: up.SessionID}, &log))
	waitForMycorrhizalPhase(t, mgr, user.ID, up.SessionID, models.SourceImportPhaseReady)
	pv, appErr := mgr.Preview(user.ID, up.SessionID)
	require.Nil(t, appErr)

	actions := make([]models.RowImportAction, len(pv.Rows))
	for i, row := range pv.Rows {
		actions[i] = models.RowImportAction{RowIndex: row.RowIndex, Action: "add"}
	}
	require.Nil(t, mgr.Confirm(db, user.ID, models.SourceImportConfirmRequest{SessionID: up.SessionID, Actions: actions}, config.Config{}, &log))
	st := waitForMycorrhizalPhase(t, mgr, user.ID, up.SessionID, models.SourceImportPhaseDone)
	require.NotNil(t, st.Result)
	require.Equal(t, 1, st.Result.Created)
	return pv.LossReport
}

// lossBundleJSON renders the bundle with extra top-level and plan keys, the way
// a newer server would have written it.
func lossBundleJSON(t *testing.T, top, plan map[string]any) []byte {
	t.Helper()
	b := lossReportBundle("Dana Scully")
	b.Attachments = []models.AccountBundleAttachment{}
	raw, err := json.Marshal(b)
	require.NoError(t, err)
	var doc map[string]any
	require.NoError(t, json.Unmarshal(raw, &doc))
	for k, v := range top {
		doc[k] = v
	}
	for k, v := range plan {
		doc["plan"].(map[string]any)[k] = v
	}
	raw, err = json.Marshal(doc)
	require.NoError(t, err)
	return raw
}

func TestMycorrhizalImport_UnknownSectionsAreReported(t *testing.T) {
	const message = "this server does not know this kind of data, so it was not moved; upgrade the server and import again"
	want := []models.SourceImportIssue{
		{Record: "bundle", Field: "future_setting", Category: ImportIssueCategoryUnsupported, Message: message},
		{Record: "bundle", Field: "plan.future_things", Category: ImportIssueCategoryUnsupported, Message: message},
	}

	got := previewLossReport(t, lossBundleJSON(t,
		map[string]any{"future_setting": "on"},
		map[string]any{"future_things": []any{map[string]any{"id": "1"}}},
	))
	assert.ElementsMatch(t, want, got)
}

func TestMycorrhizalImport_EmptyUnknownSectionsAreIgnored(t *testing.T) {
	empty := map[string]any{"f_null": nil, "f_string": "", "f_zero": 0, "f_false": false, "f_list": []any{}, "f_object": map[string]any{}}
	assert.Empty(t, previewLossReport(t, lossBundleJSON(t, empty, empty)))
}

// Every key this server itself writes is known, including the optional ones: a
// bundle from the same version must never be reported as foreign.
func TestMycorrhizalImport_OwnBundleHasNoUnknownSections(t *testing.T) {
	b := lossReportBundle("Dana Scully")
	b.SelfContactUID = lossContactUID
	b.TimeFormat = "24h"
	b.HideEmptyFields = true
	b.BirthdayFilterMode = models.BirthdayFilterModeInclude
	raw, err := json.Marshal(b)
	require.NoError(t, err)

	assert.Empty(t, previewLossReport(t, raw))
}

// The attachment loss survives the whole wizard, not only the mapping.
func TestMycorrhizalImport_LeftOutFilesReachTheReview(t *testing.T) {
	b := lossReportBundle("Dana Scully")
	b.Attachments = []models.AccountBundleAttachment{lossAttachment("will.pdf")}
	raw, err := json.Marshal(b)
	require.NoError(t, err)

	got := previewLossReport(t, raw)
	require.Len(t, got, 1)
	assert.Equal(t, "attachment", got[0].Field)
	assert.Equal(t, "Dana Scully", got[0].Record)
}

// A bundle is hostile input: a file made of unknown keys must not turn into an
// unbounded report. The first ones, in path order, are named and the rest counted.
func TestMycorrhizalImport_UnknownSectionsAreCapped(t *testing.T) {
	for _, tc := range []struct {
		keys, issues int
		last         string
	}{
		{50, 50, "this server does not know this kind of data, so it was not moved; upgrade the server and import again"},
		{53, 51, "3 more kinds of data were not moved"},
	} {
		t.Run(fmt.Sprint(tc.keys), func(t *testing.T) {
			plan := map[string]any{}
			for i := range tc.keys {
				plan[fmt.Sprintf("future_%03d", i)] = 1
			}
			got := previewLossReport(t, lossBundleJSON(t, nil, plan))
			require.Len(t, got, tc.issues)
			assert.Equal(t, "plan.future_000", got[0].Field)
			assert.Equal(t, "plan.future_049", got[49].Field)
			last := got[len(got)-1]
			assert.Equal(t, "bundle", last.Record)
			assert.Equal(t, tc.last, last.Message)
			if tc.keys > 50 {
				assert.Equal(t, "bundle", last.Field)
			}
		})
	}
}
