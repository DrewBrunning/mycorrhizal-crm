package controllers

import (
	"bytes"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"strconv"
	"sync"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/fireandforget"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4073: conditional DELETE handlers re-check the row's revision inside
// the delete transaction as its first statement. A DELETE carrying an If-Match
// that was current when the row was loaded must still lose (412) to a
// concurrent update that lands before the delete's write transaction starts.
// If the row vanished during the pause, the delete is a 404.

type deleteRaceEnv struct {
	t      *testing.T
	db     *gorm.DB
	user   models.User
	router *gin.Engine
}

func newDeleteRaceEnv(t *testing.T) *deleteRaceEnv {
	t.Helper()
	db := dbtest.New(t)
	user := models.User{Username: "deleterace", Password: "password123!A", Email: "deleterace@example.com"}
	require.NoError(t, db.Create(&user).Error)

	gin.SetMode(gin.ReleaseMode)
	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", user.ID)
		c.Set("cfg", config.Config{})
		c.Next()
	})
	router.PUT("/contacts/:id", withValidated(func() any { return &models.ContactRecordInput{} }), UpdateContact)
	router.DELETE("/contacts/:id", DeleteContact)
	router.PUT("/notes/:id", withValidated(func() any { return &models.NoteInput{} }), UpdateNote)
	router.DELETE("/notes/:id", DeleteNote)
	router.PUT("/activities/:id", withValidated(func() any { return &models.ActivityInput{} }), UpdateActivity)
	router.DELETE("/activities/:id", DeleteActivity)
	router.PUT("/life-events/:id", withValidated(func() any { return &models.LifeEventInput{} }), UpdateLifeEvent)
	router.DELETE("/life-events/:id", DeleteLifeEvent)
	router.PUT("/reminders/:id", withValidated(func() any { return &models.ReminderInput{} }), UpdateReminder)
	router.DELETE("/reminders/:id", DeleteReminder)
	router.PUT("/entities/:id", withValidated(func() any { return &models.EntityInput{} }), UpdateEntity)
	router.DELETE("/entities/:id", DeleteEntity)
	router.PUT("/contacts/:id/entity-links/:linkId", withValidated(func() any { return &models.ContactEntityLinkInput{} }), UpdateContactEntityLink)
	router.DELETE("/contacts/:id/entity-links/:linkId", DeleteContactEntityLink)

	return &deleteRaceEnv{t: t, db: db, user: user, router: router}
}

func (e *deleteRaceEnv) do(method, path, ifMatch string, body any) *httptest.ResponseRecorder {
	var buf bytes.Buffer
	if body != nil {
		require.NoError(e.t, json.NewEncoder(&buf).Encode(body))
	}
	req, _ := http.NewRequest(method, path, &buf)
	req.Header.Set("Content-Type", "application/json")
	if ifMatch != "" {
		req.Header.Set("If-Match", ifMatch)
	}
	w := httptest.NewRecorder()
	e.router.ServeHTTP(w, req)
	return w
}

// liveRevision returns the row's stored revision and whether it is still live.
func liveRevision(t *testing.T, db *gorm.DB, table string, id any) (int64, bool) {
	t.Helper()
	var row struct{ Revision int64 }
	err := db.Table(table).Select("revision").
		Where("id = ? AND deleted_at IS NULL", id).
		Take(&row).Error
	if errors.Is(err, gorm.ErrRecordNotFound) {
		return 0, false
	}
	require.NoError(t, err)
	return row.Revision, true
}

type deleteRaceCase struct {
	name  string
	table string
	setup func(t *testing.T, env *deleteRaceEnv) (path string, updateBody any, id any)
}

func deleteRaceCases() []deleteRaceCase {
	return []deleteRaceCase{
		{
			name:  "contact",
			table: "contacts",
			setup: func(t *testing.T, env *deleteRaceEnv) (string, any, any) {
				c := models.Contact{UserID: env.user.ID, Firstname: "Alice"}
				require.NoError(t, env.db.Create(&c).Error)
				return "/contacts/" + strconv.Itoa(int(c.ID)), contactCardBody("Concurrent", ""), c.ID
			},
		},
		{
			name:  "note",
			table: "notes",
			setup: func(t *testing.T, env *deleteRaceEnv) (string, any, any) {
				n := models.Note{UserID: env.user.ID, Content: "original", Date: time.Now()}
				require.NoError(t, env.db.Create(&n).Error)
				return "/notes/" + strconv.Itoa(int(n.ID)), models.NoteInput{Content: "concurrent update", Date: time.Now()}, n.ID
			},
		},
		{
			name:  "activity",
			table: "activities",
			setup: func(t *testing.T, env *deleteRaceEnv) (string, any, any) {
				a := models.Activity{UserID: env.user.ID, Title: "original", Date: time.Now()}
				require.NoError(t, env.db.Create(&a).Error)
				return "/activities/" + strconv.Itoa(int(a.ID)), models.ActivityInput{Title: "concurrent update", Date: time.Now()}, a.ID
			},
		},
		{
			name:  "reminder",
			table: "reminders",
			setup: func(t *testing.T, env *deleteRaceEnv) (string, any, any) {
				c := models.Contact{UserID: env.user.ID, Firstname: "Alice"}
				require.NoError(t, env.db.Create(&c).Error)
				byMail, reoccur := false, true
				r := models.Reminder{
					UserID: env.user.ID, Message: "original", ByMail: &byMail,
					RemindAt: time.Now().Add(24 * time.Hour), Recurrence: "once",
					ReoccurFromCompletion: &reoccur, ContactID: &c.ID,
				}
				require.NoError(t, env.db.Create(&r).Error)
				body := models.ReminderInput{
					Message: "concurrent update", ByMail: &byMail,
					RemindAt: time.Now().Add(24 * time.Hour), Recurrence: "once",
					ReoccurFromCompletion: &reoccur, ContactID: &c.ID,
				}
				return "/reminders/" + strconv.Itoa(int(r.ID)), body, r.ID
			},
		},
		{
			name:  "life event",
			table: "life_events",
			setup: func(t *testing.T, env *deleteRaceEnv) (string, any, any) {
				c := models.Contact{UserID: env.user.ID, Firstname: "Alice"}
				require.NoError(t, env.db.Create(&c).Error)
				year := 2024
				ev := models.LifeEvent{
					UserID: env.user.ID, EntityID: c.VCardUID, Type: models.LifeEventTypeMoved,
					Date: &contactmodel.PartialDate{Year: &year}, Source: models.LifeEventSourceUser,
				}
				require.NoError(t, env.db.Create(&ev).Error)
				body := models.LifeEventInput{
					EntityID: c.VCardUID, Type: models.LifeEventTypeMoved,
					Source: models.LifeEventSourceUser, Description: "concurrent update",
				}
				return "/life-events/" + ev.ID, body, ev.ID
			},
		},
		{
			name:  "entity",
			table: "entities",
			setup: func(t *testing.T, env *deleteRaceEnv) (string, any, any) {
				e := models.Entity{UserID: env.user.ID, Kind: models.EntityKindPet, Name: "Rex"}
				require.NoError(t, e.SetCore(&models.PetCore{Species: "dog"}))
				require.NoError(t, env.db.Create(&e).Error)
				return "/entities/" + e.ID, models.EntityInput{Name: "Rex Updated"}, e.ID
			},
		},
		{
			name:  "contact-entity link",
			table: "contact_entity_links",
			setup: func(t *testing.T, env *deleteRaceEnv) (string, any, any) {
				c := models.Contact{UserID: env.user.ID, Firstname: "Alice"}
				require.NoError(t, env.db.Create(&c).Error)
				e := models.Entity{UserID: env.user.ID, Kind: models.EntityKindPet, Name: "Rex"}
				require.NoError(t, e.SetCore(&models.PetCore{Species: "dog"}))
				require.NoError(t, env.db.Create(&e).Error)
				link := models.ContactEntityLink{
					UserID: env.user.ID, ContactVCardUID: c.VCardUID, EntityID: e.ID,
					Kind: models.EntityKindPet, Role: "owner", IsPrimary: false, Sensitivity: "normal",
				}
				require.NoError(t, env.db.Create(&link).Error)
				body := models.ContactEntityLinkInput{Role: "owner"}
				return "/contacts/" + strconv.Itoa(int(c.ID)) + "/entity-links/" + link.ID, body, link.ID
			},
		},
	}
}

func TestReviewConditionalDeleteRejectsStaleIfMatchAfterConcurrentUpdate(t *testing.T) {
	for _, tc := range deleteRaceCases() {
		t.Run(tc.name, func(t *testing.T) {
			env := newDeleteRaceEnv(t)
			path, updateBody, id := tc.setup(t, env)

			barrier := newRaceBarrier(t, env.db, tc.table)

			var wg sync.WaitGroup
			var wDel *httptest.ResponseRecorder
			wg.Add(1)
			go func() {
				defer wg.Done()
				wDel = env.do(http.MethodDelete, path, `"1"`, nil)
			}()

			barrier.waitForStart()

			wPut := env.do(http.MethodPut, path, `"1"`, updateBody)
			require.Equal(t, http.StatusOK, wPut.Code, wPut.Body.String())

			barrier.letGo()
			wg.Wait()
			fireandforget.Wait()

			assert412(t, wDel)
			rev, live := liveRevision(t, env.db, tc.table, id)
			require.True(t, live, "the row must stay live after the rejected stale delete")
			assert.EqualValues(t, 2, rev, "the concurrent update's revision must survive")
		})
	}
}

func TestConditionalDelete_RowDeletedDuringPauseReturns404(t *testing.T) {
	for _, tc := range deleteRaceCases() {
		t.Run(tc.name, func(t *testing.T) {
			env := newDeleteRaceEnv(t)
			path, _, id := tc.setup(t, env)

			barrier := newRaceBarrier(t, env.db, tc.table)

			var wg sync.WaitGroup
			var wDel *httptest.ResponseRecorder
			wg.Add(1)
			go func() {
				defer wg.Done()
				wDel = env.do(http.MethodDelete, path, `"1"`, nil)
			}()

			barrier.waitForStart()

			wOther := env.do(http.MethodDelete, path, `"1"`, nil)
			require.Equal(t, http.StatusOK, wOther.Code, wOther.Body.String())

			barrier.letGo()
			wg.Wait()
			fireandforget.Wait()

			require.Equal(t, http.StatusNotFound, wDel.Code, wDel.Body.String())
			_, live := liveRevision(t, env.db, tc.table, id)
			assert.False(t, live)
		})
	}
}

func TestConditionalDelete_StarAndAbsentIfMatchStillDelete(t *testing.T) {
	for _, tc := range deleteRaceCases() {
		for _, header := range []string{"*", ""} {
			name := tc.name + "/header=" + header
			if header == "" {
				name = tc.name + "/no-header"
			}
			t.Run(name, func(t *testing.T) {
				env := newDeleteRaceEnv(t)
				path, _, id := tc.setup(t, env)

				w := env.do(http.MethodDelete, path, header, nil)
				require.Equal(t, http.StatusOK, w.Code, w.Body.String())
				fireandforget.Wait()
				_, live := liveRevision(t, env.db, tc.table, id)
				assert.False(t, live)
			})
		}
	}
}

func TestConditionalDelete_ContactWithRelationshipEdgesCurrentIfMatchSucceeds(t *testing.T) {
	env := newDeleteRaceEnv(t)
	contact := models.Contact{UserID: env.user.ID, Firstname: "Alice"}
	require.NoError(t, env.db.Create(&contact).Error)
	other := models.Contact{UserID: env.user.ID, Firstname: "Bob"}
	require.NoError(t, env.db.Create(&other).Error)

	edge := models.RelationshipEdge{
		UserID: env.user.ID, SourceID: contact.VCardUID, TargetID: other.VCardUID,
		Type: "related_to", Source: models.RelationshipSourceUserConfirmed,
		Status: models.RelationshipStatusConfirmed, Sensitivity: models.RelationshipSensitivityNormal, Confidence: 1,
	}
	require.NoError(t, env.db.Create(&edge).Error)

	var current models.Contact
	require.NoError(t, env.db.First(&current, contact.ID).Error)
	path := "/contacts/" + strconv.Itoa(int(contact.ID))
	w := env.do(http.MethodDelete, path, `"`+strconv.FormatInt(current.Revision, 10)+`"`, nil)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	fireandforget.Wait()

	var edges int64
	require.NoError(t, env.db.Model(&models.RelationshipEdge{}).
		Where("user_id = ? AND (source_id = ? OR target_id = ?)", env.user.ID, contact.VCardUID, contact.VCardUID).
		Count(&edges).Error)
	assert.Zero(t, edges, "the relationship edge must be cascaded away with the contact")
}
