package services

import (
	"context"
	"sync"

	"mycorrhizal/models"

	"gorm.io/gorm"
)

// FieldDefinitionReindexer is an in-transaction seam for retire/restore.
// #3158's custom-field search index (field_values_fts) does NOT use it: the
// index is maintained by triggers on field_definitions and field_values
// (migration 000100), so retire/restore reindex in the same statement. The
// seam stays for any future non-SQL derived data.
//
// Original contract:
// It runs inside the same transaction as a retire or restore, after
// retired_at has been written, so an implementation can see the new state:
// remove the definition's search rows when def.IsRetired(), re-index its
// values when it is active again. The default is a no-op, which is correct
// until the search index exists.
type FieldDefinitionReindexer func(ctx context.Context, tx *gorm.DB, def models.FieldDefinition) error

var (
	fieldDefinitionReindexMu sync.RWMutex
	fieldDefinitionReindexer FieldDefinitionReindexer
)

// SetFieldDefinitionReindexer installs the #3158 reindex hook and returns a
// restore function for tests. The search layer installs it at startup; a nil
// hook restores the no-op.
func SetFieldDefinitionReindexer(fn FieldDefinitionReindexer) (restore func()) {
	fieldDefinitionReindexMu.Lock()
	previous := fieldDefinitionReindexer
	fieldDefinitionReindexer = fn
	fieldDefinitionReindexMu.Unlock()
	return func() {
		fieldDefinitionReindexMu.Lock()
		fieldDefinitionReindexer = previous
		fieldDefinitionReindexMu.Unlock()
	}
}

func reindexFieldDefinition(ctx context.Context, tx *gorm.DB, def models.FieldDefinition) error {
	fieldDefinitionReindexMu.RLock()
	fn := fieldDefinitionReindexer
	fieldDefinitionReindexMu.RUnlock()
	if fn == nil {
		return nil
	}
	return fn(ctx, tx, def)
}
