package controllers

import (
	"errors"
	"fmt"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/logger"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"
	"net/http"
	"strconv"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// Per-user registration caps (issue #415): every registered push
// subscription / device token is a fan-out target for each reminder and
// notification, so an unbounded count lets one user amplify a single
// outbound send into thousands. Generous — nobody legitimately owns hundreds
// of browsers/devices — and cheap to raise if a deployment needs it.
const (
	// MaxPushSubscriptionsPerUser bounds browser Web Push subscriptions.
	MaxPushSubscriptionsPerUser = 20
	// MaxDeviceRegistrationsPerUser bounds mobile push device tokens.
	MaxDeviceRegistrationsPerUser = 20
)

// notificationConfigResponse is the Settings card's full view of a user's
// notification setup: the channel config (Gotify token only as a has/hasn't),
// the per-user toggles, and the server's VAPID public key so the browser can
// subscribe to push.
type notificationConfigResponse struct {
	NtfyURL        string `json:"ntfy_url"`
	NtfyTopic      string `json:"ntfy_topic"`
	NtfyHasToken   bool   `json:"ntfy_has_token"`
	GotifyURL      string `json:"gotify_url"`
	GotifyHasToken bool   `json:"gotify_has_token"`
	NotifyNtfy     bool   `json:"notify_ntfy"`
	NotifyGotify   bool   `json:"notify_gotify"`
	NotifyPush     bool   `json:"notify_push"`
	VAPIDPublicKey string `json:"vapid_public_key"`
}

func buildNotificationConfigResponse(nc *models.NotificationConfig, user models.User, vapidPublic string) notificationConfigResponse {
	resp := notificationConfigResponse{
		NotifyNtfy:     user.NotifyNtfy,
		NotifyGotify:   user.NotifyGotify,
		NotifyPush:     user.NotifyPush,
		VAPIDPublicKey: vapidPublic,
	}
	if nc != nil {
		resp.NtfyURL = nc.NtfyURL
		resp.NtfyTopic = nc.NtfyTopic
		resp.NtfyHasToken = nc.HasNtfyToken()
		resp.GotifyURL = nc.GotifyURL
		resp.GotifyHasToken = nc.HasGotifyToken()
	}
	return resp
}

// GetNotificationConfig returns the current user's notification channel setup
// (empty defaults when nothing is configured yet) plus the VAPID public key
// the browser needs to register a push subscription.
func GetNotificationConfig(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	nc, err := services.GetNotificationConfigForUser(db, userID)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve notification config").WithError(err))
		return
	}

	user, ok := loadNotificationUser(c, db, userID)
	if !ok {
		return
	}

	vapidPublic, _, err := services.GetVAPIDKeys(db)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInternal("Failed to prepare push notifications").WithError(err))
		return
	}

	c.JSON(http.StatusOK, buildNotificationConfigResponse(nc, user, vapidPublic))
}

// SaveNotificationConfig upserts the user's channel config and per-user
// toggles from the Settings form.
func SaveNotificationConfig(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	input, appErr := middleware.GetValidated[models.NotificationConfigInput](c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	cfg := currentConfig(c)
	nc, err := services.SaveNotificationConfig(db, cfg.JWTSecretKey, userID, *input)
	if err != nil {
		// A malformed URL is the user's own input, not a database failure —
		// reject it as a 400 with the specific reason immediately at save time,
		// rather than only on first use.
		if errors.Is(err, services.ErrInvalidNotificationURL) {
			apperrors.AbortWithError(c, apperrors.ErrValidation(err.Error()).WithReason(apperrors.ReasonNotificationUrlInvalid, nil))
			return
		}
		if errors.Is(err, services.ErrNtfyTokenRequired) {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("ntfy_token", err.Error()).WithReason(apperrors.ReasonIntegrationPasswordReentryRequired, nil))
			return
		}
		if errors.Is(err, services.ErrGotifyTokenRequired) {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("gotify_token", err.Error()).WithReason(apperrors.ReasonIntegrationPasswordReentryRequired, nil))
			return
		}
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to save notification config").WithError(err))
		return
	}

	user, ok := loadNotificationUser(c, db, userID)
	if !ok {
		return
	}

	vapidPublic, _, err := services.GetVAPIDKeys(db)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInternal("Failed to prepare push notifications").WithError(err))
		return
	}

	c.JSON(http.StatusOK, buildNotificationConfigResponse(nc, user, vapidPublic))
}

// TestNotificationChannel sends a test notification through the requested
// channel using the user's saved config. A diagnosed failure (unconfigured,
// unreachable, private address blocked) is still a 200 with ok:false — the
// Settings card renders the reason — mirroring TestImmichConnection.
func TestNotificationChannel(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var input struct {
		Channel string `json:"channel" validate:"required,oneof=ntfy gotify push"`
	}
	if err := c.ShouldBindJSON(&input); err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("request body", err.Error()).WithReason(apperrors.ReasonIntegrationRequestBodyInvalid, map[string]any{"reason": err.Error()}))
		return
	}
	if verrs := middleware.ValidateStruct(&input); len(verrs) > 0 {
		apperrors.AbortWithError(c, apperrors.ErrValidationFields(verrs).WithReason(apperrors.ReasonIntegrationRequestInvalid, nil))
		return
	}

	user, ok := loadNotificationUser(c, db, userID)
	if !ok {
		return
	}

	cfg := currentConfig(c)
	if err := services.TestNotificationChannel(c.Request.Context(), db, cfg, user, models.NotificationChannel(input.Channel)); err != nil {
		// Issues #606/#3737: the full diagnostic goes to the server log —
		// where an operator can still tell the SSRF guard's distinct sentinels
		// apart — while the client receives only a health-row reason class and
		// params. The legacy `error` field stays for pre-1.9 clients and
		// carries a fixed safe sentence, never err.Error().
		logger.FromContext(c).Warn().Err(err).Str("channel", input.Channel).Msg("Test notification channel failed")
		reason, params := services.NotificationTestFailureReason(err)
		c.JSON(http.StatusOK, gin.H{
			"ok":            false,
			"reason":        reason,
			"reason_params": params,
			"error":         services.NotificationTestErrorFallback(reason),
		})
		return
	}
	c.JSON(http.StatusOK, gin.H{"ok": true})
}

// ListPushSubscriptions returns the current user's registered push devices.
func ListPushSubscriptions(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	subs, err := services.ListPushSubscriptions(db, userID)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to load push subscriptions").WithError(err))
		return
	}
	c.JSON(http.StatusOK, gin.H{"subscriptions": subs})
}

// CreatePushSubscription registers the browser's push subscription for the
// current user (called after the Push API subscribe succeeds).
func CreatePushSubscription(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	input, appErr := middleware.GetValidated[models.PushSubscriptionInput](c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	var count int64
	if err := db.Model(&models.PushSubscription{}).Where("user_id = ?", userID).Count(&count).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to count push subscriptions").WithError(err))
		return
	}
	if count >= MaxPushSubscriptionsPerUser {
		apperrors.AbortWithError(c, apperrors.ErrConflict(fmt.Sprintf("maximum of %d push subscriptions per user reached", MaxPushSubscriptionsPerUser)).WithReason(apperrors.ReasonNotificationPushSubscriptionLimit, map[string]any{"max": MaxPushSubscriptionsPerUser}))
		return
	}

	sub, err := services.CreatePushSubscription(db, userID, *input)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to register push subscription").WithError(err))
		return
	}
	c.JSON(http.StatusCreated, sub)
}

// DeletePushSubscription removes one of the current user's push devices.
func DeletePushSubscription(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	id, err := strconv.ParseUint(c.Param("id"), 10, 64)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("id", "must be a positive integer").WithReason(apperrors.ReasonIntegrationIdInvalid, nil))
		return
	}

	if err := services.DeletePushSubscription(db, userID, uint(id)); err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Push subscription"))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to delete push subscription").WithError(err))
		}
		return
	}
	c.JSON(http.StatusOK, gin.H{"message": "Push subscription deleted"})
}

// loadNotificationUser fetches the current user for the notification handlers.
func loadNotificationUser(c *gin.Context, db *gorm.DB, userID uint) (models.User, bool) {
	var user models.User
	if err := db.First(&user, userID).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("User"))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve user").WithError(err))
		}
		return models.User{}, false
	}
	return user, true
}

// ListDeviceRegistrations returns the current user's registered mobile push
// devices (M2). Platform-agnostic: each row carries its client (fcm, apns);
// an apns device is deliverable only when the server has an APNs relay
// configured (issue #3905).
func ListDeviceRegistrations(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	devices, err := services.ListDeviceRegistrations(db, userID)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to load device registrations").WithError(err))
		return
	}
	c.JSON(http.StatusOK, gin.H{"devices": devices})
}

// CreateDeviceRegistration registers a mobile device push token for the
// current user (called by the native app after the platform push service hands
// out a token). Re-registering the same (user, client, token) updates the
// existing row instead of duplicating it.
func CreateDeviceRegistration(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	input, appErr := middleware.GetValidated[models.DeviceRegistrationInput](c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	var count int64
	if err := db.Model(&models.DeviceRegistration{}).Where("user_id = ?", userID).Count(&count).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to count device registrations").WithError(err))
		return
	}
	if count >= MaxDeviceRegistrationsPerUser {
		apperrors.AbortWithError(c, apperrors.ErrConflict(fmt.Sprintf("maximum of %d device registrations per user reached", MaxDeviceRegistrationsPerUser)).WithReason(apperrors.ReasonNotificationDeviceRegistrationLimit, map[string]any{"max": MaxDeviceRegistrationsPerUser}))
		return
	}

	device, err := services.CreateDeviceRegistration(db, userID, *input)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to register device").WithError(err))
		return
	}
	c.JSON(http.StatusCreated, device)
}

// DeleteDeviceRegistration removes one of the current user's mobile push
// devices.
func DeleteDeviceRegistration(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	id, err := strconv.ParseUint(c.Param("id"), 10, strconv.IntSize)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("id", "must be a positive integer").WithReason(apperrors.ReasonIntegrationIdInvalid, nil))
		return
	}

	if err := services.DeleteDeviceRegistration(db, userID, uint(id)); err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Device registration"))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to delete device registration").WithError(err))
		}
		return
	}
	c.JSON(http.StatusOK, gin.H{"message": "Device registration deleted"})
}
