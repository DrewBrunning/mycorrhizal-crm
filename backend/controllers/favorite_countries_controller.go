package controllers

import (
	"net/http"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/middleware"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// nonNilStrings returns s, or an empty slice for nil, so a collection field
// never serialises as null (a required TS/Kotlin list would crash).
func nonNilStrings(s []string) []string {
	if s == nil {
		return []string{}
	}
	return s
}

// GetFavoriteCountries returns the caller's favourite-countries list (issue
// #3206). An account that never chose gets an empty list.
func GetFavoriteCountries(c *gin.Context) {
	userID, ok := currentUserID(c)
	if !ok {
		return
	}
	db := c.MustGet("db").(*gorm.DB)

	var user models.User
	// Scoped to the caller's own row by id, selecting only the column served.
	if err := db.Select("id", "favorite_countries").First(&user, userID).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("query user").WithError(err))
		return
	}
	c.JSON(http.StatusOK, gin.H{"favorite_countries": nonNilStrings(user.FavoriteCountries)})
}

// UpdateFavoriteCountries replaces the caller's favourite-countries list: at
// most models.MaxFavoriteCountries upper-case ISO 3166-1 alpha-2 codes, no
// duplicates. The order is the user's and is kept. An explicit [] clears it.
func UpdateFavoriteCountries(c *gin.Context) {
	userID, ok := currentUserID(c)
	if !ok {
		return
	}
	input, appErr := middleware.GetValidated[models.FavoriteCountriesInput](c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}
	if input.FavoriteCountries == nil {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("favorite_countries", "required").
			WithReason(apperrors.ReasonValidationMissingField, map[string]any{"field": "favorite_countries"}))
		return
	}
	codes := *input.FavoriteCountries

	if len(codes) > models.MaxFavoriteCountries {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("favorite_countries", "at most 20 countries").
			WithReason(apperrors.ReasonValidationMax, map[string]any{"field": "favorite_countries", "max": models.MaxFavoriteCountries}))
		return
	}
	seen := make(map[string]struct{}, len(codes))
	for _, code := range codes {
		if !models.IsISO3166Alpha2(code) {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("favorite_countries", "every entry must be an upper-case ISO 3166-1 alpha-2 country code").
				WithReason(apperrors.ReasonValidationInvalid, map[string]any{"field": "favorite_countries"}))
			return
		}
		if _, dup := seen[code]; dup {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("favorite_countries", "duplicate country code "+code).
				WithReason(apperrors.ReasonValidationInvalid, map[string]any{"field": "favorite_countries"}))
			return
		}
		seen[code] = struct{}{}
	}

	db := c.MustGet("db").(*gorm.DB)
	// Column-scoped, id-scoped write: never rewrites the password hash or OIDC
	// fields, and can only touch the caller's own row.
	stored := nonNilStrings(codes)
	user := models.User{FavoriteCountries: stored}
	if err := db.Model(&models.User{}).Where("id = ?", userID).
		Select("FavoriteCountries").Updates(&user).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("update user").WithError(err))
		return
	}
	c.JSON(http.StatusOK, gin.H{
		"message":            "Favorite countries updated successfully",
		"favorite_countries": stored,
	})
}
