package services

import (
	"errors"
	"sort"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// BirthdayFilterSelection is a validated birthday filter: a mode plus the
// selected circle ids (sorted, de-duplicated).
type BirthdayFilterSelection struct {
	Mode      string
	CircleIDs []string
}

// LoadBirthdayFilter returns the user's birthday filter (issue #3441). A user
// who never set one is in mode "all" with no circles.
func LoadBirthdayFilter(db *gorm.DB, userID uint) (BirthdayFilterSelection, error) {
	var user models.User
	err := db.Select("id", "birthday_filter_mode").First(&user, userID).Error
	if errors.Is(err, gorm.ErrRecordNotFound) {
		return BirthdayFilterSelection{Mode: models.BirthdayFilterModeAll, CircleIDs: []string{}}, nil
	}
	if err != nil {
		return BirthdayFilterSelection{}, err
	}
	ids := []string{}
	if err := db.Model(&models.Circle{}).
		Where("user_id = ? AND birthday_filter = ?", userID, true).
		Order("id ASC").Pluck("id", &ids).Error; err != nil {
		return BirthdayFilterSelection{}, err
	}
	mode := user.BirthdayFilterMode
	if mode == "" {
		mode = models.BirthdayFilterModeAll
	}
	return BirthdayFilterSelection{Mode: mode, CircleIDs: ids}, nil
}

// ValidateBirthdayFilter applies the write-time rules and resolves every
// submitted circle against the caller's own circles. An unknown id and another
// user's id are indistinguishable (backend trap #5).
func ValidateBirthdayFilter(db *gorm.DB, userID uint, input models.BirthdayFilterInput) (BirthdayFilterSelection, *apperrors.AppError) {
	invalid := func(field, message string) (BirthdayFilterSelection, *apperrors.AppError) {
		return BirthdayFilterSelection{}, apperrors.ErrInvalidInput(field, message).
			WithReason(apperrors.ReasonIntegrationRequestInvalid, nil)
	}
	seen := make(map[string]bool, len(input.CircleIDs))
	ids := make([]string, 0, len(input.CircleIDs))
	for _, id := range input.CircleIDs {
		if !seen[id] {
			seen[id] = true
			ids = append(ids, id)
		}
	}
	sort.Strings(ids)

	switch input.Mode {
	case models.BirthdayFilterModeAll:
		if len(ids) > 0 {
			return invalid("circle_ids", "circle_ids must be empty in all mode")
		}
	case models.BirthdayFilterModeInclude, models.BirthdayFilterModeExclude:
		if len(ids) == 0 {
			return invalid("circle_ids", "at least one circle is required in include and exclude mode")
		}
	default:
		return invalid("mode", "mode must be one of all, include or exclude")
	}

	if len(ids) > 0 {
		var owned int64
		if err := db.Model(&models.Circle{}).
			Where("user_id = ? AND id IN ?", userID, ids).
			Count(&owned).Error; err != nil {
			return BirthdayFilterSelection{}, apperrors.ErrDatabase("validate birthday filter circles").WithError(err)
		}
		if int(owned) != len(ids) {
			return invalid("circle_ids", "one or more circles were not found")
		}
	}
	return BirthdayFilterSelection{Mode: input.Mode, CircleIDs: ids}, nil
}

// ReplaceBirthdayFilter persists the whole filter in one transaction: the mode
// on the user and the selected flag on exactly the chosen circles. Circle flags
// are written with UpdateColumn so a circle's updated_at and hooks are left
// alone — selecting a circle for the filter is not an edit of the circle.
func ReplaceBirthdayFilter(db *gorm.DB, userID uint, sel BirthdayFilterSelection) error {
	return db.Transaction(func(tx *gorm.DB) error {
		if err := tx.Model(&models.Circle{}).Where("user_id = ?", userID).
			UpdateColumn("birthday_filter", false).Error; err != nil {
			return err
		}
		if len(sel.CircleIDs) > 0 {
			if err := tx.Model(&models.Circle{}).Where("user_id = ? AND id IN ?", userID, sel.CircleIDs).
				UpdateColumn("birthday_filter", true).Error; err != nil {
				return err
			}
		}
		return tx.Model(&models.User{}).Where("id = ?", userID).
			UpdateColumn("birthday_filter_mode", sel.Mode).Error
	})
}

// birthdayFilterPredicate returns the SQL predicate and bind args for the
// user's birthday filter. It assumes the contacts table is referenced as
// `contacts`. A contact is "in" a selected circle through circle_members,
// scoped to the user's own circles. The mode is read by a scalar subquery
// inside the same statement, so the filter adds no round trip to hot paths
// like the dashboard. Relationship-derived birthdays follow the same rule via
// the linked contact: they are contacts here, so a linked contact is filtered
// by its own circles and is never dropped by default.
func birthdayFilterPredicate(userID uint) (string, []any) {
	const mode = "COALESCE((SELECT birthday_filter_mode FROM users WHERE id = ?), 'all')"
	const inSelected = "EXISTS (SELECT 1 FROM circle_members cm JOIN circles ci ON ci.id = cm.circle_id " +
		"WHERE cm.member_vcard_uid = contacts.vcard_uid AND cm.user_id = ? AND ci.user_id = ? AND ci.birthday_filter = 1)"
	sql := "(" + mode + " = 'all' OR (" + mode + " = 'include' AND " + inSelected + ") OR (" + mode + " = 'exclude' AND NOT " + inSelected + "))"
	return sql, []any{userID, userID, userID, userID, userID, userID, userID}
}

// applyBirthdayFilter narrows a contacts query by the user's birthday filter.
// It is applied in the query, before GetUpcomingBirthdays' top-five cap, so a
// filtered-out contact can neither appear nor crowd out a visible one.
func applyBirthdayFilter(userID uint, q *gorm.DB) *gorm.DB {
	cond, args := birthdayFilterPredicate(userID)
	return q.Where(cond, args...)
}
