package models

import (
	"time"

	"github.com/google/uuid"
	"gorm.io/gorm"
)

// SavedContactView is a named, per-user saved combination of contact-list
// filters and sort order (issue #3835). It captures the structured list lens a
// user returns to ("favorites in Circle X, recently edited first"), not the
// search box or arbitrary columns.
//
// UUID-string-primary-key entity following Circle/Tag/Household: ID generated
// in BeforeCreate, hard-delete (a saved view is a small named configuration,
// not authored contact content with an undo window).
type SavedContactView struct {
	ID        string    `gorm:"primarykey" json:"id"`
	CreatedAt time.Time `json:"created_at"`
	UpdatedAt time.Time `json:"updated_at"`

	UserID uint   `gorm:"not null;index" json:"-"`
	Name   string `gorm:"not null" json:"name"`

	Search          string `gorm:"not null;default:''" json:"search"`
	Circle          string `gorm:"not null;default:''" json:"circle"`
	Favorites       bool   `gorm:"not null;default:false" json:"favorites"`
	HasContactInfo  bool   `gorm:"column:has_contact_info;not null;default:false" json:"has_contact_info"`
	IncludeArchived bool   `gorm:"column:include_archived;not null;default:false" json:"include_archived"`
	Sort            string `gorm:"not null;default:name" json:"sort"`
	SortOrder       string `gorm:"column:sort_order;not null;default:asc" json:"order"`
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
