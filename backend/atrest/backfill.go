package atrest

import (
	"fmt"
	"strings"

	"gorm.io/gorm"
)

// EncryptedColumn describes one (table, column) pair whose values are
// encrypted at rest by the "encrypted"/"encryptedjson" serializers. Backfill
// must know this list because SQL cannot run AES-GCM — the data transform
// that encrypts pre-existing plaintext rows is a Go step, the same way
// RebuildSearchIndex is the Go step that rebuilds derived FTS data.
//
// IMPORTANT: keep this list in sync with the model struct tags that carry
// `serializer:encrypted` / `serializer:encryptedjson`. A column added here
// without a serializer tag (or vice versa) silently breaks one of the two
// consistency tests in backfill_test.go.
var EncryptedColumns = []string{
	"contacts.card",
	"contacts.crm",
	"contacts.passthrough",
	"contacts.how_we_met",
	"contacts.work_information",
	"contacts.contact_information",
	"life_events.description",
	"reminders.message",
	"reminder_completions.message",
	"gifts.description",
	"gifts.notes",
	"gifts.occasion",
	"preferences.value",
	"preferences.notes",
	"conversation_agenda.content",
	"audit_events.before_snapshot",
	"contact_sync_conflicts.local_value",
	"contact_sync_conflicts.remote_value",
	"contact_sync_links.synced_values",
	"contact_deletion_snapshots.payload",
	"entities.core",
	"entity_deletion_snapshots.payload",
	"mcp_tool_calls.params",
	"mcp_tool_calls.response",
}

// ConditionallyEncryptedColumns lists columns whose rows are encrypted only
// when their owning definition is secret (issue #3728). They use the
// "encryptedjsonpassthrough" serializer and are deliberately NOT in
// EncryptedColumns: Backfill must never encrypt every row of a mixed
// plaintext/ciphertext column. The secret-only rows are encrypted by the
// ledgered services.EncryptSecretFieldValuesAtRest startup backfill.
var ConditionallyEncryptedColumns = []string{"field_values.value"}

// auditEventsTable and auditEventsNoUpdateTrigger name the append-only audit
// log and the BEFORE UPDATE trigger that enforces its immutability (migration
// 000016, carried verbatim through the 000034 table rebuild). The trigger
// RAISE(ABORT)s every UPDATE, so a sanctioned maintenance writer that must
// rewrite audit_events rows drops it for the duration of its writes and
// recreates it before its transaction commits. Two writers already do this —
// migration 000034 itself and models.RecomputeAuditChain
// (models/audit_chain.go) — and backfillColumn is the third: encrypting a
// pre-existing plaintext before_snapshot is an in-place UPDATE.
//
// The DDL is a fourth copy of a string that already lives in three places
// rather than a shared constant because atrest must not import models (models
// blank-imports atrest to register the serializers) and models must not import
// atrest's internals; a shared home would be a new package for one trigger.
const (
	auditEventsTable           = "audit_events"
	auditEventsNoUpdateTrigger = "audit_events_no_update"

	auditEventsNoUpdateTriggerDDL = "CREATE TRIGGER IF NOT EXISTS " + auditEventsNoUpdateTrigger + " " +
		"BEFORE UPDATE ON " + auditEventsTable + " BEGIN " +
		"SELECT RAISE(ABORT, 'audit_events is append-only: UPDATE is not allowed'); END"
)

// Backfill encrypts any rows whose encrypted column still holds plaintext
// (written before at-rest encryption was enabled, or in a deployment that ran
// with serializers pass-through). Idempotent and re-runnable: values that
// already carry the ciphertext prefix are left untouched, so re-running after
// an interruption simply continues. Runs inside one transaction per column so
// a failure cannot leave a half-backfilled column.
//
// Row counts are preserved by construction — this only UPDATEs existing rows,
// never inserts or deletes. The issue's "existing rows are backfilled, not
// dropped (assert row counts before/after migration)" verification is pinned
// by TestBackfill_PreservesRowCounts.
//
// Backfill is a no-op when encryption is not armed (no master key configured)
// or when the data_encryption_keys table does not exist yet.
func Backfill(db *gorm.DB) error {
	if db == nil {
		return classify(ErrDBRequired, "atrest: backfill requires a db handle", nil)
	}
	engine.mu.RLock()
	on := engine.on
	engine.mu.RUnlock()
	if !on {
		return nil
	}

	for _, spec := range EncryptedColumns {
		table, column, ok := splitSpec(spec)
		if !ok {
			return classify(ErrMalformedSpec, fmt.Sprintf("atrest: malformed encrypted-column spec %q", spec), nil)
		}
		if err := backfillColumn(db, table, column); err != nil {
			return fmt.Errorf("atrest: backfill %s.%s: %w", table, column, err)
		}
	}
	return nil
}

// backfillColumn encrypts one column's remaining plaintext rows in a single
// transaction. It batches by streaming the plaintext rows and updating each
// in place; the NOT LIKE guard makes it idempotent across runs.
func backfillColumn(db *gorm.DB, table, column string) error {
	// GORM's native map scan handles both uint and string PKs without needing
	// to know the table's id type up front.
	rows := []map[string]interface{}{}
	sel := db.Table(table).
		Select(fmt.Sprintf("id, %s AS value", column)).
		Where(fmt.Sprintf("%s IS NOT NULL AND %s <> '' AND %s NOT LIKE ?", column, column, column), ciphertextPrefix+"%").
		Scan(&rows)
	if sel.Error != nil {
		if isNoSuchTable(sel.Error) {
			// Table doesn't exist (fresh DB, an AutoMigrate-only test, a
			// disabled feature) — nothing to backfill.
			return nil
		}
		return sel.Error
	}

	return db.Transaction(func(tx *gorm.DB) error {
		// audit_events is append-only at the DB level: a BEFORE UPDATE trigger
		// RAISE(ABORT)s every UPDATE. Drop it around the backfill's own
		// UPDATEs and recreate it before commit — the sanctioned-writer
		// pattern migration 000034 and models.RecomputeAuditChain use. SQLite
		// DDL is transactional, so if the loop below fails the ROLLBACK
		// restores the trigger with the rest of the transaction: no error path
		// leaves the table mutable.
		auditTable := table == auditEventsTable
		if auditTable {
			if err := tx.Exec("DROP TRIGGER IF EXISTS " + auditEventsNoUpdateTrigger).Error; err != nil {
				return err // # pragma: no cover — DROP TRIGGER IF EXISTS inside an open write transaction has no failure mode a test can arrange; the recreate a few lines down proves the transaction is writable
			}
		}
		for _, r := range rows {
			id, err := idAsString(r["id"])
			if err != nil {
				return err
			}
			value, ok := r["value"].(string)
			if !ok {
				// NULL/other driver types are skipped by the WHERE already.
				continue
			}
			ct, err := Encrypt(value)
			if err != nil {
				return err
			}
			if err := tx.Table(table).Where("id = ?", id).Update(column, ct).Error; err != nil {
				return err
			}
		}
		if auditTable {
			return tx.Exec(auditEventsNoUpdateTriggerDDL).Error
		}
		return nil
	})
}

// idAsString normalizes the driver's id value (int64 for INTEGER PKs, string
// for TEXT/UUID PKs) to a string usable in a WHERE id = ? clause.
func idAsString(id interface{}) (string, error) {
	switch v := id.(type) {
	case string:
		return v, nil
	case int64:
		return fmt.Sprintf("%d", v), nil
	case uint64:
		return fmt.Sprintf("%d", v), nil
	case int:
		return fmt.Sprintf("%d", v), nil
	case []byte:
		return string(v), nil
	default:
		return "", fmt.Errorf("unexpected id type %T", id)
	}
}

// isNoSuchTable reports whether err is SQLite's "no such table" error.
func isNoSuchTable(err error) bool {
	return err != nil && strings.Contains(err.Error(), "no such table")
}

// splitSpec splits "table.column" into its parts.
func splitSpec(spec string) (table, column string, ok bool) {
	for i := 0; i < len(spec); i++ {
		if spec[i] == '.' {
			return spec[:i], spec[i+1:], i > 0 && i < len(spec)-1
		}
	}
	return "", "", false
}
