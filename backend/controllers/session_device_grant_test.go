package controllers

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #4021: revoking a session also ends the biometric sign-in (device
// grant) of that device, and revoking a grant ends the sessions linked to it.

type grantEnv struct {
	t   *testing.T
	db  *gorm.DB
	cfg config.Config
}

func newGrantEnv(t *testing.T) *grantEnv {
	t.Helper()
	gin.SetMode(gin.TestMode)
	return &grantEnv{t: t, db: dbtest.New(t), cfg: testConfig()}
}

func (e *grantEnv) user(name string) models.User {
	e.t.Helper()
	hashed, err := services.HashPassword("pw")
	require.NoError(e.t, err)
	u := models.User{Username: name, Email: name + "@example.com", Password: hashed}
	require.NoError(e.t, e.db.Create(&u).Error)
	return u
}

// router authenticates as userID on session sid ("" = API token caller).
func (e *grantEnv) router(userID uint, sid string) *gin.Engine {
	r := gin.New()
	r.Use(func(c *gin.Context) {
		c.Set("db", e.db)
		c.Set("userID", userID)
		c.Set("cfg", e.cfg)
		if sid != "" {
			c.Set("sessionID", sid)
		}
		c.Next()
	})
	cfg := e.cfg
	r.POST("/auth/device/session", middleware.ValidateJSONMiddleware(&models.DeviceGrantSessionInput{}), func(c *gin.Context) { ExchangeDeviceGrant(c, &cfg) })
	r.POST("/auth/device/grants", middleware.ValidateJSONMiddleware(&models.DeviceGrantInput{}), CreateDeviceGrant)
	r.POST("/auth/device/grants/link", middleware.ValidateJSONMiddleware(&models.DeviceGrantLinkInput{}), LinkDeviceGrant)
	r.POST("/auth/device/grants/revoke-all", RevokeAllDeviceGrants)
	r.DELETE("/auth/device/grants/:id", RevokeDeviceGrant)
	r.DELETE("/admin/users/:id/device-grants/:grant_id", AdminRevokeUserDeviceGrant)
	r.POST("/admin/users/:id/device-grants/revoke-all", AdminRevokeAllUserDeviceGrants)
	r.GET("/sessions", ListSessions)
	r.DELETE("/sessions", RevokeOtherSessions)
	r.DELETE("/sessions/:id", RevokeSession)
	return r
}

func (e *grantEnv) do(userID uint, sid, method, path, body string) *httptest.ResponseRecorder {
	e.t.Helper()
	req, err := http.NewRequest(method, path, strings.NewReader(body))
	require.NoError(e.t, err)
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	e.router(userID, sid).ServeHTTP(w, req)
	return w
}

// passwordSession is a password login: a session with no grant link.
func (e *grantEnv) passwordSession(u models.User) string {
	e.t.Helper()
	sid, err := services.CreateSession(e.db, u.ID, &e.cfg, "ua", "10.0.0.1")
	require.NoError(e.t, err)
	return sid
}

type grantRef struct {
	id    uint
	token string
}

func (e *grantEnv) grant(u models.User) grantRef {
	e.t.Helper()
	g, token, err := services.CreateDeviceGrant(e.db, u.ID, "phone")
	require.NoError(e.t, err)
	return grantRef{id: g.ID, token: token}
}

// exchange trades a grant for a session and returns its sid, or "" if refused.
func (e *grantEnv) exchange(g grantRef) string {
	e.t.Helper()
	w := e.do(0, "", http.MethodPost, "/auth/device/session", `{"device_token":"`+g.token+`"}`)
	if w.Code == http.StatusUnauthorized {
		return ""
	}
	require.Equal(e.t, http.StatusOK, w.Code, w.Body.String())
	for _, c := range w.Result().Cookies() {
		if c.Name == "auth_token" {
			sid := services.SessionIDFromToken(c.Value, &e.cfg)
			require.NotEmpty(e.t, sid)
			return sid
		}
	}
	e.t.Fatal("exchange set no auth_token cookie")
	return ""
}

func (e *grantEnv) sessionLive(sid string) bool {
	e.t.Helper()
	var s models.Session
	require.NoError(e.t, e.db.First(&s, "id = ?", sid).Error)
	return s.RevokedAt == nil
}

func (e *grantEnv) grantLive(g grantRef) bool {
	e.t.Helper()
	var row models.DeviceGrant
	require.NoError(e.t, e.db.First(&row, g.id).Error)
	return row.RevokedAt == nil
}

func (e *grantEnv) linkedGrant(sid string) *uint {
	e.t.Helper()
	var s models.Session
	require.NoError(e.t, e.db.First(&s, "id = ?", sid).Error)
	return s.DeviceGrantID
}

func (e *grantEnv) revokeSession(userID uint, currentSID, target string) int {
	e.t.Helper()
	return e.do(userID, currentSID, http.MethodDelete, "/sessions/"+target, "").Code
}

// TC1
func TestRevokeSession_LinkedSessionAlsoEndsItsGrant(t *testing.T) {
	e := newGrantEnv(t)
	u := e.user("alice")
	g := e.grant(u)
	phone := e.exchange(g)
	laptop := e.passwordSession(u)

	require.Equal(t, http.StatusOK, e.revokeSession(u.ID, laptop, phone))

	assert.False(t, e.sessionLive(phone))
	assert.Empty(t, e.exchange(g), "the revoked device cannot sign back in")
	assert.True(t, e.sessionLive(laptop))
}

// TC2
func TestRevokeSession_GrantCreatedDuringPasswordSessionIsEnded(t *testing.T) {
	e := newGrantEnv(t)
	u := e.user("alice")
	phone := e.passwordSession(u)
	w := e.do(u.ID, phone, http.MethodPost, "/auth/device/grants", `{"current_password":"pw"}`)
	require.Equal(t, http.StatusCreated, w.Code, w.Body.String())
	var created models.DeviceGrantCreateResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &created))
	g := grantRef{id: created.ID, token: created.Token}

	require.Equal(t, http.StatusOK, e.revokeSession(u.ID, e.passwordSession(u), phone))

	assert.False(t, e.grantLive(g))
}

// TC3
func TestRevokeSession_OtherDevicesKeepTheirGrants(t *testing.T) {
	e := newGrantEnv(t)
	u := e.user("alice")
	g1, g2 := e.grant(u), e.grant(u)
	phone1, phone2 := e.exchange(g1), e.exchange(g2)

	require.Equal(t, http.StatusOK, e.revokeSession(u.ID, e.passwordSession(u), phone1))

	assert.True(t, e.sessionLive(phone2))
	assert.True(t, e.grantLive(g2))
	assert.NotEmpty(t, e.exchange(g2))
}

// A device holds one grant but can have several sessions (an idled-out one
// plus its replacement). Ending one of them ends the grant, so the others go
// too — except the caller's own, which is the device in the user's hand.
func TestRevokeSession_EndsSiblingSessionsButNotTheCallersOwnDevice(t *testing.T) {
	e := newGrantEnv(t)
	u := e.user("alice")
	g := e.grant(u)
	stale, sibling := e.exchange(g), e.exchange(g)

	// From another device: every session of that phone ends.
	require.Equal(t, http.StatusOK, e.revokeSession(u.ID, e.passwordSession(u), stale))
	assert.False(t, e.sessionLive(sibling))
	assert.False(t, e.grantLive(g))

	// From the phone itself, clearing out its own old session: the phone
	// keeps its grant and its current session.
	g2 := e.grant(u)
	old, current := e.exchange(g2), e.exchange(g2)
	require.Equal(t, http.StatusOK, e.revokeSession(u.ID, current, old))
	assert.False(t, e.sessionLive(old))
	assert.True(t, e.sessionLive(current))
	assert.True(t, e.grantLive(g2))
}

// The Android app (1.9.x included) logs out by listing its sessions and
// deleting the current one (CurrentSessionRevoker). That is a logout, so the
// grant stays and biometric sign-in still works (ADR 0014).
func TestRevokeSession_AndroidLogoutKeepsTheDeviceGrant(t *testing.T) {
	e := newGrantEnv(t)
	u := e.user("alice")
	g := e.grant(u)
	current := e.exchange(g)

	list := e.do(u.ID, current, http.MethodGet, "/sessions", "")
	var body struct {
		Sessions []models.SessionResponse `json:"sessions"`
	}
	require.NoError(t, json.Unmarshal(list.Body.Bytes(), &body))
	var own string
	for _, s := range body.Sessions {
		if s.Current {
			own = s.ID
		}
	}
	require.Equal(t, current, own)

	require.Equal(t, http.StatusOK, e.revokeSession(u.ID, current, own))

	assert.False(t, e.sessionLive(current))
	assert.True(t, e.grantLive(g))
	assert.NotEmpty(t, e.exchange(g), "biometric sign-in still works after logout")
}

// The session and grant revocations are one unit: a failing grant write
// leaves the session alive.
func TestRevokeSession_GrantWriteFailureRevokesNothing(t *testing.T) {
	e := newGrantEnv(t)
	u := e.user("alice")
	g := e.grant(u)
	phone := e.exchange(g)
	laptop := e.passwordSession(u)
	require.NoError(t, e.db.Exec(`CREATE TRIGGER fail_grant_update BEFORE UPDATE OF revoked_at ON device_grants
		BEGIN SELECT RAISE(ABORT, 'injected'); END`).Error)

	assert.Equal(t, http.StatusInternalServerError, e.revokeSession(u.ID, laptop, phone))
	assert.True(t, e.sessionLive(phone))
	assert.True(t, e.grantLive(g))

	w := e.do(u.ID, laptop, http.MethodDelete, "/sessions", "")
	assert.Equal(t, http.StatusInternalServerError, w.Code)
	assert.True(t, e.sessionLive(phone))
	assert.True(t, e.grantLive(g))
}

// TC4
func TestRevokeOtherSessions_KeepsOnlyTheCurrentDevice(t *testing.T) {
	e := newGrantEnv(t)
	u := e.user("alice")
	mine, linked, unlinked, expired := e.grant(u), e.grant(u), e.grant(u), e.grant(u)
	current := e.exchange(mine)
	sibling := e.exchange(mine)
	other := e.exchange(linked)
	old := e.exchange(expired)
	require.NoError(t, e.db.Exec("UPDATE sessions SET expires_at = '2000-01-01 00:00:00' WHERE id = ?", old).Error)

	w := e.do(u.ID, current, http.MethodDelete, "/sessions", "")
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	assert.True(t, e.sessionLive(current))
	assert.True(t, e.grantLive(mine))
	assert.False(t, e.sessionLive(sibling))
	assert.False(t, e.sessionLive(other))
	for name, g := range map[string]grantRef{"linked": linked, "unlinked": unlinked, "expired": expired} {
		assert.False(t, e.grantLive(g), name)
		assert.Empty(t, e.exchange(g), name)
	}
}

func TestRevokeOtherSessions_UnlinkedCurrentSessionEndsEveryGrant(t *testing.T) {
	e := newGrantEnv(t)
	u := e.user("alice")
	g := e.grant(u)

	w := e.do(u.ID, e.passwordSession(u), http.MethodDelete, "/sessions", "")
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())

	assert.False(t, e.grantLive(g))
}

// TC5
func TestLogout_KeepsTheDeviceGrant(t *testing.T) {
	e := newGrantEnv(t)
	u := e.user("alice")
	g := e.grant(u)
	phone := e.exchange(g)
	token, err := services.GenerateToken(u, &e.cfg, phone)
	require.NoError(t, err)

	r := gin.New()
	r.Use(func(c *gin.Context) { c.Set("db", e.db); c.Next() })
	cfg := e.cfg
	r.POST("/logout", func(c *gin.Context) { LogoutUser(c, &cfg, nil) })
	req, _ := http.NewRequest(http.MethodPost, "/logout", nil)
	req.AddCookie(&http.Cookie{Name: "auth_token", Value: token})
	w := httptest.NewRecorder()
	r.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)

	assert.False(t, e.sessionLive(phone))
	assert.True(t, e.grantLive(g))
	assert.NotEmpty(t, e.exchange(g))
}

// TC6
func TestSessionGrantRevocation_IsScopedToTheCaller(t *testing.T) {
	e := newGrantEnv(t)
	alice, bob := e.user("alice"), e.user("bob")
	bobGrant := e.grant(bob)
	bobPhone := e.exchange(bobGrant)
	aliceSID := e.passwordSession(alice)

	assert.Equal(t, http.StatusNotFound, e.revokeSession(alice.ID, aliceSID, bobPhone))
	require.Equal(t, http.StatusOK, e.do(alice.ID, aliceSID, http.MethodDelete, "/sessions", "").Code)
	require.Equal(t, http.StatusOK, e.do(alice.ID, aliceSID, http.MethodPost, "/auth/device/grants/revoke-all", "").Code)
	assert.Equal(t, http.StatusNotFound,
		e.do(alice.ID, aliceSID, http.MethodDelete, "/auth/device/grants/"+strconv.FormatUint(uint64(bobGrant.id), 10), "").Code)

	assert.True(t, e.sessionLive(bobPhone))
	assert.True(t, e.grantLive(bobGrant))
}

// TC7
func TestRevokeSession_WithoutLinkChangesNoGrant(t *testing.T) {
	e := newGrantEnv(t)
	u := e.user("alice")
	g := e.grant(u)
	phone := e.passwordSession(u)

	require.Equal(t, http.StatusOK, e.revokeSession(u.ID, e.passwordSession(u), phone))

	assert.False(t, e.sessionLive(phone))
	assert.True(t, e.grantLive(g))
}

func TestRevokeDeviceGrant_EndsLinkedSessions(t *testing.T) {
	for _, path := range []string{"single", "all", "admin-single", "admin-all"} {
		t.Run(path, func(t *testing.T) {
			e := newGrantEnv(t)
			u, admin := e.user("alice"), e.user("admin")
			g := e.grant(u)
			phone := e.exchange(g)
			laptop := e.passwordSession(u)
			gid, uid := strconv.FormatUint(uint64(g.id), 10), strconv.FormatUint(uint64(u.ID), 10)

			var w *httptest.ResponseRecorder
			switch path {
			case "single":
				w = e.do(u.ID, laptop, http.MethodDelete, "/auth/device/grants/"+gid, "")
			case "all":
				w = e.do(u.ID, laptop, http.MethodPost, "/auth/device/grants/revoke-all", "")
			case "admin-single":
				w = e.do(admin.ID, e.passwordSession(admin), http.MethodDelete, "/admin/users/"+uid+"/device-grants/"+gid, "")
			case "admin-all":
				w = e.do(admin.ID, e.passwordSession(admin), http.MethodPost, "/admin/users/"+uid+"/device-grants/revoke-all", "")
			}
			require.Equal(t, http.StatusOK, w.Code, w.Body.String())

			assert.False(t, e.grantLive(g))
			assert.False(t, e.sessionLive(phone), "the grant's session ends with it")
			assert.True(t, e.sessionLive(laptop))
		})
	}
}

// Turning biometric sign-in off on the phone in your hand revokes its grant
// (today's Android app does exactly this) and must not sign that phone out.
func TestRevokeDeviceGrant_KeepsTheCallersOwnSession(t *testing.T) {
	for _, all := range []bool{false, true} {
		e := newGrantEnv(t)
		u := e.user("alice" + strconv.FormatBool(all))
		g := e.grant(u)
		current := e.exchange(g)
		method, path := http.MethodDelete, "/auth/device/grants/"+strconv.FormatUint(uint64(g.id), 10)
		if all {
			method, path = http.MethodPost, "/auth/device/grants/revoke-all"
		}

		require.Equal(t, http.StatusOK, e.do(u.ID, current, method, path, "").Code)

		assert.False(t, e.grantLive(g))
		assert.True(t, e.sessionLive(current))
	}
}

func TestLinkDeviceGrant_LinksTheCurrentSession(t *testing.T) {
	e := newGrantEnv(t)
	u := e.user("alice")
	g := e.grant(u)
	phone := e.passwordSession(u)
	laptop := e.passwordSession(u)

	w := e.do(u.ID, phone, http.MethodPost, "/auth/device/grants/link", `{"device_token":"`+g.token+`"}`)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	require.NotNil(t, e.linkedGrant(phone))
	assert.Equal(t, g.id, *e.linkedGrant(phone))
	assert.Nil(t, e.linkedGrant(laptop))

	list := e.do(u.ID, laptop, http.MethodGet, "/sessions", "")
	var body struct {
		Sessions []models.SessionResponse `json:"sessions"`
	}
	require.NoError(t, json.Unmarshal(list.Body.Bytes(), &body))
	linked := map[string]bool{}
	for _, s := range body.Sessions {
		linked[s.ID] = s.DeviceGrantLinked
	}
	assert.Equal(t, map[string]bool{phone: true, laptop: false}, linked)

	require.Equal(t, http.StatusOK, e.revokeSession(u.ID, laptop, phone))
	assert.False(t, e.grantLive(g))
}

func TestLinkDeviceGrant_Refusals(t *testing.T) {
	e := newGrantEnv(t)
	alice, bob := e.user("alice"), e.user("bob")
	revoked, bobs, mine := e.grant(alice), e.grant(bob), e.grant(alice)
	require.NoError(t, e.db.Exec("UPDATE device_grants SET revoked_at = CURRENT_TIMESTAMP WHERE id = ?", revoked.id).Error)
	phone := e.passwordSession(alice)

	for name, tc := range map[string]struct {
		sid, token string
		want       int
	}{
		"revoked grant":         {phone, revoked.token, http.StatusNotFound},
		"another user's grant":  {phone, bobs.token, http.StatusNotFound},
		"unknown grant":         {phone, strings.Repeat("A", 43), http.StatusNotFound},
		"short token":           {phone, "abc", http.StatusBadRequest},
		"API token, no session": {"", mine.token, http.StatusNotFound},
		"session row has ended": {"gone", mine.token, http.StatusNotFound},
	} {
		w := e.do(alice.ID, tc.sid, http.MethodPost, "/auth/device/grants/link", `{"device_token":"`+tc.token+`"}`)
		assert.Equal(t, tc.want, w.Code, name)
	}
	assert.Nil(t, e.linkedGrant(phone))
}

func (e *grantEnv) failOn(statement string) {
	e.t.Helper()
	require.NoError(e.t, e.db.Exec("CREATE TRIGGER injected BEFORE "+statement+" BEGIN SELECT RAISE(ABORT, 'injected'); END").Error)
}

// A failing write rolls the whole step back and surfaces as a 500.
func TestDeviceGrantRevocation_WriteFailures(t *testing.T) {
	for name, tc := range map[string]struct {
		statement string
		method    string
		path      func(g grantRef) string
	}{
		"single, session write": {"UPDATE OF revoked_at ON sessions", http.MethodDelete,
			func(g grantRef) string { return "/auth/device/grants/" + strconv.FormatUint(uint64(g.id), 10) }},
		"all, grant write": {"UPDATE OF revoked_at ON device_grants", http.MethodPost,
			func(grantRef) string { return "/auth/device/grants/revoke-all" }},
		"one session, session write": {"UPDATE OF revoked_at ON sessions", http.MethodDelete,
			func(grantRef) string { return "/sessions/{phone}" }},
		"other sessions, session write": {"UPDATE OF revoked_at ON sessions", http.MethodDelete,
			func(grantRef) string { return "/sessions" }},
	} {
		t.Run(name, func(t *testing.T) {
			e := newGrantEnv(t)
			u := e.user("alice")
			g := e.grant(u)
			phone := e.exchange(g)
			laptop := e.passwordSession(u)
			e.failOn(tc.statement)

			w := e.do(u.ID, laptop, tc.method, strings.Replace(tc.path(g), "{phone}", phone, 1), "")

			assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
			assert.True(t, e.grantLive(g))
			assert.True(t, e.sessionLive(phone))
		})
	}
}

func TestDeviceGrant_SessionWriteFailures(t *testing.T) {
	t.Run("exchange", func(t *testing.T) {
		e := newGrantEnv(t)
		g := e.grant(e.user("alice"))
		e.failOn("INSERT ON sessions")

		w := e.do(0, "", http.MethodPost, "/auth/device/session", `{"device_token":"`+g.token+`"}`)

		assert.Equal(t, http.StatusInternalServerError, w.Code)
	})
	t.Run("exchange cannot record the grant's use", func(t *testing.T) {
		e := newGrantEnv(t)
		g := e.grant(e.user("alice"))
		e.failOn("UPDATE OF last_used_at ON device_grants")

		w := e.do(0, "", http.MethodPost, "/auth/device/session", `{"device_token":"`+g.token+`"}`)

		assert.Equal(t, http.StatusInternalServerError, w.Code)
		var count int64
		require.NoError(t, e.db.Model(&models.Session{}).Count(&count).Error)
		assert.Zero(t, count)
	})
	t.Run("enrolment on a session that has ended creates no grant", func(t *testing.T) {
		e := newGrantEnv(t)
		u := e.user("alice")

		w := e.do(u.ID, "gone", http.MethodPost, "/auth/device/grants", `{"current_password":"pw"}`)

		assert.Equal(t, http.StatusInternalServerError, w.Code)
		var count int64
		require.NoError(t, e.db.Model(&models.DeviceGrant{}).Count(&count).Error)
		assert.Zero(t, count)
	})
	t.Run("link", func(t *testing.T) {
		e := newGrantEnv(t)
		u := e.user("alice")
		g := e.grant(u)
		sid := e.passwordSession(u)
		e.failOn("UPDATE OF device_grant_id ON sessions")

		w := e.do(u.ID, sid, http.MethodPost, "/auth/device/grants/link", `{"device_token":"`+g.token+`"}`)

		assert.Equal(t, http.StatusInternalServerError, w.Code)
		assert.Nil(t, e.linkedGrant(sid))
	})
}

func TestDeviceGrant_RevokeAllReportsAnUnreadableTable(t *testing.T) {
	e := newGrantEnv(t)
	u := e.user("alice")
	sid := e.passwordSession(u)
	dbtest.HideTable(t, e.db, "device_grants")

	assert.Equal(t, http.StatusInternalServerError,
		e.do(u.ID, sid, http.MethodPost, "/auth/device/grants/revoke-all", "").Code)
	assert.Equal(t, http.StatusInternalServerError,
		e.do(u.ID, sid, http.MethodDelete, "/sessions", "").Code)
	assert.True(t, e.sessionLive(sid))
}

// The handler without its auth and validation middleware fails closed.
func TestLinkDeviceGrant_RequiresUserAndValidatedBody(t *testing.T) {
	gin.SetMode(gin.TestMode)
	db := dbtest.New(t)
	for _, authed := range []bool{false, true} {
		r := gin.New()
		r.POST("/link", func(c *gin.Context) {
			c.Set("db", db)
			if authed {
				c.Set("userID", uint(1))
			}
			LinkDeviceGrant(c)
		})
		req, _ := http.NewRequest(http.MethodPost, "/link", nil)
		w := httptest.NewRecorder()
		r.ServeHTTP(w, req)
		assert.GreaterOrEqual(t, w.Code, http.StatusBadRequest, authed)
	}
}
