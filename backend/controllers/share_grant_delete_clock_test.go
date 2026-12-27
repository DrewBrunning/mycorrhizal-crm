package controllers

import (
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"
	"time"

	"mycorrhizal/internal/clock"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4074: deleting a note, activity or circle revokes its standing share
// grants on the request clock, not the process-wide services clock. Pin the two
// to different instants so a handler reading services.Now() fails.

var (
	grantReqClock = time.Date(2031, 2, 3, 4, 5, 6, 0, time.UTC)
	grantSvcClock = time.Date(2032, 7, 8, 9, 10, 11, 0, time.UTC)
)

// newGrantClockRouter returns the setupRouter fixture with the request clock
// pinned to grantReqClock and the services clock pinned to grantSvcClock.
func newGrantClockRouter(t *testing.T, register func(router *gin.Engine)) (*gorm.DB, *gin.Engine) {
	t.Helper()
	db, router := setupRouter(t)
	withClock(router, clock.NewFake(grantReqClock))
	t.Cleanup(services.SetClock(clock.NewFake(grantSvcClock)))
	register(router)
	return db, router
}

func assertGrantRevokedAt(t *testing.T, db *gorm.DB, grantID string, want time.Time) {
	t.Helper()
	var got models.ShareGrant
	require.NoError(t, db.First(&got, "id = ?", grantID).Error)
	assert.Equal(t, models.ShareGrantStatusRevoked, got.Status)
	require.NotNil(t, got.RevokedAt)
	assert.True(t, got.RevokedAt.Equal(want), "revoked_at = %v, want request clock %v", *got.RevokedAt, want)
}

func TestDeleteNote_RevocationUsesRequestClock(t *testing.T) {
	db, router := newGrantClockRouter(t, func(router *gin.Engine) {
		router.DELETE("/notes/:id", DeleteNote)
	})
	var user models.User
	require.NoError(t, db.First(&user).Error)

	note := models.Note{UserID: user.ID, Content: "shared note", Date: time.Now()}
	require.NoError(t, db.Create(&note).Error)
	g, _ := seedGrantFor(t, db, user.ID, models.ShareGrantEntityNote, note.UUID, models.ShareGrantStatusActive)

	req, _ := http.NewRequest(http.MethodDelete, "/notes/"+strconv.Itoa(int(note.ID)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assertGrantRevokedAt(t, db, g.ID, grantReqClock)
}

func TestDeleteActivity_RevocationUsesRequestClock(t *testing.T) {
	db, router := newGrantClockRouter(t, func(router *gin.Engine) {
		router.DELETE("/activities/:id", DeleteActivity)
	})
	var user models.User
	require.NoError(t, db.First(&user).Error)

	activity := models.Activity{UserID: user.ID, Title: "shared activity", Date: time.Now()}
	require.NoError(t, db.Create(&activity).Error)
	g, _ := seedGrantFor(t, db, user.ID, models.ShareGrantEntityActivity, activity.UUID, models.ShareGrantStatusActive)

	req, _ := http.NewRequest(http.MethodDelete, "/activities/"+strconv.Itoa(int(activity.ID)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assertGrantRevokedAt(t, db, g.ID, grantReqClock)
}

func TestDeleteCircle_RevocationUsesRequestClock(t *testing.T) {
	db, router := newGrantClockRouter(t, func(router *gin.Engine) {
		router.DELETE("/circles/:id", DeleteCircle)
	})
	var user models.User
	require.NoError(t, db.First(&user).Error)

	circle := models.Circle{UserID: user.ID, Name: "Shared circle"}
	require.NoError(t, db.Create(&circle).Error)
	g, _ := seedGrantFor(t, db, user.ID, models.ShareGrantEntityCircle, circle.ID, models.ShareGrantStatusActive)

	req, _ := http.NewRequest(http.MethodDelete, "/circles/"+circle.ID, nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assertGrantRevokedAt(t, db, g.ID, grantReqClock)
}
