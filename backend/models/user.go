package models

import (
	"time"

	"gorm.io/gorm"
)

// TimeFormats are the accepted users.time_format values (issue #1830).
var TimeFormats = []string{"auto", "12h", "24h"}

// IsValidTimeFormat reports whether v is an accepted time_format value.
func IsValidTimeFormat(v string) bool {
	for _, f := range TimeFormats {
		if v == f {
			return true
		}
	}
	return false
}

type User struct {
	gorm.Model
	Username   string `gorm:"unique" validate:"required,min=1,max=50,no_at_sign"`
	Password   string `validate:"required,min=8,strong_password"`
	Email      string `gorm:"unique" validate:"required,email"`
	Language   string `gorm:"default:'en'" json:"language" validate:"omitempty,oneof=en de it es fr nl"`
	DateFormat string `gorm:"default:'eu'" json:"date_format" validate:"omitempty,oneof=eu us iso ca eu-hyphen us-mmm us-mmmm eu-mmm eu-mmmm"`
	// TimeFormat is the user's 12/24-hour preference (issue #1830, migration
	// 000077): auto (platform/locale default) | 12h | 24h. Keep the oneof in
	// sync with UpdateTimeFormatInput (controllers) and the frontend
	// TIME_FORMATS list (frontend/src/timeFormat.ts).
	TimeFormat               string     `gorm:"default:'auto'" json:"time_format" validate:"omitempty,oneof=auto 12h 24h"`
	IsAdmin                  bool       `gorm:"default:false" json:"is_admin"`
	PasswordResetTokenHash   *string    `gorm:"column:password_reset_token_hash"`
	PasswordResetExpiresAt   *time.Time `gorm:"column:password_reset_expires_at"`
	PasswordResetRequestedAt *time.Time `gorm:"column:password_reset_requested_at"`
	EnabledContactFields     []string   `gorm:"type:text;serializer:json" json:"enabled_contact_fields"`
	// FavoriteCountries is the account's ordered favourite-countries list
	// (migration 000097, issue #3206): ISO 3166-1 alpha-2 codes the country
	// pickers float to the top. Display-only; NULL (never chosen) reads as
	// empty. Surfaced through /users/favorite-countries and /users/me, never
	// in the default user JSON.
	FavoriteCountries []string `gorm:"column:favorite_countries;type:text;serializer:json" json:"-"`
	// AllowDAVPassword lets this user authenticate CardDAV/CalDAV with the
	// account password when no second factor is enrolled. It is always
	// ignored once TOTP or a passkey is enrolled (issue #2010).
	AllowDAVPassword bool    `gorm:"column:allow_dav_password;not null" json:"allow_dav_password"`
	OIDCSubject      *string `gorm:"column:oidc_subject"`
	OIDCProvider     *string `gorm:"column:oidc_provider"`

	// TokenVersion is embedded in every JWT issued for this user and checked on
	// each authenticated request. Bumping it invalidates all outstanding tokens,
	// which is how a password change or reset ends existing sessions — JWTs are
	// stateless, so there is nothing else to revoke.
	TokenVersion uint `gorm:"not null;default:0" json:"-"`

	// N9 notification-channel toggles (migration 000013). Email stays gated
	// per-reminder by Reminder.ByMail for backwards compatibility; these toggle
	// the push-style channels globally for the user. A channel dispatches when
	// its toggle is on AND the user has a usable per-channel config.
	NotifyNtfy   bool `gorm:"column:notify_ntfy;not null;default:false" json:"notify_ntfy"`
	NotifyGotify bool `gorm:"column:notify_gotify;not null;default:false" json:"notify_gotify"`
	NotifyPush   bool `gorm:"column:notify_push;not null;default:false" json:"notify_push"`

	// Self-contact VCardUID — every user gets a contact representing themselves
	// on registration (migration 000018). Null for pre-existing users until
	// they create or are assigned one, or after they clear or delete it (the
	// automatic creation happens at most once; see SelfContactInitialized).
	// References contacts.vcard_uid.
	SelfContactVCardUID *string `gorm:"column:self_contact_vcard_uid" json:"self_contact_vcard_uid,omitempty"`

	// SelfContactInitialized records that this account has had a self contact,
	// or has chosen to have none (migration 000110, issue #3987).
	// EnsureSelfContact creates the automatic contact at most once: clearing
	// the pointer, deleting that contact or marking another one sets this flag,
	// and afterwards EnsureSelfContact is a no-op until the user marks a
	// contact. CRM-only bookkeeping, never exposed on the API or the Card.
	SelfContactInitialized bool `gorm:"column:self_contact_initialized;not null;default:false" json:"-"`

	// SelfContactAmbientSet records that choosing "This is me" is what turned
	// contacts.ambient on for the Me contact (migration 000082, issues
	// #2193/#2192). Unmarking clears that contact's ambient flag only when this
	// is true; a manual ambient edit on the Me contact, a change of Me, a delete
	// or a merge resets it. CRM-only: lives on the user, never on the Card.
	SelfContactAmbientSet bool `gorm:"column:self_contact_ambient_set;not null;default:false" json:"-"`

	// HideEmptyFields is the account-wide default for hide-empty display mode
	// (migration 000084, issue #1997): the contact detail view suppresses
	// fields that carry no value. A per-contact override
	// (ContactFieldOverride, HideEmptyOverrideKey) wins over it. Cosmetic
	// only; surfaced through the field-visibility endpoints, not the user JSON.
	HideEmptyFields bool `gorm:"column:hide_empty_fields;not null;default:false" json:"-"`

	// BirthdayFilterMode is the account's upcoming-birthdays filter (migration
	// 000104, issue #3441): all | include | exclude. The selected circles are
	// the circles with Circle.BirthdayFilter set. "all" (the default) is the
	// pre-filter behaviour. CRM-only preference; never on the Card.
	BirthdayFilterMode string `gorm:"column:birthday_filter_mode;not null;default:all" json:"-"`

	// N8 two-factor auth (migration 000024). TOTPSecretEncrypted holds the TOTP
	// shared secret AES-256-GCM encrypted at rest (services.EncryptCredential,
	// HKDF-derived from JWT_SECRET_KEY) — never plaintext. The secret is stored
	// when enrollment begins, so it may exist while TOTPEnabled is still false
	// (pending confirmation). TOTPEnabled is the single source of truth for
	// whether interactive login requires a second factor; CardDAV/API-token
	// auth is deliberately unaffected (those are scoped credentials).
	TOTPSecretEncrypted *string    `gorm:"column:totp_secret_encrypted" json:"-"`
	TOTPEnabled         bool       `gorm:"column:totp_enabled;not null;default:false" json:"-"`
	TOTPConfirmedAt     *time.Time `gorm:"column:totp_confirmed_at" json:"-"`

	// TOTPLastUsedStep is the RFC 6238 counter step (unix_seconds / 30) of the
	// most recently accepted TOTP code for this user — the single-use / anti-
	// replay guard (issue #873, RFC 6238 §5.2). A code is accepted only if its
	// step is strictly greater than this; services.BurnTOTPStep does the compare
	// and the write in one conditional UPDATE so a replay cannot race a first
	// use. Nil until the first code is spent. Migration 000054.
	TOTPLastUsedStep *int64 `gorm:"column:totp_last_used_step" json:"-"`
}
