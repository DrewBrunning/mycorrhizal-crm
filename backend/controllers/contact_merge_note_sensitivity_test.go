package controllers

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"

	"mycorrhizal/atrest"
	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"
	"mycorrhizal/services"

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

// #4410: a conflicting passthrough property that belongs to a private or secret
// custom field is named in the merge note without its value. JSContact
// passthrough has no field to take a tier from, so its values are never written.
func TestContactMerge_PassthroughSensitivityInMergeNote(t *testing.T) {
	for _, tc := range []struct {
		name, tier      string
		retired, hidden bool
	}{
		{"private", "private", false, true},
		{"secret", "secret", false, true},
		{"retired secret", "secret", true, true},
		{"normal control", "normal", false, false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			db, router := setupRouter(t)
			router.POST("/contacts/merge", withValidated(func() any { return &models.ContactMergeRequest{} }), CommitContactMerge)
			var user models.User
			require.NoError(t, db.First(&user).Error)
			def := models.FieldDefinition{UserID: user.ID, Label: "Door code", Key: "door", Target: "contact", Type: "string", Projection: "vcard:X-DOOR", Sensitivity: tc.tier}
			require.NoError(t, db.Create(&def).Error)
			if tc.retired {
				require.NoError(t, db.Model(&models.FieldDefinition{}).Where("id = ?", def.ID).
					Update("retired_at", time.Date(2026, 1, 2, 3, 4, 5, 0, time.UTC)).Error)
			}
			contact := func(door, club, extension string) models.Contact {
				c := models.Contact{UserID: user.ID, Firstname: "Same", Passthrough: contactmodel.Passthrough{
					VCard: []contactmodel.JCardProp{
						{Name: "x-door", Type: "text", Value: json.RawMessage(`"` + door + `"`)},
						{Name: "x-club", Type: "text", Value: json.RawMessage(`"` + club + `"`)},
					},
					JSContact: map[string]json.RawMessage{"/example.com:ext": json.RawMessage(`"` + extension + `"`)},
				}}
				require.NoError(t, db.Create(&c).Error)
				return c
			}
			keeper := contact("zebrakeep", "chess", "yakkeep")
			loser := contact("zebralose", "golf", "yaklose")

			body, err := json.Marshal(models.ContactMergeRequest{KeepID: keeper.ID, MergeID: loser.ID, Resolutions: map[string]string{}})
			require.NoError(t, err)
			req, err := http.NewRequest("POST", "/contacts/merge", bytes.NewReader(body))
			require.NoError(t, err)
			req.Header.Set("Content-Type", "application/json")
			w := httptest.NewRecorder()
			router.ServeHTTP(w, req)
			require.Equal(t, http.StatusOK, w.Code, w.Body.String())
			// The response is the owner's own view and keeps every value.
			assert.Contains(t, w.Body.String(), "zebralose")
			assert.Contains(t, w.Body.String(), "yaklose")

			var note models.Note
			require.NoError(t, db.Order("id desc").First(&note).Error)
			assert.Contains(t, note.Content, "passthrough.vcard.X-CLUB")
			assert.Contains(t, note.Content, "golf", "a property no field owns keeps its value")
			assert.Contains(t, note.Content, "passthrough.vcard.X-DOOR", "the property is still named")
			assert.Contains(t, note.Content, "passthrough.jscontact.example.com:ext")

			hits := func(term string) int64 {
				var n int64
				require.NoError(t, db.Raw("SELECT count(*) FROM notes_fts WHERE notes_fts MATCH ?", term).Scan(&n).Error)
				return n
			}
			assert.NotContains(t, note.Content, "yak")
			assert.Zero(t, hits("yaklose"))
			if tc.hidden {
				assert.NotContains(t, note.Content, "zebra")
				assert.Contains(t, note.Content, "(value not shown: "+tc.tier+" field)")
				assert.Zero(t, hits("zebralose"), "the protected value is in the plaintext notes index")
			} else {
				assert.Contains(t, note.Content, "zebralose")
				assert.Equal(t, int64(1), hits("zebralose"))
			}
		})
	}
}

// #4410: when the definitions cannot be read there is no telling which
// property is protected, so the merge note quotes no passthrough value.
func TestContactMerge_HidesPassthroughValuesWhenDefinitionsCannotBeLoaded(t *testing.T) {
	logtest.AllowWarnings(t, "the path under test logs the failed definition lookup")
	db, _ := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	dbtest.HideTable(t, db, "field_definitions")

	content := services.BuildContactMergeNoteContent(&models.Contact{Firstname: "Bob"},
		&models.ContactMergeResolution{NotCarried: []models.ContactMergeNotCarried{
			{Field: "pronouns", Value: "she/her"},
			{Field: "passthrough.vcard.X-DOOR", Value: "zebra"},
		}},
		map[string]string{}, models.ContactMergeAssociationCounts{}, 0,
		services.LoadPassthroughRedaction(db, user.ID))

	assert.Contains(t, content, "she/her")
	assert.Contains(t, content, "passthrough.vcard.X-DOOR: (value not shown: secret field)")
	assert.NotContains(t, content, "zebra")
}
