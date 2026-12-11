package controllers

import (
	"bytes"
	"encoding/json"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func seedWebhook(t *testing.T, db *gorm.DB, userID uint, url string) models.Webhook {
	wh := models.Webhook{
		UserID:   userID,
		Name:     "Test Hook",
		URL:      url,
		Events:   []string{"contact.created"},
		Secret:   "testsecret",
		IsActive: true,
	}
	require.NoError(t, db.Create(&wh).Error)
	return wh
}

func routerForUser(db *gorm.DB, userID uint) *gin.Engine {
	gin.SetMode(gin.ReleaseMode)
	r := gin.New()
	r.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", userID)
		c.Next()
	})
	return r
}

func TestListWebhooks(t *testing.T) {
	db, _ := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	router := routerForUser(db, user.ID)
	router.GET("/webhooks", ListWebhooks)

	seedWebhook(t, db, user.ID, "https://example.com/a")
	seedWebhook(t, db, user.ID, "https://example.com/b")

	req, _ := http.NewRequest("GET", "/webhooks", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)
	var body map[string]any
	json.Unmarshal(w.Body.Bytes(), &body)
	assert.Len(t, body["webhooks"], 2)
}

// TestListWebhooksDeliveryHealth pins the INT-04 (#467) rollup: the latest
// delivery per webhook is summarized in `delivery_health`, and a webhook with
// no deliveries reports a zero-valued one.
func TestListWebhooksDeliveryHealth(t *testing.T) {
	db, _ := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	router := routerForUser(db, user.ID)
	router.GET("/webhooks", ListWebhooks)

	whFailed := seedWebhook(t, db, user.ID, "https://example.com/dead")
	whQuiet := seedWebhook(t, db, user.ID, "https://example.com/quiet")

	code200, code404 := 200, 404
	errStr := "unexpected status 404"
	// Two deliveries for the failed hook — the newer one is the terminal 404.
	require.NoError(t, db.Create(&models.WebhookDelivery{
		WebhookID: whFailed.ID, EventType: "contact.created", Payload: "{}", StatusCode: &code200, Attempts: 1,
	}).Error)
	require.NoError(t, db.Create(&models.WebhookDelivery{
		WebhookID: whFailed.ID, EventType: "contact.created", Payload: "{}", StatusCode: &code404,
		Error: &errStr, Attempts: 1, FailedPermanently: true, TerminalReason: "remote-resource-deleted",
	}).Error)

	req, _ := http.NewRequest("GET", "/webhooks", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)

	var body struct {
		Webhooks []models.WebhookResponse `json:"webhooks"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))

	byID := map[uint]models.WebhookResponse{}
	for _, wh := range body.Webhooks {
		byID[wh.ID] = wh
	}
	failed := byID[whFailed.ID].DeliveryHealth
	assert.True(t, failed.FailedPermanently, "the newest delivery (404) drives the rollup")
	assert.Equal(t, "remote-resource-deleted", failed.TerminalReason)
	assert.NotNil(t, failed.LastDeliveryAt)
	require.NotNil(t, failed.LastStatusCode)
	assert.Equal(t, 404, *failed.LastStatusCode)

	quiet := byID[whQuiet.ID].DeliveryHealth
	assert.False(t, quiet.FailedPermanently)
	assert.Nil(t, quiet.LastDeliveryAt, "a webhook with no deliveries has a zero-valued rollup")

	// latestDeliveryHealth short-circuits on an empty id list.
	got, err := latestDeliveryHealth(db, nil)
	require.NoError(t, err)
	assert.Empty(t, got)
}

func TestCreateWebhook(t *testing.T) {
	db, _ := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	router := routerForUser(db, user.ID)
	router.POST("/webhooks", withValidated(func() any { return &models.WebhookInput{} }), CreateWebhook)

	input := models.WebhookInput{
		Name:     "My Hook",
		URL:      "https://example.com/hook",
		Events:   []string{"contact.created", "note.created"},
		IsActive: true,
	}
	body, _ := json.Marshal(input)

	req, _ := http.NewRequest("POST", "/webhooks", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusCreated, w.Code)
	var resp map[string]any
	json.Unmarshal(w.Body.Bytes(), &resp)
	assert.Equal(t, "My Hook", resp["name"])
	assert.Equal(t, "https://example.com/hook", resp["url"])
	assert.Len(t, resp["events"], 2)
	assert.NotNil(t, resp["id"])

	var count int64
	require.NoError(t, db.Model(&models.Webhook{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Equal(t, int64(1), count)
}

// TestCreateWebhook_TooManyEventTokens pins issue #415's Events-array bound:
// dive/oneof alone would let a client repeat a valid token (e.g.
// "contact.created") hundreds of times, turning one webhook into a
// hundreds-wide fan-out target on every matching event. The max=16 tag
// (exactly the number of oneof tokens) rejects such a payload with a 400.
func TestCreateWebhook_TooManyEventTokens(t *testing.T) {
	db, _ := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	router := routerForUser(db, user.ID)
	// The real ValidateJSONMiddleware (not withValidated) so the max=16
	// Events bound is actually enforced, matching how routes.go registers the
	// webhook routes.
	router.POST("/webhooks", middleware.ValidateJSONMiddleware(&models.WebhookInput{}), CreateWebhook)

	events := make([]string, 17)
	for i := range events {
		events[i] = "contact.created"
	}
	input := models.WebhookInput{
		Name:   "Overfull Hook",
		URL:    "https://example.com/hook",
		Events: events,
	}
	body, _ := json.Marshal(input)

	req, _ := http.NewRequest("POST", "/webhooks", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusBadRequest, w.Code, "an Events array beyond the token count must be rejected")

	var count int64
	require.NoError(t, db.Model(&models.Webhook{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Zero(t, count, "the over-limit webhook must not be persisted")
}

// TestCreateWebhookInactive is the regression test for a bug found while
// writing webhook broadcast tests: Webhook.IsActive is tagged
// `gorm:"default:true"`, and GORM's Create() treats a Go zero-value field
// (false) with a `default:` tag as "unset", silently falling back to the SQL
// default of true. A user unchecking the "active" toggle on the create form
// therefore got an immediately-active webhook against their explicit choice.
func TestCreateWebhookInactive(t *testing.T) {
	db, _ := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	router := routerForUser(db, user.ID)
	router.POST("/webhooks", withValidated(func() any { return &models.WebhookInput{} }), CreateWebhook)

	input := models.WebhookInput{
		Name:     "Dormant Hook",
		URL:      "https://example.com/hook",
		Events:   []string{"contact.created"},
		IsActive: false,
	}
	body, _ := json.Marshal(input)

	req, _ := http.NewRequest("POST", "/webhooks", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusCreated, w.Code)
	var resp models.WebhookCreateResponse
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &resp))
	assert.False(t, resp.IsActive, "response should report the webhook as inactive")

	var persisted models.Webhook
	require.NoError(t, db.First(&persisted, resp.ID).Error)
	assert.False(t, persisted.IsActive, "webhook must be persisted as inactive, not silently reset to the SQL default")
}

func TestCreateWebhookLimit(t *testing.T) {
	db, _ := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	router := routerForUser(db, user.ID)
	router.POST("/webhooks", withValidated(func() any { return &models.WebhookInput{} }), CreateWebhook)

	for i := 0; i < maxWebhooksPerUser; i++ {
		require.NoError(t, db.Create(&models.Webhook{
			UserID:   user.ID,
			Name:     "Hook " + strconv.Itoa(i),
			URL:      "https://example.com/" + strconv.Itoa(i),
			Events:   []string{"contact.created"},
			Secret:   "secret",
			IsActive: true,
		}).Error)
	}

	input := models.WebhookInput{Name: "One Too Many", URL: "https://example.com/extra", Events: []string{"contact.created"}}
	body, _ := json.Marshal(input)
	req, _ := http.NewRequest("POST", "/webhooks", bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	mzErrorCode(t, w, http.StatusConflict, "CONFLICT")
	requireReason(t, w, 409, "integration_webhook_limit")
	var count int64
	require.NoError(t, db.Model(&models.Webhook{}).Where("user_id = ?", user.ID).Count(&count).Error)
	assert.Equal(t, int64(maxWebhooksPerUser), count, "the over-limit create must not insert a row")
}

func TestGetWebhook(t *testing.T) {
	db, _ := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	router := routerForUser(db, user.ID)
	router.GET("/webhooks/:id", GetWebhook)

	wh := seedWebhook(t, db, user.ID, "https://example.com/hook")

	req, _ := http.NewRequest("GET", "/webhooks/"+strconv.Itoa(int(wh.ID)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)
	var resp models.WebhookResponse
	json.Unmarshal(w.Body.Bytes(), &resp)
	assert.Equal(t, wh.ID, resp.ID)
	assert.Equal(t, wh.Name, resp.Name)
}

func TestGetWebhookNotFound(t *testing.T) {
	db, _ := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	router := routerForUser(db, user.ID)
	router.GET("/webhooks/:id", GetWebhook)

	req, _ := http.NewRequest("GET", "/webhooks/99999", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	mzErrorCode(t, w, http.StatusNotFound, "NOT_FOUND")
}

func TestUpdateWebhook(t *testing.T) {
	db, _ := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	router := routerForUser(db, user.ID)
	router.PUT("/webhooks/:id", withValidated(func() any { return &models.WebhookInput{} }), UpdateWebhook)

	wh := seedWebhook(t, db, user.ID, "https://example.com/hook")

	update := models.WebhookInput{
		Name:     "Renamed Hook",
		URL:      "https://example.com/new",
		Events:   []string{"activity.created"},
		IsActive: false,
	}
	body, _ := json.Marshal(update)

	req, _ := http.NewRequest("PUT", "/webhooks/"+strconv.Itoa(int(wh.ID)), bytes.NewBuffer(body))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)
	var resp models.WebhookResponse
	json.Unmarshal(w.Body.Bytes(), &resp)
	assert.Equal(t, "Renamed Hook", resp.Name)
	assert.Equal(t, "https://example.com/new", resp.URL)
	assert.False(t, resp.IsActive)
}

func TestDeleteWebhook(t *testing.T) {
	db, _ := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	router := routerForUser(db, user.ID)
	router.DELETE("/webhooks/:id", DeleteWebhook)

	wh := seedWebhook(t, db, user.ID, "https://example.com/hook")

	req, _ := http.NewRequest("DELETE", "/webhooks/"+strconv.Itoa(int(wh.ID)), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)

	var deleted models.Webhook
	result := db.Unscoped().First(&deleted, wh.ID)
	assert.NoError(t, result.Error)
	assert.NotNil(t, deleted.DeletedAt)
}

func TestTestWebhook(t *testing.T) {
	received := make(chan struct{}, 1)
	target := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		assert.Equal(t, http.MethodPost, r.Method)
		assert.NotEmpty(t, r.Header.Get("X-Webhook-Signature"))
		assert.Equal(t, "test", r.Header.Get("X-Mycorrhizal-Event"))
		received <- struct{}{}
		w.WriteHeader(http.StatusOK)
	}))
	defer target.Close()

	db, _ := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	router := routerForUser(db, user.ID)
	router.POST("/webhooks/:id/test", TestWebhook)

	wh := seedWebhook(t, db, user.ID, target.URL)

	req, _ := http.NewRequest("POST", "/webhooks/"+strconv.Itoa(int(wh.ID))+"/test", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)
	var body map[string]any
	json.Unmarshal(w.Body.Bytes(), &body)
	assert.NotNil(t, body["delivery"])
	assert.Len(t, received, 1, "target server should have received exactly one request")
}

func TestGetWebhookDeliveries(t *testing.T) {
	db, _ := setupRouter(t)
	var user models.User
	require.NoError(t, db.First(&user).Error)

	router := routerForUser(db, user.ID)
	router.GET("/webhooks/:id/deliveries", GetWebhookDeliveries)

	wh := seedWebhook(t, db, user.ID, "https://example.com/hook")
	code := 200
	require.NoError(t, db.Create(&models.WebhookDelivery{WebhookID: wh.ID, EventType: "contact.created", Payload: "{}", StatusCode: &code, Attempts: 1}).Error)
	require.NoError(t, db.Create(&models.WebhookDelivery{WebhookID: wh.ID, EventType: "note.created", Payload: "{}", StatusCode: &code, Attempts: 1}).Error)

	req, _ := http.NewRequest("GET", "/webhooks/"+strconv.Itoa(int(wh.ID))+"/deliveries", nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)

	assert.Equal(t, http.StatusOK, w.Code)
	var body map[string]any
	json.Unmarshal(w.Body.Bytes(), &body)
	assert.Len(t, body["deliveries"], 2)
}

func TestWebhookUserIsolation(t *testing.T) {
	db, _ := setupRouter(t)
	var user1 models.User
	require.NoError(t, db.First(&user1).Error)

	user2 := models.User{Username: "other", Password: "pass", Email: "other@example.com"}
	require.NoError(t, db.Create(&user2).Error)

	wh := seedWebhook(t, db, user1.ID, "https://example.com/hook")

	router := routerForUser(db, user2.ID)
	router.GET("/webhooks/:id", GetWebhook)
	router.PUT("/webhooks/:id", withValidated(func() any { return &models.WebhookInput{} }), UpdateWebhook)
	router.DELETE("/webhooks/:id", DeleteWebhook)

	id := strconv.Itoa(int(wh.ID))
	for _, tc := range []struct {
		method string
		path   string
		body   []byte
	}{
		{"GET", "/webhooks/" + id, nil},
		{"PUT", "/webhooks/" + id, func() []byte {
			b, _ := json.Marshal(models.WebhookInput{Name: "x", URL: "https://x.com", Events: []string{"contact.created"}})
			return b
		}()},
		{"DELETE", "/webhooks/" + id, nil},
	} {
		req, _ := http.NewRequest(tc.method, tc.path, bytes.NewBuffer(tc.body))
		req.Header.Set("Content-Type", "application/json")
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		require.Equal(t, http.StatusNotFound, w.Code, "method %s should return 404 for wrong user", tc.method)
		assert.Equal(t, "NOT_FOUND", mzDecode(t, w).Error.Code, "method %s", tc.method)
	}

	var after models.Webhook
	require.NoError(t, db.First(&after, wh.ID).Error, "another user's webhook must survive the rejected DELETE")
	assert.Equal(t, wh.Name, after.Name, "another user's PUT must not rename the webhook")
	assert.Equal(t, wh.URL, after.URL, "another user's PUT must not change the URL")
}
