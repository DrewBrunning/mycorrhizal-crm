package controllers

import (
	apperrors "mycorrhizal/errors"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"
	"net/http"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// birthdayFilterResponse never has a nil CircleIDs: LoadBirthdayFilter and
// ValidateBirthdayFilter both build a non-nil slice, so the JSON key is always
// an array (frontend trap #8).
func birthdayFilterResponse(sel services.BirthdayFilterSelection) models.BirthdayFilterResponse {
	return models.BirthdayFilterResponse{Mode: sel.Mode, CircleIDs: sel.CircleIDs}
}

// GetBirthdayFilter returns the caller's upcoming-birthdays filter (issue
// #3441). A user who never set one gets mode "all" with no circles.
func GetBirthdayFilter(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}
	sel, err := services.LoadBirthdayFilter(db, userID)
	if err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("load birthday filter").WithError(err))
		return
	}
	c.JSON(http.StatusOK, birthdayFilterResponse(sel))
}

// PutBirthdayFilter replaces the whole filter (no partial update). Every
// submitted circle must belong to the caller.
func PutBirthdayFilter(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}
	input, appErr := middleware.GetValidated[models.BirthdayFilterInput](c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}
	sel, appErr := services.ValidateBirthdayFilter(db, userID, *input)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}
	if err := services.ReplaceBirthdayFilter(db, userID, sel); err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("save birthday filter").WithError(err))
		return
	}
	c.JSON(http.StatusOK, birthdayFilterResponse(sel))
}
