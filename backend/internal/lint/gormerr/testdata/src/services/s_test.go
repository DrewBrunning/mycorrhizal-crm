package services

import "gorm.io/gorm"

// A discarded read finisher in a services _test.go makes a failed query read
// as "no rows": the count is 0 / the slice is empty and the assertion passes
// for the wrong reason (issue #3478).
func uncheckedReads(db *gorm.DB, c *Contact) {
	var n int64
	db.Model(c).Count(&n) // want `result of \(\*gorm.DB\).Count is discarded`
	db.Find(&[]Contact{}) // want `result of \(\*gorm.DB\).Find is discarded`
	db.First(c)           // want `result of \(\*gorm.DB\).First is discarded`
	_ = db.First(c)       // want `blank-assigned result of \(\*gorm.DB\).First is discarded`
}

// Reading .Error is the fix the lint wants.
func checkedReads(db *gorm.DB, c *Contact) error {
	var n int64
	if err := db.Model(c).Count(&n).Error; err != nil {
		return err
	}
	var cs []Contact
	if err := db.Find(&cs).Error; err != nil {
		return err
	}
	if err := db.First(c).Error; err != nil {
		return err
	}
	_ = db.First(c).Error
	return nil
}

// Only the read finishers are enforced in these test files: a write finisher
// that discards its result is out of scope for issue #3478.
func writeFinishersAreStillExempt(db *gorm.DB, c *Contact) {
	db.Save(c)
	db.Create(c)
}
