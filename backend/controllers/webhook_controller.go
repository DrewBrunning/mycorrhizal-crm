package controllers

import (
	"crypto/rand"
	"encoding/base64"
	"errors"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"
	"net/http"
	"strconv"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// webhookIncludeSensitiveDeprecationSunset is the earliest permitted removal of
// the full-fidelity webhook default (docs/deprecations.md, id
// webhook-payload-full-fidelity; issues #2888 and #2071). v2.0.0 flips the
// default for a webhook whose include_sensitive is unset (NULL).
const webhookIncludeSensitiveDeprecationSunset = "Thu, 25 Feb 2027 00:00:00 GMT"

// signalWebhookDefaultDeprecation announces the deprecated full-fidelity
// default when a returned webhook still relies on it (IncludeSensitive nil).
// An explicit true or false is a recorded choice and stays silent.
func signalWebhookDefaultDeprecation(c *gin.Context, webhooks ...models.Webhook) {
	for _, wh := range webhooks {
		if wh.IncludeSensitive == nil {
			middleware.WriteDeprecationHeaders(c, "true", webhookIncludeSensitiveDeprecationSunset, "")
			return
		}
	}
}

func ListWebhooks(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var webhooks []models.Webhook
	if err := db.Where("user_id = ?", userID).Order("created_at DESC").Find(&webhooks).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query"))
		return
	}

	ids := make([]uint, len(webhooks))
	for i, wh := range webhooks {
		ids[i] = wh.ID
	}
	health, err := latestDeliveryHealth(db, ids)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query"))
		return
	}

	signalWebhookDefaultDeprecation(c, webhooks...)

	c.JSON(http.StatusOK, gin.H{"webhooks": toWebhookResponses(webhooks, health)})
}

// latestDeliveryHealth returns the most recent delivery attempt per webhook, as
// the always-visible INT-04 (#467) rollup surfaced next to the webhook itself.
func latestDeliveryHealth(db *gorm.DB, webhookIDs []uint) (map[uint]models.WebhookDeliveryHealth, error) {
	out := map[uint]models.WebhookDeliveryHealth{}
	if len(webhookIDs) == 0 {
		return out, nil
	}
	var newest []struct {
		WebhookID uint
		MaxID     uint
	}
	if err := db.Model(&models.WebhookDelivery{}).
		Select("webhook_id, MAX(id) AS max_id").
		Where("webhook_id IN ? AND deleted_at IS NULL", webhookIDs).
		Group("webhook_id").
		Scan(&newest).Error; err != nil {
		return nil, err
	}
	ids := make([]uint, 0, len(newest))
	for _, row := range newest {
		ids = append(ids, row.MaxID)
	}
	if len(ids) == 0 {
		return out, nil
	}

	var rows []models.WebhookDelivery
	if err := db.Where("id IN ?", ids).Find(&rows).Error; err != nil {
		return nil, err
	}
	for _, d := range rows {
		created := d.CreatedAt
		out[d.WebhookID] = models.WebhookDeliveryHealth{
			LastDeliveryAt:    &created,
			LastStatusCode:    d.StatusCode,
			LastError:         d.Error,
			FailedPermanently: d.FailedPermanently,
			TerminalReason:    d.TerminalReason,
			Retrying:          d.NextRetryAt != nil,
		}
	}
	return out, nil
}

const maxWebhooksPerUser = 20

func CreateWebhook(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var count int64
	if err := db.Model(&models.Webhook{}).Where("user_id = ? AND deleted_at IS NULL", userID).Count(&count).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("count"))
		return
	}
	if count >= maxWebhooksPerUser {
		apperrors.AbortWithError(c, apperrors.ErrConflict("maximum of 20 webhooks per user reached").WithReason(apperrors.ReasonIntegrationWebhookLimit, nil))
		return
	}

	input, appErr := middleware.GetValidated[models.WebhookInput](c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	secret, err := generateSecret()
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInternal("secret generation failed"))
		return
	}

	wh := models.Webhook{
		UserID:           userID,
		Name:             input.Name,
		URL:              input.URL,
		Events:           input.Events,
		Secret:           secret,
		IsActive:         input.IsActive,
		IncludeSensitive: input.IncludeSensitive,
	}
	if err := db.Create(&wh).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("insert"))
		return
	}

	signalWebhookDefaultDeprecation(c, wh)

	c.JSON(http.StatusCreated, models.WebhookCreateResponse{
		ID:               wh.ID,
		Name:             wh.Name,
		URL:              wh.URL,
		Events:           wh.Events,
		IsActive:         wh.IsActive,
		CreatedAt:        wh.CreatedAt,
		IncludeSensitive: wh.IncludeSensitive,
		Secret:           secret,
	})
}

func GetWebhook(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	wh, found := findWebhook(c, db, userID)
	if !found {
		return
	}

	health, err := latestDeliveryHealth(db, []uint{wh.ID})
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query"))
		return
	}

	signalWebhookDefaultDeprecation(c, wh)

	c.JSON(http.StatusOK, toWebhookResponses([]models.Webhook{wh}, health)[0])
}

func UpdateWebhook(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	wh, found := findWebhook(c, db, userID)
	if !found {
		return
	}

	input, appErr := middleware.GetValidated[models.WebhookInput](c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	wh.Name = input.Name
	wh.URL = input.URL
	wh.Events = input.Events
	wh.IsActive = input.IsActive
	// PUT is a full replace: omitting include_sensitive resets the webhook to
	// the server default (NULL), exactly like the other form fields.
	wh.IncludeSensitive = input.IncludeSensitive

	// Read health before writing so a failed health query cannot leave the
	// update committed while the response reports a 500 (issue #4102).
	health, err := latestDeliveryHealth(db, []uint{wh.ID})
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query"))
		return
	}

	if err := db.Save(&wh).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("update"))
		return
	}

	signalWebhookDefaultDeprecation(c, wh)

	c.JSON(http.StatusOK, toWebhookResponses([]models.Webhook{wh}, health)[0])
}

func DeleteWebhook(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	wh, found := findWebhook(c, db, userID)
	if !found {
		return
	}

	if err := db.Delete(&wh).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("delete"))
		return
	}

	c.JSON(http.StatusOK, gin.H{"message": "Webhook deleted"})
}

func TestWebhook(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	wh, found := findWebhook(c, db, userID)
	if !found {
		return
	}

	delivery := services.TestWebhookDelivery(db, currentConfig(c), wh)
	c.JSON(http.StatusOK, gin.H{"delivery": toDeliveryResponse(delivery)})
}

func GetWebhookDeliveries(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	wh, found := findWebhook(c, db, userID)
	if !found {
		return
	}

	var deliveries []models.WebhookDelivery
	if err := db.Where("webhook_id = ?", wh.ID).Order("created_at DESC").Limit(50).Find(&deliveries).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query"))
		return
	}

	c.JSON(http.StatusOK, gin.H{"deliveries": toDeliveryResponses(deliveries)})
}

func findWebhook(c *gin.Context, db *gorm.DB, userID uint) (models.Webhook, bool) {
	idParam := c.Param("id")
	id, err := strconv.ParseUint(idParam, 10, 64)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("id", "must be a positive integer").WithReason(apperrors.ReasonIntegrationIdInvalid, nil))
		return models.Webhook{}, false
	}

	var wh models.Webhook
	if err := db.Where("id = ? AND user_id = ?", id, userID).First(&wh).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Webhook"))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("query"))
		}
		return models.Webhook{}, false
	}
	return wh, true
}

func generateSecret() (string, error) {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		return "", err
	}
	return base64.RawURLEncoding.EncodeToString(b), nil
}

func toWebhookResponse(wh models.Webhook) models.WebhookResponse {
	return models.WebhookResponse{
		ID:               wh.ID,
		Name:             wh.Name,
		URL:              wh.URL,
		Events:           wh.Events,
		IsActive:         wh.IsActive,
		CreatedAt:        wh.CreatedAt,
		IncludeSensitive: wh.IncludeSensitive,
	}
}

func toWebhookResponses(whs []models.Webhook, health map[uint]models.WebhookDeliveryHealth) []models.WebhookResponse {
	out := make([]models.WebhookResponse, len(whs))
	for i, wh := range whs {
		out[i] = toWebhookResponse(wh)
		out[i].DeliveryHealth = health[wh.ID]
	}
	return out
}

func toDeliveryResponse(d models.WebhookDelivery) models.WebhookDeliveryResponse {
	return models.WebhookDeliveryResponse{
		ID:                d.ID,
		WebhookID:         d.WebhookID,
		EventType:         d.EventType,
		StatusCode:        d.StatusCode,
		Error:             d.Error,
		Attempts:          d.Attempts,
		NextRetryAt:       d.NextRetryAt,
		CreatedAt:         d.CreatedAt,
		FailedPermanently: d.FailedPermanently,
		TerminalReason:    d.TerminalReason,
	}
}

func toDeliveryResponses(ds []models.WebhookDelivery) []models.WebhookDeliveryResponse {
	out := make([]models.WebhookDeliveryResponse, len(ds))
	for i, d := range ds {
		out[i] = toDeliveryResponse(d)
	}
	return out
}
