package services

import (
	"context"
	"errors"
	"html"
	"net"
	"net/url"
	"regexp"
	"strconv"
	"strings"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/i18n"
	"mycorrhizal/logger"
	"mycorrhizal/models"

	"gorm.io/gorm"
	"gorm.io/gorm/clause"
)

// User-facing notification delivery health (issue #3157).
//
// notification_health.go is the operator's instance-wide fold. This file is the
// per-user view: for each channel (and each push device) it keeps a counter of
// consecutive failed delivery RUNS -- one daily run that fails for a channel
// counts once, however many reminders it carried -- reset by the next success.
// It stores an error class and an HTTP status, never a token, endpoint,
// address or message body.
//
// Auto-disable is behind cfg.NotificationAutoDisable (default off): health is
// always recorded and shown, but a channel is only switched off, and only
// stops being used, when the operator turns the flag on.

const (
	// NotificationFailingThreshold is how many consecutive failed runs turn a
	// channel from "ok" into "failing" in the user's view. A single transient
	// failure is not worth alarming anyone.
	NotificationFailingThreshold = 3
	// NotificationAutoDisableThreshold is how many consecutive failed runs
	// disable a channel when NOTIFICATION_AUTO_DISABLE is on.
	NotificationAutoDisableThreshold = 10
)

// Channel health states exposed to clients.
const (
	ChannelStateOK       = "ok"
	ChannelStateFailing  = "failing"
	ChannelStateDisabled = "disabled"
)

// Failure reason classes. Clients translate these; they are never English prose.
const (
	FailureReasonAuthRejected        = "auth_rejected"
	FailureReasonEndpointNotFound    = "endpoint_not_found"
	FailureReasonRateLimited         = "rate_limited"
	FailureReasonProviderUnavailable = "provider_unavailable"
	FailureReasonRequestRejected     = "request_rejected"
	FailureReasonUnreachable         = "unreachable"
	FailureReasonBlockedAddress      = "blocked_address"
	FailureReasonNotConfigured       = "not_configured"
	FailureReasonUnknown             = "unknown"
)

// Push device kinds for a per-device health row.
const (
	TargetKindWeb  = "web"
	TargetKindFCM  = "fcm"
	TargetKindAPNS = "apns"
)

// ChannelTarget addresses a health row: the zero value is the whole channel.
type ChannelTarget struct {
	Kind string
	ID   uint
}

var deliveryStatusRe = regexp.MustCompile(`status (\d{3})`)

// classifyDeliveryError reduces a delivery error to a reason class and, for an
// HTTP rejection, its status code. Only the class is stored: the error text may
// carry a URL, topic or response body.
func classifyDeliveryError(err error) (reason string, status int) {
	if err == nil {
		return "", 0
	}
	switch {
	case errors.Is(err, ErrNotificationPrivateAddress),
		errors.Is(err, ErrWebhookPrivateAddress),
		errors.Is(err, ErrWebhookUnreachable):
		return FailureReasonBlockedAddress, 0
	case errors.Is(err, ErrFCMInvalidServiceAccount):
		return FailureReasonNotConfigured, 0
	}
	msg := err.Error()
	if m := deliveryStatusRe.FindStringSubmatch(msg); m != nil {
		code, _ := strconv.Atoi(m[1])
		switch {
		case code == 401 || code == 403:
			return FailureReasonAuthRejected, code
		case code == 404 || code == 410:
			return FailureReasonEndpointNotFound, code
		case code == 429:
			return FailureReasonRateLimited, code
		case code >= 500:
			return FailureReasonProviderUnavailable, code
		default:
			return FailureReasonRequestRejected, code
		}
	}
	var netErr net.Error
	var urlErr *url.Error
	switch {
	case errors.Is(err, context.DeadlineExceeded), errors.As(err, &netErr), errors.As(err, &urlErr):
		return FailureReasonUnreachable, 0
	case strings.Contains(msg, "not configured"):
		return FailureReasonNotConfigured, 0
	}
	return FailureReasonUnknown, 0
}

func loadChannelState(db *gorm.DB, userID uint, ch models.NotificationChannel, t ChannelTarget) (*models.NotificationChannelState, error) {
	var rows []models.NotificationChannelState
	err := db.Where("user_id = ? AND channel = ? AND device_kind = ? AND device_id = ?", userID, string(ch), t.Kind, t.ID).
		Limit(1).Find(&rows).Error
	if err != nil || len(rows) == 0 {
		return nil, err
	}
	return &rows[0], nil
}

// isChannelDisabled reports whether delivery to the channel/target is switched
// off. It is always false while the auto-disable flag is off, so turning the
// flag off resumes every disabled channel.
func isChannelDisabled(db *gorm.DB, cfg config.Config, userID uint, ch models.NotificationChannel, t ChannelTarget) bool {
	if !cfg.NotificationAutoDisable {
		return false
	}
	st, err := loadChannelState(db, userID, ch, t)
	if err != nil {
		logger.Warn().Err(err).Uint("user_id", userID).Msg("Failed to read notification channel state")
		return false
	}
	return st != nil && st.DisabledAt != nil
}

// recordChannelOutcome folds one delivery run for a channel/target into its
// health row: a success resets the failure count, a failure increments it and,
// with the flag on and the threshold reached, disables the channel -- except
// email when it is the user's only usable channel, which is kept and surfaced
// as a warning instead.
//
// The write is an upsert on the unique (user, channel, device_kind, device_id)
// target, not load-then-Save: two first failures at the same moment both see no
// row, and a plain Save would have the second INSERT lose to
// idx_notification_channel_health_target (issue #3416). A failure increments
// the stored counter atomically, so a concurrent failure can never lose an
// increment.
func recordChannelOutcome(ctx context.Context, db *gorm.DB, cfg config.Config, user models.User, ch models.NotificationChannel, t ChannelTarget, deliveryErr error) {
	st, err := loadChannelState(db, user.ID, ch, t)
	if err != nil {
		logger.Ctx(ctx).Warn().Err(err).Uint("user_id", user.ID).Msg("Failed to load notification channel state")
		return
	}
	now := Now()
	if st == nil {
		st = &models.NotificationChannelState{UserID: user.ID, Channel: string(ch), TargetKind: t.Kind, TargetID: t.ID}
	}
	updates := map[string]any{"updated_at": now}
	if deliveryErr == nil {
		st.ConsecutiveFailures = 0
		st.LastSuccessAt = &now
		st.DisabledAt = nil
		updates["consecutive_failures"] = 0
		updates["last_success_at"] = st.LastSuccessAt
		updates["disabled_at"] = nil
	} else {
		st.ConsecutiveFailures++
		st.LastFailureAt = &now
		st.LastFailureReason, st.LastFailureStatus = classifyDeliveryError(deliveryErr)
		updates["consecutive_failures"] = gorm.Expr("consecutive_failures + 1")
		updates["last_failure_at"] = st.LastFailureAt
		updates["last_failure_reason"] = st.LastFailureReason
		updates["last_failure_status"] = st.LastFailureStatus
		if cfg.NotificationAutoDisable && st.DisabledAt == nil &&
			st.ConsecutiveFailures >= NotificationAutoDisableThreshold &&
			(ch != models.ChannelEmail || otherChannelUsable(db, cfg, user, ch)) {
			st.DisabledAt = &now
			updates["disabled_at"] = now
			logger.Ctx(ctx).Warn().
				Str(logger.FieldEvent, "notification_channel_disabled").
				Str(logger.FieldComponent, logger.ComponentNotify).
				Str("channel", string(ch)).
				Str("reason", st.LastFailureReason).
				Int("consecutive_failures", st.ConsecutiveFailures).
				Msg("notification channel disabled after repeated failures")
		}
	}
	// The loaded row's ID is deliberately dropped: a fresh row inserts (ID 0)
	// and an existing row conflicts on the unique target index and takes the
	// atomic update instead.
	row := *st
	row.ID = 0
	res := db.Clauses(clause.OnConflict{
		Columns:   []clause.Column{{Name: "user_id"}, {Name: "channel"}, {Name: "device_kind"}, {Name: "device_id"}},
		DoUpdates: clause.Assignments(updates),
	}).Create(&row)
	if res.Error != nil {
		logger.Ctx(ctx).Warn().Err(res.Error).Uint("user_id", user.ID).Msg("Failed to save notification channel state")
	}
}

// otherChannelUsable reports whether the user has an enabled channel other than
// `except` that is not itself disabled.
func otherChannelUsable(db *gorm.DB, cfg config.Config, user models.User, except models.NotificationChannel) bool {
	for _, s := range notificationSenders {
		ch := s.Channel()
		if ch == except || !s.Enabled(db, cfg, user) {
			continue
		}
		if ch != models.ChannelPush {
			return true
		}
		if pushHasUsableDevice(db, cfg, user.ID) {
			return true
		}
	}
	return false
}

// pushHasUsableDevice reports whether at least one registered push device is
// not disabled and has a sender on this server (an APNs device only counts
// once a relay URL is configured).
func pushHasUsableDevice(db *gorm.DB, cfg config.Config, userID uint) bool {
	var subs []models.PushSubscription
	var devs []models.DeviceRegistration
	if db.Where("user_id = ?", userID).Find(&subs).Error != nil ||
		db.Where("user_id = ?", userID).Find(&devs).Error != nil {
		return true // cannot tell; err on the side of "usable"
	}
	for _, s := range subs {
		if !isChannelDisabled(db, cfg, userID, models.ChannelPush, ChannelTarget{TargetKindWeb, s.ID}) {
			return true
		}
	}
	for _, d := range devs {
		target := deviceChannelTarget(d)
		if target.Kind == TargetKindAPNS && !apnsRelayConfigured(cfg) {
			continue
		}
		if !isChannelDisabled(db, cfg, userID, models.ChannelPush, target) {
			return true
		}
	}
	return false
}

// deleteChannelState removes one health row (a push device was removed).
func deleteChannelState(db *gorm.DB, userID uint, t ChannelTarget) {
	if err := db.Where("user_id = ? AND channel = ? AND device_kind = ? AND device_id = ?",
		userID, string(models.ChannelPush), t.Kind, t.ID).Delete(&models.NotificationChannelState{}).Error; err != nil {
		logger.Warn().Err(err).Uint("user_id", userID).Msg("Failed to delete notification channel state")
	}
}

// deleteChannelHealth removes a user's whole-channel health row (issue #3411).
// Unlike a push device's row, which is removed with the device, this is for a
// channel whose destination the user just changed: the row describes the OLD
// URL/topic/token, so keeping it would leave a fixed channel auto-disabled (or
// "failing") on evidence about something that no longer exists. The row is
// deleted rather than reset, so the health view says "no data yet" until the
// next run, which is accurate for a new destination.
func deleteChannelHealth(db *gorm.DB, userID uint, ch models.NotificationChannel) error {
	return db.Where("user_id = ? AND channel = ? AND device_kind = ? AND device_id = ?",
		userID, string(ch), "", 0).Delete(&models.NotificationChannelState{}).Error
}

// DeleteNotificationChannelStates removes every health row of a user (account
// deletion).
func DeleteNotificationChannelStates(db *gorm.DB, userID uint) error {
	return db.Where("user_id = ?", userID).Delete(&models.NotificationChannelState{}).Error
}

// ---------------------------------------------------------------------------
// User-facing view
// ---------------------------------------------------------------------------

// EmailBounceHandlingUnavailable records the issue #3157 decision: neither
// provider's bounce/complaint signal is consumed. Resend reports them through
// signed webhooks and SMTP through asynchronous DSN mail; both would need an
// inbound surface this server does not expose. Delivery health therefore
// covers what the send call itself reports (a rejected or unreachable send).
const EmailBounceHandlingUnavailable = "unavailable"

// ChannelDeviceHealth is the health of one push device.
type ChannelDeviceHealth struct {
	Kind                string         `json:"kind"`
	ID                  uint           `json:"id"`
	Label               string         `json:"label"`
	State               string         `json:"state"`
	ConsecutiveFailures int            `json:"consecutive_failures"`
	LastSuccessAt       *time.Time     `json:"last_success_at"`
	LastFailureAt       *time.Time     `json:"last_failure_at"`
	Reason              string         `json:"reason"`
	ReasonParams        map[string]any `json:"reason_params"`
	DisabledAt          *time.Time     `json:"disabled_at"`
}

// UserChannelHealth is the health of one channel for one user.
type UserChannelHealth struct {
	Channel             string                `json:"channel"`
	Enabled             bool                  `json:"enabled"`
	State               string                `json:"state"`
	ConsecutiveFailures int                   `json:"consecutive_failures"`
	LastSuccessAt       *time.Time            `json:"last_success_at"`
	LastFailureAt       *time.Time            `json:"last_failure_at"`
	Reason              string                `json:"reason"`
	ReasonParams        map[string]any        `json:"reason_params"`
	DisabledAt          *time.Time            `json:"disabled_at"`
	OnlyEnabledChannel  bool                  `json:"only_enabled_channel"`
	Devices             []ChannelDeviceHealth `json:"devices"`
}

// UserNotificationHealth is GET /notifications/health.
type UserNotificationHealth struct {
	AutoDisableEnabled  bool                `json:"auto_disable_enabled"`
	FailingThreshold    int                 `json:"failing_threshold"`
	DisableThreshold    int                 `json:"disable_threshold"`
	EmailBounceHandling string              `json:"email_bounce_handling"`
	Channels            []UserChannelHealth `json:"channels"`
}

func channelStateOf(cfg config.Config, st *models.NotificationChannelState) string {
	switch {
	case st == nil:
		return ChannelStateOK
	case st.DisabledAt != nil && cfg.NotificationAutoDisable:
		return ChannelStateDisabled
	case st.ConsecutiveFailures >= NotificationFailingThreshold:
		return ChannelStateFailing
	}
	return ChannelStateOK
}

func reasonParams(st *models.NotificationChannelState) map[string]any {
	p := map[string]any{}
	if st != nil && st.LastFailureStatus > 0 {
		p["status"] = st.LastFailureStatus
	}
	return p
}

func laterOf(a, b *time.Time) *time.Time {
	if a == nil {
		return b
	}
	if b == nil || a.After(*b) {
		return a
	}
	return b
}

func fillChannelFromState(h *UserChannelHealth, cfg config.Config, st *models.NotificationChannelState) {
	h.State = channelStateOf(cfg, st)
	h.ReasonParams = reasonParams(st)
	if st == nil {
		return
	}
	h.ConsecutiveFailures = st.ConsecutiveFailures
	h.LastSuccessAt = st.LastSuccessAt
	h.LastFailureAt = st.LastFailureAt
	if st.ConsecutiveFailures > 0 {
		h.Reason = st.LastFailureReason
	}
	if h.State == ChannelStateDisabled {
		h.DisabledAt = st.DisabledAt
	}
}

// GetUserNotificationHealth builds the per-user health view. Only channels the
// user has set up (or that already have a health row) are listed.
func GetUserNotificationHealth(db *gorm.DB, cfg config.Config, user models.User) (UserNotificationHealth, error) {
	out := UserNotificationHealth{
		AutoDisableEnabled:  cfg.NotificationAutoDisable,
		FailingThreshold:    NotificationFailingThreshold,
		DisableThreshold:    NotificationAutoDisableThreshold,
		EmailBounceHandling: EmailBounceHandlingUnavailable,
		Channels:            []UserChannelHealth{},
	}

	var rows []models.NotificationChannelState
	if err := db.Where("user_id = ?", user.ID).Find(&rows).Error; err != nil {
		return out, err
	}
	byKey := map[string]*models.NotificationChannelState{}
	for i := range rows {
		r := &rows[i]
		byKey[r.Channel+"|"+r.TargetKind+"|"+strconv.FormatUint(uint64(r.TargetID), 10)] = r
	}
	lookup := func(ch models.NotificationChannel, t ChannelTarget) *models.NotificationChannelState {
		return byKey[string(ch)+"|"+t.Kind+"|"+strconv.FormatUint(uint64(t.ID), 10)]
	}

	nc, err := GetNotificationConfigForUser(db, user.ID)
	if err != nil {
		return out, err
	}

	for _, ch := range models.AllNotificationChannels {
		h := UserChannelHealth{Channel: string(ch), Devices: []ChannelDeviceHealth{}, ReasonParams: map[string]any{}}
		st := lookup(ch, ChannelTarget{})
		switch ch {
		case models.ChannelEmail:
			if (!cfg.EmailEnabled() || user.Email == "") && st == nil {
				continue
			}
			h.Enabled = true
			fillChannelFromState(&h, cfg, st)
			h.OnlyEnabledChannel = !otherChannelUsable(db, cfg, user, ch)
		case models.ChannelNtfy:
			configured := nc != nil && nc.NtfyURL != "" && nc.NtfyTopic != ""
			if !configured && st == nil {
				continue
			}
			h.Enabled = configured && user.NotifyNtfy
			fillChannelFromState(&h, cfg, st)
		case models.ChannelGotify:
			configured := nc != nil && nc.GotifyURL != "" && nc.HasGotifyToken()
			if !configured && st == nil {
				continue
			}
			h.Enabled = configured && user.NotifyGotify
			fillChannelFromState(&h, cfg, st)
		case models.ChannelPush:
			var subs []models.PushSubscription
			if err := db.Where("user_id = ?", user.ID).Order("id").Find(&subs).Error; err != nil {
				return out, err
			}
			var devs []models.DeviceRegistration
			if err := db.Where("user_id = ?", user.ID).Order("id").Find(&devs).Error; err != nil {
				return out, err
			}
			if len(subs)+len(devs) == 0 {
				continue
			}
			h.Enabled = user.NotifyPush
			for _, s := range subs {
				h.Devices = append(h.Devices, deviceHealth(cfg, TargetKindWeb, s.ID, s.DeviceLabel, lookup(ch, ChannelTarget{TargetKindWeb, s.ID})))
			}
			for _, d := range devs {
				target := deviceChannelTarget(d)
				h.Devices = append(h.Devices, deviceHealth(cfg, target.Kind, d.ID, d.DeviceLabel, lookup(ch, target)))
			}
			aggregatePush(&h)
		}
		out.Channels = append(out.Channels, h)
	}
	return out, nil
}

func deviceHealth(cfg config.Config, kind string, id uint, label string, st *models.NotificationChannelState) ChannelDeviceHealth {
	d := ChannelDeviceHealth{Kind: kind, ID: id, Label: label, State: channelStateOf(cfg, st), ReasonParams: reasonParams(st)}
	if st == nil {
		return d
	}
	d.ConsecutiveFailures = st.ConsecutiveFailures
	d.LastSuccessAt = st.LastSuccessAt
	d.LastFailureAt = st.LastFailureAt
	if st.ConsecutiveFailures > 0 {
		d.Reason = st.LastFailureReason
	}
	if d.State == ChannelStateDisabled {
		d.DisabledAt = st.DisabledAt
	}
	return d
}

// aggregatePush rolls the device rows up to one push-channel row: disabled when
// every device is, failing when any is failing or disabled.
func aggregatePush(h *UserChannelHealth) {
	h.State = ChannelStateOK
	disabled := 0
	var worst *ChannelDeviceHealth
	for i := range h.Devices {
		d := &h.Devices[i]
		h.LastSuccessAt = laterOf(h.LastSuccessAt, d.LastSuccessAt)
		h.LastFailureAt = laterOf(h.LastFailureAt, d.LastFailureAt)
		if d.ConsecutiveFailures > h.ConsecutiveFailures {
			h.ConsecutiveFailures = d.ConsecutiveFailures
		}
		if d.State == ChannelStateDisabled {
			disabled++
		}
		if d.State != ChannelStateOK && (worst == nil || d.ConsecutiveFailures > worst.ConsecutiveFailures) {
			worst = d
		}
	}
	switch {
	case disabled == len(h.Devices):
		h.State = ChannelStateDisabled
		h.DisabledAt = worst.DisabledAt
	case worst != nil:
		h.State = ChannelStateFailing
	}
	if worst != nil {
		h.Reason = worst.Reason
		h.ReasonParams = worst.ReasonParams
	}
}

// ---------------------------------------------------------------------------
// Re-enable
// ---------------------------------------------------------------------------

// ErrChannelTargetNotFound is returned when a re-enable names a push device the
// user does not own (or that no longer exists).
var ErrChannelTargetNotFound = errors.New("notification channel target not found")

// ReenableNotificationChannel clears the channel's (or one device's) failure
// state and sends a test through it, recording the test as the first outcome.
// The returned error is the test's failure (nil when the test went out); the
// state is cleared either way, so a failing test starts a fresh count.
// ErrChannelTargetNotFound is returned, without touching anything, when the
// named device is not the user's.
func ReenableNotificationChannel(ctx context.Context, db *gorm.DB, cfg config.Config, user models.User, ch models.NotificationChannel, t ChannelTarget) (testErr error, err error) {
	lang := notificationLanguage(user)
	title := i18n.T(lang, "notifications.testTitle")
	message := i18n.T(lang, "notifications.testBody")

	reset := func(q *gorm.DB) error { return q.Delete(&models.NotificationChannelState{}).Error }
	base := db.Where("user_id = ? AND channel = ?", user.ID, string(ch))

	switch ch {
	case models.ChannelEmail:
		if err := reset(base); err != nil {
			return nil, err
		}
		if !cfg.EmailEnabled() || user.Email == "" {
			testErr = errors.New("email is not configured")
		} else {
			testErr = SendEmail(ctx, cfg, EmailMessage{To: user.Email, Subject: title, HTML: "<p>" + html.EscapeString(message) + "</p>"})
		}
		recordChannelOutcome(ctx, db, cfg, user, ch, ChannelTarget{}, testErr)
		return testErr, nil

	case models.ChannelNtfy, models.ChannelGotify:
		if err := reset(base); err != nil {
			return nil, err
		}
		testErr = TestNotificationChannel(ctx, db, cfg, user, ch)
		recordChannelOutcome(ctx, db, cfg, user, ch, ChannelTarget{}, testErr)
		return testErr, nil

	case models.ChannelPush:
		return reenablePush(ctx, db, cfg, user, t, title, message)
	}
	return nil, errors.New("unsupported notification channel")
}

func reenablePush(ctx context.Context, db *gorm.DB, cfg config.Config, user models.User, t ChannelTarget, title, message string) (testErr, err error) {
	base := db.Where("user_id = ? AND channel = ?", user.ID, string(models.ChannelPush))
	switch t.Kind {
	case TargetKindWeb:
		var sub models.PushSubscription
		if err := db.Where("id = ? AND user_id = ?", t.ID, user.ID).Take(&sub).Error; err != nil {
			if errors.Is(err, gorm.ErrRecordNotFound) {
				return nil, ErrChannelTargetNotFound
			}
			return nil, err
		}
		if err := base.Where("device_kind = ? AND device_id = ?", t.Kind, t.ID).Delete(&models.NotificationChannelState{}).Error; err != nil {
			return nil, err
		}
		vapidPublic, vapidPrivate, kerr := GetVAPIDKeys(db)
		if kerr != nil {
			return nil, kerr
		}
		stale, serr := sendPushMessage(db, cfg, user, sub, vapidPublic, vapidPrivate, title, message, "")
		if serr == nil && stale {
			serr = errors.New("push subscription is no longer valid (status 410)")
		}
		recordChannelOutcome(ctx, db, cfg, user, models.ChannelPush, t, serr)
		return serr, nil

	case TargetKindFCM:
		var dev models.DeviceRegistration
		if err := db.Where("id = ? AND user_id = ? AND client = ?", t.ID, user.ID, string(models.PushClientFCM)).Take(&dev).Error; err != nil {
			if errors.Is(err, gorm.ErrRecordNotFound) {
				return nil, ErrChannelTargetNotFound
			}
			return nil, err
		}
		if err := base.Where("device_kind = ? AND device_id = ?", t.Kind, t.ID).Delete(&models.NotificationChannelState{}).Error; err != nil {
			return nil, err
		}
		sa, lerr := LoadFCMServiceAccount(cfg.FCMServiceAccountFile)
		if lerr != nil || sa == nil {
			serr := errors.New("mobile push delivery is not configured on this server")
			recordChannelOutcome(ctx, db, cfg, user, models.ChannelPush, t, serr)
			return serr, nil
		}
		return testFCMDevice(ctx, db, cfg, user, dev, sa, title, message), nil

	case TargetKindAPNS:
		var dev models.DeviceRegistration
		if err := db.Where("id = ? AND user_id = ? AND client = ?", t.ID, user.ID, string(models.PushClientAPNS)).Take(&dev).Error; err != nil {
			if errors.Is(err, gorm.ErrRecordNotFound) {
				return nil, ErrChannelTargetNotFound
			}
			return nil, err
		}
		if err := base.Where("device_kind = ? AND device_id = ?", t.Kind, t.ID).Delete(&models.NotificationChannelState{}).Error; err != nil {
			return nil, err
		}
		if !apnsRelayConfigured(cfg) {
			serr := errors.New("APNs relay is not configured on this server")
			recordChannelOutcome(ctx, db, cfg, user, models.ChannelPush, t, serr)
			return serr, nil
		}
		return testAPNSDevice(ctx, db, cfg, user, dev, title, message), nil
	}

	// No target: re-enable every device of the channel and test them together.
	if err := base.Delete(&models.NotificationChannelState{}).Error; err != nil {
		return nil, err
	}
	var subs []models.PushSubscription
	if err := db.Where("user_id = ?", user.ID).Find(&subs).Error; err != nil {
		return nil, err
	}
	var devs []models.DeviceRegistration
	if err := db.Where("user_id = ?", user.ID).Find(&devs).Error; err != nil {
		return nil, err
	}
	var first error
	attempted := false
	for _, s := range subs {
		attempted = true
		terr, perr := reenablePush(ctx, db, cfg, user, ChannelTarget{TargetKindWeb, s.ID}, title, message)
		if perr != nil {
			return nil, perr
		}
		if first == nil {
			first = terr
		}
	}
	if len(devs) > 0 {
		fcmAccount, fcmErr := LoadFCMServiceAccount(cfg.FCMServiceAccountFile)
		if fcmErr != nil {
			logger.Warn().Err(fcmErr).Msg("FCM service account misconfigured; mobile push test skipped")
		}
		for _, d := range devs {
			switch models.PushClient(d.Client) {
			case models.PushClientAPNS:
				if !apnsRelayConfigured(cfg) {
					logger.Debug().Uint("device_id", d.ID).Msg("APNS relay is not configured; skipping mobile push device")
					continue
				}
				attempted = true
				terr := testAPNSDevice(ctx, db, cfg, user, d, title, message)
				if first == nil {
					first = terr
				}
			case models.PushClientFCM:
				if fcmAccount == nil {
					logger.Debug().Uint("device_id", d.ID).Msg("FCM is not configured; skipping mobile push device")
					continue
				}
				attempted = true
				terr := testFCMDevice(ctx, db, cfg, user, d, fcmAccount, title, message)
				if first == nil {
					first = terr
				}
			}
		}
	}
	if len(subs)+len(devs) == 0 {
		first = errors.New("no push devices registered")
	} else if !attempted && len(devs) > 0 {
		first = errors.New("mobile push delivery is not configured on this server")
	}
	return first, nil
}

func testFCMDevice(ctx context.Context, db *gorm.DB, cfg config.Config, user models.User, dev models.DeviceRegistration, sa *fcmServiceAccount, title, message string) error {
	stale, serr := sendFCMMessage(ctx, cfg, sa, dev.Token, title, message, nil)
	if serr == nil && stale {
		serr = errors.New("device registration is no longer valid (status 404)")
	}
	recordChannelOutcome(ctx, db, cfg, user, models.ChannelPush, deviceChannelTarget(dev), serr)
	return serr
}

func testAPNSDevice(ctx context.Context, db *gorm.DB, cfg config.Config, user models.User, dev models.DeviceRegistration, title, message string) error {
	stale, serr := sendAPNSMessage(ctx, cfg, dev.Token, title, message, nil)
	if serr == nil && stale {
		serr = errors.New("device registration is no longer valid (status 410)")
	}
	recordChannelOutcome(ctx, db, cfg, user, models.ChannelPush, deviceChannelTarget(dev), serr)
	return serr
}
