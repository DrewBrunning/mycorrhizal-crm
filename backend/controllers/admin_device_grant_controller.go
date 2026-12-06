package controllers

import (
	"errors"
	"fmt"
	"net/http"
	"strconv"

	"mycorrhizal/internal/clock"
	"mycorrhizal/models"
	"mycorrhizal/services"

	apperrors "mycorrhizal/errors"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// adminTargetUser resolves the :id path parameter and loads the target account.
// Admin routes are already gated by AdminMiddleware; this helper only enforces
// that the target exists, so a typo is a 404 rather than an empty list.
func adminTargetUser(c *gin.Context) (uint, bool) {
	db := c.MustGet("db").(*gorm.DB)
	id, err := strconv.ParseUint(c.Param("id"), 10, 32)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("id", "Invalid user ID").WithReason(apperrors.ReasonAdminUserIDInvalid, nil))
		return 0, false
	}

	var user models.User
	if err := db.First(&user, uint(id)).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("User"))
			return 0, false
		}
		apperrors.AbortWithError(c, apperrors.ErrDatabase("get user").WithError(err))
		return 0, false
	}
	return uint(id), true
}

// AdminListUserDeviceGrants lets an administrator see a target user's standing
// biometric-login device grants (issue #3301), so a lost or stolen device can
// be identified before it is revoked. The token is never returned.
func AdminListUserDeviceGrants(c *gin.Context) {
	targetID, ok := adminTargetUser(c)
	if !ok {
		return
	}

	db := c.MustGet("db").(*gorm.DB)
	var grants []models.DeviceGrant
	if err := db.Where("user_id = ? AND revoked_at IS NULL", targetID).
		Order("created_at DESC").
		Find(&grants).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query"))
		return
	}

	response := make([]models.DeviceGrantResponse, len(grants))
	for i, grant := range grants {
		response[i] = deviceGrantToResponse(grant)
	}
	c.JSON(http.StatusOK, gin.H{"device_grants": response})
}

// AdminRevokeUserDeviceGrant ends one of a target user's standing grants. The
// grant is looked up by both id and user_id, so an admin cannot revoke a grant
// that belongs to a different account through the wrong target path.
func AdminRevokeUserDeviceGrant(c *gin.Context) {
	actorID, ok := currentUserID(c)
	if !ok {
		return
	}
	targetID, ok := adminTargetUser(c)
	if !ok {
		return
	}

	grantID, err := strconv.ParseUint(c.Param("grant_id"), 10, 64)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("grant_id", "must be a positive integer").WithReason(apperrors.ReasonIntegrationIdInvalid, nil))
		return
	}

	db := c.MustGet("db").(*gorm.DB)
	var grant models.DeviceGrant
	if err := db.Where("id = ? AND user_id = ?", grantID, targetID).First(&grant).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Device grant"))
			return
		}
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query").WithError(err))
		return
	}

	if err := db.Model(&grant).Update("revoked_at", clock.FromContext(c).Now()).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("update"))
		return
	}

	models.RecordAuditEvent(db, models.AuditEntityAuth, fmt.Sprintf("device_grant:%d", grant.ID), models.AuditOpRevoke, actorID)
	c.JSON(http.StatusOK, gin.H{"message": "Device grant revoked successfully"})
}

// AdminRevokeAllUserDeviceGrants is the operator-side lost/stolen-device
// response: end every standing grant for the target account in one call.
func AdminRevokeAllUserDeviceGrants(c *gin.Context) {
	actorID, ok := currentUserID(c)
	if !ok {
		return
	}
	targetID, ok := adminTargetUser(c)
	if !ok {
		return
	}

	db := c.MustGet("db").(*gorm.DB)
	var ids []uint
	if err := db.Model(&models.DeviceGrant{}).
		Where("user_id = ? AND revoked_at IS NULL", targetID).
		Pluck("id", &ids).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query"))
		return
	}

	revoked, err := services.RevokeAllDeviceGrants(db, targetID)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("update"))
		return
	}

	for _, id := range ids {
		models.RecordAuditEvent(db, models.AuditEntityAuth, fmt.Sprintf("device_grant:%d", id), models.AuditOpRevoke, actorID)
	}

	c.JSON(http.StatusOK, gin.H{"revoked": revoked})
}
