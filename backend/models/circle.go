package models

import (
	"time"

	"github.com/google/uuid"
	"gorm.io/gorm"
)

// Circle is a social grouping — "how I know them / that they likely know
// each other" (docs/adrs/0001-neutral-hub-and-spoke-contact-model.md). Distinct
// from Tag (an attribute of the person, tag.go): a circle says something
// about *my* connection/context, not about the contact as an individual, so
// it has no standards projection.
//
// UUID-string-primary-key entity, following Household's exact template
// (household.go): ID generated in BeforeCreate, no soft-delete.
type Circle struct {
	ID        string    `gorm:"primarykey" json:"id"`
	CreatedAt time.Time `json:"created_at"`
	UpdatedAt time.Time `json:"updated_at"`

	UserID uint   `gorm:"not null;index" json:"-"`
	Name   string `gorm:"not null" json:"name"`

	// Description and Color are internal-only presentation metadata (issue
	// #1995): never on the neutral Card, CardDAV/CalDAV, or any export that
	// leaves the instance's own surfaces. Color is a models.CircleColors token
	// ("" = none), not arbitrary CSS, so web and Android themes stay consistent.
	Description string `gorm:"not null;default:''" json:"description"`
	Color       string `gorm:"not null;default:''" json:"color"`

	// BirthdayFilter marks the circle as selected in the owner's birthday
	// filter (migration 000104, issue #3441); User.BirthdayFilterMode says
	// whether selected circles are included or excluded. Written only through
	// PUT /users/me/birthday-filter and the account-bundle import, so it stays
	// off the circle API.
	BirthdayFilter bool `gorm:"column:birthday_filter;not null;default:false" json:"-"`
}

// CircleDescriptionMaxLen is the maximum rune length of Circle.Description.
const CircleDescriptionMaxLen = 500

// CircleColors is the fixed palette of Circle.Color tokens. Clients map each
// token to a theme-appropriate shade. Keep in step with CircleInput's oneof
// tag, openapi.yaml, and the web/Android palettes.
var CircleColors = []string{"red", "orange", "yellow", "green", "teal", "blue", "purple", "pink", "grey"}

// BeforeCreate generates a UUID for new Circles, mirroring Household's own
// BeforeCreate.
func (ci *Circle) BeforeCreate(tx *gorm.DB) error {
	if ci.ID == "" {
		ci.ID = uuid.New().String()
	}
	return nil
}

// CircleMember is the membership join ("members" — circle_members
// join → entity UUIDs), following HouseholdMember's exact template
// (household.go): uint primary key, no soft-delete, MemberVCardUID is a
// Contact.VCardUID (the graph invariant), unique per (circle, member).
type CircleMember struct {
	ID        uint      `gorm:"primarykey" json:"id"`
	CreatedAt time.Time `json:"created_at"`
	UpdatedAt time.Time `json:"updated_at"`

	CircleID string `gorm:"not null;index;uniqueIndex:idx_circle_member,priority:1" json:"circle_id"`
	UserID   uint   `gorm:"not null;index" json:"-"`

	// Explicit column name, matching HouseholdMember.MemberVCardUID's own
	// fix — GORM's default namer would otherwise split "VCardUID" into
	// v_card_uid, mismatching the raw-SQL migration's member_vcard_uid-style
	// column (a caught, documented bug, not a hypothetical here).
	MemberVCardUID string `gorm:"column:member_vcard_uid;not null;index;uniqueIndex:idx_circle_member,priority:2" json:"member_vcard_uid" validate:"required,uuid4"`
}

// IsValidCircleColor reports whether c is "" (no colour) or a CircleColors token.
func IsValidCircleColor(c string) bool {
	if c == "" {
		return true
	}
	for _, v := range CircleColors {
		if v == c {
			return true
		}
	}
	return false
}
