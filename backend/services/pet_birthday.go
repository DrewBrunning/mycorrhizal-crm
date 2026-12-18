package services

import (
	"fmt"
	"time"

	"mycorrhizal/models"

	"gorm.io/gorm"
)

// BirthdayOptions are the opt-in surfaces of GetUpcomingBirthdaysWithOptions.
type BirthdayOptions struct {
	// IncludePets adds a derived item per live pet entity with a birth month
	// and day (issue #3839). Off by default so older clients that key every
	// item by contact_id never see an item without one.
	IncludePets bool
	// IncludeSensitive re-includes private and secret pets (the surface's
	// explicit include flag, backend/AGENTS.md "Sensitivity").
	IncludeSensitive bool
}

// upcomingPetBirthdays derives pet birthdays at read time from the stored
// PetCore.Birth partial date. Nothing is materialised: Reminder.ContactID stays
// required. Scoped by user_id and filtered by sensitivity in the query; soft-
// deleted pets are excluded by GORM; a pet with a Death date is omitted.
func upcomingPetBirthdays(db *gorm.DB, userID uint, now time.Time, includeSensitive bool) ([]models.Birthday, error) {
	q := db.Model(&models.Entity{}).Where("user_id = ? AND kind = ?", userID, models.EntityKindPet)
	if !includeSensitive {
		q = q.Where("sensitivity = ?", models.RelationshipSensitivityNormal)
	}
	var pets []models.Entity
	if err := q.Order("name_key ASC, id ASC").Find(&pets).Error; err != nil {
		return nil, fmt.Errorf("failed to retrieve pet birthdays: %w", err)
	}

	type candidate struct {
		entity models.Entity
		item   models.Birthday
	}
	var cands []candidate
	for _, e := range pets {
		raw, err := e.DecodeCore()
		if err != nil {
			continue // an undecodable core carries no birthday; never fail the card
		}
		core, ok := raw.(*models.PetCore)
		if !ok || core.Birth == nil || core.Birth.Month == nil || core.Birth.Day == nil {
			continue
		}
		if d := core.Death; d != nil && (d.Year != nil || d.Month != nil || d.Day != nil) {
			continue
		}
		month, day := *core.Birth.Month, *core.Birth.Day
		if !inBirthdayWindow(month, day, now) {
			continue
		}
		stored := fmt.Sprintf("--%02d-%02d", month, day)
		if core.Birth.Year != nil {
			stored = fmt.Sprintf("%04d-%02d-%02d", *core.Birth.Year, month, day)
		}
		days := DaysUntilBirthday(stored, now)
		if days == 999 {
			continue
		}
		today := time.Date(now.Year(), now.Month(), now.Day(), 0, 0, 0, 0, now.Location())
		next := today.AddDate(0, 0, days)
		item := models.Birthday{
			Type:     "pet",
			Kind:     "pet",
			Name:     e.Name,
			Birthday: stored,
			EntityID: e.ID,
			NextDate: next.Format("2006-01-02"),
		}
		if core.Birth.Year != nil {
			age := next.Year() - *core.Birth.Year
			item.Age = &age
		}
		cands = append(cands, candidate{entity: e, item: item})
	}
	if len(cands) == 0 {
		return nil, nil
	}

	visible, err := petsVisibleToBirthdayFilter(db, userID, func() []string {
		ids := make([]string, len(cands))
		for i, c := range cands {
			ids[i] = c.entity.ID
		}
		return ids
	}())
	if err != nil {
		return nil, err
	}
	var out []models.Birthday
	for _, c := range cands {
		if visible(c.entity.ID) {
			out = append(out, c.item)
		}
	}
	return out, nil
}

// inBirthdayWindow mirrors the SQL month window GetUpcomingBirthdays applies
// to contacts, so a pet and a contact with the same stored date are listed on
// exactly the same days (including the 29-Feb-on-1-March case).
func inBirthdayWindow(month, day int, now time.Time) bool {
	cur, nxt := int(now.Month()), int(time.Date(now.Year(), now.Month()+1, 1, 0, 0, 0, 0, now.Location()).Month())
	switch {
	case month == cur && day >= now.Day():
		return true
	case month == nxt:
		return true
	case now.Month() == time.March && now.Day() == 1 && !isLeapYear(now.Year()) && month == 2 && day == 29:
		return true
	}
	return false
}

// petsVisibleToBirthdayFilter applies the user's birthday filter (#3441) to
// pets through their live contact links: include mode keeps a pet linked to a
// contact in a selected circle (an unlinked pet is omitted); exclude mode keeps
// an unlinked pet or one with any linked contact outside the selected circles.
func petsVisibleToBirthdayFilter(db *gorm.DB, userID uint, entityIDs []string) (func(string) bool, error) {
	sel, err := LoadBirthdayFilter(db, userID)
	if err != nil {
		return nil, fmt.Errorf("failed to load birthday filter: %w", err)
	}
	if sel.Mode == models.BirthdayFilterModeAll || sel.Mode == "" {
		return func(string) bool { return true }, nil
	}
	var links []models.ContactEntityLink
	if err := db.Select("entity_id", "contact_vcard_uid").
		Where("user_id = ? AND entity_id IN ?", userID, entityIDs).Find(&links).Error; err != nil {
		return nil, fmt.Errorf("failed to load pet links: %w", err)
	}
	selected := map[string]bool{}
	if len(sel.CircleIDs) > 0 {
		var uids []string
		if err := db.Model(&models.CircleMember{}).
			Where("user_id = ? AND circle_id IN ?", userID, sel.CircleIDs).
			Pluck("member_vcard_uid", &uids).Error; err != nil {
			return nil, fmt.Errorf("failed to load birthday filter members: %w", err)
		}
		for _, u := range uids {
			selected[u] = true
		}
	}
	byEntity := map[string][]string{}
	for _, l := range links {
		byEntity[l.EntityID] = append(byEntity[l.EntityID], l.ContactVCardUID)
	}
	return func(id string) bool {
		uids := byEntity[id]
		if sel.Mode == models.BirthdayFilterModeInclude {
			for _, u := range uids {
				if selected[u] {
					return true
				}
			}
			return false
		}
		if len(uids) == 0 {
			return true
		}
		for _, u := range uids {
			if !selected[u] {
				return true
			}
		}
		return false
	}, nil
}
