package services

import "gorm.io/gorm"

type Contact struct{ ID uint }

// Production files under a testFileFinishers directory keep the full set of
// finishers.
func production(db *gorm.DB, c *Contact) {
	db.Save(c) // want `result of \(\*gorm.DB\).Save is discarded`
}
