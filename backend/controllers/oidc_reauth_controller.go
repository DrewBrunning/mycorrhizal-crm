package controllers

import (
	"crypto/subtle"
	"net/http"
	"net/url"

	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/logger"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// Fresh OIDC re-authentication for accounts with no password (issue #4028,
// ADR 0020). The callback shares the registered redirect URI with sign-in and
// is told apart by its state: a re-authentication never signs anyone in,
// links or provisions.

const (
	// oidcReauthStateCookie binds a web re-authentication to the browser that
	// started it. Separate from oidc_state so it cannot clobber a sign-in.
	oidcReauthStateCookie = "oidc_reauth_state"
	// oidcReauthProofCookie carries a web proof back to DELETE /account.
	oidcReauthProofCookie = "oidc_reauth_proof"
	oidcReauthProofPath   = "/api/v1/account"
)

// OIDCReauthStartHandler returns the provider URL that re-authenticates the
// signed-in, password-less caller. It needs an interactive session: an API
// token has none for the proof to be bound to.
func OIDCReauthStartHandler(provider *services.OIDCProvider, cfg *config.Config) gin.HandlerFunc {
	return func(c *gin.Context) {
		if cfg.DemoMode {
			apperrors.AbortWithError(c, apperrors.ErrForbidden("Account deletion is disabled in demo mode").WithReason(apperrors.ReasonAccountDeletionDisabledDemo, nil))
			return
		}
		input, appErr := middleware.GetValidated[models.OIDCReauthStartInput](c)
		if appErr != nil {
			apperrors.AbortWithError(c, appErr)
			return
		}
		userID, ok := currentUserID(c)
		if !ok {
			return
		}
		db := c.MustGet("db").(*gorm.DB)
		var user models.User
		if err := db.First(&user, userID).Error; err != nil {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("query user").WithError(err)) // # pragma: no cover — AuthMiddleware just read this row
			return
		}
		sessionID := c.GetString("sessionID")
		// An account with a password (or no linked identity) confirms with it.
		if user.Password != "" || user.OIDCSubject == nil || user.OIDCProvider == nil || sessionID == "" {
			apperrors.AbortWithError(c, apperrors.ErrMissingField("current_password"))
			return
		}

		pending := services.OIDCReauthPending{
			UserID:       user.ID,
			SessionID:    sessionID,
			Subject:      *user.OIDCSubject,
			Provider:     *user.OIDCProvider,
			PKCEVerifier: services.GeneratePKCEVerifier(),
		}
		if isNativeOIDCClient(input.Client) {
			if input.State == "" {
				apperrors.AbortWithError(c, apperrors.ErrMissingField("state"))
				return
			}
			if input.CodeChallenge == "" {
				apperrors.AbortWithError(c, apperrors.ErrMissingField("code_challenge"))
				return
			}
			pending.AppState, pending.AppChallenge = input.State, input.CodeChallenge
		}
		nonce, err := services.GenerateStateToken()
		if err != nil {
			apperrors.AbortWithError(c, apperrors.ErrInternal("Could not start re-authentication").WithError(err)) // # pragma: no cover — crypto/rand failure
			return
		}
		pending.Nonce = nonce
		state, err := services.DefaultOIDCReauths.Begin(pending)
		if err != nil {
			apperrors.AbortWithError(c, apperrors.ErrInternal("Could not start re-authentication").WithError(err)) // # pragma: no cover — crypto/rand failure
			return
		}

		if !pending.Native() {
			// Lax for the same reason as oidc_state (issue #392): the callback
			// is a cross-site redirect from the provider.
			c.SetSameSite(http.SameSiteLaxMode)
			setOIDCCookie(c, cfg, oidcReauthStateCookie, state, oidcCallbackPath, int(services.OIDCReauthPendingTTL.Seconds()))
		}
		c.JSON(http.StatusOK, models.OIDCReauthStartResponse{
			AuthorizationURL: provider.BuildReauthURL(state, pending.Nonce, pending.PKCEVerifier),
		})
	}
}

// oidcReauthRedirect sends the user back with the outcome: the web settings
// page, or the app's deep link. reauth_* names keep it apart from a sign-in.
func oidcReauthRedirect(c *gin.Context, pending services.OIDCReauthPending, proof string) {
	if !pending.Native() {
		result := "ok"
		if proof == "" {
			result = "failed"
		}
		c.Redirect(http.StatusFound, "/settings/account?oidc_reauth="+result)
		return
	}
	params := url.Values{"state": {pending.AppState}}
	if proof == "" {
		params.Set("reauth_error", "oidc_reauth_failed")
	} else {
		params.Set("reauth_code", proof)
	}
	c.Redirect(http.StatusFound, (&url.URL{
		Scheme: androidOIDCScheme, Host: "oidc", Path: "callback", RawQuery: params.Encode(),
	}).String())
}

// handleOIDCReauthCallback completes a re-authentication if this callback
// belongs to one, and reports whether it did. Anything else is a sign-in.
func handleOIDCReauthCallback(c *gin.Context, provider *services.OIDCProvider, cfg *config.Config) bool {
	log := logger.FromContext(c)
	state := c.Query("state")
	cookie, cookieErr := c.Cookie(oidcReauthStateCookie)
	ownBrowser := cookieErr == nil && state != "" && subtle.ConstantTimeCompare([]byte(cookie), []byte(state)) == 1

	pending, found := services.DefaultOIDCReauths.Pending(state)
	if !found {
		if !ownBrowser {
			return false
		}
		// Expired or replayed: still this browser's re-authentication.
		oidcReauthRedirect(c, services.OIDCReauthPending{}, "")
		return true
	}
	// Leave the request pending for the browser that started it.
	if !pending.Native() && !ownBrowser {
		log.Warn().Msg("OIDC re-authentication: callback from a browser that did not start it")
		oidcReauthRedirect(c, pending, "")
		return true
	}
	pending, found = services.DefaultOIDCReauths.TakePending(state)
	if !found {
		oidcReauthRedirect(c, pending, "") // # pragma: no cover — lost a race with a concurrent callback or expiry
		return true                        // # pragma: no cover
	}
	if !pending.Native() {
		c.SetSameSite(http.SameSiteLaxMode)
		setOIDCCookie(c, cfg, oidcReauthStateCookie, "", oidcCallbackPath, -1)
	}

	fail := func(reason string, err error) {
		log.Warn().Err(err).Uint("user_id", pending.UserID).Str("cause", reason).Msg("OIDC re-authentication failed")
		oidcReauthRedirect(c, pending, "")
	}
	// RFC 6749 4.1.2: the provider returns the code in the query by spec.
	code := c.Query("code") // nosemgrep: mycorrhizal-query-string-auth-material
	if c.Query("error") != "" || code == "" {
		fail("the provider returned no code", nil)
		return true
	}
	idToken, _, _, err := provider.ExchangeAndVerify(c.Request.Context(), code, pending.PKCEVerifier)
	if err != nil {
		fail("token exchange or verification", err)
		return true
	}
	if subtle.ConstantTimeCompare([]byte(idToken.Nonce), []byte(pending.Nonce)) != 1 {
		fail("nonce mismatch", nil)
		return true
	}
	authTime, err := provider.AuthTime(idToken)
	if err != nil {
		fail("claims", err)
		return true
	}
	if idToken.Subject != pending.Subject || cfg.OIDC.ProviderURL != pending.Provider {
		fail("a different identity signed in", nil)
		return true
	}
	if !services.CheckOIDCAuthTime(authTime, pending.StartedAt, services.Now()) {
		fail("auth_time is missing or does not show a fresh sign-in", nil)
		return true
	}
	proof, err := services.DefaultOIDCReauths.Grant(pending)
	if err != nil {
		fail("minting the proof", err) // # pragma: no cover — crypto/rand failure
		return true                    // # pragma: no cover
	}
	if !pending.Native() {
		c.SetSameSite(http.SameSiteStrictMode)
		setOIDCCookie(c, cfg, oidcReauthProofCookie, proof, oidcReauthProofPath, int(services.OIDCReauthProofTTL.Seconds()))
	}
	oidcReauthRedirect(c, pending, proof)
	return true
}
