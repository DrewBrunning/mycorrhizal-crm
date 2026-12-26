package routes

import (
	"context"
	"fmt"
	"net/http"
	"net/http/httptest"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// Issue #4028: the re-authentication start route exists only with OIDC on, and
// is never reachable without a session.
func TestOIDCReauthRouteRegistration(t *testing.T) {
	gin.SetMode(gin.TestMode)
	var issuer string
	idp := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		fmt.Fprintf(w, `{"issuer":%q,"authorization_endpoint":%q,"token_endpoint":%q,"jwks_uri":%q}`,
			issuer, issuer+"/auth", issuer+"/token", issuer+"/keys")
	}))
	defer idp.Close()
	issuer = idp.URL

	for _, enabled := range []bool{true, false} {
		cfg := &config.Config{
			JWTSecretKey: "test-secret-key-32-chars-minimum!",
			OIDC:         config.OIDCConfig{Enabled: enabled, ProviderURL: issuer, ClientID: "c", ClientSecret: "s"},
		}
		provider, err := services.InitOIDCProvider(context.Background(), cfg)
		require.NoError(t, err)
		router := gin.New()
		RegisterRoutes(router, cfg, dbtest.New(t), provider)

		w := httptest.NewRecorder()
		router.ServeHTTP(w, httptest.NewRequest(http.MethodPost, "/api/v1/account/reauth/oidc", nil))
		want := http.StatusUnauthorized
		if !enabled {
			want = http.StatusNotFound
		}
		assert.Equal(t, want, w.Code, "OIDC enabled=%v", enabled)
	}
}
