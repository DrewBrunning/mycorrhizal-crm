package services

import (
	"errors"

	apperrors "mycorrhizal/errors"

	"gorm.io/gorm"
)

// CheckDeletePrecondition is the conditional-DELETE race fix (issue #4073,
// ADR 0018 §5). It must run as the first statement of the delete's own write
// transaction: SQLite's _txlock=immediate has already taken the write lock at
// BEGIN (backend trap #9), so no concurrent update can land between this
// re-read and the delete that follows.
//
// It re-reads the row's revision scoped by id, owner (user_id) and
// deleted_at IS NULL, then evaluates the request's If-Match against that fresh
// revision with CheckIfMatch (which uses IfMatchSatisfied). A missing row (or
// one soft-deleted / owned by someone else) rolls the transaction back with
// 404; a stale If-Match rolls it back with the existing 412 shape; an absent
// or `*` If-Match permits the delete as before.
//
// Callers must NOT put `AND revision = ?` on the final DELETE statement
// instead: a cascade can bump the row's own revision before that statement
// runs (for example RelationshipEdge.AfterDelete bumps both contacts), which
// would turn valid deletes into 412s.
func CheckDeletePrecondition(tx *gorm.DB, ifMatch, entity, table string, id any, ownerID uint) error {
	var row struct{ Revision int64 }
	err := tx.Table(table).
		Select("revision").
		Where("id = ? AND user_id = ? AND deleted_at IS NULL", id, ownerID).
		Take(&row).Error
	if errors.Is(err, gorm.ErrRecordNotFound) {
		// Keep gorm.ErrRecordNotFound in the chain so existing service callers
		// that classify a missing row with errors.Is keep working, while the
		// HTTP handlers can abort with the typed 404.
		return apperrors.ErrNotFound(entity).WithDetails("id", id).WithError(gorm.ErrRecordNotFound)
	}
	if err != nil {
		return err
	}
	if appErr := CheckIfMatch(ifMatch, row.Revision); appErr != nil {
		return appErr
	}
	return nil
}

// firstIfMatch returns the optional If-Match value passed to a service delete
// helper, defaulting to "" (no precondition) for callers without one.
func firstIfMatch(ifMatch []string) string {
	if len(ifMatch) == 0 {
		return ""
	}
	return ifMatch[0]
}
