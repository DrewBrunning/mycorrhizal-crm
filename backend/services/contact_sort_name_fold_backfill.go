package services

import (
	"fmt"
	"time"

	"mycorrhizal/logger"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// Sort-key diacritic fold backfill (issue #3836).
//
// models.DeriveSortName now folds diacritics so accented names order beside
// their base letter. Rows written before that hold the old key (plain Unicode
// lowercase, or migration 000021's ASCII-only lower()), so "Ågren" sits after
// "Zed" until it is next saved. This job re-derives contacts.sort_name for
// every contact, soft-deleted rows included (someone's undo button). It must
// be Go, not SQL: this SQLite build has no Unicode normalization, and the
// canonical card the key derives from may be encrypted at rest.
//
// Only sort_name is written, with UpdateColumns (no hooks): no audit event, no
// etag bump, no updated_at churn — it is derived data, the same stance as
// RebuildDerivedContactColumns. Idempotent and ledgered in data_backfills so
// later boots skip the scan; an interrupted run re-processes the uncommitted
// remainder. The derived-column rebuild (cmd/backfill-derived-columns, the
// admin endpoint) converges on the same values, which is the INV-A5 parity.
const (
	// ContactSortNameFoldBackfillName is the data_backfills.name ledger key.
	ContactSortNameFoldBackfillName = "contacts.sort_name_fold"
	// ContactSortNameFoldBackfillVersion bumps if the fold rule changes again.
	ContactSortNameFoldBackfillVersion = 1

	sortNameFoldPageSize = 200
)

// SortNameFoldStats reports what a run did.
type SortNameFoldStats struct {
	ContactsScanned int64 `json:"contacts_scanned"`
	ContactsUpdated int64 `json:"contacts_updated"`
	AlreadyDone     bool  `json:"already_done"`
}

// FoldContactSortNames re-derives every contact's sort_name once per database.
func FoldContactSortNames(db *gorm.DB) (*SortNameFoldStats, error) {
	stats := &SortNameFoldStats{}
	if db == nil {
		return stats, nil
	}

	var done int64
	if err := db.Table("data_backfills").
		Where("name = ? AND version = ?", ContactSortNameFoldBackfillName, ContactSortNameFoldBackfillVersion).
		Count(&done).Error; err != nil {
		return stats, fmt.Errorf("sort name fold backfill (read ledger): %w", err)
	}
	if done > 0 {
		stats.AlreadyDone = true
		logger.Info().Msg("sort name fold backfill: already complete, skipping")
		return stats, nil
	}

	start := time.Now() // rawtime:allow elapsed-duration measurement for a latency/duration log or metric; the value is never compared to a stored instant, so a pinned clock adds nothing
	var lastID uint
	for {
		var page []models.Contact
		if err := db.Unscoped().Where("id > ?", lastID).Order("id").Limit(sortNameFoldPageSize).
			Find(&page).Error; err != nil {
			return stats, fmt.Errorf("sort name fold backfill (load page): %w", err)
		}
		if len(page) == 0 {
			break
		}
		lastID = page[len(page)-1].ID

		err := db.Transaction(func(tx *gorm.DB) error {
			for i := range page {
				c := &page[i]
				stats.ContactsScanned++
				for _, f := range c.RecomputeDerivedColumns() {
					if f.Column != "sort_name" {
						continue
					}
					if err := tx.Unscoped().Model(&models.Contact{}).Where("id = ?", c.ID).
						UpdateColumn("sort_name", f.Want).Error; err != nil {
						return fmt.Errorf("sort name fold backfill (write id=%d): %w", c.ID, err)
					}
					stats.ContactsUpdated++
				}
			}
			return nil
		})
		if err != nil {
			return stats, err
		}
		if len(page) < sortNameFoldPageSize {
			break
		}
	}

	if err := db.Exec(`INSERT INTO data_backfills (name, version, completed_at) VALUES (?, ?, ?)`,
		ContactSortNameFoldBackfillName, ContactSortNameFoldBackfillVersion, Now().UTC()).Error; err != nil {
		return stats, fmt.Errorf("sort name fold backfill (record completion): %w", err)
	}
	logger.Info().
		Int64("contacts_scanned", stats.ContactsScanned).
		Int64("contacts_updated", stats.ContactsUpdated).
		Int64("duration_ms", time.Since(start).Milliseconds()). // rawtime:allow elapsed-duration measurement for a latency/duration log or metric; the value is never compared to a stored instant, so a pinned clock adds nothing
		Msg("sort name fold backfill complete")
	return stats, nil
}
