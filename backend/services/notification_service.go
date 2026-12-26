package services

import (
	"bytes"
	"context"
	"crypto/rsa"
	"crypto/x509"
	"encoding/json"
	"encoding/pem"
	"errors"
	"fmt"
	"io"
	"mycorrhizal/config"
	"mycorrhizal/i18n"
	"mycorrhizal/internal/faults"
	"mycorrhizal/logger"
	"mycorrhizal/models"
	"net/http"
	"net/url"
	"os"
	"strconv"
	"strings"
	"time"

	"github.com/SherClockHolmes/webpush-go"
	"github.com/golang-jwt/jwt/v4"
	"gorm.io/gorm"
)

// ErrNotificationPrivateAddress is the sentinel surfaced when a user-supplied
// ntfy/Gotify URL resolves to a private/loopback address while
// WEBHOOK_BLOCK_PRIVATE_URLS is on. It ends up in the stored delivery record's
// Error field, exactly like the webhook dialer sentinels — and the Settings UI
// documents the flag next to the URL field so a private-address URL fails with
// an explanation, not a silent no-op.
var ErrNotificationPrivateAddress = errors.New("notification URL resolves to a private or loopback address")

// ErrInvalidNotificationURL is returned when a user-supplied ntfy/Gotify URL is
// not a well-formed http(s) URL — caught at save time, like
// NormalizeImmichBaseURL, rather than the first time the channel is used.
var ErrInvalidNotificationURL = errors.New("notification URL must be a valid http(s) URL")

// normalizeNotificationURL trims and validates a user-supplied ntfy/Gotify base
// URL. Empty is allowed (a user may use only one push-style channel); non-empty
// must parse as an explicit http/https URL with a host. Mirrors the
// NormalizeImmichBaseURL precedent: reject malformed input rather than guessing
// what the user meant (there is no way to tell whether a schemeless input means
// http or https).
func normalizeNotificationURL(raw string) (string, error) {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" {
		return "", nil
	}
	parsed, err := url.Parse(trimmed)
	if err != nil || (parsed.Scheme != "http" && parsed.Scheme != "https") || parsed.Host == "" {
		return "", ErrInvalidNotificationURL
	}
	return strings.TrimRight(parsed.String(), "/"), nil
}

// NotificationSender is one notification channel's delivery implementation
// (email, ntfy, gotify, push). Register an implementation in
// notificationSenders and SendReminders dispatches it automatically — adding a
// channel is a new implementation, never a new branch inside the dispatcher.
type NotificationSender interface {
	// Channel identifies the channel this sender delivers on.
	Channel() models.NotificationChannel

	// Enabled reports whether the channel can currently deliver for the user:
	// the channel's per-user toggle plus a usable per-channel config. When
	// false, SendReminders skips the channel entirely and the reminders are
	// preserved (not marked sent) so they are picked up once it is configured.
	Enabled(db *gorm.DB, cfg config.Config, user models.User) bool

	// Send delivers each of the given reminders to the user and records one
	// NotificationDelivery row per reminder (status 'sent'|'failed'). A failure
	// for one reminder must never prevent the others from being delivered, and
	// must never mark any reminder as sent. Returns nil when every reminder was
	// handled (sent or recorded failed).
	Send(ctx context.Context, db *gorm.DB, cfg config.Config, user models.User, reminders []models.Reminder) error
}

// notificationSenders is the channel registry, in dispatch order.
var notificationSenders = []NotificationSender{
	emailNotificationSender{},
	ntfyNotificationSender{},
	gotifyNotificationSender{},
	pushNotificationSender{},
}

// recordNotificationDelivery writes one delivery row for a reminder/channel
// attempt. sent=false stores status 'failed' plus the error message; the
// reminder stays "due" for that channel (no 'sent' row), so the next run
// retries it.
//
// It also emits the operational notification_sent / notification_failed event
// (issue #424) and a standardized log line (issue #425). `detail` carries the
// channel name only — never a recipient address, ntfy topic, or push endpoint
// (#424 non-goal).
func recordNotificationDelivery(ctx context.Context, db *gorm.DB, reminderID uint, channel models.NotificationChannel, sent bool, errMsg string) {
	var (
		sentAt *time.Time
		status = "failed"
		errPtr *string
	)
	if sent {
		status = "sent"
		now := Now()
		sentAt = &now
	} else if errMsg != "" {
		msg := errMsg
		errPtr = &msg
	}

	d := models.NotificationDelivery{
		ReminderID: reminderID,
		Channel:    string(channel),
		Status:     status,
		SentAt:     sentAt,
		Error:      errPtr,
	}
	if err := db.Create(&d).Error; err != nil {
		logger.Ctx(ctx).Error().Err(err).Uint("reminder_id", reminderID).Str("channel", string(channel)).Msg("Failed to record notification delivery")
	}

	if sent {
		logger.Ctx(ctx).Info().
			Str(logger.FieldEvent, models.SysEventNotificationSent).
			Str(logger.FieldComponent, logger.ComponentNotify).
			Str(logger.FieldResult, logger.ResultSuccess).
			Str("channel", string(channel)).
			Msg("notification sent")
		models.RecordSystemEvent(ctx, db, models.SystemEvent{
			EventType: models.SysEventNotificationSent, Component: logger.ComponentNotify,
			Operation: string(channel), Result: models.SysResult(logger.ResultSuccess),
			Detail: "channel=" + string(channel),
		})
	} else {
		logger.Ctx(ctx).Warn().
			Str(logger.FieldEvent, models.SysEventNotificationFailed).
			Str(logger.FieldComponent, logger.ComponentNotify).
			Str(logger.FieldResult, logger.ResultFailure).
			Str("channel", string(channel)).
			Str(logger.FieldError, logger.SanitizeLogField(errMsg)).
			Msg("notification failed")
		models.RecordSystemEvent(ctx, db, models.SystemEvent{
			EventType: models.SysEventNotificationFailed, Component: logger.ComponentNotify,
			Operation: string(channel), Result: models.SysResult(logger.ResultFailure),
			Error: errMsg, Detail: "channel=" + string(channel),
		})
	}
}

// DeleteNotificationDeliveries hard-deletes every delivery row for the given
// reminders. Called by the controllers' manual cascade wherever reminders are
// deleted (soft deletes leave the reminder row in place, so the delivery rows
// would otherwise dangle), and when a recurring reminder is rescheduled to its
// next occurrence (the old occurrence's deliveries must not block the new one).
func DeleteNotificationDeliveries(db *gorm.DB, reminderIDs []uint) error {
	if len(reminderIDs) == 0 {
		return nil
	}
	return db.Where("reminder_id IN ?", reminderIDs).Delete(&models.NotificationDelivery{}).Error
}

// ---------------------------------------------------------------------------
// Email
// ---------------------------------------------------------------------------

type emailNotificationSender struct{}

func (emailNotificationSender) Channel() models.NotificationChannel { return models.ChannelEmail }

func (emailNotificationSender) Enabled(db *gorm.DB, cfg config.Config, user models.User) bool {
	// Email is configured server-side (Resend/SMTP env vars) and gated
	// per-reminder by Reminder.ByMail; the per-user email address is required.
	return cfg.EmailEnabled() && user.Email != "" &&
		!isChannelDisabled(db, cfg, user.ID, models.ChannelEmail, ChannelTarget{})
}

// Send delivers the daily email digest for the user's eligible reminders
// (birthdays are included by sendReminderEmail). On success each eligible
// reminder gets a 'sent' delivery row AND its legacy email_sent mirror flipped
// (pre-N9 consumers still read it); on failure each gets a 'failed' row and
// email_sent stays untouched so the next run retries.
func (emailNotificationSender) Send(ctx context.Context, db *gorm.DB, cfg config.Config, user models.User, reminders []models.Reminder) error {
	eligible := make([]models.Reminder, 0, len(reminders))
	for _, r := range reminders {
		if r.ByMail != nil && *r.ByMail {
			eligible = append(eligible, r)
		}
	}

	if err := sendReminderEmailFn(ctx, user, eligible, cfg, db); err != nil {
		for _, r := range eligible {
			recordNotificationDelivery(ctx, db, r.ID, models.ChannelEmail, false, err.Error())
		}
		recordChannelOutcome(ctx, db, cfg, user, models.ChannelEmail, ChannelTarget{}, err)
		return err
	}
	if len(eligible) > 0 {
		// A digest that carried nothing (no eligible reminder) proves nothing
		// about delivery, so it neither resets nor counts.
		recordChannelOutcome(ctx, db, cfg, user, models.ChannelEmail, ChannelTarget{}, nil)
	}

	for _, r := range eligible {
		now := Now()
		r.EmailSent = true
		r.LastSent = &now
		if err := db.Save(&r).Error; err != nil {
			logger.Error().Err(err).Uint("reminder_id", r.ID).Msg("Failed to update reminder after sending email")
		}
		recordNotificationDelivery(ctx, db, r.ID, models.ChannelEmail, true, "")
	}
	return nil
}

// ---------------------------------------------------------------------------
// ntfy
// ---------------------------------------------------------------------------

type ntfyNotificationSender struct{}

func (ntfyNotificationSender) Channel() models.NotificationChannel { return models.ChannelNtfy }

func (ntfyNotificationSender) Enabled(db *gorm.DB, cfg config.Config, user models.User) bool {
	if !user.NotifyNtfy {
		return false
	}
	nc, err := GetNotificationConfigForUser(db, user.ID)
	if err != nil {
		logger.Warn().Err(err).Uint("user_id", user.ID).Msg("Failed to load notification config for ntfy enablement")
		return false
	}
	return nc != nil && nc.NtfyURL != "" && nc.NtfyTopic != "" &&
		!isChannelDisabled(db, cfg, user.ID, models.ChannelNtfy, ChannelTarget{})
}

// sendNtfyMessage publishes a single ntfy message to the user's configured
// topic using ntfy's JSON publishing API: a POST to the server's base URL with
// {"topic","title","message"} (https://docs.ntfy.sh/publish/#publish-as-json).
//
// It must NOT POST a JSON body to /{topic}: there ntfy treats the entire body
// as the plain-text message, so the real server showed users a notification
// whose text was the raw JSON object and which had no title. The fake ntfy the
// unit tests used accepted either shape, so this shipped until the real-server
// contract test (issue #1490, integrations/realserver) read the message back
// from an actual ntfy.
func sendNtfyMessage(ctx context.Context, cfg config.Config, nc *models.NotificationConfig, title, message string) error {
	target := strings.TrimRight(nc.NtfyURL, "/") + "/"
	payload, err := json.Marshal(map[string]string{"topic": nc.NtfyTopic, "title": title, "message": message})
	if err != nil {
		return err
	}
	// An access token (issue #2339) authenticates against a self-hosted ntfy
	// that denies anonymous publish: https://docs.ntfy.sh/publish/#access-tokens
	headerKey, headerValue := "", ""
	if nc.HasNtfyToken() {
		token, err := DecryptCredential(cfg.JWTSecretKey, nc.NtfyTokenEncrypted)
		if err != nil {
			return fmt.Errorf("failed to decrypt ntfy token: %w", err)
		}
		headerKey, headerValue = "Authorization", "Bearer "+token
	}
	return postNotificationJSON(ctx, cfg, target, payload, headerKey, headerValue)
}

func (ntfyNotificationSender) Send(ctx context.Context, db *gorm.DB, cfg config.Config, user models.User, reminders []models.Reminder) error {
	nc, err := GetNotificationConfigForUser(db, user.ID)
	if err != nil {
		return fmt.Errorf("failed to load notification config: %w", err)
	}
	if nc == nil || nc.NtfyURL == "" || nc.NtfyTopic == "" {
		return fmt.Errorf("ntfy is not configured")
	}

	lang := notificationLanguage(user)
	contactMap := loadReminderContactNames(db, user.ID, reminders)
	title := i18n.T(lang, "notifications.reminderTitle")

	var sendErr error
	for _, r := range reminders {
		body := notificationShortBody(r, contactMap)
		if err := sendNtfyMessage(ctx, cfg, nc, title, body); err != nil {
			recordNotificationDelivery(ctx, db, r.ID, models.ChannelNtfy, false, err.Error())
			if sendErr == nil {
				sendErr = err
			}
			continue
		}
		recordNotificationDelivery(ctx, db, r.ID, models.ChannelNtfy, true, "")
	}
	if len(reminders) > 0 {
		recordChannelOutcome(ctx, db, cfg, user, models.ChannelNtfy, ChannelTarget{}, sendErr)
	}
	return sendErr
}

// ---------------------------------------------------------------------------
// Gotify
// ---------------------------------------------------------------------------

type gotifyNotificationSender struct{}

func (gotifyNotificationSender) Channel() models.NotificationChannel { return models.ChannelGotify }

func (gotifyNotificationSender) Enabled(db *gorm.DB, cfg config.Config, user models.User) bool {
	if !user.NotifyGotify {
		return false
	}
	nc, err := GetNotificationConfigForUser(db, user.ID)
	if err != nil {
		logger.Warn().Err(err).Uint("user_id", user.ID).Msg("Failed to load notification config for Gotify enablement")
		return false
	}
	return nc != nil && nc.GotifyURL != "" && nc.HasGotifyToken() &&
		!isChannelDisabled(db, cfg, user.ID, models.ChannelGotify, ChannelTarget{})
}

// sendGotifyMessage posts a single message to the user's Gotify instance.
func sendGotifyMessage(ctx context.Context, cfg config.Config, nc *models.NotificationConfig, title, message string) error {
	token, err := DecryptCredential(cfg.JWTSecretKey, nc.GotifyTokenEncrypted)
	if err != nil {
		return fmt.Errorf("failed to decrypt Gotify token: %w", err)
	}
	target := strings.TrimRight(nc.GotifyURL, "/") + "/message"
	payload, err := json.Marshal(map[string]interface{}{
		"title":    title,
		"message":  message,
		"priority": 5,
	})
	if err != nil {
		return err
	}
	return postNotificationJSON(ctx, cfg, target, payload, "X-Gotify-Key", token)
}

func (gotifyNotificationSender) Send(ctx context.Context, db *gorm.DB, cfg config.Config, user models.User, reminders []models.Reminder) error {
	nc, err := GetNotificationConfigForUser(db, user.ID)
	if err != nil {
		return fmt.Errorf("failed to load notification config: %w", err)
	}
	if nc == nil || nc.GotifyURL == "" || !nc.HasGotifyToken() {
		return fmt.Errorf("gotify is not configured")
	}

	lang := notificationLanguage(user)
	contactMap := loadReminderContactNames(db, user.ID, reminders)
	title := i18n.T(lang, "notifications.reminderTitle")

	var sendErr error
	for _, r := range reminders {
		body := notificationShortBody(r, contactMap)
		if err := sendGotifyMessage(ctx, cfg, nc, title, body); err != nil {
			recordNotificationDelivery(ctx, db, r.ID, models.ChannelGotify, false, err.Error())
			if sendErr == nil {
				sendErr = err
			}
			continue
		}
		recordNotificationDelivery(ctx, db, r.ID, models.ChannelGotify, true, "")
	}
	if len(reminders) > 0 {
		recordChannelOutcome(ctx, db, cfg, user, models.ChannelGotify, ChannelTarget{}, sendErr)
	}
	return sendErr
}

// ---------------------------------------------------------------------------
// Web Push
// ---------------------------------------------------------------------------

const (
	serverSettingVAPIDPublicKey  = "vapid_public_key"
	serverSettingVAPIDPrivateKey = "vapid_private_key"
)

// GetVAPIDKeys returns the server-wide Web Push VAPID keypair, generating and
// persisting one on first use. VAPID identifies the application (like the email
// From address), so it is shared by all users — per-user keys would orphan
// every existing subscription when a user re-saved their config.
func GetVAPIDKeys(db *gorm.DB) (publicKey, privateKey string, err error) {
	var public, private models.ServerSetting
	pubErr := db.Where("key = ?", serverSettingVAPIDPublicKey).First(&public).Error
	privErr := db.Where("key = ?", serverSettingVAPIDPrivateKey).First(&private).Error
	if pubErr == nil && privErr == nil {
		return public.Value, private.Value, nil
	}

	privateKey, publicKey, err = webpush.GenerateVAPIDKeys()
	if err != nil {
		return "", "", fmt.Errorf("failed to generate VAPID keys: %w", err)
	}

	if err := db.Transaction(func(tx *gorm.DB) error {
		for _, kv := range []models.ServerSetting{
			{Key: serverSettingVAPIDPublicKey, Value: publicKey},
			{Key: serverSettingVAPIDPrivateKey, Value: privateKey},
		} {
			var existing models.ServerSetting
			if err := tx.Where("key = ?", kv.Key).First(&existing).Error; err == nil {
				existing.Value = kv.Value
				if err := tx.Save(&existing).Error; err != nil {
					return err
				}
			} else if errors.Is(err, gorm.ErrRecordNotFound) {
				if err := tx.Create(&kv).Error; err != nil {
					return err
				}
			} else {
				return err
			}
		}
		return nil
	}); err != nil {
		return "", "", fmt.Errorf("failed to persist VAPID keys: %w", err)
	}

	return publicKey, privateKey, nil
}

type pushNotificationSender struct{}

func (pushNotificationSender) Channel() models.NotificationChannel { return models.ChannelPush }

func (pushNotificationSender) Enabled(db *gorm.DB, cfg config.Config, user models.User) bool {
	if !user.NotifyPush {
		return false
	}
	var webCount int64
	if err := db.Model(&models.PushSubscription{}).Where("user_id = ?", user.ID).Count(&webCount).Error; err != nil {
		logger.Warn().Err(err).Uint("user_id", user.ID).Msg("Failed to count push subscriptions for enablement")
		return false
	}
	if webCount > 0 {
		return true
	}
	// No browser subscriptions: the channel is enabled only if the user has a
	// mobile device whose client has a configured sender on this server: FCM
	// needs a service account, APNs needs an operator-run relay URL.
	var fcmDevices, apnsDevices int64
	if err := db.Model(&models.DeviceRegistration{}).
		Where("user_id = ? AND client = ?", user.ID, string(models.PushClientFCM)).
		Count(&fcmDevices).Error; err != nil {
		logger.Warn().Err(err).Uint("user_id", user.ID).Msg("Failed to count FCM device registrations for enablement")
		return false
	}
	if err := db.Model(&models.DeviceRegistration{}).
		Where("user_id = ? AND client = ?", user.ID, string(models.PushClientAPNS)).
		Count(&apnsDevices).Error; err != nil {
		logger.Warn().Err(err).Uint("user_id", user.ID).Msg("Failed to count APNs device registrations for enablement")
		return false
	}
	if fcmDevices > 0 {
		sa, err := LoadFCMServiceAccount(cfg.FCMServiceAccountFile)
		if err != nil {
			logger.Warn().Err(err).Uint("user_id", user.ID).Msg("FCM service account misconfigured")
		} else if sa != nil {
			return true
		}
	}
	return apnsDevices > 0 && apnsRelayConfigured(cfg)
}

// webPushRecordOverhead is the fixed non-payload overhead webpush-go's
// aes128gcm encoding wraps around the plaintext for every record: 16-byte
// salt + 4-byte record-size header + 1-byte public-key-length + 65-byte
// uncompressed P-256 public key + 1-byte padding delimiter + 16-byte
// AES-GCM auth tag (RFC 8291 §4; webpush-go's SendNotificationWithContext).
// A webpush.Options.RecordSize smaller than len(payload)+webPushRecordOverhead
// makes webpush-go's internal pad() fail with ErrMaxPadExceeded.
const webPushRecordOverhead = 103

// pushRecordSize sizes webpush.Options.RecordSize to the payload actually
// being sent instead of relying on webpush-go's default (MaxRecordSize,
// 4096), which pads every message — including a two-word test notification
// — out to a request body of exactly RecordSize bytes regardless of content
// (the framing is self-balancing: header 86 + ciphertext RecordSize-86), and
// gets rejected with 413 by push services enforcing a smaller per-message
// limit (T51). Capped at webpush.MaxRecordSize, the largest size push
// services are generally known to accept; a payload too large to fit even
// then still fails, just with webpush-go's own "payload has exceeded the
// maximum length" error instead of a 413 from the service — the same
// threshold (payload > 3993 bytes) the library's own default already had.
func pushRecordSize(payloadLen int) uint32 {
	size := payloadLen + webPushRecordOverhead
	if size > int(webpush.MaxRecordSize) {
		return webpush.MaxRecordSize
	}
	return uint32(size) // #nosec G115 -- size is clamped to webpush.MaxRecordSize above, so it cannot overflow
}

// pushPayload builds the Web Push JSON payload: {"title","body","path"?}.
// path is the in-app route the service worker's notificationclick opens
// (ADR 0029 §2, issue #1270); it is omitted when empty.
func pushPayload(title, message, path string) map[string]string {
	p := map[string]string{"title": title, "body": message}
	if path != "" {
		p["path"] = path
	}
	return p
}

// reminderWebPath is the web click target for a reminder push: the linked
// contact's page, or "" (the client falls back to "/") when unlinked.
func reminderWebPath(r models.Reminder) string {
	if r.ContactID == nil {
		return ""
	}
	return contactWebPath(*r.ContactID)
}

// sendPushMessage delivers one Web Push message to a subscription. Returns
// stale=true when the push service no longer knows the subscription
// (404/410) — the caller should drop it. Reuses clientFor so the webhook SSRF
// policy governs the push endpoint too, on a no-redirect copy (issue #4079).
func sendPushMessage(db *gorm.DB, cfg config.Config, user models.User, sub models.PushSubscription, vapidPublic, vapidPrivate, title, message, path string) (stale bool, err error) {
	// Issue #434 failure-injection seam for the Web Push path (webpush-go does
	// not route through postNotificationJSON). An armed fault surfaces as a
	// non-stale send failure — a failed NotificationDelivery row, subscription
	// kept, reminder retried next run.
	if ferr := faults.Hook(faultNotificationDelivery); ferr != nil {
		return false, ferr
	}

	payload, err := json.Marshal(pushPayload(title, message, path))
	if err != nil {
		return false, err
	}

	resp, err := webpush.SendNotification(payload, &webpush.Subscription{
		Endpoint: sub.Endpoint,
		Keys:     webpush.Keys{Auth: sub.Auth, P256dh: sub.P256dh},
	}, &webpush.Options{
		Subscriber:      "mailto:" + user.Email,
		VAPIDPublicKey:  vapidPublic,
		VAPIDPrivateKey: vapidPrivate,
		TTL:             86400,
		RecordSize:      pushRecordSize(len(payload)),
		HTTPClient:      notificationClient(cfg),
	})
	if err != nil {
		if resp != nil {
			resp.Body.Close()
		}
		return false, err
	}
	defer func() {
		io.Copy(io.Discard, resp.Body) //nolint:errcheck
		resp.Body.Close()
	}()

	if resp.StatusCode == http.StatusNotFound || resp.StatusCode == http.StatusGone {
		return true, nil
	}
	if resp.StatusCode >= 200 && resp.StatusCode < 300 {
		return false, nil
	}
	return false, fmt.Errorf("unexpected status %d from push service", resp.StatusCode)
}

func (pushNotificationSender) Send(ctx context.Context, db *gorm.DB, cfg config.Config, user models.User, reminders []models.Reminder) error {
	var subs []models.PushSubscription
	if err := db.Where("user_id = ?", user.ID).Find(&subs).Error; err != nil {
		return fmt.Errorf("failed to load push subscriptions: %w", err)
	}
	var devices []models.DeviceRegistration
	if err := db.Where("user_id = ?", user.ID).Find(&devices).Error; err != nil {
		return fmt.Errorf("failed to load device registrations: %w", err)
	}
	if len(subs) == 0 && len(devices) == 0 {
		return fmt.Errorf("no push devices registered")
	}

	vapidPublic, vapidPrivate, err := GetVAPIDKeys(db)
	if err != nil {
		return fmt.Errorf("failed to load VAPID keys: %w", err)
	}

	// FCM service account is loaded once per run; nil when the server isn't
	// configured for mobile push delivery (M2). An fcm device is only
	// deliverable when it's non-nil; otherwise the device is skipped and the
	// reminder stays due for push (so enabling FCM later picks it up).
	var fcmAccount *fcmServiceAccount
	if cfg.FCMServiceAccountFile != "" {
		fcmAccount, err = LoadFCMServiceAccount(cfg.FCMServiceAccountFile)
		if err != nil {
			logger.Warn().Err(err).Msg("FCM service account misconfigured; mobile push delivery skipped")
		}
	}

	lang := notificationLanguage(user)
	contactMap := loadReminderContactNames(db, user.ID, reminders)
	title := i18n.T(lang, "notifications.reminderTitle")

	var sendErr error
	for _, sub := range subs {
		target := ChannelTarget{Kind: TargetKindWeb, ID: sub.ID}
		if isChannelDisabled(db, cfg, user.ID, models.ChannelPush, target) {
			continue
		}
		var deviceErr error
		var attempted, removed bool
		for _, r := range reminders {
			body := notificationShortBody(r, contactMap)
			stale, err := sendPushMessage(db, cfg, user, sub, vapidPublic, vapidPrivate, title, body, reminderWebPath(r))
			if err != nil {
				recordNotificationDelivery(ctx, db, r.ID, models.ChannelPush, false, err.Error())
				if sendErr == nil {
					sendErr = err
				}
				if deviceErr == nil {
					deviceErr = err
				}
				attempted = true
				continue
			}
			if stale {
				if delErr := db.Delete(&sub).Error; delErr != nil {
					logger.Warn().Err(delErr).Uint("subscription_id", sub.ID).Msg("Failed to delete stale push subscription")
				} else {
					deleteChannelState(db, user.ID, target)
					removed = true
					logger.Info().Uint("subscription_id", sub.ID).Msg("Removed stale push subscription (404/410 from push service)")
				}
				continue
			}
			attempted = true
			recordNotificationDelivery(ctx, db, r.ID, models.ChannelPush, true, "")
		}
		if attempted && !removed {
			recordChannelOutcome(ctx, db, cfg, user, models.ChannelPush, target, deviceErr)
		}
	}

	for _, device := range devices {
		var target ChannelTarget
		var send func(r models.Reminder) (bool, error)
		devToken := device.Token
		switch models.PushClient(device.Client) {
		case models.PushClientAPNS:
			// Accepted and stored at registration (issue #3843); delivered only
			// through an operator-configured APNs relay (issue #3905). When no
			// relay is configured, skip without marking anything sent so the
			// reminder stays due once a relay is added.
			if !apnsRelayConfigured(cfg) {
				logger.Debug().Uint("device_id", device.ID).Msg("APNS relay is not configured; skipping mobile push device")
				continue
			}
			target = ChannelTarget{Kind: TargetKindAPNS, ID: device.ID}
			send = func(r models.Reminder) (bool, error) {
				return sendAPNSMessage(ctx, cfg, devToken, title, notificationShortBody(r, contactMap), fcmReminderData(r))
			}
		case models.PushClientFCM:
			if fcmAccount == nil {
				continue
			}
			target = ChannelTarget{Kind: TargetKindFCM, ID: device.ID}
			send = func(r models.Reminder) (bool, error) {
				return sendFCMMessage(ctx, cfg, fcmAccount, devToken, title, notificationShortBody(r, contactMap), fcmReminderData(r))
			}
		default:
			continue
		}
		if isChannelDisabled(db, cfg, user.ID, models.ChannelPush, target) {
			continue
		}
		var deviceErr error
		var attempted, removed bool
		for _, r := range reminders {
			stale, err := send(r)
			if err != nil {
				recordNotificationDelivery(ctx, db, r.ID, models.ChannelPush, false, err.Error())
				if sendErr == nil {
					sendErr = err
				}
				if deviceErr == nil {
					deviceErr = err
				}
				attempted = true
				continue
			}
			if stale {
				if delErr := db.Delete(&device).Error; delErr != nil {
					logger.Warn().Err(delErr).Uint("device_id", device.ID).Msg("Failed to delete stale mobile push device registration")
				} else {
					deleteChannelState(db, user.ID, target)
					removed = true
					logger.Info().Uint("device_id", device.ID).Str("client", device.Client).Msg("Removed stale mobile push device registration (stale token from push service)")
				}
				continue
			}
			attempted = true
			recordNotificationDelivery(ctx, db, r.ID, models.ChannelPush, true, "")
		}
		if attempted && !removed {
			recordChannelOutcome(ctx, db, cfg, user, models.ChannelPush, target, deviceErr)
		}
	}

	return sendErr
}

// apnsRelayConfigured reports whether the server has an operator-configured
// APNs relay URL. Config validation enforces HTTPS at boot; a hand-built
// Config is assumed valid here.
func apnsRelayConfigured(cfg config.Config) bool {
	return cfg.APNSRelayURL != ""
}

// ---------------------------------------------------------------------------
// Mobile push (APNs relay)
// ---------------------------------------------------------------------------

// sendAPNSMessage delivers one notification through the operator-configured
// APNs relay (issue #3905). The relay holds the Apple credentials; the CRM
// server only POSTs {"token","title","body","data"} (minimal data, reusing the
// FCM reminder shape) with an optional bearer token. Returns stale=true only
// on 410 Gone (APNs's unregistered-token status) so the caller drops the
// registration; a 404 (for example a mistyped relay path) is an ordinary
// failed delivery and keeps the registration. Uses clientFor's no-redirect
// copy (issue #4079) so the webhook SSRF policy governs the call without
// replaying the relay token to a redirect target.
func sendAPNSMessage(ctx context.Context, cfg config.Config, token, title, message string, data map[string]string) (stale bool, err error) {
	if ferr := faults.Hook(faultNotificationDelivery); ferr != nil {
		return false, ferr
	}
	if cfg.WebhookBlockPrivateURLs && isPrivateURL(ctx, cfg.APNSRelayURL) {
		return false, ErrNotificationPrivateAddress
	}

	payload := map[string]interface{}{
		"token": token,
		"title": title,
		"body":  message,
	}
	if len(data) > 0 {
		payload["data"] = data
	}
	body, err := json.Marshal(payload)
	if err != nil {
		return false, err
	}

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, cfg.APNSRelayURL, bytes.NewReader(body))
	if err != nil {
		return false, err
	}
	req.Header.Set("Content-Type", "application/json")
	if cfg.APNSRelayToken != "" {
		req.Header.Set("Authorization", "Bearer "+cfg.APNSRelayToken)
	}

	resp, err := notificationClient(cfg).Do(req)
	if err != nil {
		return false, err
	}
	defer func() {
		io.Copy(io.Discard, resp.Body) //nolint:errcheck
		resp.Body.Close()
	}()

	if resp.StatusCode == http.StatusGone {
		return true, nil
	}
	if resp.StatusCode >= 200 && resp.StatusCode < 300 {
		return false, nil
	}
	bodyBytes, _ := io.ReadAll(resp.Body)
	return false, fmt.Errorf("unexpected status %d from APNs relay: %s", resp.StatusCode, strings.TrimSpace(string(bodyBytes)))
}

// ---------------------------------------------------------------------------
// Mobile push (FCM) — M2
// ---------------------------------------------------------------------------

// fcmMessagingScope is the OAuth2 scope required to call the FCM HTTP v1 API.
const fcmMessagingScope = "https://www.googleapis.com/auth/firebase.messaging"

// fcmTokenEndpoint and fcmSendEndpoint are package vars so tests can redirect
// them at a fake Google server (the fakeChannelServer pattern) — the production
// values are Google's real endpoints.
var (
	fcmTokenEndpoint = "https://oauth2.googleapis.com/token" // #nosec G101 -- public OAuth2 endpoint URL, not a credential
	fcmSendEndpoint  = "https://fcm.googleapis.com/v1"
)

// fcmServiceAccount is the subset of a Firebase service-account JSON that FCM
// delivery needs: the project ID (to address the v1 API), and the client
// email + private key (to mint the OAuth2 JWT that exchanges for an access
// token). Everything else in the JSON (client_id, token_uri, ...) is ignored.
type fcmServiceAccount struct {
	ProjectID   string `json:"project_id"`
	ClientEmail string `json:"client_email"`
	PrivateKey  string `json:"private_key"`
}

// ErrFCMInvalidServiceAccount is returned when FCM_SERVICE_ACCOUNT_FILE points
// at a file that is set but unreadable or missing a required field — rejected
// at boot (config load) rather than failing the first send, per M2's design
// decision 4.
var ErrFCMInvalidServiceAccount = errors.New("FCM service account file is invalid")

// LoadFCMServiceAccount reads and validates the Firebase service-account JSON
// at path. Empty path returns (nil, nil) — FCM delivery is simply not
// configured. A set-but-invalid path returns ErrFCMInvalidServiceAccount so
// the server refuses to boot with a misconfiguration instead of discovering it
// on the first reminder.
func LoadFCMServiceAccount(path string) (*fcmServiceAccount, error) {
	if path == "" {
		return nil, nil
	}
	data, err := os.ReadFile(path) // #nosec G304 -- path is an operator-supplied config path, not request input
	if err != nil {
		return nil, fmt.Errorf("%w: %v", ErrFCMInvalidServiceAccount, err)
	}
	var sa fcmServiceAccount
	if err := json.Unmarshal(data, &sa); err != nil {
		return nil, fmt.Errorf("%w: %v", ErrFCMInvalidServiceAccount, err)
	}
	if sa.ProjectID == "" || sa.ClientEmail == "" || sa.PrivateKey == "" {
		return nil, fmt.Errorf("%w: missing project_id, client_email, or private_key", ErrFCMInvalidServiceAccount)
	}
	return &sa, nil
}

// sendFCMMessage delivers one notification to one device token via the FCM
// HTTP v1 API. Returns stale=true when FCM no longer knows the token
// (404 NOT_FOUND) — the caller should drop the registration, mirroring
// sendPushMessage's 404/410 handling for web push subscriptions.
//
// [data] is the FCM `data` payload, carried alongside the visible
// `notification` block so the Android client can deep-link into the app and
// dedupe against the WorkManager polling worker (M5 §6.6/§6.8 — the
// reminder_id + due_at idempotence key). Empty/nil emits no `data` key (the
// Settings "test push" path sends a bare notification).
//
// Auth: mints an RS256 JWT signed with the service account's private key and
// exchanges it for a short-lived OAuth2 access token at Google's token
// endpoint (github.com/golang-jwt/jwt/v4 — already a dependency). The access
// token is minted fresh per call; reminder dispatch is a low-frequency daily
// job, so caching adds complexity for no measurable win.
func sendFCMMessage(ctx context.Context, cfg config.Config, sa *fcmServiceAccount, token, title, message string, data map[string]string) (stale bool, err error) {
	accessToken, err := fcmAccessToken(ctx, cfg, sa)
	if err != nil {
		return false, err
	}

	messagePayload := map[string]interface{}{
		"token": token,
		"notification": map[string]string{
			"title": title,
			"body":  message,
		},
	}
	if len(data) > 0 {
		messagePayload["data"] = data
	}
	payload, err := json.Marshal(map[string]interface{}{
		"message": messagePayload,
	})
	if err != nil {
		return false, err
	}

	target := fcmSendEndpoint + "/projects/" + sa.ProjectID + "/messages:send"
	req, err := http.NewRequestWithContext(ctx, http.MethodPost, target, bytes.NewReader(payload))
	if err != nil {
		return false, err
	}
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Authorization", "Bearer "+accessToken)

	resp, err := notificationClient(cfg).Do(req)
	if err != nil {
		return false, err
	}
	defer func() {
		io.Copy(io.Discard, resp.Body) //nolint:errcheck
		resp.Body.Close()
	}()

	if resp.StatusCode == http.StatusNotFound {
		return true, nil
	}
	if resp.StatusCode >= 200 && resp.StatusCode < 300 {
		return false, nil
	}
	bodyBytes, _ := io.ReadAll(resp.Body)
	return false, fmt.Errorf("unexpected status %d from FCM: %s", resp.StatusCode, strings.TrimSpace(string(bodyBytes)))
}

// fcmReminderData builds the FCM `data` payload for a reminder push. The
// Android client keys on it for two things (M5 §6.6/§6.8): `deep_link` routes
// the notification tap into the contact's page, and the `reminder_id` +
// `due_at` pair is the idempotence key that suppresses the double-notify when
// the WorkManager polling worker posts the same reminder around the same time.
// Kept on the reminder so a future APNS sender can reuse the same payload.
func fcmReminderData(reminder models.Reminder) map[string]string {
	data := map[string]string{
		"type":        "reminder",
		"reminder_id": strconv.FormatUint(uint64(reminder.ID), 10),
		// Canonical UTC, truncated to the second. The Android client normalizes
		// the polling worker's `remind_at` (Go's RFC3339Nano, which carries
		// nanoseconds and the server's local offset) to epoch seconds when it
		// derives the same idempotence key — so the two sides must agree on a
		// second-granularity, offset-free instant, or the poll-boundary
		// double-notify would survive (two different `due_at` strings → two
		// different notification ids).
		"due_at": reminder.RemindAt.UTC().Truncate(time.Second).Format(time.RFC3339),
	}
	if reminder.ContactID != nil {
		data["deep_link"] = contactDeepLink(*reminder.ContactID)
	}
	return data
}

// contactDeepLink renders the notification deep link for a contact. This is
// the single emitter of a `mycorrhizal://` navigation URI on the backend, and
// its exact format is pinned by the shared cross-client vector table
// (testdata/deep-links/vectors.json, ADR 0029 §5, issue #1267): the
// service-level conformance test asserts the emitted URI is an accepted vector,
// so changing the grammar here without updating the table — and every client
// parser that consumes it — fails CI instead of shipping a link the clients
// reject.
func contactDeepLink(id uint) string {
	return fmt.Sprintf("mycorrhizal://contacts/%d", id)
}

// contactWebPath is the web counterpart of contactDeepLink: the path on the
// user's own server that a Web Push click opens. Pinned to the shared vector
// table's web_path by deep_link_vectors_test.go (ADR 0029 §5, issue #1270).
func contactWebPath(id uint) string {
	return fmt.Sprintf("/contacts/%d", id)
}

// fcmAccessToken obtains a short-lived OAuth2 access token for the FCM API by
// minting a signed JWT from the service account's private key and exchanging
// it at Google's token endpoint (the two-legged OAuth2 JWT flow, RFC 7523).
// Uses clientFor's no-redirect copy (issue #4079) so the webhook SSRF dialer
// policy governs the call.
func fcmAccessToken(ctx context.Context, cfg config.Config, sa *fcmServiceAccount) (string, error) {
	block, _ := pem.Decode([]byte(sa.PrivateKey))
	if block == nil {
		return "", fmt.Errorf("failed to decode FCM service account private key")
	}
	parsed, err := x509.ParsePKCS8PrivateKey(block.Bytes)
	if err != nil {
		return "", fmt.Errorf("failed to parse FCM service account private key: %w", err)
	}
	rsaKey, ok := parsed.(*rsa.PrivateKey)
	if !ok {
		return "", fmt.Errorf("FCM service account private key is not an RSA key")
	}

	now := Now()
	claims := jwt.MapClaims{
		"iss":   sa.ClientEmail,
		"scope": fcmMessagingScope,
		"aud":   "https://oauth2.googleapis.com/token",
		"iat":   now.Unix(),
		"exp":   now.Add(time.Hour).Unix(),
	}
	signed, err := jwt.NewWithClaims(jwt.SigningMethodRS256, claims).SignedString(rsaKey)
	if err != nil {
		return "", fmt.Errorf("failed to sign FCM access token JWT: %w", err)
	}

	form := url.Values{}
	form.Set("grant_type", "urn:ietf:params:oauth:grant-type:jwt-bearer")
	form.Set("assertion", signed)

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, fcmTokenEndpoint, strings.NewReader(form.Encode()))
	if err != nil {
		return "", err
	}
	req.Header.Set("Content-Type", "application/x-www-form-urlencoded")

	resp, err := notificationClient(cfg).Do(req)
	if err != nil {
		return "", err
	}
	defer func() {
		io.Copy(io.Discard, resp.Body) //nolint:errcheck
		resp.Body.Close()
	}()

	if resp.StatusCode != http.StatusOK {
		bodyBytes, _ := io.ReadAll(resp.Body)
		return "", fmt.Errorf("unexpected status %d from Google token endpoint: %s", resp.StatusCode, strings.TrimSpace(string(bodyBytes)))
	}
	var tokenResp struct {
		AccessToken string `json:"access_token"`
	}
	if err := json.NewDecoder(resp.Body).Decode(&tokenResp); err != nil {
		return "", fmt.Errorf("failed to decode Google token response: %w", err)
	}
	if tokenResp.AccessToken == "" {
		return "", fmt.Errorf("Google token response contained no access_token")
	}
	return tokenResp.AccessToken, nil
}

// ---------------------------------------------------------------------------
// Device registrations (M2)
// ---------------------------------------------------------------------------

// ListDeviceRegistrations returns the user's registered mobile push devices.
func ListDeviceRegistrations(db *gorm.DB, userID uint) ([]models.DeviceRegistration, error) {
	var devices []models.DeviceRegistration
	if err := db.Where("user_id = ?", userID).Order("created_at DESC").Find(&devices).Error; err != nil {
		return nil, err
	}
	return devices, nil
}

// deviceChannelTarget maps a mobile device row to its push-channel health
// target kind (web/fcm/apns), so health rows are removed under the right
// device kind on reassignment/deletion/stale-token cleanup.
func deviceChannelTarget(device models.DeviceRegistration) ChannelTarget {
	kind := TargetKindFCM
	if models.PushClient(device.Client) == models.PushClientAPNS {
		kind = TargetKindAPNS
	}
	return ChannelTarget{Kind: kind, ID: device.ID}
}

// CreateDeviceRegistration registers a mobile device push token. Re-registering
// the same (client, token) reassigns the existing row's UserID (and label)
// instead of duplicating it: a device re-registers on every app launch, and
// the token identifies a physical app install, not a person — if a device
// logs out of one user and into another, the second registration must move
// the row rather than leaving a stale row that still pushes the first user's
// reminders to it. See migration 000019's comment.
func CreateDeviceRegistration(db *gorm.DB, userID uint, input models.DeviceRegistrationInput) (*models.DeviceRegistration, error) {
	var existing models.DeviceRegistration
	if err := db.Where("client = ? AND token = ?", input.Client, input.Token).First(&existing).Error; err == nil {
		if existing.UserID != userID {
			// The row moves to a new owner: the previous owner's health
			// record for it must not follow (or leak into) the new one.
			deleteChannelState(db, existing.UserID, deviceChannelTarget(existing))
		}
		existing.UserID = userID
		existing.DeviceLabel = input.DeviceLabel
		if err := db.Save(&existing).Error; err != nil {
			return nil, err
		}
		return &existing, nil
	} else if !errors.Is(err, gorm.ErrRecordNotFound) {
		return nil, err
	}

	device := models.DeviceRegistration{
		UserID:      userID,
		Token:       input.Token,
		Client:      input.Client,
		DeviceLabel: input.DeviceLabel,
	}
	if err := db.Create(&device).Error; err != nil {
		return nil, err
	}
	return &device, nil
}

// DeleteDeviceRegistration removes one of the user's mobile push devices.
func DeleteDeviceRegistration(db *gorm.DB, userID uint, id uint) error {
	var device models.DeviceRegistration
	if err := db.Where("id = ? AND user_id = ?", id, userID).First(&device).Error; err != nil {
		return err
	}
	if err := db.Delete(&device).Error; err != nil {
		return err
	}
	deleteChannelState(db, userID, deviceChannelTarget(device))
	return nil
}

// ---------------------------------------------------------------------------
// Shared helpers
// ---------------------------------------------------------------------------

// notificationClient returns a shallow copy of clientFor(cfg) that never
// follows redirects (issue #4079). Notification channels attach stored
// credentials (X-Gotify-Key, ntfy Authorization, push/APNs/FCM tokens) to the
// request; Go forwards custom headers on every redirect and only strips
// Authorization across hostnames, so a redirect to another host or another
// port on the same host would replay the credential. Webhook delivery keeps
// using clientFor directly and still follows redirects.
func notificationClient(cfg config.Config) *http.Client {
	c := *clientFor(cfg)
	c.CheckRedirect = func(*http.Request, []*http.Request) error {
		return http.ErrUseLastResponse
	}
	return &c
}

// postNotificationJSON performs the SSRF-guarded HTTP POST every push-style
// channel uses (ntfy and Gotify are both trivial POSTs; push goes through
// webpush-go's own HTTP client, which gets the same no-redirect copy of
// clientFor). When WEBHOOK_BLOCK_PRIVATE_URLS is on, a private-address target
// is rejected with ErrNotificationPrivateAddress before any network call.
// Redirects are never followed (issue #4079) so stored credentials
// (X-Gotify-Key, ntfy Authorization) cannot be replayed to another host or
// port; a 3xx is a failed delivery.
func postNotificationJSON(ctx context.Context, cfg config.Config, rawURL string, body []byte, headerKey, headerValue string) error {
	// Issue #434 failure-injection seam for the ntfy / Gotify POST path. An
	// armed fault surfaces to the sender, which records a failed
	// NotificationDelivery row and leaves the reminder due for the next run.
	if err := faults.Hook(faultNotificationDelivery); err != nil {
		return err
	}

	if cfg.WebhookBlockPrivateURLs && isPrivateURL(ctx, rawURL) {
		return ErrNotificationPrivateAddress
	}

	req, err := http.NewRequestWithContext(ctx, http.MethodPost, rawURL, bytes.NewReader(body))
	if err != nil {
		return err
	}
	req.Header.Set("Content-Type", "application/json")
	if headerKey != "" {
		req.Header.Set(headerKey, headerValue)
	}

	resp, err := notificationClient(cfg).Do(req)
	if err != nil {
		return err
	}
	defer func() {
		io.Copy(io.Discard, resp.Body) //nolint:errcheck
		resp.Body.Close()
	}()

	if resp.StatusCode >= 200 && resp.StatusCode < 300 {
		return nil
	}
	if isRedirectStatus(resp.StatusCode) {
		return fmt.Errorf("unexpected redirect (status %d) from notification endpoint: check the server URL", resp.StatusCode)
	}
	return fmt.Errorf("unexpected status %d from notification endpoint", resp.StatusCode)
}

// notificationLanguage returns the user's language, defaulting to the app
// default when unset — the same rule sendReminderEmail uses.
func notificationLanguage(user models.User) string {
	if user.Language == "" {
		return i18n.DefaultLanguage
	}
	return user.Language
}

// loadReminderContactNames batch-fetches contact display names for a set of
// reminders so the push-style channels can prefix "<Contact>: " without one
// query per reminder.
func loadReminderContactNames(db *gorm.DB, userID uint, reminders []models.Reminder) map[uint]string {
	contactIDs := make([]uint, 0, len(reminders))
	for _, r := range reminders {
		if r.ContactID != nil {
			contactIDs = append(contactIDs, *r.ContactID)
		}
	}
	contactMap := make(map[uint]string, len(contactIDs))
	if len(contactIDs) == 0 {
		return contactMap
	}

	var contacts []models.Contact
	if err := db.Where("user_id = ? AND id IN ?", userID, contactIDs).Find(&contacts).Error; err != nil {
		logger.Warn().Err(err).Uint("user_id", userID).Msg("Failed to batch-fetch contacts for notification")
		return contactMap
	}
	for _, c := range contacts {
		contactMap[c.ID] = strings.TrimSpace(c.Firstname + " " + c.Lastname)
	}
	return contactMap
}

// notificationShortBody builds the short-form body for the push-style
// channels: "<Contact>: <Message>" when a contact name resolves, otherwise the
// raw message. The format is locale-agnostic (every locale uses the same
// `Name: message` pattern for push notifications); if a future locale needs a
// different template, add an i18n key with a {{contact}} placeholder.
func notificationShortBody(reminder models.Reminder, contactMap map[uint]string) string {
	if reminder.ContactID != nil {
		if name, ok := contactMap[*reminder.ContactID]; ok && name != "" {
			return name + ": " + reminder.Message
		}
	}
	return reminder.Message
}

// ---------------------------------------------------------------------------
// Config + subscriptions (Settings UI backing)
// ---------------------------------------------------------------------------

// GetNotificationConfigForUser returns the user's NotificationConfig, or nil
// when they have not set one up.
func GetNotificationConfigForUser(db *gorm.DB, userID uint) (*models.NotificationConfig, error) {
	var nc models.NotificationConfig
	if err := db.Where("user_id = ?", userID).First(&nc).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			return nil, nil
		}
		return nil, err
	}
	return &nc, nil
}

// keepOrEncryptToken returns the stored ciphertext unchanged when no new token
// was supplied (the write-only "empty keeps" rule), else the new ciphertext.
func keepOrEncryptToken(jwtSecret, token, current string) (string, error) {
	if token == "" {
		return current, nil
	}
	return EncryptCredential(jwtSecret, token)
}

// ErrNtfyTokenRequired / ErrGotifyTokenRequired are returned when a channel's
// URL moves to a different origin while a token is stored and none was sent.
var (
	ErrNtfyTokenRequired   = errors.New("re-enter the ntfy token when changing the ntfy server")
	ErrGotifyTokenRequired = errors.New("re-enter the Gotify token when changing the Gotify server")
)

// SaveNotificationConfig upserts the user's channel config and applies the
// per-user channel toggles (which live on users, so they are updated in the
// same call the Settings form makes). A non-empty GotifyToken is encrypted at
// rest (credential_crypto.go); an empty one keeps the stored token unchanged.
func SaveNotificationConfig(db *gorm.DB, jwtSecret string, userID uint, input models.NotificationConfigInput) (*models.NotificationConfig, error) {
	ntfyURL, err := normalizeNotificationURL(input.NtfyURL)
	if err != nil {
		return nil, err
	}
	gotifyURL, err := normalizeNotificationURL(input.GotifyURL)
	if err != nil {
		return nil, err
	}

	nc, err := GetNotificationConfigForUser(db, userID)
	if err != nil {
		return nil, err
	}
	if nc == nil {
		nc = &models.NotificationConfig{UserID: userID}
	}
	// A stored token is write-only and an empty input token means "keep it",
	// so moving the channel's URL to a different origin without re-entering
	// the token would hand the stored token to whatever server the new URL
	// names (GHSA-vc54-fx27-hrjw). Same rule as the other integrations
	// (immich/paperless/seafile/webdav/geopulse). Emptying the URL is allowed.
	if nc.NtfyTokenEncrypted != "" && input.NtfyToken == "" && !input.ClearNtfyToken &&
		ntfyURL != "" && !SameOrigin(nc.NtfyURL, ntfyURL) {
		return nil, ErrNtfyTokenRequired
	}
	if nc.GotifyTokenEncrypted != "" && input.GotifyToken == "" &&
		gotifyURL != "" && !SameOrigin(nc.GotifyURL, gotifyURL) {
		return nil, ErrGotifyTokenRequired
	}
	// A supplied token is always a new credential (the stored value is
	// ciphertext with a random nonce, so it cannot be compared), and clearing a
	// stored ntfy token changes the destination's auth too (issue #3411).
	ntfyChanged := nc.NtfyURL != ntfyURL || nc.NtfyTopic != input.NtfyTopic ||
		input.NtfyToken != "" || (input.ClearNtfyToken && nc.NtfyTokenEncrypted != "")
	gotifyChanged := nc.GotifyURL != gotifyURL || input.GotifyToken != ""
	nc.NtfyURL = ntfyURL
	nc.NtfyTopic = input.NtfyTopic
	nc.GotifyURL = gotifyURL
	ntfyEnc, ntfyErr := keepOrEncryptToken(jwtSecret, input.NtfyToken, nc.NtfyTokenEncrypted)
	gotifyEnc, gotifyErr := keepOrEncryptToken(jwtSecret, input.GotifyToken, nc.GotifyTokenEncrypted)
	if err := errors.Join(ntfyErr, gotifyErr); err != nil {
		return nil, err
	}
	nc.NtfyTokenEncrypted = ntfyEnc
	if input.ClearNtfyToken {
		nc.NtfyTokenEncrypted = ""
	}
	nc.GotifyTokenEncrypted = gotifyEnc
	if err := db.Save(nc).Error; err != nil {
		return nil, err
	}

	// A changed destination is the natural way to fix a failing or
	// auto-disabled channel, so drop its health row: the health view then reads
	// "no data yet" and the next run tries the new destination. A save that
	// leaves a destination as it was (including a toggle-only save) keeps it.
	if ntfyChanged {
		if err := deleteChannelHealth(db, userID, models.ChannelNtfy); err != nil {
			return nil, err
		}
	}
	if gotifyChanged {
		if err := deleteChannelHealth(db, userID, models.ChannelGotify); err != nil {
			return nil, err
		}
	}

	updates := map[string]interface{}{}
	if input.NotifyNtfy != nil {
		updates["notify_ntfy"] = *input.NotifyNtfy
	}
	if input.NotifyGotify != nil {
		updates["notify_gotify"] = *input.NotifyGotify
	}
	if input.NotifyPush != nil {
		updates["notify_push"] = *input.NotifyPush
	}
	if len(updates) > 0 {
		if err := db.Model(&models.User{}).Where("id = ?", userID).Updates(updates).Error; err != nil {
			return nil, err
		}
	}
	return nc, nil
}

// TestNotificationChannel sends a single test notification through the given
// channel using the user's saved config, without touching reminder delivery
// records. Returns a descriptive error when the channel is unconfigured,
// misconfigured, or the delivery fails — the Settings "test" button reports a
// translated reason class while the raw error stays in the server log.
func TestNotificationChannel(ctx context.Context, db *gorm.DB, cfg config.Config, user models.User, channel models.NotificationChannel) error {
	lang := notificationLanguage(user)
	title := i18n.T(lang, "notifications.testTitle")
	message := i18n.T(lang, "notifications.testBody")

	switch channel {
	case models.ChannelNtfy:
		nc, err := GetNotificationConfigForUser(db, user.ID)
		if err != nil {
			return err
		}
		if nc == nil || nc.NtfyURL == "" || nc.NtfyTopic == "" {
			return fmt.Errorf("ntfy is not configured — set a URL and topic and save first")
		}
		return sendNtfyMessage(ctx, cfg, nc, title, message)

	case models.ChannelGotify:
		nc, err := GetNotificationConfigForUser(db, user.ID)
		if err != nil {
			return err
		}
		if nc == nil || nc.GotifyURL == "" || !nc.HasGotifyToken() {
			return fmt.Errorf("gotify is not configured — set a URL and token and save first")
		}
		return sendGotifyMessage(ctx, cfg, nc, title, message)

	case models.ChannelPush:
		// M2: the test button probes every registered push endpoint — browser
		// Web Push subscriptions AND FCM mobile devices — mirroring
		// pushNotificationSender.Send's dispatch (design decision 5: one
		// "push" channel, tested as one unit).
		return deliverPushToUser(ctx, db, cfg, user, title, message)

	case models.ChannelEmail:
		// Email delivery is configured globally (SMTP), not per-user, so the
		// per-user "test" button has nothing to probe for it.
		return fmt.Errorf("email is not a per-user test channel")

	default:
		return fmt.Errorf("unsupported notification channel %q", channel)
	}
}

// deliverPushToUser sends one arbitrary title/body to every push endpoint the
// user has registered — browser Web Push subscriptions and mobile FCM/APNs
// devices — deleting any that come back stale. It returns the first send
// error, a "not configured" error when the user has no usable endpoint, and
// nil when at least one endpoint accepted the message. Shared by the Settings
// "test" button (TestNotificationChannel) and operational alerting (issue
// #428), so the two dispatch the push channel identically.
func deliverPushToUser(ctx context.Context, db *gorm.DB, cfg config.Config, user models.User, title, message string) error {
	var subs []models.PushSubscription
	if err := db.Where("user_id = ?", user.ID).Find(&subs).Error; err != nil {
		return err
	}
	var devices []models.DeviceRegistration
	if err := db.Where("user_id = ?", user.ID).Find(&devices).Error; err != nil {
		return err
	}
	if len(subs) == 0 && len(devices) == 0 {
		return fmt.Errorf("no push devices registered — enable browser notifications or register a mobile device first")
	}

	var sendErr error
	var attempted bool

	if len(subs) > 0 {
		vapidPublic, vapidPrivate, err := GetVAPIDKeys(db)
		if err != nil {
			return err
		}
		for _, sub := range subs {
			attempted = true
			stale, err := sendPushMessage(db, cfg, user, sub, vapidPublic, vapidPrivate, title, message, "")
			if err != nil {
				if sendErr == nil {
					sendErr = err
				}
				continue
			}
			if stale {
				if delErr := db.Delete(&sub).Error; delErr != nil {
					logger.Warn().Err(delErr).Uint("subscription_id", sub.ID).Msg("Failed to delete stale push subscription")
				} else {
					deleteChannelState(db, user.ID, ChannelTarget{Kind: TargetKindWeb, ID: sub.ID})
				}
			}
		}
	}

	if len(devices) > 0 {
		fcmAccount, fcmErr := LoadFCMServiceAccount(cfg.FCMServiceAccountFile)
		if fcmErr != nil {
			logger.Warn().Err(fcmErr).Msg("FCM service account misconfigured; mobile push test skipped")
		}
		var sawFCM, sawAPNS bool
		for _, device := range devices {
			switch models.PushClient(device.Client) {
			case models.PushClientFCM:
				sawFCM = true
				if fcmAccount == nil {
					continue
				}
			case models.PushClientAPNS:
				sawAPNS = true
				if !apnsRelayConfigured(cfg) {
					continue
				}
			default:
				continue
			}
			attempted = true
			var stale bool
			var err error
			if models.PushClient(device.Client) == models.PushClientAPNS {
				stale, err = sendAPNSMessage(ctx, cfg, device.Token, title, message, nil)
			} else {
				stale, err = sendFCMMessage(ctx, cfg, fcmAccount, device.Token, title, message, nil)
			}
			if err != nil {
				if sendErr == nil {
					sendErr = err
				}
				continue
			}
			if stale {
				if delErr := db.Delete(&device).Error; delErr != nil {
					logger.Warn().Err(delErr).Uint("device_id", device.ID).Msg("Failed to delete stale mobile push device registration")
				} else {
					deleteChannelState(db, user.ID, deviceChannelTarget(device))
				}
			}
		}
		if !attempted && len(subs) == 0 && (sawFCM || sawAPNS) {
			// Nothing else was even attempted — a silent no-op would look like
			// success. Surface the missing server config instead.
			switch {
			case sawFCM && sawAPNS:
				return fmt.Errorf("mobile push delivery is not configured on this server (FCM_SERVICE_ACCOUNT_FILE and APNS_RELAY_URL unset)")
			case sawAPNS:
				return fmt.Errorf("mobile push delivery is not configured on this server (APNS_RELAY_URL unset)")
			default:
				return fmt.Errorf("mobile push delivery is not configured on this server (FCM_SERVICE_ACCOUNT_FILE unset)")
			}
		}
		// A web subscription was already probed above (or another mobile
		// sender is configured); an unconfigured device is inert-by-design
		// (M2 design decision 4), not a failure of the channel as a whole.
	}

	if !attempted {
		return fmt.Errorf("no push devices registered — enable browser notifications or register a mobile device first")
	}
	return sendErr
}

// NotificationTestFailureReason maps a TestNotificationChannel failure to the
// same reason class + params vocabulary the delivery-health row uses (issue
// #3737). Clients translate the class; the raw Go error — which can carry a
// URL, resolver address or upstream body — stays in the server log only,
// regardless of WEBHOOK_BLOCK_PRIVATE_URLS. The guard's distinct SSRF
// sentinels all classify as FailureReasonBlockedAddress, keeping issue #606's
// anti-oracle property.
func NotificationTestFailureReason(err error) (string, map[string]any) {
	reason, status := classifyDeliveryError(err)
	params := map[string]any{}
	if status > 0 {
		params["status"] = status
	}
	return reason, params
}

// NotificationTestErrorFallback returns the safe, non-diagnostic English text
// for the deprecated `error` field kept on the older /notifications/config/test
// response for pre-1.9 clients (MAINT-02). It never includes err.Error() or any
// server-side network detail.
func NotificationTestErrorFallback(reason string) string {
	switch reason {
	case FailureReasonAuthRejected:
		return "the service rejected the credentials"
	case FailureReasonEndpointNotFound:
		return "the address no longer exists"
	case FailureReasonRateLimited:
		return "the service is rate limiting requests"
	case FailureReasonProviderUnavailable:
		return "the service had an error"
	case FailureReasonRequestRejected:
		return "the service rejected the request"
	case FailureReasonUnreachable:
		return "the service could not be reached"
	case FailureReasonBlockedAddress:
		return "the address is blocked by this server's outbound policy"
	case FailureReasonNotConfigured:
		return "the channel is not fully configured"
	default:
		return "an unexpected error"
	}
}

// ListPushSubscriptions returns the user's registered push devices.
func ListPushSubscriptions(db *gorm.DB, userID uint) ([]models.PushSubscription, error) {
	var subs []models.PushSubscription
	if err := db.Where("user_id = ?", userID).Order("created_at DESC").Find(&subs).Error; err != nil {
		return nil, err
	}
	return subs, nil
}

// CreatePushSubscription registers a browser push subscription. Re-registering
// the same endpoint updates the existing row (keys/label) instead of
// duplicating it — a browser re-subscribe is a refresh, not a second device.
func CreatePushSubscription(db *gorm.DB, userID uint, input models.PushSubscriptionInput) (*models.PushSubscription, error) {
	var existing models.PushSubscription
	if err := db.Where("user_id = ? AND endpoint = ?", userID, input.Endpoint).First(&existing).Error; err == nil {
		existing.P256dh = input.P256dh
		existing.Auth = input.Auth
		existing.DeviceLabel = input.DeviceLabel
		if err := db.Save(&existing).Error; err != nil {
			return nil, err
		}
		return &existing, nil
	} else if !errors.Is(err, gorm.ErrRecordNotFound) {
		return nil, err
	}

	sub := models.PushSubscription{
		UserID:      userID,
		Endpoint:    input.Endpoint,
		P256dh:      input.P256dh,
		Auth:        input.Auth,
		DeviceLabel: input.DeviceLabel,
	}
	if err := db.Create(&sub).Error; err != nil {
		return nil, err
	}
	return &sub, nil
}

// DeletePushSubscription removes one of the user's push devices.
func DeletePushSubscription(db *gorm.DB, userID uint, id uint) error {
	result := db.Where("id = ? AND user_id = ?", id, userID).Delete(&models.PushSubscription{})
	if result.Error != nil {
		return result.Error
	}
	if result.RowsAffected == 0 {
		return gorm.ErrRecordNotFound
	}
	deleteChannelState(db, userID, ChannelTarget{Kind: TargetKindWeb, ID: id})
	return nil
}
