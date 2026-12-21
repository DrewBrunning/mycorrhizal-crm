package models

import (
	"time"

	"gorm.io/gorm"
)

// NotificationChannel is the wire name of one reminder delivery channel.
// The allowed set must stay in step with the frontend's channel list
// (frontend/src/api/notifications.ts and NotificationSettings.tsx) — there is
// no dynamic type-list endpoint in this codebase, by design.
type NotificationChannel string

const (
	ChannelEmail  NotificationChannel = "email"
	ChannelNtfy   NotificationChannel = "ntfy"
	ChannelGotify NotificationChannel = "gotify"
	ChannelPush   NotificationChannel = "push"
)

// AllNotificationChannels is the complete registry of channels, in dispatch
// order (email first, then the push-style channels). Keep in sync with the
// CHECK constraint in migration 000013 and the frontend copies.
var AllNotificationChannels = []NotificationChannel{
	ChannelEmail,
	ChannelNtfy,
	ChannelGotify,
	ChannelPush,
}

// NotificationDelivery records one reminder's delivery state for one channel,
// mirroring WebhookDelivery. A reminder is "due" for a channel when no row
// exists with that reminder_id + channel + status='sent'; a 'failed' row
// leaves it due so the next run retries.
//
// Hard-delete (an accessory of its reminder — not independently meaningful,
// per the T26 join/edge rule). The reminder FK cascades on hard delete; soft
// deletes are cleaned manually by the controllers' cascade (see
// deleteReminderDeliveries).
type NotificationDelivery struct {
	ID         uint       `gorm:"primaryKey" json:"id"`
	CreatedAt  time.Time  `json:"created_at"`
	UpdatedAt  time.Time  `json:"updated_at"`
	ReminderID uint       `gorm:"not null;index" json:"reminder_id"`
	Channel    string     `gorm:"not null;size:16;index" json:"channel"`
	SentAt     *time.Time `json:"sent_at"` // NULL means not yet delivered
	Status     string     `gorm:"not null;default:'pending'" json:"status"`
	Error      *string    `json:"error,omitempty"`
}

// NotificationConfig holds a user's connection settings for the push-style
// channels. Same shape/pattern as ImmichConfig (the exception where a
// small typed per-user config table is right): soft-deletes, and the real
// uniqueness is the migration's PARTIAL index (000013: WHERE deleted_at IS
// NULL) so a removed config can be re-created. The Gotify token is stored
// encrypted via services/credential_crypto.go and never returned by the API.
type NotificationConfig struct {
	gorm.Model
	UserID uint `gorm:"not null;index" json:"-"`

	NtfyURL   string `gorm:"column:ntfy_url;not null;default:''" json:"ntfy_url"`
	NtfyTopic string `gorm:"column:ntfy_topic;not null;default:''" json:"ntfy_topic"`
	// NtfyTokenEncrypted is the optional ntfy access token (issue #2339),
	// encrypted like the Gotify token and never returned by the API.
	NtfyTokenEncrypted string `gorm:"column:ntfy_token_encrypted;not null;default:''" json:"-"`

	GotifyURL            string `gorm:"column:gotify_url;not null;default:''" json:"gotify_url"`
	GotifyTokenEncrypted string `gorm:"column:gotify_token_encrypted;not null;default:''" json:"-"`
}

// NotificationConfigInput is the DTO for creating/updating a NotificationConfig
// plus the per-user channel toggles (which live on users, not on the config
// row). GotifyToken is write-only: empty means "keep the stored token
// unchanged". URLs are optional (a user may use only one push-style channel)
// but, when present, must be valid http(s) URLs.
//
// The URLs use `httpurl` (T41's allowlist), not `safeurl` (the older
// four-scheme blocklist): these are targets the *server* posts to, so "not one
// of four known-dangerous schemes" is the wrong bar — only http/https can ever
// be dispatched. This is the outer gate; `normalizeNotificationURL` in
// services/notification_service.go still re-checks scheme and host, since it
// also enforces the non-empty host that a tag cannot express.
type NotificationConfigInput struct {
	NtfyURL   string `json:"ntfy_url" validate:"max=2000,httpurl"`
	NtfyTopic string `json:"ntfy_topic" validate:"max=200"`
	NtfyToken string `json:"ntfy_token" validate:"max=512"`
	// ClearNtfyToken removes the stored ntfy token (an empty NtfyToken alone
	// means "keep"); it wins over a non-empty NtfyToken.
	ClearNtfyToken bool   `json:"clear_ntfy_token,omitempty"`
	GotifyURL      string `json:"gotify_url" validate:"max=2000,httpurl"`
	GotifyToken    string `json:"gotify_token" validate:"max=512"`
	NotifyNtfy     *bool  `json:"notify_ntfy,omitempty"`
	NotifyGotify   *bool  `json:"notify_gotify,omitempty"`
	NotifyPush     *bool  `json:"notify_push,omitempty"`
}

// HasNtfyToken reports whether a usable (non-empty) encrypted ntfy token is stored.
func (c *NotificationConfig) HasNtfyToken() bool {
	return c.NtfyTokenEncrypted != ""
}

// HasGotifyToken reports whether a usable (non-empty) encrypted token is stored.
func (c *NotificationConfig) HasGotifyToken() bool {
	return c.GotifyTokenEncrypted != ""
}

// PushSubscription is one device registered for Web Push via the browser Push
// API. Endpoint is the push service URL the browser handed us; p256dh/auth are
// the subscription's encryption keys.
//
// Hard-delete (transient device state, not user-authored content — a stale
// subscription is auto-removed when the push service reports 404/410, and
// tombstones would accumulate for nothing). No DeletedAt field; ID is explicit
// so the JSON response is the clean {id, created_at, ...} shape the API
// clients expect (gorm.Model's embedded fields serialize as capitalized Go
// names).
type PushSubscription struct {
	ID          uint      `gorm:"primaryKey" json:"id"`
	CreatedAt   time.Time `json:"created_at"`
	UpdatedAt   time.Time `json:"updated_at"`
	UserID      uint      `gorm:"not null;index" json:"-"`
	Endpoint    string    `gorm:"not null" json:"endpoint"`
	P256dh      string    `gorm:"not null" json:"p256dh"`
	Auth        string    `gorm:"not null" json:"auth"`
	DeviceLabel string    `gorm:"not null;default:''" json:"device_label"`
}

// PushSubscriptionInput is the DTO for registering a browser Push subscription.
// Endpoint is `httpurl` for the same reason as NotificationConfigInput's URLs —
// it is a server-dispatched target, and every real push service hands out an
// https URL.
type PushSubscriptionInput struct {
	Endpoint    string `json:"endpoint" validate:"required,max=2000,httpurl"`
	P256dh      string `json:"p256dh" validate:"required,max=1024"`
	Auth        string `json:"auth" validate:"required,max=1024"`
	DeviceLabel string `json:"device_label" validate:"max=200"`
}

// PushClient is the wire name of one mobile push platform. The registration
// API is deliberately platform-agnostic: a client identifies itself by string
// so an iOS client can register APNS tokens against the same endpoint without
// a contract change (M2). Delivery dispatch keys on this value; fcm has a
// sender implementation, while apns registrations are accepted and stored but
// not delivered by the server today (the admin health view reports them as
// undeliverable, issue #3843).
type PushClient string

const (
	// PushClientFCM is Firebase Cloud Messaging (Android).
	PushClientFCM PushClient = "fcm"
	// PushClientAPNS is Apple Push Notification Service (iOS) — accepted and
	// stored at registration, but not delivered by the server (issue #3843).
	PushClientAPNS PushClient = "apns"
)

// AllPushClients is the complete registry of accepted mobile push clients, in
// dispatch order. Keep in sync with the CHECK constraint in migration 000019
// and any frontend copies (there is no dynamic type-list endpoint, by design).
var AllPushClients = []PushClient{
	PushClientFCM,
	PushClientAPNS,
}

// DeviceRegistration is one mobile device registered for platform push
// (FCM delivered today; APNS accepted and stored but undeliverable). Token is
// the platform push service's device token; Client identifies the platform.
// Unlike PushSubscription, the registration is just a token + client — there
// are no encryption keys to store, the platform push service does the message
// encryption.
//
// Hard-delete (transient device state, not user-authored content — a stale
// registration is auto-removed when the push service reports the token dead,
// and tombstones would accumulate for nothing). No DeletedAt field; ID is
// explicit so the JSON response is the clean {id, created_at, ...} shape the
// API clients expect.
//
// The unique key is (client, token), not (user_id, client, token) — see
// migration 000019's comment. Re-registering an existing token reassigns the
// row's UserID rather than creating a second row for the new owner.
type DeviceRegistration struct {
	ID          uint      `gorm:"primaryKey" json:"id"`
	CreatedAt   time.Time `json:"created_at"`
	UpdatedAt   time.Time `json:"updated_at"`
	UserID      uint      `gorm:"not null;index" json:"-"`
	Token       string    `gorm:"not null" json:"token"`
	Client      string    `gorm:"not null;size:16" json:"client"`
	DeviceLabel string    `gorm:"not null;default:''" json:"device_label"`
}

// DeviceRegistrationInput is the DTO for registering a mobile device push
// token. Client is restricted to the known push platforms (fcm, apns); Token
// is opaque but bounded. An apns registration is stored for forward
// compatibility but is not delivered to (issue #3843).
type DeviceRegistrationInput struct {
	Token       string `json:"token" validate:"required,max=1024"`
	Client      string `json:"client" validate:"required,oneof=fcm apns"`
	DeviceLabel string `json:"device_label" validate:"max=200"`
}

// ServerSetting is one key/value row in the server-global settings store
// (currently: the generated Web Push VAPID keypair).
type ServerSetting struct {
	Key   string `gorm:"primaryKey" json:"key"`
	Value string `gorm:"not null" json:"-"`
}

// NotificationChannelState is the delivery-health record for one user's
// channel, or for one push device of that channel (issue #3157): consecutive
// failed delivery runs, last success/failure, and (when the operator enabled
// NOTIFICATION_AUTO_DISABLE) when the channel was switched off after repeated
// failures. It carries an error CLASS and an HTTP status only -- never a
// token, endpoint, topic, address or message body.
//
// TargetKind/TargetID are ”/0 for the whole-channel rows (email, ntfy,
// Gotify) and 'web'/'fcm' plus the push_subscriptions / device_registrations
// id for one push device. Hard-delete: transient operational state, removed
// with its device and with the user (migration 000100 also cascades on the
// user FK).
type NotificationChannelState struct {
	ID                  uint       `gorm:"primaryKey" json:"id"`
	CreatedAt           time.Time  `json:"created_at"`
	UpdatedAt           time.Time  `json:"updated_at"`
	UserID              uint       `gorm:"not null;index" json:"-"`
	Channel             string     `gorm:"not null;size:16" json:"channel"`
	TargetKind          string     `gorm:"column:device_kind;not null;default:''" json:"-"`
	TargetID            uint       `gorm:"column:device_id;not null;default:0" json:"-"`
	ConsecutiveFailures int        `gorm:"not null;default:0" json:"consecutive_failures"`
	LastSuccessAt       *time.Time `json:"last_success_at"`
	LastFailureAt       *time.Time `json:"last_failure_at"`
	LastFailureReason   string     `gorm:"not null;default:''" json:"last_failure_reason"`
	LastFailureStatus   int        `gorm:"not null;default:0" json:"last_failure_status"`
	DisabledAt          *time.Time `json:"disabled_at"`
}

// TableName maps to migration 000100's table.
func (NotificationChannelState) TableName() string { return "notification_channel_health" }
