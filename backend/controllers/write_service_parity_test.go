package controllers

import (
	"context"
	"encoding/json"
	"fmt"
	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"
	"net/http"
	"testing"
	"time"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3349 (ADR 0047 §3): the REST controllers are thin adapters over the
// same services the MCP write tools call. This pins that, for the same input
// and database, a REST refusal and the service's refusal are the same error —
// status, code, reason code and details — so validation, ownership and
// conditional-write behaviour cannot drift between the two surfaces. The
// service path takes no HTTP request: it is called with a context and *gorm.DB.

type restErr struct {
	Error struct {
		Code         string         `json:"code"`
		ReasonCode   string         `json:"reason_code"`
		ReasonParams map[string]any `json:"reason_params"`
		Details      map[string]any `json:"details"`
	} `json:"error"`
}

func assertSameError(t *testing.T, name string, w interface {
	Bytes() []byte
}, status int, svc *apperrors.AppError) {
	t.Helper()
	require.NotNil(t, svc, name)
	var r restErr
	require.NoError(t, json.Unmarshal(w.Bytes(), &r), name)
	assert.Equal(t, svc.HTTPStatus, status, name)
	assert.Equal(t, svc.Code, r.Error.Code, name)
	assert.Equal(t, svc.ReasonCode, r.Error.ReasonCode, name)
	// Compare details via JSON so numeric/string typing matches the wire.
	want, _ := json.Marshal(svc.Details)
	got, _ := json.Marshal(r.Error.Details)
	if len(svc.Details) == 0 {
		assert.Empty(t, r.Error.Details, name)
	} else {
		assert.JSONEq(t, string(want), string(got), name)
	}
}

type bufWrap struct{ b []byte }

func (b bufWrap) Bytes() []byte { return b.b }

func TestParity_NoteAndActivityRefusals_RESTEqualsService(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/contacts/:id/notes", middleware.ValidateJSONMiddleware(&models.NoteInput{}), CreateNote)
	router.POST("/notes", middleware.ValidateJSONMiddleware(&models.NoteInput{}), CreateUnassignedNote)
	router.PUT("/notes/:id", middleware.ValidateJSONMiddleware(&models.NoteInput{}), UpdateNote)
	router.POST("/activities", middleware.ValidateJSONMiddleware(&models.ActivityInput{}), CreateActivity)
	router.PUT("/activities/:id", middleware.ValidateJSONMiddleware(&models.ActivityInput{}), UpdateActivity)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	other := models.User{Username: "other", Password: "password123", Email: "o@example.com"}
	require.NoError(t, db.Create(&other).Error)
	theirs := models.Contact{UserID: other.ID, Firstname: "T"}
	require.NoError(t, db.Create(&theirs).Error)
	theirNote := models.Note{UserID: other.ID, Content: "theirs", Date: time.Now()}
	require.NoError(t, db.Create(&theirNote).Error)
	note := models.Note{UserID: user.ID, Content: "mine", Date: time.Now()}
	require.NoError(t, db.Create(&note).Error)
	act := models.Activity{UserID: user.ID, Title: "mine", Date: time.Now()}
	require.NoError(t, db.Create(&act).Error)

	ctx := context.Background()
	cfg := config.Config{}
	date := "2026-03-04T00:00:00Z"
	d, _ := time.Parse(time.RFC3339, date)
	before := map[string]string{"If-Match": "999"}

	type tc struct {
		name   string
		method string
		path   string
		body   map[string]any
		hdr    map[string]string
		svc    func() *apperrors.AppError
	}
	noteIn := func(content string, cid *uint) models.NoteInput {
		return models.NoteInput{Content: content, Date: d, ContactID: cid}
	}
	tid := theirs.ID
	missing := uint(99999)
	cases := []tc{
		{"note create empty", "POST", "/notes", map[string]any{"content": "", "date": date}, nil, func() *apperrors.AppError {
			_, e := services.CreateNote(ctx, db, cfg, user.ID, noteIn("", nil), services.NoteCreateOptions{})
			return e
		}},
		{"note create foreign contact", "POST", "/notes", map[string]any{"content": "x", "date": date, "contact_id": tid}, nil, func() *apperrors.AppError {
			_, e := services.CreateNote(ctx, db, cfg, user.ID, noteIn("x", &tid), services.NoteCreateOptions{})
			return e
		}},
		{"note create path foreign contact", "POST", fmt.Sprintf("/contacts/%d/notes", tid), map[string]any{"content": "x", "date": date}, nil, func() *apperrors.AppError {
			_, e := services.CreateNote(ctx, db, cfg, user.ID, noteIn("x", &tid), services.NoteCreateOptions{ContactFromPath: true})
			return e
		}},
		{"note create path missing contact", "POST", fmt.Sprintf("/contacts/%d/notes", missing), map[string]any{"content": "", "date": date}, nil, func() *apperrors.AppError {
			_, e := services.CreateNote(ctx, db, cfg, user.ID, noteIn("", &missing), services.NoteCreateOptions{ContactFromPath: true})
			return e
		}},
		{"note update foreign note", "PUT", fmt.Sprintf("/notes/%d", theirNote.ID), map[string]any{"content": "x", "date": date}, nil, func() *apperrors.AppError {
			_, e := services.UpdateNote(ctx, db, cfg, user.ID, theirNote.ID, "", noteIn("x", nil))
			return e
		}},
		{"note update stale", "PUT", fmt.Sprintf("/notes/%d", note.ID), map[string]any{"content": "x", "date": date}, before, func() *apperrors.AppError {
			_, e := services.UpdateNote(ctx, db, cfg, user.ID, note.ID, "999", noteIn("x", nil))
			return e
		}},
		{"note update empty", "PUT", fmt.Sprintf("/notes/%d", note.ID), map[string]any{"content": "", "date": date}, nil, func() *apperrors.AppError {
			_, e := services.UpdateNote(ctx, db, cfg, user.ID, note.ID, "", noteIn("", nil))
			return e
		}},
		{"note update foreign contact", "PUT", fmt.Sprintf("/notes/%d", note.ID), map[string]any{"content": "x", "date": date, "contact_id": tid}, nil, func() *apperrors.AppError {
			_, e := services.UpdateNote(ctx, db, cfg, user.ID, note.ID, "", noteIn("x", &tid))
			return e
		}},
		{"activity create foreign contact", "POST", "/activities", map[string]any{"title": "t", "date": date, "contact_ids": []uint{tid}}, nil, func() *apperrors.AppError {
			_, _, e := services.CreateActivity(ctx, db, cfg, user.ID, models.ActivityInput{Title: "t", Date: d, ContactIDs: []uint{tid}})
			return e
		}},
		{"activity create end before start", "POST", "/activities", map[string]any{"title": "t", "date": date, "end_date": "2026-03-03T00:00:00Z"}, nil, func() *apperrors.AppError {
			e := d.AddDate(0, 0, -1)
			_, _, err := services.CreateActivity(ctx, db, cfg, user.ID, models.ActivityInput{Title: "t", Date: d, EndDate: models.OptionalDate{Set: true, Value: &e}})
			return err
		}},
		{"activity update foreign", "PUT", "/activities/" + fmt.Sprint(act.ID+1000), map[string]any{"title": "t", "date": date}, nil, func() *apperrors.AppError {
			_, e := services.UpdateActivity(ctx, db, cfg, user.ID, act.ID+1000, "", models.ActivityInput{Title: "t", Date: d})
			return e
		}},
		{"activity update stale", "PUT", fmt.Sprintf("/activities/%d", act.ID), map[string]any{"title": "t", "date": date}, before, func() *apperrors.AppError {
			_, e := services.UpdateActivity(ctx, db, cfg, user.ID, act.ID, "999", models.ActivityInput{Title: "t", Date: d})
			return e
		}},
		{"activity update foreign contact", "PUT", fmt.Sprintf("/activities/%d", act.ID), map[string]any{"title": "t", "date": date, "contact_ids": []uint{tid}}, nil, func() *apperrors.AppError {
			_, e := services.UpdateActivity(ctx, db, cfg, user.ID, act.ID, "", models.ActivityInput{Title: "t", Date: d, ContactIDs: []uint{tid}})
			return e
		}},
	}
	for _, c := range cases {
		w := charDo(t, router, c.method, c.path, c.body, c.hdr)
		assertSameError(t, c.name, bufWrap{w.Body.Bytes()}, w.Code, c.svc())
		assert.GreaterOrEqual(t, w.Code, 400, c.name)
	}
}

// A successful REST write and a successful service write produce the same row
// shape: the controller adds nothing the service does not.
func TestParity_SuccessfulWritesProduceSameRows(t *testing.T) {
	db, router := setupRouter(t)
	router.POST("/notes", middleware.ValidateJSONMiddleware(&models.NoteInput{}), CreateUnassignedNote)
	var user models.User
	require.NoError(t, db.First(&user).Error)
	date := "2026-03-04T00:00:00Z"
	d, _ := time.Parse(time.RFC3339, date)

	w := charDo(t, router, "POST", "/notes", map[string]any{"content": "same", "date": date}, nil)
	require.Equal(t, http.StatusOK, w.Code)
	svcNote, err := services.CreateNote(context.Background(), db, config.Config{}, user.ID, models.NoteInput{Content: "same", Date: d}, services.NoteCreateOptions{})
	require.Nil(t, err)

	var rows []models.Note
	require.NoError(t, db.Order("id").Find(&rows).Error)
	require.Len(t, rows, 2)
	assert.Equal(t, rows[0].Content, rows[1].Content)
	assert.Equal(t, rows[0].UserID, rows[1].UserID)
	assert.True(t, rows[0].Date.Equal(rows[1].Date))
	assert.Equal(t, rows[0].Revision, rows[1].Revision)
	assert.Equal(t, svcNote.ID, rows[1].ID)
}
