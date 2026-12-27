package controllers

import (
	"bufio"
	"bytes"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"net/http/httptest"
	"regexp"
	"strings"
	"sync"
	"testing"
	"time"

	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/faults"
	"mycorrhizal/internal/fireandforget"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/google/uuid"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"golang.org/x/crypto/bcrypt"
	"gorm.io/gorm"
)

// reviewSMTPSink is a tiny concurrent SMTP sink that records every delivered
// message body, so tests can assert that a reset email was (or was not) sent.
type reviewSMTPSink struct {
	host string
	port int

	mu       sync.Mutex
	messages []string
}

func startReviewSMTPSink(t *testing.T) *reviewSMTPSink {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	require.NoError(t, err)
	t.Cleanup(func() { _ = ln.Close() })
	s := &reviewSMTPSink{host: "127.0.0.1", port: ln.Addr().(*net.TCPAddr).Port}
	go func() {
		for {
			conn, err := ln.Accept()
			if err != nil {
				return
			}
			go s.serve(conn)
		}
	}()
	return s
}

func (s *reviewSMTPSink) serve(conn net.Conn) {
	defer conn.Close()
	reader := bufio.NewReader(conn)
	respond := func(line string) { _, _ = conn.Write([]byte(line + "\r\n")) }
	respond("220 review-smtp ESMTP")
	inData := false
	var body strings.Builder
	for {
		line, err := reader.ReadString('\n')
		if err != nil {
			return
		}
		trimmed := strings.TrimRight(line, "\r\n")
		if inData {
			if trimmed == "." {
				s.mu.Lock()
				s.messages = append(s.messages, body.String())
				s.mu.Unlock()
				body.Reset()
				inData = false
				respond("250 queued")
				continue
			}
			body.WriteString(line)
			continue
		}
		upper := strings.ToUpper(trimmed)
		switch {
		case strings.HasPrefix(upper, "EHLO"), strings.HasPrefix(upper, "HELO"):
			respond("250 review-smtp")
		case strings.HasPrefix(upper, "DATA"):
			respond("354 end with .")
			inData = true
		case strings.HasPrefix(upper, "QUIT"):
			respond("221 bye")
			return
		default:
			respond("250 ok")
		}
	}
}

func (s *reviewSMTPSink) cfg() *config.Config {
	return &config.Config{
		JWTSecretKey:   testJWTSecret,
		JWTExpiryHours: 24,
		UseSMTP:        true,
		SMTPHost:       s.host,
		SMTPPort:       s.port,
		SMTPFromEmail:  "noreply@example.com",
	}
}

func (s *reviewSMTPSink) messageCount() int {
	s.mu.Lock()
	defer s.mu.Unlock()
	return len(s.messages)
}

func (s *reviewSMTPSink) message(i int) string {
	s.mu.Lock()
	defer s.mu.Unlock()
	return s.messages[i]
}

func reviewPostJSON(router *gin.Engine, path string, body any) *httptest.ResponseRecorder {
	raw, err := json.Marshal(body)
	if err != nil {
		panic(err)
	}
	req, _ := http.NewRequest("POST", path, bytes.NewReader(raw))
	req.Header.Set("Content-Type", "application/json")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	return w
}

func reviewResetResp(w *httptest.ResponseRecorder) resetResp {
	return resetResp{code: w.Code, body: w.Body.String(), header: w.Header()}
}

func registerReviewResetRoutes(router *gin.Engine, cfg *config.Config) {
	router.POST("/password-reset/request",
		middleware.ValidateJSONMiddleware(&models.PasswordResetRequestInput{}),
		func(c *gin.Context) { RequestPasswordReset(c, cfg) })
	router.POST("/password-reset/confirm",
		middleware.ValidateJSONMiddleware(&models.PasswordResetConfirmInput{}),
		func(c *gin.Context) { ConfirmPasswordReset(c, cfg) })
	router.POST("/login", func(c *gin.Context) { LoginUser(c, cfg) })
}

var reviewResetTokenSpanRe = regexp.MustCompile(`<span[^>]*>([A-Za-z0-9_-]{43})</span>`)

func reviewExtractResetToken(t *testing.T, message string) string {
	t.Helper()
	m := reviewResetTokenSpanRe.FindStringSubmatch(message)
	require.Len(t, m, 2, "reset email must contain the raw token")
	return m[1]
}

// Issue #4065: an OIDC-only account (no local password) must not acquire a
// local password through the email reset flow. The request path answers
// exactly like an unknown email and writes nothing; a token issued before the
// fix is rejected at confirmation and the account still cannot log in locally.
func TestReviewAuth_OIDCPasswordResetDoesNotCreateLocalLogin(t *testing.T) {
	sink := startReviewSMTPSink(t)
	cfg := sink.cfg()
	db, router := setupRouter(t)
	registerReviewResetRoutes(router, cfg)

	sub := "review-oidc-subject"
	oidc := models.User{Username: "oidconly", Email: "oidconly@example.com", Password: "", OIDCSubject: &sub}
	require.NoError(t, db.Create(&oidc).Error)

	unknown := reviewResetResp(reviewPostJSON(router, "/password-reset/request", map[string]string{"email": "nobody4065@example.com"}))
	requested := reviewResetResp(reviewPostJSON(router, "/password-reset/request", map[string]string{"email": oidc.Email}))
	assertIndistinguishable(t, unknown, requested, "OIDC-only reset request")
	fireandforget.Wait()

	var stored models.User
	require.NoError(t, db.First(&stored, oidc.ID).Error)
	assert.Nil(t, stored.PasswordResetTokenHash, "no reset token may be stored for an OIDC-only account")
	assert.Nil(t, stored.PasswordResetExpiresAt)
	assert.Nil(t, stored.PasswordResetRequestedAt)
	assert.Zero(t, sink.messageCount(), "no reset email may be sent for an OIDC-only account")
	assert.Zero(t, countResetFailureEvents(t, db))

	// A token issued before the fix must still be refused at confirmation.
	token, hash, err := services.GeneratePasswordResetToken()
	require.NoError(t, err)
	now := time.Now()
	require.NoError(t, db.Model(&models.User{}).Where("id = ?", oidc.ID).Updates(map[string]any{
		"password_reset_token_hash":   hash,
		"password_reset_expires_at":   now.Add(time.Hour),
		"password_reset_requested_at": now,
	}).Error)

	confirm := reviewPostJSON(router, "/password-reset/confirm", models.PasswordResetConfirmInput{Token: token, Password: strongPasswordAlt})
	assert.Equal(t, http.StatusBadRequest, confirm.Code, confirm.Body.String())
	assert.Contains(t, confirm.Body.String(), string(apperrors.ReasonAuthResetTokenInvalid))

	require.NoError(t, db.First(&stored, oidc.ID).Error)
	assert.Empty(t, stored.Password, "a refused confirmation must leave the account without a local password")

	login := reviewPostJSON(router, "/login", map[string]string{"identifier": oidc.Email, "password": strongPasswordAlt})
	assert.NotEqual(t, http.StatusOK, login.Code, "an OIDC-only account must not log in with a locally reset password")
}

// Issue #4065: the empty-password condition is the guard, not OIDC linkage: an
// account that has both a local password and a linked OIDC identity keeps the
// normal reset flow.
func TestReviewAuth_OIDCAccountWithPasswordCanStillReset(t *testing.T) {
	sink := startReviewSMTPSink(t)
	cfg := sink.cfg()
	db, router := setupRouter(t)
	registerReviewResetRoutes(router, cfg)

	hashed, err := services.HashPassword(strongPassword)
	require.NoError(t, err)
	sub := "linked-oidc-subject"
	user := models.User{Username: "linkedoidc", Email: "linkedoidc@example.com", Password: hashed, OIDCSubject: &sub}
	require.NoError(t, db.Create(&user).Error)

	w := reviewPostJSON(router, "/password-reset/request", map[string]string{"email": user.Email})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	fireandforget.Wait()
	require.Equal(t, 1, sink.messageCount(), "a local password means the reset email is sent")
	token := reviewExtractResetToken(t, sink.message(0))

	confirm := reviewPostJSON(router, "/password-reset/confirm", models.PasswordResetConfirmInput{Token: token, Password: strongPasswordAlt})
	require.Equal(t, http.StatusOK, confirm.Code, confirm.Body.String())

	login := reviewPostJSON(router, "/login", map[string]string{"identifier": user.Email, "password": strongPasswordAlt})
	assert.Equal(t, http.StatusOK, login.Code, login.Body.String())
}

// Issue #4065: an ordinary local account still resets end to end.
func TestReviewAuth_LocalAccountPasswordResetEndToEnd(t *testing.T) {
	sink := startReviewSMTPSink(t)
	cfg := sink.cfg()
	db, router := setupRouter(t)
	registerReviewResetRoutes(router, cfg)

	hashed, err := services.HashPassword(strongPassword)
	require.NoError(t, err)
	user := models.User{Username: "localreset", Email: "localreset@example.com", Password: hashed}
	require.NoError(t, db.Create(&user).Error)

	w := reviewPostJSON(router, "/password-reset/request", map[string]string{"email": user.Email})
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	fireandforget.Wait()
	require.Equal(t, 1, sink.messageCount())
	token := reviewExtractResetToken(t, sink.message(0))

	confirm := reviewPostJSON(router, "/password-reset/confirm", models.PasswordResetConfirmInput{Token: token, Password: strongPasswordAlt})
	require.Equal(t, http.StatusOK, confirm.Code, confirm.Body.String())

	loginNew := reviewPostJSON(router, "/login", map[string]string{"identifier": user.Email, "password": strongPasswordAlt})
	assert.Equal(t, http.StatusOK, loginNew.Code, loginNew.Body.String())
	loginOld := reviewPostJSON(router, "/login", map[string]string{"identifier": user.Email, "password": strongPassword})
	assert.NotEqual(t, http.StatusOK, loginOld.Code, "the old password must stop working after reset")
}

// Issue #4066: the fire-and-forget reset email must use a context that
// outlives the HTTP request. Run the real handler behind httptest.NewServer so
// net/http cancels the request context as soon as the response is written, with
// a short pause in the send seam so the background send starts after that.
func TestReviewAuth_PasswordResetEmailUsesLiveContext(t *testing.T) {
	logtest.AllowWarnings(t, "the armed fault pause logs its warning marker")
	faults.Reset()
	t.Cleanup(faults.Reset)
	faults.ArmPause(faultEmailSendSeam, 150*time.Millisecond)

	sink := startReviewSMTPSink(t)
	cfg := sink.cfg()
	db, router := setupRouter(t)
	require.NoError(t, db.Create(&models.User{Username: "resetctx", Email: "resetctx@example.com", Password: "x"}).Error)
	registerReviewResetRoutes(router, cfg)

	srv := httptest.NewServer(router)
	defer srv.Close()
	resp, err := http.Post(srv.URL+"/password-reset/request", "application/json", strings.NewReader(`{"email":"resetctx@example.com"}`))
	require.NoError(t, err)
	resp.Body.Close()
	require.Equal(t, http.StatusOK, resp.StatusCode)
	fireandforget.Wait()

	var stored models.User
	require.NoError(t, db.Where("email = ?", "resetctx@example.com").First(&stored).Error)
	assert.NotNil(t, stored.PasswordResetTokenHash, "the token row must be committed")
	assert.NotNil(t, stored.PasswordResetExpiresAt)
	assert.Equal(t, 1, sink.messageCount(), "the reset email must be delivered after the response context is canceled")
	assert.Zero(t, countResetFailureEvents(t, db), "no send failure event may be recorded")

	var canceled int64
	require.NoError(t, db.Model(&models.SystemEvent{}).Where("error LIKE ?", "%context canceled%").Count(&canceled).Error)
	assert.Zero(t, canceled, "no system_event may record context canceled")
}

type reviewStandingCredentials struct {
	apiToken models.ApiToken
	feed     models.Feed
	grant    models.DeviceGrant
	session  models.Session
}

func seedReviewStandingCredentials(t *testing.T, db *gorm.DB, userID uint) reviewStandingCredentials {
	t.Helper()
	creds := reviewStandingCredentials{
		apiToken: models.ApiToken{UserID: userID, Name: "review-token", TokenHash: "api-" + uuid.NewString()},
		feed:     models.Feed{UserID: userID, Name: "review-feed", Kind: models.FeedKindAggregate, Detail: models.FeedDetailHeadlines, TokenHash: "feed-" + uuid.NewString()},
		grant:    models.DeviceGrant{UserID: userID, TokenHash: "grant-" + uuid.NewString(), Label: "phone"},
	}
	now := time.Now()
	creds.session = models.Session{
		ID: "session-" + uuid.NewString(), UserID: userID,
		CreatedAt: now, LastSeenAt: now, ExpiresAt: now.Add(time.Hour),
	}
	require.NoError(t, db.Create(&creds.apiToken).Error)
	require.NoError(t, db.Create(&creds.feed).Error)
	require.NoError(t, db.Create(&creds.grant).Error)
	require.NoError(t, db.Create(&creds.session).Error)
	return creds
}

func armReviewRevocationTrigger(t *testing.T, db *gorm.DB, table string) {
	t.Helper()
	trigger := fmt.Sprintf(`CREATE TRIGGER fail_revocation_%s BEFORE UPDATE ON %s BEGIN SELECT RAISE(ABORT, 'forced revocation failure'); END`, table, table)
	require.NoError(t, db.Exec(trigger).Error)
}

func assertReviewCredentialsIntact(t *testing.T, db *gorm.DB, creds reviewStandingCredentials) {
	t.Helper()
	var apiToken models.ApiToken
	require.NoError(t, db.First(&apiToken, creds.apiToken.ID).Error)
	assert.Nil(t, apiToken.RevokedAt, "API token must not be revoked by a rolled-back change")

	var feed models.Feed
	require.NoError(t, db.First(&feed, "id = ?", creds.feed.ID).Error)
	assert.Nil(t, feed.RevokedAt, "feed must not be revoked by a rolled-back change")

	var grant models.DeviceGrant
	require.NoError(t, db.First(&grant, creds.grant.ID).Error)
	assert.Nil(t, grant.RevokedAt, "device grant must not be revoked by a rolled-back change")

	var session models.Session
	require.NoError(t, db.First(&session, "id = ?", creds.session.ID).Error)
	assert.Nil(t, session.RevokedAt, "session must not be revoked by a rolled-back change")
}

// Issue #4067: ConfirmPasswordReset must revoke standing credentials in the
// same transaction as the password write; a revocation failure rolls back the
// password change and answers 500.
func TestReviewAuth_ConfirmPasswordResetFailsClosedOnRevocationError(t *testing.T) {
	for _, table := range []string{"api_tokens", "feeds", "device_grants", "sessions"} {
		t.Run(table, func(t *testing.T) {
			logtest.AllowWarnings(t, "the injected revocation failure is logged")
			db, router := setupRouter(t)
			cfg := &config.Config{JWTSecretKey: testJWTSecret, JWTExpiryHours: 24}
			var user models.User
			require.NoError(t, db.Where("username = ?", "tester").First(&user).Error)
			originalPassword := user.Password
			originalVersion := user.TokenVersion
			creds := seedReviewStandingCredentials(t, db, user.ID)

			token, hash, err := services.GeneratePasswordResetToken()
			require.NoError(t, err)
			now := time.Now()
			require.NoError(t, db.Model(&models.User{}).Where("id = ?", user.ID).Updates(map[string]any{
				"password_reset_token_hash":   hash,
				"password_reset_expires_at":   now.Add(time.Hour),
				"password_reset_requested_at": now,
			}).Error)
			armReviewRevocationTrigger(t, db, table)

			router.POST("/password-reset/confirm",
				middleware.ValidateJSONMiddleware(&models.PasswordResetConfirmInput{}),
				func(c *gin.Context) { ConfirmPasswordReset(c, cfg) })
			w := reviewPostJSON(router, "/password-reset/confirm", models.PasswordResetConfirmInput{Token: token, Password: strongPasswordAlt})
			require.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())

			var stored models.User
			require.NoError(t, db.First(&stored, user.ID).Error)
			assert.Equal(t, originalPassword, stored.Password, "a failed revocation must roll back the password change")
			assert.Equal(t, originalVersion, stored.TokenVersion, "a failed revocation must roll back token_version")
			assert.NotNil(t, stored.PasswordResetTokenHash, "the reset token must remain unconsumed after rollback")
			assert.NotNil(t, stored.PasswordResetExpiresAt)
			assertReviewCredentialsIntact(t, db, creds)
		})
	}
}

// Issue #4067: admin UpdateUser with a password must save and revoke standing
// credentials in one transaction, rolling back the password change on failure.
func TestReviewAuth_AdminPasswordUpdateFailsClosedOnRevocationError(t *testing.T) {
	for _, table := range []string{"api_tokens", "feeds", "device_grants", "sessions"} {
		t.Run(table, func(t *testing.T) {
			logtest.AllowWarnings(t, "the injected revocation failure is logged")
			db, router := setupRouter(t)
			target := models.User{Username: "target", Email: "target@example.com", Password: "original-hash"}
			require.NoError(t, db.Create(&target).Error)
			creds := seedReviewStandingCredentials(t, db, target.ID)
			armReviewRevocationTrigger(t, db, table)

			router.PATCH("/users/:id", middleware.ValidateJSONMiddleware(&models.AdminUserUpdateInput{}), UpdateUser)
			newPassword := strongPasswordAlt
			raw, err := json.Marshal(models.AdminUserUpdateInput{Password: &newPassword})
			require.NoError(t, err)
			req, _ := http.NewRequest("PATCH", fmt.Sprintf("/users/%d", target.ID), bytes.NewReader(raw))
			req.Header.Set("Content-Type", "application/json")
			w := httptest.NewRecorder()
			router.ServeHTTP(w, req)
			require.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())

			var stored models.User
			require.NoError(t, db.First(&stored, target.ID).Error)
			assert.Equal(t, "original-hash", stored.Password, "a failed revocation must roll back the admin password update")
			assert.Zero(t, stored.TokenVersion)
			assertReviewCredentialsIntact(t, db, creds)
		})
	}
}

// Issue #4067: admin ResetUserTwoFactor must revoke device grants and sessions
// in the same transaction as the 2FA/passkey/recovery-code reset.
func TestResetUserTwoFactor_FailsClosedOnRevocationError(t *testing.T) {
	for _, table := range []string{"device_grants", "sessions"} {
		t.Run(table, func(t *testing.T) {
			logtest.AllowWarnings(t, "the injected revocation failure is logged")
			db, router := setupRouter(t)
			secret := "encrypted-secret"
			confirmedAt := time.Now()
			target := models.User{
				Username: "target", Email: "target@example.com", Password: "password123",
				TokenVersion: 3, TOTPEnabled: true, TOTPSecretEncrypted: &secret, TOTPConfirmedAt: &confirmedAt,
			}
			require.NoError(t, db.Create(&target).Error)
			require.NoError(t, db.Create(&models.RecoveryCode{UserID: target.ID, CodeHash: "hash-one"}).Error)
			require.NoError(t, db.Create(&models.WebAuthnCredential{UserID: target.ID, CredentialID: []byte{1}, PublicKey: []byte("pk"), Name: "key"}).Error)
			creds := seedReviewStandingCredentials(t, db, target.ID)
			armReviewRevocationTrigger(t, db, table)

			router.POST("/users/:id/reset-2fa", ResetUserTwoFactor)
			req, _ := http.NewRequest("POST", fmt.Sprintf("/users/%d/reset-2fa", target.ID), nil)
			w := httptest.NewRecorder()
			router.ServeHTTP(w, req)
			require.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())

			var stored models.User
			require.NoError(t, db.First(&stored, target.ID).Error)
			assert.True(t, stored.TOTPEnabled, "a failed revocation must roll back the 2FA disable")
			assert.NotNil(t, stored.TOTPSecretEncrypted)
			assert.NotNil(t, stored.TOTPConfirmedAt)
			assert.Equal(t, uint(3), stored.TokenVersion)

			var recoveryCodes int64
			require.NoError(t, db.Model(&models.RecoveryCode{}).Where("user_id = ?", target.ID).Count(&recoveryCodes).Error)
			assert.EqualValues(t, 1, recoveryCodes, "recovery codes must survive a rolled-back reset")
			var passkeys int64
			require.NoError(t, db.Model(&models.WebAuthnCredential{}).Where("user_id = ?", target.ID).Count(&passkeys).Error)
			assert.EqualValues(t, 1, passkeys, "passkeys must survive a rolled-back reset")
			assertReviewCredentialsIntact(t, db, creds)
		})
	}
}

// Issue #4067: first-passkey enrollment must revoke device grants and sessions
// in the same transaction that stores the passkey; failure rolls it all back.
func TestReviewAuth_FirstPasskeyEnrollmentFailsClosedOnRevocationError(t *testing.T) {
	for _, table := range []string{"device_grants", "sessions"} {
		t.Run(table, func(t *testing.T) {
			logtest.AllowWarnings(t, "the injected revocation failure is logged")
			e := newWAEnv(t)
			va := e.auth()
			tok := e.session()
			_, _, err := services.CreateDeviceGrant(e.db, e.user.ID, "phone")
			require.NoError(t, err)
			before := e.reload()
			armReviewRevocationTrigger(t, e.db, table)

			w, _ := e.register(va, "phone", tok)
			assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
			assert.Zero(t, e.credentialCount(), "a failed revocation must not persist the passkey")
			assert.Zero(t, e.recoveryCount(), "a failed revocation must not mint recovery codes")
			after := e.reload()
			assert.Equal(t, before.TokenVersion, after.TokenVersion, "a failed revocation must roll back token_version")

			var grant models.DeviceGrant
			require.NoError(t, e.db.Where("user_id = ?", e.user.ID).First(&grant).Error)
			assert.Nil(t, grant.RevokedAt, "device grant must remain intact after rollback")
			var session models.Session
			require.NoError(t, e.db.Where("user_id = ?", e.user.ID).First(&session).Error)
			assert.Nil(t, session.RevokedAt, "session must remain intact after rollback")
		})
	}
}

// Issue #4067: removing the last passkey is the same posture change, so its
// standing-credential revocations also share the transaction and fail closed.
func TestReviewAuth_DeleteLastPasskeyFailsClosedOnRevocationError(t *testing.T) {
	for _, table := range []string{"device_grants", "sessions"} {
		t.Run(table, func(t *testing.T) {
			logtest.AllowWarnings(t, "the injected revocation failure is logged")
			e := newWAEnv(t)
			va := e.auth()
			id, codes, session := e.enroll(va, "Only", e.session())
			_, _, err := services.CreateDeviceGrant(e.db, e.user.ID, "phone")
			require.NoError(t, err)
			before := e.reload()
			codesBefore := e.recoveryCount()
			armReviewRevocationTrigger(t, e.db, table)

			w, _ := e.do("DELETE", "/webauthn/credentials/"+id, map[string]string{"code": codes[0]}, session)
			assert.Equal(t, http.StatusInternalServerError, w.Code, w.Body.String())
			assert.Equal(t, int64(1), e.credentialCount(), "a failed revocation must not delete the last passkey")
			assert.Equal(t, codesBefore-1, e.recoveryCount(), "recovery codes must survive a rolled-back delete (only the spent proof is consumed)")
			after := e.reload()
			assert.Equal(t, before.TokenVersion, after.TokenVersion, "a failed revocation must roll back token_version")

			var grant models.DeviceGrant
			require.NoError(t, e.db.Where("user_id = ?", e.user.ID).First(&grant).Error)
			assert.Nil(t, grant.RevokedAt, "device grant must remain intact after rollback")
			var liveSessions int64
			require.NoError(t, e.db.Model(&models.Session{}).Where("user_id = ? AND revoked_at IS NULL", e.user.ID).Count(&liveSessions).Error)
			assert.Positive(t, liveSessions, "active session must remain intact after rollback")
		})
	}
}

// Issue #4068: an admin password reset must clear the target's pending reset
// token so an older link cannot overwrite the admin-set password.
func TestReviewAuth_AdminPasswordResetInvalidatesResetToken(t *testing.T) {
	t.Run("clears pending token and rejects old token", func(t *testing.T) {
		db, router := setupRouter(t)
		target := models.User{Username: "resetvictim", Email: "resetvictim@example.com", Password: "x"}
		require.NoError(t, db.Create(&target).Error)
		token, hash, err := services.GeneratePasswordResetToken()
		require.NoError(t, err)
		now := time.Now()
		require.NoError(t, db.Model(&target).Updates(map[string]any{
			"password_reset_token_hash":   hash,
			"password_reset_expires_at":   now.Add(time.Hour),
			"password_reset_requested_at": now,
		}).Error)

		cfg := &config.Config{JWTSecretKey: testJWTSecret, JWTExpiryHours: 24}
		router.PATCH("/users/:id", middleware.ValidateJSONMiddleware(&models.AdminUserUpdateInput{}), UpdateUser)
		router.POST("/password-reset/confirm",
			middleware.ValidateJSONMiddleware(&models.PasswordResetConfirmInput{}),
			func(c *gin.Context) { ConfirmPasswordReset(c, cfg) })

		newPassword := strongPasswordAlt
		raw, err := json.Marshal(models.AdminUserUpdateInput{Password: &newPassword})
		require.NoError(t, err)
		req, _ := http.NewRequest("PATCH", fmt.Sprintf("/users/%d", target.ID), bytes.NewReader(raw))
		req.Header.Set("Content-Type", "application/json")
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		require.Equal(t, http.StatusOK, w.Code, w.Body.String())

		var stored models.User
		require.NoError(t, db.First(&stored, target.ID).Error)
		assert.Nil(t, stored.PasswordResetTokenHash, "admin password reset must clear password_reset_token_hash")
		assert.Nil(t, stored.PasswordResetExpiresAt, "admin password reset must clear password_reset_expires_at")
		assert.Nil(t, stored.PasswordResetRequestedAt, "admin password reset must clear password_reset_requested_at")

		confirm := reviewPostJSON(router, "/password-reset/confirm", models.PasswordResetConfirmInput{Token: token, Password: strongPasswordAnother})
		require.Equal(t, http.StatusBadRequest, confirm.Code, confirm.Body.String())
		assert.Contains(t, confirm.Body.String(), string(apperrors.ReasonAuthResetTokenInvalid))

		require.NoError(t, db.First(&stored, target.ID).Error)
		assert.NoError(t, bcrypt.CompareHashAndPassword([]byte(stored.Password), []byte(strongPasswordAlt)),
			"the admin-set password must remain in place")
		assert.ErrorIs(t, bcrypt.CompareHashAndPassword([]byte(stored.Password), []byte(strongPasswordAnother)), bcrypt.ErrMismatchedHashAndPassword)
	})

	t.Run("non-admin forbidden leaves token pending", func(t *testing.T) {
		db, _ := setupRouter(t)
		var nonAdmin models.User
		require.NoError(t, db.Where("username = ?", "tester").First(&nonAdmin).Error)
		require.False(t, nonAdmin.IsAdmin)

		target := models.User{Username: "resetvictim2", Email: "resetvictim2@example.com", Password: "x"}
		require.NoError(t, db.Create(&target).Error)
		_, hash, err := services.GeneratePasswordResetToken()
		require.NoError(t, err)
		now := time.Now()
		require.NoError(t, db.Model(&target).Updates(map[string]any{
			"password_reset_token_hash":   hash,
			"password_reset_expires_at":   now.Add(time.Hour),
			"password_reset_requested_at": now,
		}).Error)

		router := gin.New()
		router.Use(func(c *gin.Context) {
			c.Set("db", db)
			c.Set("userID", nonAdmin.ID)
			c.Next()
		})
		router.Use(middleware.AdminMiddleware())
		router.PATCH("/users/:id", middleware.ValidateJSONMiddleware(&models.AdminUserUpdateInput{}), UpdateUser)

		newPassword := strongPasswordAlt
		raw, err := json.Marshal(models.AdminUserUpdateInput{Password: &newPassword})
		require.NoError(t, err)
		req, _ := http.NewRequest("PATCH", fmt.Sprintf("/users/%d", target.ID), bytes.NewReader(raw))
		req.Header.Set("Content-Type", "application/json")
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		assert.Equal(t, http.StatusForbidden, w.Code, w.Body.String())

		var stored models.User
		require.NoError(t, db.First(&stored, target.ID).Error)
		assert.NotNil(t, stored.PasswordResetTokenHash, "a forbidden reset must not clear the reset token")
		assert.NotNil(t, stored.PasswordResetExpiresAt)
		assert.NotNil(t, stored.PasswordResetRequestedAt)
		assert.Equal(t, "x", stored.Password)
	})
}
