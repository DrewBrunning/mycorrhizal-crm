package controllers

import (
	"bytes"
	"encoding/json"
	"net/http"
	"os"
	"path/filepath"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestContactMerge_CardOnlyDataPreviewCommitAndNoteAgree pins #4091's
// endpoint contract: the loser's Card-only data is carried into the keeper,
// conflicting single values are reported in not_carried identically on preview
// and commit, and the audit note names them.
func TestContactMerge_CardOnlyDataPreviewCommitAndNoteAgree(t *testing.T) {
	db := dbtest.New(t)
	closeTestDBAtTeardown(t, db)
	user := models.User{Username: "card-only-merge", Password: "password123!A", Email: "card-only-merge@example.com"}
	require.NoError(t, db.Create(&user).Error)

	keeper := models.Contact{UserID: user.ID}
	models.ApplyRecordToContact(&keeper, &contactmodel.Record{
		Card: contactmodel.Card{
			Name: &contactmodel.Name{
				Full:       "Ada Keeper",
				Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}, {Kind: "surname", Value: "Example"}},
			},
			SpeakToAs: &contactmodel.SpeakToAs{Pronouns: []contactmodel.Pronouns{{Pronouns: "they/them"}}},
		},
		Passthrough: contactmodel.Passthrough{
			VCard: []contactmodel.JCardProp{{Name: "X-CLUB", Type: "text", Value: json.RawMessage(`"silver"`)}},
		},
	}, "")
	require.NoError(t, db.Create(&keeper).Error)

	loser := models.Contact{UserID: user.ID}
	models.ApplyRecordToContact(&loser, &contactmodel.Record{
		Card: contactmodel.Card{
			Name: &contactmodel.Name{
				Full:       "Ada Loser",
				Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}, {Kind: "surname", Value: "Example"}},
			},
			PersonalInfo: []contactmodel.PersonalInfo{{ID: "l-hobby", Kind: "hobby", Value: "Chess"}},
			Notes:        []contactmodel.Note{{ID: "l-note", Note: "a loser note"}},
			Keywords:     []string{"loser-keyword"},
			Anniversaries: []contactmodel.Anniversary{{
				ID: "l-death", Kind: "death",
				Date: contactmodel.AnniversaryDate{Partial: partialDateForControllerTest(2020, 1, 2)},
			}},
			SpeakToAs: &contactmodel.SpeakToAs{Pronouns: []contactmodel.Pronouns{{Pronouns: "she/her"}}},
			Media:     []contactmodel.Resource{{ID: "l-logo", Kind: "logo", URI: "https://example.com/logo.png"}},
		},
		Envelope: contactmodel.CRMEnvelope{
			PersonalInfoMeta: map[string]contactmodel.PersonalInfoMeta{
				"l-hobby": {Sensitivity: models.RelationshipSensitivitySecret},
			},
		},
		Passthrough: contactmodel.Passthrough{
			VCard: []contactmodel.JCardProp{{Name: "X-CLUB", Type: "text", Value: json.RawMessage(`"gold"`)}, {Name: "X-OTHER", Type: "text", Value: json.RawMessage(`"new"`)}},
		},
	}, "")
	require.NoError(t, db.Create(&loser).Error)

	router := goldenMergeRouter(t, db, user.ID)
	previewResp := doGoldenMerge(t, router, "/contacts/merge/preview",
		models.ContactMergeRequest{KeepID: keeper.ID, MergeID: loser.ID})
	require.Equal(t, http.StatusOK, previewResp.Code, previewResp.Body.String())
	var previewJSON map[string]json.RawMessage
	require.NoError(t, json.Unmarshal(previewResp.Body.Bytes(), &previewJSON))
	require.Contains(t, previewJSON, "not_carried", "preview response must carry the additive not_carried array")
	var previewNC []models.ContactMergeNotCarried
	require.NoError(t, json.Unmarshal(previewJSON["not_carried"], &previewNC))

	commitResp := doGoldenMerge(t, router, "/contacts/merge",
		models.ContactMergeRequest{KeepID: keeper.ID, MergeID: loser.ID})
	require.Equal(t, http.StatusOK, commitResp.Code, commitResp.Body.String())
	var commitJSON map[string]json.RawMessage
	require.NoError(t, json.Unmarshal(commitResp.Body.Bytes(), &commitJSON))
	require.Contains(t, commitJSON, "not_carried", "merge response must carry the additive not_carried array")
	var commitNC []models.ContactMergeNotCarried
	require.NoError(t, json.Unmarshal(commitJSON["not_carried"], &commitNC))
	assert.Equal(t, previewNC, commitNC, "preview and commit must report the same not_carried values")
	require.NotEmpty(t, commitNC)
	assert.Contains(t, string(commitJSON["not_carried"]), "she/her")
	assert.Contains(t, string(commitJSON["not_carried"]), "gold")

	var got models.Contact
	require.NoError(t, db.First(&got, keeper.ID).Error)
	require.Len(t, got.Card.PersonalInfo, 1)
	assert.Equal(t, "Chess", got.Card.PersonalInfo[0].Value)
	assert.Equal(t, models.RelationshipSensitivitySecret, got.CRM.PersonalInfoMeta[got.Card.PersonalInfo[0].ID].Sensitivity)
	require.Len(t, got.Card.Notes, 1)
	assert.Equal(t, "a loser note", got.Card.Notes[0].Note)
	assert.Contains(t, got.Card.Keywords, "loser-keyword")
	require.Len(t, got.Card.Anniversaries, 1)
	assert.Equal(t, "death", got.Card.Anniversaries[0].Kind)
	require.Len(t, got.Card.Media, 1)
	assert.Equal(t, "logo", got.Card.Media[0].Kind)
	assert.Equal(t, 2, len(got.Passthrough.VCard))
	// Conflicting values keep the keeper's.
	require.NotNil(t, got.Card.SpeakToAs)
	assert.Equal(t, "they/them", got.Card.SpeakToAs.Pronouns[0].Pronouns)
	for _, p := range got.Passthrough.VCard {
		if p.Name == "X-CLUB" {
			assert.JSONEq(t, `"silver"`, string(p.Value))
		}
	}

	var note models.Note
	require.NoError(t, db.Where("user_id = ? AND contact_id = ? AND content LIKE ?", user.ID, keeper.ID, "%Merged contact #% into this record.%").First(&note).Error)
	assert.Contains(t, note.Content, "she/her")
	assert.Contains(t, note.Content, "gold")
	assert.Contains(t, note.Content, "X-CLUB")
}

// The web and Android suites read this fixture (#4446), so its example must hold
// exactly the fields the server sends, including a non-empty not_carried.
func TestContactMergePreviewFixture_MatchesTheServerResponse(t *testing.T) {
	raw, err := os.ReadFile(filepath.Join("..", "..", "testdata", "contract-fixtures", "contact-merge-preview.json"))
	require.NoError(t, err, "regenerate with `cd backend && go run ./cmd/gencontract`")

	var preview models.ContactMergePreviewResponse
	dec := json.NewDecoder(bytes.NewReader(raw))
	dec.DisallowUnknownFields()
	require.NoError(t, dec.Decode(&preview), "the example has a field the server does not send")

	encoded, err := json.Marshal(preview)
	require.NoError(t, err)
	require.JSONEq(t, string(encoded), string(raw), "the example does not match what the server would send")
	assert.Equal(t, []models.ContactMergeNotCarried{
		{Field: "pronouns", Value: "she/her"},
		{Field: "passthrough.vcard.X-CLUB", Value: "gold"},
		{Field: "card.language", Value: "de"},
	}, preview.NotCarried)
}

func partialDateForControllerTest(y, m, d int) *contactmodel.PartialDate {
	return &contactmodel.PartialDate{Year: &y, Month: &m, Day: &d}
}

// The loser's graph-projected tags/relationships must not be copied into the
// keeper's stored Card by the Card-only merge; they are repointed as graph
// rows and projected read-time only.
func TestContactMerge_DoesNotStoreProjectedTagsOrRelationshipsInKeeperCard(t *testing.T) {
	db := dbtest.New(t)
	closeTestDBAtTeardown(t, db)
	user := models.User{Username: "card-only-proj", Password: "password123!A", Email: "card-only-proj@example.com"}
	require.NoError(t, db.Create(&user).Error)

	keeper := models.Contact{UserID: user.ID, Firstname: "Ada"}
	loser := models.Contact{UserID: user.ID, Firstname: "Ada", Lastname: "L"}
	third := models.Contact{UserID: user.ID, Firstname: "Cy"}
	require.NoError(t, db.Create(&keeper).Error)
	require.NoError(t, db.Create(&loser).Error)
	require.NoError(t, db.Create(&third).Error)
	require.NoError(t, db.Create(&models.Tag{UserID: user.ID, Name: "loser-tag"}).Error)
	var tag models.Tag
	require.NoError(t, db.Where("user_id = ? AND name = ?", user.ID, "loser-tag").First(&tag).Error)
	require.NoError(t, db.Create(&models.ContactTag{TagID: tag.ID, UserID: user.ID, ContactVCardUID: loser.VCardUID}).Error)
	require.NoError(t, db.Create(&models.RelationshipEdge{
		UserID: user.ID, SourceID: loser.VCardUID, TargetID: third.VCardUID,
		Type: "friend_of", Source: models.RelationshipSourceUserConfirmed, Confidence: 1,
		Status: models.RelationshipStatusConfirmed, Sensitivity: models.RelationshipSensitivityNormal,
	}).Error)

	router := goldenMergeRouter(t, db, user.ID)
	commitResp := doGoldenMerge(t, router, "/contacts/merge",
		models.ContactMergeRequest{KeepID: keeper.ID, MergeID: loser.ID})
	require.Equal(t, http.StatusOK, commitResp.Code, commitResp.Body.String())

	var got models.Contact
	require.NoError(t, db.First(&got, keeper.ID).Error)
	assert.NotContains(t, got.Card.Keywords, "loser-tag", "projected tag must live only in ContactTag")
	assert.Empty(t, got.Card.RelatedTo, "projected relationship must live only in RelationshipEdge")
}
