package controllers

import (
	"errors"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/clock"
	"mycorrhizal/logger"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"
	"net/http"
	"strings"
	"time"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

func CreateActivity(c *gin.Context) {
	activityInput, err := middleware.GetValidated[models.ActivityInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	// Shared write service (issue #3349): REST and MCP call the same function.
	activity, existed, appErr := services.CreateActivity(c.Request.Context(), db, currentConfig(c), userID, *activityInput)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}
	if existed {
		c.JSON(http.StatusOK, gin.H{"message": "Activity already exists", "activity": activity})
		return
	}
	c.JSON(http.StatusOK, gin.H{"message": "Activity created successfully", "activity": activity})
}

func GetActivity(c *gin.Context) {
	id, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}
	var activity models.Activity
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	if err := db.Preload("Contacts", func(db *gorm.DB) *gorm.DB {
		return db.Select("ID", "Firstname", "Lastname", "PhotoThumbnail", "Circles").Where("user_id = ?", userID)
	}).Where("user_id = ?", userID).First(&activity, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Activity").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve activity").WithError(err))
		}
		return
	}

	c.JSON(http.StatusOK, activity)
}

func GetActivities(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	// T17: cursor pagination on (updated_at, id); ?since= turns the endpoint
	// into a change feed including soft-deleted rows (tombstones). An exact
	// `total` count is deliberately gone — activities accumulate without bound.
	//
	// Issue #2360: ?sort=date is the human list order — by the activity's own
	// date, newest first, with its own (date, id) cursor — so editing an old
	// activity does not move it. Default stays the sync order (MAINT-02).
	sort, err := parseActivitySort(c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	dateSorted := sort == "date"
	params, err := GetCursorParamsForActivitySort(c, sort)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	// Decided like contacts' sort=name+since: a sync client asking for a
	// date-ordered change feed would quietly diverge, so it is a 400: with
	// since=, updated_at is the only valid sort.
	if params.Since && dateSorted {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("sort", "must be one of: updated_at").WithReason(apperrors.ReasonValidationSortInvalid, map[string]any{"supported": "updated_at"}))
		return
	}
	if err := CheckFeedCursorAge(c, params); err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	// Change feed (?since=): every activity changed after the cursor,
	// including soft-deleted ones (Unscoped, marked deleted:true). Contact
	// preloading and search/date filters are deliberately ignored here — a
	// feed is a mirror, not a filtered view.
	if params.Since {
		var activities []models.Activity
		query := db.Unscoped().Model(&models.Activity{}).
			Where("activities.user_id = ?", userID)
		if params.Cursor != nil {
			id, ok := parseCursorID(params.Cursor)
			if !ok {
				apperrors.AbortWithError(c, apperrors.ErrInvalidInput("since", "cursor id is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
				return
			}
			pred, t, idv := cursorPredicate("activities", params.Cursor, id, false)
			query = query.Where(pred, t, idv)
		}
		query = cursorOrderBy(query, "activities", false).Limit(params.Limit + 1)
		if err := query.Find(&activities).Error; err != nil {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve activities").WithError(err))
			return
		}
		nextCursor := ""
		if len(activities) > params.Limit {
			activities = activities[:params.Limit]
			nextCursor = EncodeCursor(activities[len(activities)-1].UpdatedAt, activities[len(activities)-1].ID)
		}
		for i := range activities {
			activities[i].Deleted = activities[i].DeletedAt.Valid
		}
		c.JSON(http.StatusOK, gin.H{
			"activities":  activities,
			"next_cursor": nextCursor,
			"limit":       params.Limit,
			"sync":        buildSyncMeta(SyncModeIncremental),
		})
		return
	}

	includeContacts := c.DefaultQuery("include", "") == "contacts"
	search := services.NormalizeSearchTerm(strings.ToLower(strings.TrimSpace(c.Query("search"))))
	fromDateStr := c.Query("fromDate")
	toDateStr := c.Query("toDate")

	var activities []models.Activity

	baseQuery := db.Model(&models.Activity{}).
		Where("activities.user_id = ?", userID)

	// Apply date filters
	if fromDateStr != "" {
		if fromDate, err := time.Parse("2006-01-02", fromDateStr); err == nil {
			baseQuery = baseQuery.Where("activities.date >= ?", fromDate)
		}
	}
	if toDateStr != "" {
		if toDate, err := time.Parse("2006-01-02", toDateStr); err == nil {
			// Add one day to include the entire end date
			toDate = toDate.AddDate(0, 0, 1)
			baseQuery = baseQuery.Where("activities.date < ?", toDate)
		}
	}

	if search != "" {
		like := "%" + search + "%"
		searchClause := db.Where("LOWER(activities.title) LIKE ?", like).
			Or("LOWER(activities.description) LIKE ?", like).
			Or("LOWER(activities.location) LIKE ?", like).
			Or("LOWER(COALESCE(contacts.firstname, '')) LIKE ?", like).
			Or("LOWER(COALESCE(contacts.lastname, '')) LIKE ?", like).
			Or("LOWER(COALESCE(contacts.nickname, '')) LIKE ?", like)

		baseQuery = baseQuery.
			Select("DISTINCT activities.*").
			Joins("LEFT JOIN activity_contacts ON activity_contacts.activity_id = activities.id").
			Joins("LEFT JOIN contacts ON contacts.id = activity_contacts.contact_id AND contacts.user_id = ?", userID).
			Where(searchClause)
	}

	// T17: resume-after cursor. Ordering is (updated_at, id); the ORDER BY
	// columns are all present in activities.* so the SELECT DISTINCT search
	// branch stays valid.
	desc := params.Order == "desc"
	if params.DateCursor != nil {
		id, ok := parseCursorID(params.DateCursor)
		if !ok {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("cursor", "cursor id is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
			return
		}
		pred, t, idv := dateCursorPredicate("activities", params.DateCursor, id, desc)
		baseQuery = baseQuery.Where(pred, t, idv)
	} else if params.Cursor != nil {
		id, ok := parseCursorID(params.Cursor)
		if !ok {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("cursor", "cursor id is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
			return
		}
		pred, t, idv := cursorPredicate("activities", params.Cursor, id, desc)
		baseQuery = baseQuery.Where(pred, t, idv)
	}

	query := baseQuery.Session(&gorm.Session{})
	if dateSorted {
		query = dateCursorOrderBy(query, "activities", desc)
	} else {
		query = cursorOrderBy(query, "activities", desc)
	}
	query = query.Limit(params.Limit + 1)

	if includeContacts {
		query = query.Preload("Contacts", func(db *gorm.DB) *gorm.DB {
			return db.Select("ID", "Firstname", "Lastname", "PhotoThumbnail", "Circles").Where("user_id = ?", userID)
		})
		logger.FromContext(c).Debug().Msg("Preloading contacts for activities")
	}

	if err := query.Find(&activities).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve activities").WithError(err))
		return
	}
	nextCursor := ""
	if len(activities) > params.Limit {
		activities = activities[:params.Limit]
		last := activities[len(activities)-1]
		if dateSorted {
			nextCursor = EncodeDateCursor(last.Date, last.ID)
		} else {
			nextCursor = EncodeCursor(last.UpdatedAt, last.ID)
		}
	}

	c.JSON(http.StatusOK, gin.H{
		"activities":  activities,
		"next_cursor": nextCursor,
		"limit":       params.Limit,
		"sync":        buildSyncMeta(SyncModeIncremental),
	})
}

func UpdateActivity(c *gin.Context) {
	id, ok := requirePathUint(c, "id")
	if !ok {
		return
	}
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	activityInput, err := middleware.GetValidated[models.ActivityInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	// CON-01 (ADR 0008): the shared service enforces If-Match before touching
	// the row (issue #3349).
	activity, appErr := services.UpdateActivity(c.Request.Context(), db, currentConfig(c), userID, id, c.GetHeader("If-Match"), *activityInput)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}
	c.JSON(http.StatusOK, activity)
}

func DeleteActivity(c *gin.Context) {
	id, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	// Check if activity exists first
	var activity models.Activity
	if err := db.Where("user_id = ?", userID).First(&activity, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Activity").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve activity").WithError(err))
		}
		return
	}

	// CON-01 (issue #456, ADR 0008): a conditional DELETE with a stale
	// If-Match revision is rejected before the row is touched.
	if !checkIfMatch(c, activity.Revision) {
		return
	}

	// ADR 0042 decision 10: deleting the activity ends its standing-share
	// grants, in the same transaction so the two cannot diverge. Issue #4073:
	// re-check the revision as the transaction's first statement.
	if err := db.Transaction(func(tx *gorm.DB) error {
		if err := services.CheckDeletePrecondition(tx, c.GetHeader("If-Match"), "Activity", "activities", activity.ID, userID); err != nil {
			return err
		}
		if err := tx.Delete(&activity).Error; err != nil {
			return err
		}
		_, err := services.RevokeShareGrantsForEntity(tx, userID, models.ShareGrantEntityActivity, activity.UUID, clock.FromContext(c).Now())
		return err
	}); err != nil {
		abortDeleteTransactionError(c, err, "Failed to delete activity")
		return
	}

	services.TriggerWebhooksAsync(c.Request.Context(), db, currentConfig(c), userID, "activity.deleted", gin.H{"id": activity.ID})
	c.JSON(http.StatusOK, gin.H{"message": "Activity deleted"})
}

func GetActivitiesForContact(c *gin.Context) {
	// Get contact ID from the request URL
	contactID, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}

	// Get the database instance from the context
	db := c.MustGet("db").(*gorm.DB)

	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var contact models.Contact
	if err := db.Where("user_id = ?", userID).First(&contact, contactID).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Contact").WithDetails("id", contactID))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contact").WithError(err))
		}
		return
	}

	// M19: same search/date/cursor controls as the global GetActivities
	// handler — the per-contact list pages by (updated_at, id). Search stays
	// on title/description/location only (no participant-name join): every
	// row already involves the viewed contact, so matching that contact's own
	// name would be meaningless, and joining all participants just to search
	// names buys nothing here. ?since= is deliberately not handled — a
	// contact-scoped change feed has no consumer.
	params, err := GetCursorParams(c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	search := services.NormalizeSearchTerm(strings.ToLower(strings.TrimSpace(c.Query("search"))))
	fromDateStr := c.Query("fromDate")
	toDateStr := c.Query("toDate")

	baseQuery := db.Model(&models.Activity{}).
		Where("activities.user_id = ?", userID).
		Joins("JOIN activity_contacts ON activities.id = activity_contacts.activity_id").
		Where("activity_contacts.contact_id = ?", contact.ID)

	// Apply date filters
	if fromDateStr != "" {
		if fromDate, err := time.Parse("2006-01-02", fromDateStr); err == nil {
			baseQuery = baseQuery.Where("activities.date >= ?", fromDate)
		}
	}
	if toDateStr != "" {
		if toDate, err := time.Parse("2006-01-02", toDateStr); err == nil {
			// Add one day to include the entire end date
			toDate = toDate.AddDate(0, 0, 1)
			baseQuery = baseQuery.Where("activities.date < ?", toDate)
		}
	}

	if search != "" {
		like := "%" + search + "%"
		searchClause := db.Where("LOWER(activities.title) LIKE ?", like).
			Or("LOWER(activities.description) LIKE ?", like).
			Or("LOWER(activities.location) LIKE ?", like)
		baseQuery = baseQuery.Where(searchClause)
	}

	// T17: resume-after cursor. Ordering is (updated_at, id); the ORDER BY
	// columns live in activities.* so the join-based query stays valid.
	desc := params.Order == "desc"
	if params.Cursor != nil {
		id, ok := parseCursorID(params.Cursor)
		if !ok {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("cursor", "cursor id is malformed").WithReason(apperrors.ReasonValidationCursorMalformed, nil))
			return
		}
		pred, t, idv := cursorPredicate("activities", params.Cursor, id, desc)
		baseQuery = baseQuery.Where(pred, t, idv)
	}

	var activities []models.Activity
	query := cursorOrderBy(baseQuery.Session(&gorm.Session{}), "activities", desc).
		Limit(params.Limit + 1)

	// Eager load contacts associated with each activity
	query = query.Preload("Contacts", func(db *gorm.DB) *gorm.DB {
		return db.Select("ID", "Firstname", "Lastname", "PhotoThumbnail", "Circles").Where("user_id = ?", userID)
	})

	if err := query.Find(&activities).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve activities for contact").WithError(err))
		return
	}
	nextCursor := ""
	if len(activities) > params.Limit {
		activities = activities[:params.Limit]
		nextCursor = EncodeCursor(activities[len(activities)-1].UpdatedAt, activities[len(activities)-1].ID)
	}

	// If successful, return the contact and its notes as JSON
	c.JSON(http.StatusOK, gin.H{
		"activities":  activities,
		"next_cursor": nextCursor,
		"limit":       params.Limit,
	})
}

// Per-activity outcomes of AddContactToActivities.
const (
	addToActivityAdded         = "added"
	addToActivityAlreadyMember = "already_member"
	addToActivityNotFound      = "not_found"
)

// AddContactToActivities adds the path contact to each named existing
// activity (POST /contacts/:id/activities). It touches only the
// activity_contacts join: no other activity field or member changes. A repeat
// is a per-activity no-op ("already_member"); an activity that is missing,
// soft-deleted or owned by someone else is reported "not_found" with no write.
// A contact the caller does not own is a 404 for the whole call.
func AddContactToActivities(c *gin.Context) {
	contactID, ok := requirePathUintID(c, "id")
	if !ok {
		return
	}
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var contact models.Contact
	if err := db.Where("user_id = ?", userID).First(&contact, contactID).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Contact").WithDetails("id", contactID))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contact").WithError(err))
		}
		return
	}

	input, err := middleware.GetValidated[models.ContactActivitiesInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}
	if n := len(input.ActivityIDs); n == 0 || n > models.MaxContactActivitiesBatch {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("activity_ids", "must contain between 1 and 100 ids").WithReason(apperrors.ReasonValidationActivityIDsRange, nil))
		return
	}

	type result struct {
		ActivityID uint   `json:"activity_id"`
		Status     string `json:"status"`
	}
	results := make([]result, 0, len(input.ActivityIDs))
	var changed []models.Activity

	txErr := db.Transaction(func(tx *gorm.DB) error {
		seen := make(map[uint]bool, len(input.ActivityIDs))
		for _, aid := range input.ActivityIDs {
			if seen[aid] {
				continue
			}
			seen[aid] = true

			var activity models.Activity
			if err := tx.Where("user_id = ?", userID).First(&activity, aid).Error; err != nil {
				if errors.Is(err, gorm.ErrRecordNotFound) {
					results = append(results, result{aid, addToActivityNotFound})
					continue
				}
				return apperrors.ErrDatabase("Failed to retrieve activity").WithError(err)
			}

			var existing int64
			if err := tx.Table("activity_contacts").
				Where("activity_id = ? AND contact_id = ?", activity.ID, contact.ID).
				Count(&existing).Error; err != nil {
				return apperrors.ErrDatabase("Failed to check activity membership").WithError(err)
			}
			if existing > 0 {
				results = append(results, result{aid, addToActivityAlreadyMember})
				continue
			}

			if err := tx.Exec("INSERT INTO activity_contacts (activity_id, contact_id) VALUES (?, ?)", activity.ID, contact.ID).Error; err != nil {
				return apperrors.ErrDatabase("Failed to add contact to activity").WithError(err)
			}
			// Save with no field changes still runs AfterSave, which bumps the
			// revision/ETag and updated_at so sync clients see the new member.
			if err := tx.Save(&activity).Error; err != nil {
				return apperrors.ErrDatabase("Failed to update activity").WithError(err)
			}
			changed = append(changed, activity)
			results = append(results, result{aid, addToActivityAdded})
		}
		return nil
	})
	if txErr != nil {
		var appErr *apperrors.AppError
		if errors.As(txErr, &appErr) {
			apperrors.AbortWithError(c, appErr)
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to add contact to activities").WithError(txErr))
		}
		return
	}

	for _, a := range changed {
		services.TriggerWebhooksAsync(c.Request.Context(), db, currentConfig(c), userID, "activity.updated", a)
	}
	c.JSON(http.StatusOK, gin.H{"contact_id": contact.ID, "results": results})
}
