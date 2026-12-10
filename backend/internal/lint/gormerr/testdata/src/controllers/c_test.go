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

// Only Create is enforced in these test files for now: the unchecked
// query/Count finishers are tracked separately, so a bare Save here is not a
// diagnostic.
func otherFinishersAreStillExempt(db *gorm.DB, c *Contact) {
	db.Save(c)
	db.First(c)
}
