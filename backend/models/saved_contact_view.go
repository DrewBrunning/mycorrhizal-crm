package models

import (
	"time"

	"github.com/google/uuid"
	"gorm.io/gorm"
)

// SavedContactView is a named, per-user saved combination of contact-list
// filters and sort order (issue #3835).
//
// UUID-string-primary-key entity following LinkFieldType: ID generated in
// BeforeCreate, soft-deleted (user-authored configuration, purged after the
// retention window). Live names are unique per user ignoring case (partial
// index, migration 000109).
type SavedContactView struct {
	ID        string         `gorm:"primarykey" json:"id"`
	CreatedAt time.Time      `json:"created_at"`
	UpdatedAt time.Time      `json:"updated_at"`
	DeletedAt gorm.DeletedAt `gorm:"index" json:"-"`

	UserID uint   `gorm:"not null;index" json:"-"`
	Name   string `gorm:"not null" json:"name"`

	Search string `gorm:"not null;default:''" json:"search"`
	// CircleID is deliberately not a foreign key: circles are hard-deleted and
	// the view outlives its circle.
	CircleID *string `gorm:"column:circle_id" json:"circle_id"`
	// CircleName is looked up by CircleID and owner at read time; it is nil
	// when the view has no circle or the circle no longer exists.
	CircleName      *string `gorm:"-" json:"circle_name"`
	Favorites       bool    `gorm:"not null;default:false" json:"favorites"`
	HasContactInfo  bool    `gorm:"column:has_contact_info;not null;default:false" json:"has_contact_info"`
	IncludeArchived bool    `gorm:"column:include_archived;not null;default:false" json:"include_archived"`
	Sort            string  `gorm:"not null;default:name" json:"sort"`
	SortOrder       string  `gorm:"column:sort_order;not null;default:asc" json:"order"`
}

// Saved contact view sort keys. Kept in step with the contact list's web sort
// control (name and updated_at) and SavedContactViewInput's oneof tag.
const (
	SavedContactViewSortName      = "name"
	SavedContactViewSortUpdatedAt = "updated_at"
)

// Saved contact view sort directions.
const (
	SavedContactViewOrderAsc  = "asc"
	SavedContactViewOrderDesc = "desc"
)

// BeforeCreate generates a UUID for new saved views, mirroring Circle's
// BeforeCreate.
func (v *SavedContactView) BeforeCreate(tx *gorm.DB) error {
	if v.ID == "" {
		v.ID = uuid.New().String()
	}
	return nil
}
