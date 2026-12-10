package controllers

import "gorm.io/gorm"

type Contact struct{ ID uint }

// Production files under a testFileDirs directory keep the full set of
// finishers; only _test.go narrows to Create.
func production(db *gorm.DB, c *Contact) {
	db.Save(c) // want `result of \(\*gorm.DB\).Save is discarded`
}
