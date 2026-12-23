package services

import (
	"context"
	"errors"
	"strconv"
	"strings"

	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/logger"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// Shared activity write service (issue #3349, ADR 0047 §3): the REST
// controllers and the MCP write tools call these functions. Every contact id
// is verified against userID, so a foreign id is indistinguishable from a
// missing one (404). Activities carry no sensitivity tier (ADR 0047 §4).

// ActivityEndBeforeStartError is the 400 field error on end_date (issue #2006).
func ActivityEndBeforeStartError() *apperrors.AppError {
	return apperrors.ErrInvalidInput("end_date", "end date precedes the start date").WithReason(apperrors.ReasonActivityEndBeforeStart, nil)
}

// activityContacts loads the caller's contacts for ids, 404 unless all exist.
func activityContacts(db *gorm.DB, userID uint, ids []uint) ([]models.Contact, *apperrors.AppError) {
	var contacts []models.Contact
	if len(ids) == 0 {
		return contacts, nil
	}
	// De-duplicate the ids first: [own, own] names one owned contact, so the
	// row count must be compared against the distinct id count, not the raw
	// input length (otherwise a legitimate duplicate 404s).
	uniqueIDs := make([]uint, 0, len(ids))
	seen := make(map[uint]struct{}, len(ids))
	for _, id := range ids {
		if _, ok := seen[id]; ok {
			continue
		}
		seen[id] = struct{}{}
		uniqueIDs = append(uniqueIDs, id)
	}
	if err := db.Where("user_id = ? AND id IN ?", userID, uniqueIDs).Find(&contacts).Error; err != nil {
		logger.Error().Err(err).Uints("contact_ids", ids).Msg("Error finding contacts with IDs")
		return nil, apperrors.ErrNotFound("One or more contacts")
	}
	if len(contacts) != len(uniqueIDs) {
		return nil, apperrors.ErrNotFound("One or more contacts")
	}
	return contacts, nil
}

// CreateActivity validates and creates an activity with its contact links in
// one transaction. existed is true when a GeoPulse stay confirmation matched an
// activity already created for the same stay (ADR 0033): that activity is
// returned instead of a second one and no webhook fires.
func CreateActivity(ctx context.Context, db *gorm.DB, cfg config.Config, userID uint, in models.ActivityInput) (activity *models.Activity, existed bool, appErr *apperrors.AppError) {
	if models.ActivityEndBeforeStart(in.Date, in.EndDate.Value) {
		return nil, false, ActivityEndBeforeStartError()
	}
	contacts, cErr := activityContacts(db, userID, in.ContactIDs)
	if cErr != nil {
		return nil, false, cErr
	}

	activityType := ""
	if in.Type != nil {
		activityType = *in.Type
	}
	externalRef := ""
	if in.ExternalRef != nil {
		externalRef = *in.ExternalRef
	}
	if strings.HasPrefix(externalRef, GeoPulseStayRefPrefix) {
		prior, err := FindActivityByExternalRef(db, userID, externalRef)
		if err != nil {
			return nil, false, apperrors.ErrDatabase("Failed to check for an existing activity").WithError(err)
		}
		if prior != nil {
			return prior, true, nil
		}
	}

	row := models.Activity{
		UserID:      userID,
		Title:       in.Title,
		Date:        in.Date,
		EndDate:     in.EndDate.Value,
		Description: in.Description,
		Location:    in.Location,
		Type:        activityType,
		ExternalRef: externalRef,
	}
	// The row and its contact associations commit together: a failed
	// association must not leave an orphan contact-less activity behind (a
	// client retry after the 500 would then create a duplicate).
	txErr := db.Transaction(func(tx *gorm.DB) error {
		if err := tx.Create(&row).Error; err != nil {
			logger.Error().Err(err).Msg("Error saving activity to database")
			return apperrors.ErrDatabase("Failed to save activity").WithError(err)
		}
		if len(contacts) > 0 {
			if err := tx.Model(&row).Association("Contacts").Append(contacts); err != nil {
				logger.Error().Err(err).Msg("Error creating relationship between activity and contacts")
				return apperrors.ErrDatabase("Failed to associate contacts with activity").WithError(err)
			}
		}
		return nil
	})
	if txErr != nil {
		var ae *apperrors.AppError
		if errors.As(txErr, &ae) {
			return nil, false, ae
		}
		return nil, false, apperrors.ErrDatabase("Failed to save activity").WithError(txErr)
	}
	TriggerWebhooksAsync(ctx, db, cfg, userID, "activity.created", row)
	return &row, false, nil
}

// UpdateActivity replaces an activity's fields. Omitted description, location,
// end_date, type, external_ref and contact_ids keep their stored values;
// explicit empty values clear them. ifMatch is the raw conditional-write value
// ("" for none); a stale value is a 412 returned before the row or its
// associations are touched.
func UpdateActivity(ctx context.Context, db *gorm.DB, cfg config.Config, userID uint, activityID uint, ifMatch string, in models.ActivityInput) (*models.Activity, *apperrors.AppError) {
	var activity models.Activity
	if err := db.Preload("Contacts", "contacts.user_id = ?", userID).Where("user_id = ?", userID).First(&activity, activityID).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			return nil, apperrors.ErrNotFound("Activity").WithDetails("id", strconv.FormatUint(uint64(activityID), 10))
		}
		return nil, apperrors.ErrDatabase("Failed to retrieve activity").WithError(err)
	}
	if err := CheckIfMatch(ifMatch, activity.Revision); err != nil {
		return nil, err
	}

	activity.Title = in.Title
	// MCP omits these to keep the stored value (issue #3408); REST still
	// assigns the zero string because its Keep flags are never set.
	if !in.KeepDescription {
		activity.Description = in.Description
	}
	if !in.KeepLocation {
		activity.Location = in.Location
	}
	activity.Date = in.Date
	// Omitted end_date keeps the stored value; null or "" clears it. A start
	// moved past a kept end is rejected, never cleared silently (issue #2006).
	if in.EndDate.Set {
		activity.EndDate = in.EndDate.Value
	}
	if models.ActivityEndBeforeStart(activity.Date, activity.EndDate) {
		return nil, ActivityEndBeforeStartError()
	}
	if in.Type != nil {
		activity.Type = *in.Type
	}
	if in.ExternalRef != nil {
		activity.ExternalRef = *in.ExternalRef
	}

	var contacts []models.Contact
	if in.ContactIDs != nil {
		var cErr *apperrors.AppError
		contacts, cErr = activityContacts(db, userID, in.ContactIDs)
		if cErr != nil {
			return nil, cErr
		}
	}

	// The association replace and the row save commit together: a failed or
	// conflicting save must not leave the contact links already replaced
	// (issue #3409). The typed AppError is returned from the closure and
	// unwrapped below so 412/500 statuses survive (backend trap 8).
	txErr := db.Transaction(func(tx *gorm.DB) error {
		if in.ContactIDs != nil {
			if err := tx.Model(&activity).Association("Contacts").Replace(contacts); err != nil {
				// Replace re-saves the owner row, so it can hit the revision
				// compare-and-swap too.
				if conflict := ClassifyRevisionConflict("Activity", err); conflict != nil {
					return conflict
				}
				logger.Error().Err(err).Msg("Error updating contacts association")
				return apperrors.ErrDatabase("Failed to update contacts association").WithError(err)
			}
		}
		if err := tx.Save(&activity).Error; err != nil {
			if conflict := ClassifyRevisionConflict("Activity", err); conflict != nil {
				return conflict
			}
			logger.Error().Err(err).Msg("Error saving activity")
			return apperrors.ErrDatabase("Failed to save activity").WithError(err)
		}
		return nil
	})
	if txErr != nil {
		var ae *apperrors.AppError
		if errors.As(txErr, &ae) {
			return nil, ae
		}
		return nil, apperrors.ErrDatabase("Failed to save activity").WithError(txErr)
	}

	// The write is already committed, so a failed re-read must not answer 5xx
	// (a client retry would be told the change did not happen): fall back to
	// the in-memory committed entity (issue #1663).
	var reloaded models.Activity
	if err := db.Preload("Contacts", "contacts.user_id = ?", userID).Where("user_id = ?", userID).First(&reloaded, activityID).Error; err != nil {
		logger.Warn().Err(err).Uint("activity_id", activity.ID).Msg("Activity updated but response reload failed; returning the committed in-memory entity")
	} else {
		activity = reloaded
	}
	TriggerWebhooksAsync(ctx, db, cfg, userID, "activity.updated", activity)
	return &activity, nil
}
