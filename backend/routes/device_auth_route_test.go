package routes

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	"mycorrhizal/internal/dbtest"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #3440: the device-authorization start route is reachable through the
// real router with no session, and its response is never cached.
func TestDeviceAuthStartRoute_IsPublicAndUncached(t *testing.T) {
	gin.SetMode(gin.TestMode)
	db := dbtest.New(t)
	cfg := testConfig()
	r := gin.New()
	r.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("cfg", *cfg)
		c.Next()
	})
	RegisterRoutes(r, cfg, db, nil)

	req := httptest.NewRequest(http.MethodPost, "/api/v1/device-auth", strings.NewReader("client_id=mycorrhizal-cli&name=Pixel+8a"))
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")
	req.RemoteAddr = uniqueTestClientIP() + ":40000"
	w := httptest.NewRecorder()
	r.ServeHTTP(w, req)

	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.Equal(t, "no-store", w.Header().Get("Cache-Control"))
	assert.Equal(t, "no-cache", w.Header().Get("Pragma"))
	var body map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &body))
	assert.Equal(t, "http://localhost:5173/device", body["verification_uri"])
	for _, k := range []string{"device_code", "user_code", "verification_uri_complete", "expires_in", "interval"} {
		assert.Contains(t, body, k)
	}
}
