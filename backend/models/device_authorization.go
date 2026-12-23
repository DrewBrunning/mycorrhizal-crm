package models

import (
	"strings"
	"time"
)

// Device-authorization (RFC 8628) flow parameters (issue #3440).
const (
	// DeviceAuthTTL is how long a started flow stays usable: the window in
	// which the user must approve and the client must collect its token.
	DeviceAuthTTL = 10 * time.Minute
	// DeviceAuthDefaultIntervalSeconds is the minimum polling interval handed
	// to the client (RFC 8628 §3.2 default).
	DeviceAuthDefaultIntervalSeconds = 5
	// DeviceAuthSlowDownStepSeconds is added to the interval each time the
	// client polls too fast (RFC 8628 §3.5 slow_down).
	DeviceAuthSlowDownStepSeconds = 5
	// DeviceAuthRetention is how long a flow is kept after it expires before
	// the scheduled device_auth_purge job hard-deletes it.
	DeviceAuthRetention = 24 * time.Hour
	// DeviceAuthVerificationPath is the web approval screen, relative to the
	// frontend origin.
	DeviceAuthVerificationPath = "/device"
	// DeviceAuthGrantType is the RFC 8628 §3.4 grant_type of a token request.
	DeviceAuthGrantType = "urn:ietf:params:oauth:grant-type:device_code"
)

// DeviceAuthorization status tokens. Expiry is derived from ExpiresAt and is
// never stored.
const (
	DeviceAuthStatusPending  = "pending"
	DeviceAuthStatusApproved = "approved"
	DeviceAuthStatusDenied   = "denied"
	DeviceAuthStatusConsumed = "consumed"
)

// DeviceAuthorization is one RFC 8628 device-authorization flow (issue
// #3440). Both codes are stored only as SHA-256 hashes; the plaintext codes
// are returned once to the client that started the flow. UserID is nil until a
// signed-in user approves or denies the flow; ApiTokenID names the single API
// token the flow minted. Rows are short-lived operational records and are
// hard-deleted (no deleted_at): a day after expiry by the device_auth_purge job, and
// with the account.
type DeviceAuthorization struct {
	ID              uint      `gorm:"primaryKey"`
	CreatedAt       time.Time `gorm:"not null"`
	UpdatedAt       time.Time `gorm:"not null"`
	DeviceCodeHash  string    `gorm:"not null;unique"`
	UserCodeHash    string    `gorm:"not null;unique"`
	ClientID        string    `gorm:"not null"`
	ClientName      string    `gorm:"not null"`
	Scopes          string    `gorm:"not null"`
	Status          string    `gorm:"not null;default:'pending'"`
	UserID          *uint
	ApiTokenID      *uint
	ExpiresAt       time.Time `gorm:"not null"`
	IntervalSeconds int       `gorm:"not null"`
	LastPolledAt    *time.Time
	DecidedAt       *time.Time
}

// ScopeList is the flow's requested API-token scopes, in canonical order.
func (d DeviceAuthorization) ScopeList() []string { return strings.Fields(d.Scopes) }

// Expired reports whether the flow is past its expiry at now.
func (d DeviceAuthorization) Expired(now time.Time) bool { return !now.Before(d.ExpiresAt) }
