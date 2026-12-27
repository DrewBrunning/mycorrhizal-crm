package controllers

import (
	"errors"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/clock"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"
	"net/http"
	"strings"
	"time"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// applyCircleMetadata copies the optional description/colour from input onto
// circle. A nil field keeps the current value; "" clears it. The description is
// trimmed (a whitespace-only value clears it) and the colour must be a
// models.CircleColors token — never arbitrary CSS.
func applyCircleMetadata(circle *models.Circle, input *models.CircleInput) *apperrors.AppError {
	if input.Description != nil {
		circle.Description = strings.TrimSpace(*input.Description)
	}
	if input.Color != nil {
		if !models.IsValidCircleColor(*input.Color) {
			return apperrors.ErrInvalidInput("color", "color must be one of the palette tokens").WithReason(apperrors.ReasonCircleColorInvalid, nil)
		}
		circle.Color = *input.Color
	}
	return nil
}

// circleNameTaken reports whether the user already has a circle, other than
// exceptID ("" on create), whose name equals name case-insensitively
// (Unicode simple folding; surrounding whitespace ignored). Issue #2362.
//
// This is an app-level check run inside the write's transaction rather than a
// unique index on purpose: production data may already hold duplicate names,
// and the maintainer ruled they are neither merged nor rewritten, so an index
// would fail the migration on exactly those rows. The rule therefore guards
// create and rename only; imports, restore and sync paths create circles
// directly and stay lenient.
func circleNameTaken(tx *gorm.DB, userID uint, name, exceptID string) (bool, error) {
	var names []struct{ Name string }
	if err := tx.Model(&models.Circle{}).Select("name").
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

// circleNameTakenError is the 409 for a duplicate circle name. It is an
// ErrConflict (not ErrAlreadyExists) so its message can say what clashed;
// clients localize from the circle_already_exists reason code.
func circleNameTakenError(name string) *apperrors.AppError {
	return apperrors.ErrConflict("A circle with this name already exists").
		WithReason(apperrors.ReasonCircleAlreadyExists, nil).WithDetails("name", name)
}

// CreateCircle creates a new Circle (circle.go) for the authenticated user.
func CreateCircle(c *gin.Context) {
	input, err := middleware.GetValidated[models.CircleInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	circle := models.Circle{UserID: userID, Name: input.Name}
	if err := applyCircleMetadata(&circle, input); err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	taken := false
	if err := db.Transaction(func(tx *gorm.DB) error {
		var err error
		if taken, err = circleNameTaken(tx, userID, circle.Name, ""); err != nil || taken {
			return err
		}
		return tx.Create(&circle).Error
	}); err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to save circle").WithError(err))
		return
	}
	if taken {
		apperrors.AbortWithError(c, circleNameTakenError(circle.Name))
		return
	}
	services.TriggerWebhooksAsync(c.Request.Context(), db, currentConfig(c), userID, "circle.created", circle)

	c.JSON(http.StatusOK, gin.H{"message": "Circle created successfully", "circle": circle})
}

// GetCircle returns one Circle plus its current membership.
func GetCircle(c *gin.Context) {
	id := c.Param("id")
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var circle models.Circle
	if err := db.Where("id = ? AND user_id = ?", id, userID).First(&circle).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Circle").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve circle").WithError(err))
		}
		return
	}

	var members []models.CircleMember
	if err := db.Where("circle_id = ? AND user_id = ?", circle.ID, userID).Find(&members).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve circle members").WithError(err))
		return
	}

	c.JSON(http.StatusOK, gin.H{"circle": circle, "members": members})
}

// ListCircles returns the authenticated user's Circles, paginated. Named
// ListCircles (not GetCircles) because contact_controller.go already owns
// that name for the legacy flat-Contact.Circles distinct-values endpoint.
//
// When ?include_members=true, each circle carries its current member
// VCardUIDs, so the caller can resolve contact-circle relationships in one
// request instead of N+1.
func ListCircles(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	params, err := GetCursorParams(c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	var circles []models.Circle
	var total int64

	baseQuery := db.Model(&models.Circle{}).Where("user_id = ?", userID)
	if err := baseQuery.Session(&gorm.Session{}).Count(&total).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to count circles").WithError(err))
		return
	}

	desc := params.Order == "desc"
	if params.Cursor != nil {
		pred, t, idv := cursorPredicate("circles", params.Cursor, params.Cursor.ID, desc)
		baseQuery = baseQuery.Where(pred, t, idv)
	}

	if err := cursorOrderBy(baseQuery, "circles", desc).
		Limit(params.Limit + 1).
		Find(&circles).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve circles").WithError(err))
		return
	}
	nextCursor := ""
	if len(circles) > params.Limit {
		circles = circles[:params.Limit]
		nextCursor = EncodeCursor(circles[len(circles)-1].UpdatedAt, circles[len(circles)-1].ID)
	}

	result := gin.H{
		"circles":     circles,
		"total":       total,
		"next_cursor": nextCursor,
		"limit":       params.Limit,
		"sync":        buildSyncMeta(SyncModeFullResync),
	}

	if c.Query("include_members") == "true" {
		circleIDs := make([]string, len(circles))
		for i, circle := range circles {
			circleIDs[i] = circle.ID
		}
		var members []models.CircleMember
		if err := db.Where("circle_id IN ? AND user_id = ?", circleIDs, userID).Find(&members).Error; err != nil {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve circle members").WithError(err))
			return
		}
		result["members"] = members
	}

	c.JSON(http.StatusOK, result)
}

// UpdateCircle updates a Circle's Name, Description and Color. Membership lifecycle is not editable
// here — see AddCircleMember/RemoveCircleMember below.
func UpdateCircle(c *gin.Context) {
	id := c.Param("id")
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var circle models.Circle
	if err := db.Where("id = ? AND user_id = ?", id, userID).First(&circle).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Circle").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve circle").WithError(err))
		}
		return
	}

	input, err := middleware.GetValidated[models.CircleInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	// A rename that only keeps (or re-cases) the circle's own name is never a
	// conflict, so a pre-existing duplicate stays editable (issue #2362).
	nameChanged := !strings.EqualFold(strings.TrimSpace(circle.Name), strings.TrimSpace(input.Name))
	circle.Name = input.Name
	if err := applyCircleMetadata(&circle, input); err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	taken := false
	if err := db.Transaction(func(tx *gorm.DB) error {
		if nameChanged {
			var err error
			if taken, err = circleNameTaken(tx, userID, circle.Name, circle.ID); err != nil || taken {
				return err
			}
		}
		return tx.Save(&circle).Error
	}); err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to save circle").WithError(err))
		return
	}
	if taken {
		apperrors.AbortWithError(c, circleNameTakenError(circle.Name))
		return
	}
	services.TriggerWebhooksAsync(c.Request.Context(), db, currentConfig(c), userID, "circle.updated", circle)

	c.JSON(http.StatusOK, circle)
}

// GetCircleTimeline returns a page of the merged timeline of a circle's live
// members (issue #1995 Part 2, "aggregate": no schema change, no circle-owned
// notes/activities), plus the circle's member_count. It reuses the contact
// timeline's filters and cursor (?type=, ?bucket=, ?order=, ?cursor=, ?limit=).
func GetCircleTimeline(c *gin.Context) {
	id := c.Param("id")
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var circle models.Circle
	if err := db.Where("id = ? AND user_id = ?", id, userID).First(&circle).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Circle").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve circle").WithError(err))
		}
		return
	}

	limit, order, cur, types, bucket, appErr := parseTimelineParams(c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}
	now := reminderNow(c)
	var cutoffPtr *time.Time
	if cutoff, has := timelineBucketCutoff(bucket, now); has {
		cutoffPtr = &cutoff
	}

	var memberCount int64
	if err := db.Model(&models.CircleMember{}).Where("circle_id = ? AND user_id = ?", circle.ID, userID).Count(&memberCount).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to count circle members").WithError(err))
		return
	}

	items, nextCursor, err := services.ComposeTimeline(db, userID, services.TimelineQuery{
		CircleID: circle.ID,
		Limit:    limit,
		Desc:     order == "desc",
		Types:    types,
		Cutoff:   cutoffPtr,
		Cursor:   cur,
		Now:      now,
	})
	if err != nil {
		if errors.Is(err, services.ErrTimelineBadCursor) {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("cursor", "cursor id is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
			return
		}
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve circle timeline").WithError(err))
		return
	}

	circleItems, err := services.CircleTimelineMembers(db, userID, circle.ID, items)
	if err != nil { // # pragma: no cover — DB failure only; the composer's own queries fail first
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve circle timeline").WithError(err))
		return
	}

	c.JSON(http.StatusOK, gin.H{
		"items":        circleItems,
		"next_cursor":  nextCursor,
		"limit":        limit,
		"member_count": memberCount,
	})
}

// DeleteCircle deletes a Circle. Its CircleMembers cascade-delete at the DB
// level (migrations/000031's ON DELETE CASCADE).
func DeleteCircle(c *gin.Context) {
	id := c.Param("id")
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var circle models.Circle
	if err := db.Where("id = ? AND user_id = ?", id, userID).First(&circle).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Circle").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve circle").WithError(err))
		}
		return
	}

	// ADR 0042 decision 10: deleting the circle ends its standing-share grants,
	// in the same transaction so the two cannot diverge.
	if err := db.Transaction(func(tx *gorm.DB) error {
		if err := tx.Delete(&circle).Error; err != nil {
			return err
		}
		_, err := services.RevokeShareGrantsForEntity(tx, userID, models.ShareGrantEntityCircle, circle.ID, clock.FromContext(c).Now())
		return err
	}); err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to delete circle").WithError(err))
		return
	}
	services.TriggerWebhooksAsync(c.Request.Context(), db, currentConfig(c), userID, "circle.deleted", gin.H{"id": circle.ID})

	c.JSON(http.StatusOK, gin.H{"message": "Circle deleted"})
}

// AddCircleMember adds a contact to a Circle. Checks membership existence
// before inserting (rather than relying on the unique-index error) so the
// "already a member" case is a clear ErrAlreadyExists, not a generic
// database-error string.
func AddCircleMember(c *gin.Context) {
	id := c.Param("id")
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var circle models.Circle
	if err := db.Where("id = ? AND user_id = ?", id, userID).First(&circle).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Circle").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve circle").WithError(err))
		}
		return
	}

	input, err := middleware.GetValidated[models.CircleMemberInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	var contact models.Contact
	if err := db.Where("vcard_uid = ? AND user_id = ?", input.MemberVCardUID, userID).First(&contact).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Contact").WithDetails("vcard_uid", input.MemberVCardUID))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contact").WithError(err))
		}
		return
	}

	var existing models.CircleMember
	lookupErr := db.Where("circle_id = ? AND member_vcard_uid = ?", circle.ID, input.MemberVCardUID).First(&existing).Error
	if lookupErr == nil {
		apperrors.AbortWithError(c, apperrors.ErrAlreadyExists("Circle membership"))
		return
	}
	if !errors.Is(lookupErr, gorm.ErrRecordNotFound) {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to check existing circle membership").WithError(lookupErr))
		return
	}

	member := models.CircleMember{CircleID: circle.ID, UserID: userID, MemberVCardUID: input.MemberVCardUID}
	if err := db.Create(&member).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to add circle member").WithError(err))
		return
	}

	c.JSON(http.StatusOK, gin.H{"message": "Member added", "member": member})
}

// RemoveCircleMember removes a contact from a Circle.
func RemoveCircleMember(c *gin.Context) {
	id := c.Param("id")
	vcardUID := c.Param("vcard_uid")
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var circle models.Circle
	if err := db.Where("id = ? AND user_id = ?", id, userID).First(&circle).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Circle").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve circle").WithError(err))
		}
		return
	}

	result := db.Where("circle_id = ? AND user_id = ? AND member_vcard_uid = ?", circle.ID, userID, vcardUID).
		Delete(&models.CircleMember{})
	if result.Error != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to remove circle member").WithError(result.Error))
		return
	}
	if result.RowsAffected == 0 {
		apperrors.AbortWithError(c, apperrors.ErrNotFound("Circle membership").WithDetails("vcard_uid", vcardUID))
		return
	}

	c.JSON(http.StatusOK, gin.H{"message": "Member removed"})
}
