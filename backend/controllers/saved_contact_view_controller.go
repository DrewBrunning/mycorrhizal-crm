package controllers

import (
	"errors"
	"net/http"
	"strings"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// savedContactViewNameTaken reports whether the user already has a saved view,
// other than exceptID ("" on create), whose name equals name case-insensitively
// (surrounding whitespace ignored) — the same app-level rule Circle's name
// check uses, backed by the case-insensitive unique index in migration 000109.
func savedContactViewNameTaken(tx *gorm.DB, userID uint, name, exceptID string) (bool, error) {
	var names []struct{ Name string }
	if err := tx.Model(&models.SavedContactView{}).Select("name").
		Where("user_id = ? AND id <> ?", userID, exceptID).Find(&names).Error; err != nil {
		return false, err
	}
	want := strings.TrimSpace(name)
	for _, n := range names {
		if strings.EqualFold(strings.TrimSpace(n.Name), want) {
			return true, nil
		}
	}
	return false, nil
}

// normalizeSavedContactViewInput trims and NFC-folds the free-text fields. The
// view name is required after trimming; the search term is normalized the same
// way the contact list normalizes ?search=.
func normalizeSavedContactViewInput(input *models.SavedContactViewInput) (string, *apperrors.AppError) {
	name := strings.TrimSpace(input.Name)
	if name == "" {
		return "", apperrors.ErrInvalidInput("name", "name is required").
			WithReason(apperrors.ReasonValidationRequired, map[string]any{"field": "name"})
	}
	input.Name = name
	input.Search = services.NormalizeSearchTerm(strings.TrimSpace(input.Search))
	return name, nil
}

// ListSavedContactViews returns the authenticated user's saved contact-list
// views (issue #3835). Small per-user configuration list — not paginated, like
// link field types. The key is always an array (frontend trap #8).
func ListSavedContactViews(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	views := make([]models.SavedContactView, 0)
	if err := db.Where("user_id = ?", userID).
		Order("name COLLATE NOCASE ASC, id ASC").
		Find(&views).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve saved views").WithError(err))
		return
	}

	c.JSON(http.StatusOK, gin.H{"saved_views": views})
}

// CreateSavedContactView creates a named saved view for the authenticated user.
// The stored row is scoped by the authenticated user's id; the body cannot
// choose an owner. A duplicate name for the same user is a checked 409.
func CreateSavedContactView(c *gin.Context) {
	input, err := middleware.GetValidated[models.SavedContactViewInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	name, appErr := normalizeSavedContactViewInput(input)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var view models.SavedContactView
	taken := false
	txErr := db.Transaction(func(tx *gorm.DB) error {
		var err error
		if taken, err = savedContactViewNameTaken(tx, userID, name, ""); err != nil || taken {
			return err
		}
		view = models.SavedContactView{
			UserID:          userID,
			Name:            name,
			Search:          input.Search,
			Circle:          input.Circle,
			Favorites:       input.Favorites,
			HasContactInfo:  input.HasContactInfo,
			IncludeArchived: input.IncludeArchived,
			Sort:            input.Sort,
			SortOrder:       input.Order,
		}
		return tx.Create(&view).Error
	})
	if txErr != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to save saved view").WithError(txErr))
		return
	}
	if taken {
		apperrors.AbortWithError(c, apperrors.ErrAlreadyExists("Saved view"))
		return
	}

	c.JSON(http.StatusCreated, gin.H{"message": "Saved view created", "saved_view": view})
}

// UpdateSavedContactView replaces a saved view's name and stored criteria.
// Ownership is enforced by the id+user_id lookup before the row is touched, so
// another user's exact id is an indistinguishable 404.
func UpdateSavedContactView(c *gin.Context) {
	id := c.Param("id")
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var view models.SavedContactView
	if err := db.Where("id = ? AND user_id = ?", id, userID).First(&view).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Saved view").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve saved view").WithError(err))
		}
		return
	}

	input, err := middleware.GetValidated[models.SavedContactViewInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	name, appErr := normalizeSavedContactViewInput(input)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	nameChanged := !strings.EqualFold(view.Name, name)
	view.Name = name
	view.Search = input.Search
	view.Circle = input.Circle
	view.Favorites = input.Favorites
	view.HasContactInfo = input.HasContactInfo
	view.IncludeArchived = input.IncludeArchived
	view.Sort = input.Sort
	view.SortOrder = input.Order

	taken := false
	txErr := db.Transaction(func(tx *gorm.DB) error {
		if nameChanged {
			var err error
			if taken, err = savedContactViewNameTaken(tx, userID, view.Name, view.ID); err != nil || taken {
				return err
			}
		}
		return tx.Save(&view).Error
	})
	if txErr != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to save saved view").WithError(txErr))
		return
	}
	if taken {
		apperrors.AbortWithError(c, apperrors.ErrAlreadyExists("Saved view"))
		return
	}

	c.JSON(http.StatusOK, view)
}

// DeleteSavedContactView hard-deletes one of the authenticated user's saved
// views. Ownership is enforced by the id+user_id lookup; a foreign id is 404.
func DeleteSavedContactView(c *gin.Context) {
	id := c.Param("id")
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var view models.SavedContactView
	if err := db.Where("id = ? AND user_id = ?", id, userID).First(&view).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Saved view").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve saved view").WithError(err))
		}
		return
	}

	if err := db.Delete(&view).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to delete saved view").WithError(err))
		return
	}

	c.JSON(http.StatusOK, gin.H{"message": "Saved view deleted"})
}
