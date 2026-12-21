package controllers

import (
	"errors"
	"net/http"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/logger"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// Per-user notification delivery health (issue #3157). The operator-facing
// instance view lives in notification_health_controller.go; these routes are
// the caller's own channels and devices, scoped by the authenticated user, and
// carry counters and reason classes only -- never a token, endpoint or body.

// GetUserNotificationHealth returns the caller's per-channel health.
func GetUserNotificationHealth(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}
	user, ok := loadNotificationUser(c, db, userID)
	if !ok {
		return
	}
	health, err := services.GetUserNotificationHealth(db, currentConfig(c), user)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to load notification health").WithError(err))
		return
	}
	c.JSON(http.StatusOK, health)
}

// ReenableNotificationChannelRequest names the channel (and, for push, the
// device) to re-enable.
type ReenableNotificationChannelRequest struct {
	Channel    string `json:"channel" validate:"required,oneof=email ntfy gotify push"`
	TargetKind string `json:"target_kind" validate:"omitempty,oneof=web fcm apns"`
	TargetID   uint   `json:"target_id"`
}

// ReenableNotificationChannel clears a channel's (or push device's) failure
// state and sends a test through it. A failed test is a 200 with ok:false --
// the state is cleared either way and the response carries the fresh health --
// mirroring the Settings test button.
func ReenableNotificationChannel(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}
	var input ReenableNotificationChannelRequest
	if err := c.ShouldBindJSON(&input); err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("request body", err.Error()).WithReason(apperrors.ReasonIntegrationRequestBodyInvalid, map[string]any{"reason": err.Error()}))
		return
	}
	if verrs := middleware.ValidateStruct(&input); len(verrs) > 0 {
		apperrors.AbortWithError(c, apperrors.ErrValidationFields(verrs).WithReason(apperrors.ReasonIntegrationRequestInvalid, nil))
		return
	}
	if (input.TargetKind == "") != (input.TargetID == 0) || (input.TargetKind != "" && input.Channel != string(models.ChannelPush)) {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("target", "target_kind and target_id must be given together, for push only").WithReason(apperrors.ReasonIntegrationRequestInvalid, nil))
		return
	}

	user, ok := loadNotificationUser(c, db, userID)
	if !ok {
		return
	}
	cfg := currentConfig(c)
	testErr, err := services.ReenableNotificationChannel(c.Request.Context(), db, cfg, user,
		models.NotificationChannel(input.Channel), services.ChannelTarget{Kind: input.TargetKind, ID: input.TargetID})
	switch {
	case errors.Is(err, services.ErrChannelTargetNotFound):
		if input.TargetKind == services.TargetKindFCM || input.TargetKind == services.TargetKindAPNS {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Device registration"))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Push subscription"))
		}
		return
	case err != nil:
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to re-enable notification channel").WithError(err))
		return
	}

	health, err := services.GetUserNotificationHealth(db, cfg, user)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to load notification health").WithError(err))
		return
	}
	resp := gin.H{"ok": testErr == nil, "health": health}
	if testErr != nil {
		logger.FromContext(c).Warn().Err(testErr).Str("channel", input.Channel).Msg("Re-enable test notification failed")
		reason, params := services.NotificationTestFailureReason(testErr)
		resp["reason"] = reason
		resp["reason_params"] = params
	}
	c.JSON(http.StatusOK, resp)
}
