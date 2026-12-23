package controllers

import "gorm.io/gorm"

// A bare Create in a controllers _test.go is a discarded seed error: the row
// keeps its empty id and the request under test can 404 for the wrong reason.
func bareCreate(db *gorm.DB, c *Contact) {
	db.Create(c)     // want `result of \(\*gorm.DB\).Create is discarded`
	_ = db.Create(c) // want `blank-assigned result of \(\*gorm.DB\).Create is discarded`
}

// Reading .Error is the fix the lint wants.
func checkedCreate(db *gorm.DB, c *Contact) error {
	if err := db.Create(c).Error; err != nil {
		return err
	}
	_ = db.Create(c).Error
	return nil
}

// Create and the read finishers (Count/Find/First, issue #3478) are enforced in
// these test files: a failed read looks like "no rows". Write finishers other
// than Create keep the historical exemption, so a bare Save is not a
// diagnostic.
func otherFinishers(db *gorm.DB, c *Contact) {
	db.Save(c)
	db.First(c) // want `result of \(\*gorm.DB\).First is discarded`
}
