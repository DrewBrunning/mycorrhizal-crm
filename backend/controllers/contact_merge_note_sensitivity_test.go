package controllers

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"

	"mycorrhizal/atrest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// #4373: a merge note has no sensitivity tier and is indexed in notes_fts, so a
// private or secret custom-field value must never be written into it.
func TestContactMerge_FieldValueSensitivityInMergeNote(t *testing.T) {
	for _, tc := range []struct{ name, tier string }{
		{"private", "private"},
		{"secret", "secret"},
		{"normal control", "normal"},
		{"empty tier means normal", ""},
	} {
		t.Run(tc.name, func(t *testing.T) {
			db, router := setupRouter(t)
			require.NoError(t, atrest.Initialize(db, bytes.Repeat([]byte{7}, 32)))
			t.Cleanup(atrest.ResetForTest)
			router.POST("/contacts/merge/preview", withValidated(func() any { return &models.ContactMergeRequest{} }), PreviewContactMerge)
			router.POST("/contacts/merge", withValidated(func() any { return &models.ContactMergeRequest{} }), CommitContactMerge)
			var user models.User
			require.NoError(t, db.First(&user).Error)
			keeper := models.Contact{UserID: user.ID, Firstname: "Same"}
			loser := models.Contact{UserID: user.ID, Firstname: "Same"}
			require.NoError(t, db.Create(&keeper).Error)
			require.NoError(t, db.Create(&loser).Error)
			def := models.FieldDefinition{UserID: user.ID, Label: "Door code", Key: "door", Target: "contact", Type: "string", Sensitivity: tc.tier}
			require.NoError(t, db.Create(&def).Error)
			for uid, v := range map[string]string{keeper.VCardUID: `"zebrakeep"`, loser.VCardUID: `"zebralose"`} {
				require.NoError(t, db.Create(&models.FieldValue{UserID: user.ID, EntityID: uid, FieldDefinitionID: def.ID, Value: json.RawMessage(v)}).Error)
			}

			post := func(path string) string {
				body, err := json.Marshal(models.ContactMergeRequest{KeepID: keeper.ID, MergeID: loser.ID, Resolutions: map[string]string{def.ID: `"zebrakeep"`}})
				require.NoError(t, err)
				req, err := http.NewRequest("POST", path, bytes.NewReader(body))
				require.NoError(t, err)
				req.Header.Set("Content-Type", "application/json")
				w := httptest.NewRecorder()
				router.ServeHTTP(w, req)
				require.Equal(t, http.StatusOK, w.Code, w.Body.String())
				return w.Body.String()
			}
			// The owner still sees every tier in the preview, and the wire
			// shape is unchanged.
			preview := post("/contacts/merge/preview")
			assert.Contains(t, preview, "zebrakeep")
			assert.Contains(t, preview, "zebralose")
			assert.NotContains(t, preview, `"sensitivity"`)
			post("/contacts/merge")

			var note models.Note
			require.NoError(t, db.Order("id desc").First(&note).Error)
			assert.Contains(t, note.Content, "Door code")
			protected := tc.tier == "private" || tc.tier == "secret"
			if protected {
				assert.Contains(t, note.Content, "- Door code: resolved (value not shown: "+tc.tier+" field)")
			} else {
				assert.Contains(t, note.Content, `- Door code: set to "\"zebrakeep\"" (was "\"zebrakeep\"", merged contact had "\"zebralose\"")`)
			}
			for _, term := range []string{"zebrakeep", "zebralose"} {
				var hits int64
				require.NoError(t, db.Raw("SELECT count(*) FROM notes_fts WHERE notes_fts MATCH ?", term).Scan(&hits).Error)
				if protected {
					assert.NotContains(t, note.Content, term)
					assert.Zero(t, hits, "protected value %q is in the plaintext notes index", term)
				} else {
					assert.Equal(t, int64(1), hits, term)
				}
			}
		})
	}
}
