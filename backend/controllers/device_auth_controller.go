package controllers

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"net/url"
	"reflect"
	"sort"
	"strings"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/clock"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	apperrors "mycorrhizal/errors"

	"github.com/gin-gonic/gin"
	"github.com/gin-gonic/gin/binding"
	"golang.org/x/crypto/bcrypt"
	"gorm.io/gorm"
)

// RFC 8628 device authorization for native clients (issue #3440).
//
//	POST /device-auth          public: start a flow, get device_code + user_code
//	POST /device-auth/verify   session: what is asking behind this user code?
//	POST /device-auth/approve  session + re-auth: approve or deny the flow
//	POST /device-auth/token    public: poll with device_code until one token
//
// The two public endpoints speak the RFC's wire format: parameters arrive
// application/x-www-form-urlencoded (JSON is accepted as an equivalent), and
// errors are RFC 6749 §5.2 bodies ({"error": ..., "error_description": ...},
// plus this API's reason_code/reason_params extension members) rather than
// the API's error envelope. Every client is an unregistered public client:
// client_id is required and binds the flow, and client authentication is
// refused as invalid_client.
//
// The minted credential is an ordinary ApiToken carrying the requested scopes
// (default: the full set) and the default expiry, so it is listed in and
// revocable from the API-token UI and authenticates exactly like one. Both
// codes are stored only as SHA-256 hashes, a flow is single use and lives
// models.DeviceAuthTTL, the token is shown once, and no code or token is ever
// written to a log or an audit row.

// RFC 6749 §5.2 and RFC 8628 §3.5 error codes.
const (
	oauthErrInvalidRequest       = "invalid_request"
	oauthErrInvalidClient        = "invalid_client"
	oauthErrInvalidScope         = "invalid_scope"
	oauthErrUnsupportedGrantType = "unsupported_grant_type"
	deviceAuthErrPending         = "authorization_pending"
	deviceAuthErrSlowDown        = "slow_down"
	deviceAuthErrDenied          = "access_denied"
	deviceAuthErrExpired         = "expired_token"
	deviceAuthErrInvalidGran     = "invalid_grant"
)

// deviceAuthMintAttempts bounds the user-code collision retries on start.
const deviceAuthMintAttempts = 3

// noStore marks a device-authorization response uncacheable (RFC 6749 §5.1).
func noStore(c *gin.Context) {
	c.Header("Cache-Control", "no-store")
	c.Header("Pragma", "no-cache")
}

// oauthError aborts with an RFC 6749 §5.2 error body. description must stay
// within the RFC's error_description charset (printable ASCII without '"' or
// '\\').
func oauthError(c *gin.Context, status int, rfcError string, reason apperrors.ReasonCode, params map[string]any, description string) {
	noStore(c)
	if params == nil {
		params = map[string]any{}
	}
	c.AbortWithStatusJSON(status, models.DeviceAuthOAuthError{
		Error:            rfcError,
		ErrorDescription: description,
		ReasonCode:       string(reason),
		ReasonParams:     params,
	})
}

func deviceAuthPollError(c *gin.Context, rfcError string, reason apperrors.ReasonCode, params map[string]any, message string) {
	oauthError(c, http.StatusBadRequest, rfcError, reason, params, message)
}

func oauthInvalidRequest(c *gin.Context, field, description string) {
	oauthError(c, http.StatusBadRequest, oauthErrInvalidRequest, apperrors.ReasonAuthDeviceAuthInvalidRequest,
		map[string]any{"field": field}, description)
}

// bindOAuthParams reads a public device-authorization request into dst (a
// struct with form and json tags). The body must be form-encoded (RFC 8628
// §3.1/§3.4) or the equivalent JSON object; query-string parameters are never
// read. Per RFC 6749 §3.1 a repeated parameter is invalid_request, while an
// unknown parameter is ignored and an empty one counts as omitted. Any attempt
// at client authentication is invalid_client: these are public clients. It
// returns false after aborting.
func bindOAuthParams(c *gin.Context, dst any, clientSecret func() string) bool {
	// RFC 6749 §2.3.1 client authentication is the Basic scheme. A Bearer
	// header is a user credential, not client authentication, and is ignored
	// here like any other parameter these public endpoints do not use.
	if scheme, _, _ := strings.Cut(c.GetHeader("Authorization"), " "); strings.EqualFold(scheme, "Basic") {
		c.Header("WWW-Authenticate", `Basic realm="device-auth"`)
		oauthError(c, http.StatusUnauthorized, oauthErrInvalidClient, apperrors.ReasonAuthDeviceAuthInvalidClient, nil,
			"Client authentication is not supported; send only client_id")
		return false
	}
	switch c.ContentType() {
	case "application/x-www-form-urlencoded":
		if err := c.Request.ParseForm(); err != nil {
			oauthInvalidRequest(c, "body", "The request body is not valid form encoding")
			return false
		}
		for _, key := range sortedFormKeys(c.Request.PostForm) {
			if len(c.Request.PostForm[key]) > 1 {
				oauthInvalidRequest(c, key, "A parameter was sent more than once: "+key)
				return false
			}
		}
		if err := binding.FormPost.Bind(c.Request, dst); err != nil {
			oauthInvalidRequest(c, "body", "The request parameters could not be read")
			return false
		}
	case "application/json":
		if err := json.NewDecoder(c.Request.Body).Decode(dst); err != nil {
			oauthInvalidRequest(c, "body", "The request body is not a valid JSON object")
			return false
		}
	default:
		oauthInvalidRequest(c, "content_type", "Send parameters as application/x-www-form-urlencoded")
		return false
	}
	if clientSecret() != "" {
		oauthError(c, http.StatusUnauthorized, oauthErrInvalidClient, apperrors.ReasonAuthDeviceAuthInvalidClient, nil,
			"Client authentication is not supported; send only client_id")
		return false
	}
	if verrs := middleware.ValidateStruct(dst); len(verrs) > 0 {
		param := formParamName(dst, verrs[0].Field)
		oauthInvalidRequest(c, param, "A parameter is malformed or too long: "+param)
		return false
	}
	return true
}

// formParamName maps a validation error's Go field name back to the
// request parameter it was bound from.
func formParamName(dst any, field string) string {
	if f, ok := reflect.TypeOf(dst).Elem().FieldByName(field); ok {
		if tag := f.Tag.Get("form"); tag != "" {
			return tag
		}
	}
	return field // # pragma: no cover — every bound DTO field carries a form tag
}

func sortedFormKeys(v url.Values) []string {
	keys := make([]string, 0, len(v))
	for k := range v {
		keys = append(keys, k)
	}
	sort.Strings(keys)
	return keys
}

// parseDeviceAuthScope turns an RFC 6749 §3.3 scope parameter into the
// canonical API-token scope list. Empty means the default full set; an
// unknown token is returned as bad.
func parseDeviceAuthScope(raw string) (scopes []string, bad string) {
	tokens := strings.Fields(raw)
	if len(tokens) == 0 {
		return models.ScopesForLegacyScope(models.DefaultApiTokenScope), ""
	}
	for _, tok := range tokens {
		if !models.IsValidTokenScope(tok) {
			return nil, tok
		}
	}
	return models.NormalizeTokenScopes(tokens), ""
}

// deviceAuthVerificationURI is the web approval screen. FRONTEND_URL is the
// configured origin; in dev ("*") the request's own origin stands in.
func deviceAuthVerificationURI(c *gin.Context, cfg *config.Config) string {
	origin := strings.TrimRight(cfg.FrontendURL, "/")
	if origin == "" || origin == "*" {
		scheme := "http"
		if c.Request.TLS != nil {
			scheme = "https"
		}
		origin = scheme + "://" + c.Request.Host
	}
	return origin + models.DeviceAuthVerificationPath
}

// StartDeviceAuth (POST /device-auth, public, rate-limited per IP) begins a
// flow. It needs no session: the client is the one that cannot sign in yet.
func StartDeviceAuth(c *gin.Context, cfg *config.Config) {
	var input models.DeviceAuthStartInput
	if !bindOAuthParams(c, &input, func() string { return input.ClientSecret }) {
		return
	}
	if input.ClientID == "" {
		oauthInvalidRequest(c, "client_id", "Missing required parameter: client_id")
		return
	}
	scopes, badScope := parseDeviceAuthScope(input.Scope)
	if badScope != "" {
		oauthError(c, http.StatusBadRequest, oauthErrInvalidScope, apperrors.ReasonAuthDeviceAuthInvalidScope,
			map[string]any{"scope": badScope}, "Unknown scope: "+badScope)
		return
	}
	name := strings.TrimSpace(input.Name)
	if name == "" {
		name = input.ClientID
	}
	db := c.MustGet("db").(*gorm.DB)
	now := clock.FromContext(c).Now()

	// Abandoned flows are hard-deleted a day after they expire, so the table
	// is bounded by recent traffic rather than growing forever.
	if err := db.Where("expires_at < ?", now.Add(-models.DeviceAuthRetention)).Delete(&models.DeviceAuthorization{}).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("delete").WithError(err))
		return
	}

	var deviceCode, userCode string
	var created bool
	for range deviceAuthMintAttempts {
		var err error
		deviceCode, userCode, err = services.GenerateDeviceAuthCodes()
		if err != nil {
			apperrors.AbortWithError(c, apperrors.ErrInternal("code generation failed")) // # pragma: no cover — crypto/rand failure only
			return
		}
		row := models.DeviceAuthorization{
			CreatedAt:       now,
			UpdatedAt:       now,
			DeviceCodeHash:  services.HashDeviceAuthCode(deviceCode),
			UserCodeHash:    services.HashDeviceAuthCode(services.NormalizeUserCode(userCode)),
			ClientID:        input.ClientID,
			ClientName:      name,
			Scopes:          strings.Join(scopes, " "),
			Status:          models.DeviceAuthStatusPending,
			ExpiresAt:       now.Add(models.DeviceAuthTTL),
			IntervalSeconds: models.DeviceAuthDefaultIntervalSeconds,
		}
		err = db.Create(&row).Error
		if err == nil {
			created = true
			break
		}
		if !strings.Contains(err.Error(), "UNIQUE constraint failed") {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("insert").WithError(err))
			return
		}
		// A live user code collided (1 in 2.6e10): draw again.
	}
	if !created {
		apperrors.AbortWithError(c, apperrors.ErrInternal("could not allocate a unique code")) // # pragma: no cover — three consecutive collisions in a 2.6e10 space
		return
	}

	noStore(c)
	verificationURI := deviceAuthVerificationURI(c, cfg)
	c.JSON(http.StatusOK, models.DeviceAuthStartResponse{
		DeviceCode:              deviceCode,
		UserCode:                userCode,
		VerificationURI:         verificationURI,
		VerificationURIComplete: verificationURI + "?user_code=" + url.QueryEscape(userCode),
		ExpiresIn:               int(models.DeviceAuthTTL / time.Second),
		Interval:                models.DeviceAuthDefaultIntervalSeconds,
	})
}

// DeviceAuthToken (POST /device-auth/token, public, rate-limited per IP) is
// the client's poll. It answers authorization_pending, slow_down,
// access_denied, expired_token or invalid_grant until the flow is approved,
// then mints exactly one API token; every later poll is invalid_grant.
func DeviceAuthToken(c *gin.Context) {
	var input models.DeviceAuthTokenInput
	if !bindOAuthParams(c, &input, func() string { return input.ClientSecret }) {
		return
	}
	for _, p := range [...]struct{ name, value string }{
		{"grant_type", input.GrantType}, {"device_code", input.DeviceCode}, {"client_id", input.ClientID},
	} {
		if p.value == "" {
			oauthInvalidRequest(c, p.name, "Missing required parameter: "+p.name)
			return
		}
	}
	if input.GrantType != models.DeviceAuthGrantType {
		oauthError(c, http.StatusBadRequest, oauthErrUnsupportedGrantType, apperrors.ReasonAuthDeviceAuthUnsupportedGrantType, nil,
			"Only the urn:ietf:params:oauth:grant-type:device_code grant is supported here")
		return
	}
	db := c.MustGet("db").(*gorm.DB)
	now := clock.FromContext(c).Now()

	hash := services.HashDeviceAuthCode(input.DeviceCode)
	var row models.DeviceAuthorization
	err := db.Where("device_code_hash = ?", hash).First(&row).Error
	if err != nil && !errors.Is(err, gorm.ErrRecordNotFound) {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query").WithError(err))
		return
	}
	// A flow presented by a client other than the one that started it is
	// invalid_grant ("issued to another client", RFC 6749 §5.2), exactly like
	// an unknown code, so the response reveals nothing about the flow.
	if err != nil || !services.DeviceAuthHashesEqual(row.DeviceCodeHash, hash) || row.ClientID != input.ClientID || row.Status == models.DeviceAuthStatusConsumed {
		deviceAuthPollError(c, deviceAuthErrInvalidGran, apperrors.ReasonAuthDeviceAuthInvalidGrant, nil, "This sign-in request is not valid or was already used")
		return
	}
	if row.Expired(now) {
		deviceAuthPollError(c, deviceAuthErrExpired, apperrors.ReasonAuthDeviceAuthExpired, nil, "The sign-in request expired; start again")
		return
	}

	switch row.Status {
	case models.DeviceAuthStatusDenied:
		deviceAuthPollError(c, deviceAuthErrDenied, apperrors.ReasonAuthDeviceAuthDenied, nil, "The sign-in request was denied")
	case models.DeviceAuthStatusApproved:
		mintDeviceAuthToken(c, db, row, now)
	default:
		pollPendingDeviceAuth(c, db, row, now)
	}
}

// pollPendingDeviceAuth enforces the per-code polling interval (RFC 8628
// §3.5): a poll that arrives early is answered slow_down and the interval
// grows by five seconds for the rest of the flow.
func pollPendingDeviceAuth(c *gin.Context, db *gorm.DB, row models.DeviceAuthorization, now time.Time) {
	interval := row.IntervalSeconds
	early := row.LastPolledAt != nil && now.Before(row.LastPolledAt.Add(time.Duration(interval)*time.Second))
	if early {
		interval += models.DeviceAuthSlowDownStepSeconds
	}
	if err := db.Model(&models.DeviceAuthorization{}).Where("id = ?", row.ID).
		Updates(map[string]any{"last_polled_at": now, "interval_seconds": interval, "updated_at": now}).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("update").WithError(err)) // # pragma: no cover — a single-row UPDATE failing after a successful read needs a failing store
		return
	}
	if early {
		deviceAuthPollError(c, deviceAuthErrSlowDown, apperrors.ReasonAuthDeviceAuthSlowDown, map[string]any{"interval": interval}, fmt.Sprintf("Polling too fast; wait %d s between requests", interval))
		return
	}
	deviceAuthPollError(c, deviceAuthErrPending, apperrors.ReasonAuthDeviceAuthPending, nil, "Waiting for the sign-in to be approved")
}

// errDeviceAuthAlreadyConsumed is the lost race for an approved flow's mint.
var errDeviceAuthAlreadyConsumed = errors.New("device authorization already consumed")

// mintDeviceAuthToken turns an approved flow into its one API token. The
// conditional approved->consumed UPDATE and the token insert share one
// transaction, so concurrent polls cannot mint twice and a failed insert
// leaves the flow approved for the next poll.
func mintDeviceAuthToken(c *gin.Context, db *gorm.DB, row models.DeviceAuthorization, now time.Time) {
	if row.UserID == nil {
		deviceAuthPollError(c, deviceAuthErrInvalidGran, apperrors.ReasonAuthDeviceAuthInvalidGrant, nil, "This sign-in request is not valid or was already used") // # pragma: no cover — the CHECK-free invariant "approved implies user_id" is kept by ApproveDeviceAuth's single UPDATE
		return
	}
	plaintext, tokenHash, err := generateApiToken()
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInternal("token generation failed")) // # pragma: no cover — crypto/rand failure only
		return
	}
	scopes := row.ScopeList()
	expiresAt := now.Add(time.Duration(models.DefaultApiTokenExpiryDays) * 24 * time.Hour)
	token := models.ApiToken{
		UserID:    *row.UserID,
		Name:      row.ClientName,
		TokenHash: tokenHash,
		ExpiresAt: &expiresAt,
		Scope:     models.LegacyScopeForScopes(scopes),
		Scopes:    scopes,
	}

	err = db.Transaction(func(tx *gorm.DB) error {
		res := tx.Model(&models.DeviceAuthorization{}).
			Where("id = ? AND status = ?", row.ID, models.DeviceAuthStatusApproved).
			Updates(map[string]any{"status": models.DeviceAuthStatusConsumed, "last_polled_at": now, "updated_at": now})
		if res.Error != nil {
			return res.Error
		}
		if res.RowsAffected == 0 {
			return errDeviceAuthAlreadyConsumed
		}
		if err := tx.Create(&token).Error; err != nil {
			return err
		}
		return tx.Model(&models.DeviceAuthorization{}).Where("id = ?", row.ID).Update("api_token_id", token.ID).Error
	})
	if errors.Is(err, errDeviceAuthAlreadyConsumed) {
		deviceAuthPollError(c, deviceAuthErrInvalidGran, apperrors.ReasonAuthDeviceAuthInvalidGrant, nil, "This sign-in request is not valid or was already used")
		return
	}
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("insert").WithError(err))
		return
	}

	// Audit the mint under the flow, and the issuance under the token, the
	// same event CreateApiToken records.
	models.RecordAuditEvent(db, models.AuditEntityDeviceAuth, fmt.Sprintf("%d", row.ID), models.AuditOpCreate, *row.UserID)
	models.RecordAuditEvent(db, models.AuditEntityAPIToken, fmt.Sprintf("%d", token.ID), models.AuditOpCreate, *row.UserID)

	noStore(c)
	c.JSON(http.StatusOK, models.DeviceAuthTokenResponse{
		AccessToken: plaintext,
		TokenType:   "Bearer",
		ExpiresIn:   int64(expiresAt.Sub(now) / time.Second),
		Scope:       strings.Join(scopes, " "),
		TokenID:     token.ID,
		Scopes:      scopes,
	})
}

// deviceAuthUserCodeKeys are the two account-limiter buckets a wrong user
// code counts against: the signed-in account and the source IP. Neither is
// ever reset by a correct code — anyone can start a flow of their own to get
// one — so they only drain through the limiter's own TTL.
func deviceAuthUserCodeKeys(userID uint, ip string) [2]string {
	return [2]string{fmt.Sprintf("device-auth-code:%d", userID), "device-auth-code-ip:" + ip}
}

// lookupPendingDeviceAuth resolves a typed user code to its live, pending
// flow, enforcing the per-account and per-IP guess lockout. Unknown, expired
// and already-decided codes are indistinguishable to the caller and all count
// as a wrong guess. Returns false after aborting the request.
func lookupPendingDeviceAuth(c *gin.Context, db *gorm.DB, userID uint, rawCode string, now time.Time) (models.DeviceAuthorization, bool) {
	limiter := middleware.GetAccountRateLimiter()
	keys := deviceAuthUserCodeKeys(userID, c.ClientIP())
	for _, key := range keys {
		if locked, secs := limiter.IsLocked(key); locked {
			abortLocked(c, secs, "Too many incorrect codes. Please try again later.")
			return models.DeviceAuthorization{}, false
		}
	}

	var row models.DeviceAuthorization
	hash := services.HashDeviceAuthCode(services.NormalizeUserCode(rawCode))
	err := db.Where("user_code_hash = ?", hash).First(&row).Error
	if err != nil && !errors.Is(err, gorm.ErrRecordNotFound) {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query").WithError(err))
		return row, false
	}
	if err == nil && services.DeviceAuthHashesEqual(row.UserCodeHash, hash) && row.Status == models.DeviceAuthStatusPending && !row.Expired(now) {
		return row, true
	}

	lockedSecs := 0
	for _, key := range keys {
		if locked, secs := limiter.RecordFailedAttempt(key); locked && secs > lockedSecs {
			lockedSecs = secs
		}
	}
	if lockedSecs > 0 {
		abortLocked(c, lockedSecs, "Too many incorrect codes. Please try again later.")
		return row, false
	}
	apperrors.AbortWithError(c, apperrors.ErrInvalidInput("user_code", "That code is not valid or has expired").WithReason(apperrors.ReasonAuthDeviceAuthUserCodeInvalid, nil))
	return row, false
}

// VerifyDeviceAuth (POST /device-auth/verify, session only) shows the
// approver which client is asking before they decide — the RFC 8628 §5.4
// remote-phishing mitigation. Read-only; a wrong code counts as a guess.
func VerifyDeviceAuth(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}
	input, appErr := middleware.GetValidated[models.DeviceAuthVerifyInput](c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}
	row, ok := lookupPendingDeviceAuth(c, db, userID, input.UserCode, clock.FromContext(c).Now())
	if !ok {
		return
	}
	c.JSON(http.StatusOK, models.DeviceAuthVerifyResponse{Name: row.ClientName, ClientID: row.ClientID, Scopes: row.ScopeList(), CreatedAt: row.CreatedAt, ExpiresAt: row.ExpiresAt})
}

// ApproveDeviceAuth (POST /device-auth/approve, session only) records the
// signed-in user's decision. Approving hands a long-lived credential to
// another device, so it needs re-authentication (requireDeviceAuthReauth);
// denying hands out nothing and needs none. A flow is decided exactly once.
func ApproveDeviceAuth(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}
	input, appErr := middleware.GetValidated[models.DeviceAuthApproveInput](c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}
	now := clock.FromContext(c).Now()
	row, ok := lookupPendingDeviceAuth(c, db, userID, input.UserCode, now)
	if !ok {
		return
	}

	status, op := models.DeviceAuthStatusDenied, models.AuditOpDecline
	if input.Decision == "approve" {
		status, op = models.DeviceAuthStatusApproved, models.AuditOpAccept
		var user models.User
		if err := db.First(&user, userID).Error; err != nil {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("query user").WithError(err))
			return
		}
		if !requireDeviceAuthReauth(c, db, &user, input) {
			return
		}
	}

	res := db.Model(&models.DeviceAuthorization{}).
		Where("id = ? AND status = ? AND expires_at > ?", row.ID, models.DeviceAuthStatusPending, now).
		Updates(map[string]any{"status": status, "user_id": userID, "decided_at": now, "updated_at": now})
	if res.Error != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("update").WithError(res.Error))
		return
	}
	if res.RowsAffected == 0 {
		// Another decision (or expiry) won the race since the lookup.
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("user_code", "That code is not valid or has expired").WithReason(apperrors.ReasonAuthDeviceAuthUserCodeInvalid, nil))
		return
	}

	models.RecordAuditEvent(db, models.AuditEntityDeviceAuth, fmt.Sprintf("%d", row.ID), op, userID)
	c.JSON(http.StatusOK, models.DeviceAuthApproveResponse{Status: status, Name: row.ClientName})
}

// requireDeviceAuthReauth is the re-authentication gate for approving a
// device: the account password (current_password) and, when the account has
// confirmed TOTP, a live code. It mirrors the contract of the passwordless
// enrolment gate (requireReauthentication, branch
// fix/passwordless-enrolment-reauth — not yet on main when this landed): same
// fields, same shared per-account proof bucket (secondFactorProofLockKey, so a
// stolen session cannot multiply its password guesses across endpoints), and
// the same OIDC carve-out (an OIDC-provisioned account holds no local password
// to re-prove). It does not honour that branch's post-login window yet; when
// that branch lands this should call requireReauthentication instead.
func requireDeviceAuthReauth(c *gin.Context, db *gorm.DB, user *models.User, in *models.DeviceAuthApproveInput) bool {
	if isOIDCUser(*user) {
		return true
	}
	if in.CurrentPassword == "" {
		apperrors.AbortWithError(c, apperrors.ErrMissingField("current_password"))
		return false
	}
	limiter := middleware.GetAccountRateLimiter()
	key := secondFactorProofLockKey(user.ID)
	if locked, secs := limiter.IsLocked(key); locked {
		abortLocked(c, secs, "Too many failed verification attempts. Please try again later.")
		return false
	}
	if bcrypt.CompareHashAndPassword([]byte(user.Password), []byte(in.CurrentPassword)) != nil {
		if locked, secs := limiter.RecordFailedAttempt(key); locked {
			abortLocked(c, secs, "Too many failed verification attempts. Please try again later.")
			return false
		}
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("current_password", "Current password is incorrect").WithReason(apperrors.ReasonAccountCurrentPasswordIncorrect, nil))
		return false
	}
	confirmedTOTP := user.TOTPEnabled && user.TOTPSecretEncrypted != nil && *user.TOTPSecretEncrypted != ""
	if !confirmedTOTP {
		limiter.RecordSuccessfulLogin(key)
		return true
	}
	if in.Code == "" {
		apperrors.AbortWithError(c, apperrors.ErrMissingField("code"))
		return false
	}
	cfg := currentConfig(c)
	return requireSecondFactorProof(c, db, &cfg, user, nil, secondFactorProofInput{Code: in.Code}, proofOptions{field: "code"})
}
