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

// savedContactViewNameIndex is the partial unique index from migration 000109,
// as SQLite names it in a constraint error.
const savedContactViewNameIndex = "idx_saved_contact_views_user_name"

// savedContactViewNameTaken reports whether the user already has a live saved
// view, other than exceptID ("" on create), whose name equals name ignoring case.
// strings.EqualFold folds all of Unicode, unlike the index's ASCII-only lower();
// callers run it in the same write transaction as the write it guards.
func savedContactViewNameTaken(tx *gorm.DB, userID uint, name, exceptID string) (bool, error) {
	var names []string
	if err := tx.Model(&models.SavedContactView{}).
		Where("user_id = ? AND id <> ?", userID, exceptID).Pluck("name", &names).Error; err != nil {
		return false, err
	}
	for _, n := range names {
		if strings.EqualFold(n, name) {
			return true, nil
		}
	}
	return false, nil
}

// normalizeSavedContactViewName trims and NFC-folds a view name; it must not be
// empty afterwards.
func normalizeSavedContactViewName(raw string) (string, *apperrors.AppError) {
	name := services.NormalizeSearchTerm(strings.TrimSpace(raw))
	if name == "" {
		return "", apperrors.ErrInvalidInput("name", "name is required").
			WithReason(apperrors.ReasonValidationRequired, map[string]any{"field": "name"})
	}
	return name, nil
}

// fillSavedContactViewCircleNames sets CircleName on every view whose circle
// still exists and belongs to userID, with one query for the whole slice.
func fillSavedContactViewCircleNames(db *gorm.DB, userID uint, views []models.SavedContactView) error {
	ids := make([]string, 0, len(views))
	for _, v := range views {
		if v.CircleID != nil {
			ids = append(ids, *v.CircleID)
		}
	}
	if len(ids) == 0 {
		return nil
	}
	var circles []models.Circle
	if err := db.Select("id", "name").Where("user_id = ? AND id IN ?", userID, ids).Find(&circles).Error; err != nil {
		return err
	}
	names := make(map[string]string, len(circles))
	for _, circle := range circles {
		names[circle.ID] = circle.Name
	}
	for i := range views {
		views[i].CircleName = nil
		if views[i].CircleID == nil {
			continue
		}
		if name, ok := names[*views[i].CircleID]; ok {
			views[i].CircleName = &name
		}
	}
	return nil
}

// abortSavedContactViewWrite maps a create/rename transaction error. A duplicate
// that slipped past the name check is caught by the unique index and answers the
// same 409.
func abortSavedContactViewWrite(c *gin.Context, err error) {
	var appErr *apperrors.AppError
	switch {
	case errors.As(err, &appErr):
		apperrors.AbortWithError(c, appErr)
	case strings.Contains(err.Error(), savedContactViewNameIndex):
		apperrors.AbortWithError(c, apperrors.ErrAlreadyExists("Saved view"))
	default:
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to save saved view").WithError(err))
	}
}

// findOwnSavedContactView loads a live view by id and owner; another user's id
// is the same 404 as a missing one.
func findOwnSavedContactView(db *gorm.DB, userID uint, id string) (models.SavedContactView, *apperrors.AppError) {
	var view models.SavedContactView
	if err := db.Where("id = ? AND user_id = ?", id, userID).First(&view).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			return view, apperrors.ErrNotFound("Saved view").WithDetails("id", id)
		}
		return view, apperrors.ErrDatabase("Failed to retrieve saved view").WithError(err)
	}
	return view, nil
}

// ListSavedContactViews returns the authenticated user's saved contact-list
// views ordered by name (issue #3835). Small per-user configuration list — not
// paginated, like link field types. The key is always an array (frontend trap #8).
func ListSavedContactViews(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	views := make([]models.SavedContactView, 0)
	err := db.Where("user_id = ?", userID).Order("name COLLATE NOCASE ASC, id ASC").Find(&views).Error
	if err == nil {
		err = fillSavedContactViewCircleNames(db, userID, views)
	}
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve saved views").WithError(err))
		return
	}

	c.JSON(http.StatusOK, gin.H{"contact_views": views})
}

// CreateSavedContactView creates a named saved view for the authenticated user.
// The body cannot choose an owner; a circle the caller does not own is a 400 and
// a duplicate name a 409.
func CreateSavedContactView(c *gin.Context) {
	input, err := middleware.GetValidated[models.SavedContactViewInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	name, appErr := normalizeSavedContactViewName(input.Name)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	views := []models.SavedContactView{{
		UserID:          userID,
		Name:            name,
		Search:          services.NormalizeSearchTerm(strings.TrimSpace(input.Search)),
		CircleID:        input.CircleID,
		Favorites:       input.Favorites,
		HasContactInfo:  input.HasContactInfo,
		IncludeArchived: input.IncludeArchived,
		Sort:            input.Sort,
		SortOrder:       input.Order,
	}}
	txErr := db.Transaction(func(tx *gorm.DB) error {
		if input.CircleID != nil {
			var owned int64
			if err := tx.Model(&models.Circle{}).Where("id = ? AND user_id = ?", *input.CircleID, userID).Count(&owned).Error; err != nil {
				return err
			}
			if owned == 0 {
				return apperrors.ErrInvalidInput("circle_id", "circle not found").
					WithReason(apperrors.ReasonCircleNotFound, nil)
			}
		}
		taken, err := savedContactViewNameTaken(tx, userID, name, "")
		if err != nil {
			return err
		}
		if taken {
			return apperrors.ErrAlreadyExists("Saved view")
		}
		if err := tx.Create(&views[0]).Error; err != nil {
			return err
		}
		return fillSavedContactViewCircleNames(tx, userID, views)
	})
	if txErr != nil {
		abortSavedContactViewWrite(c, txErr)
		return
	}

	c.JSON(http.StatusCreated, gin.H{"message": "Saved view created", "contact_view": views[0]})
}

// RenameSavedContactView changes a saved view's name and nothing else.
func RenameSavedContactView(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}
	view, appErr := findOwnSavedContactView(db, userID, c.Param("id"))
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}
	input, err := middleware.GetValidated[models.SavedContactViewRenameInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	name, appErr := normalizeSavedContactViewName(input.Name)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	views := []models.SavedContactView{view}
	txErr := db.Transaction(func(tx *gorm.DB) error {
		taken, err := savedContactViewNameTaken(tx, userID, name, view.ID)
		if err != nil {
			return err
		}
		if taken {
			return apperrors.ErrAlreadyExists("Saved view")
		}
		if err := tx.Model(&views[0]).Update("name", name).Error; err != nil {
			return err
		}
		return fillSavedContactViewCircleNames(tx, userID, views)
	})
	if txErr != nil {
		abortSavedContactViewWrite(c, txErr)
		return
	}

	c.JSON(http.StatusOK, views[0])
}

// DeleteSavedContactView soft-deletes one of the authenticated user's saved
// views; the purge job removes it after the retention window.
func DeleteSavedContactView(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}
	view, appErr := findOwnSavedContactView(db, userID, c.Param("id"))
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	if err := db.Delete(&view).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to delete saved view").WithError(err))
		return
	}

	c.JSON(http.StatusOK, gin.H{"message": "Saved view deleted"})
}
