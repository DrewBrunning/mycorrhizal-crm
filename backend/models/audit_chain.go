package models

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"time"

	"mycorrhizal/logger"

	"gorm.io/gorm"
)

// Tamper-evident audit chain (issue #381, ASVS V7.3).
//
// Every AuditEvent carries Hash = SHA-256(prev_hash || canonical content) and
// PrevHash = the preceding row's Hash ("" for the head of the chain). A
// verifier recomputes the whole chain in id order: any insertion, deletion,
// reorder, or edit breaks the linkage at exactly the first affected row, which
// is what VerifyAuditChain reports.
//
// The chain detects tampering; it does not prevent it (an attacker with full
// DB write access can always recompute the chain, same as they can drop the
// immutability trigger). The sanctioned writers — the recorder's insert path,
// BackfillAuditChain (startup: hashes only rows that have no hash yet),
// GuardedAuditDelete (retention purge / user delete: verifies, deletes, and
// re-links only if the chain was intact beforehand) and RecomputeAuditChain
// (operator-invoked repair via cmd/audit-backfill) — are the only code that
// ever produces a hash, and they serialize on the recorder's chainMu so a
// live append can never interleave with a recompute.
//
// Tamper evidence must survive a restart (issue #3744): nothing on the server
// start or request path re-hashes a row that already carries a hash unless the
// chain was verified intact first. A break is reported (error log, system
// event, the scheduled integrity check) and left in place for the operator.

// auditChainGenesis is the PrevHash of the first row. Empty string is chosen
// over a fixed constant so the chain is deterministic and trivially inspectable.
const auditChainGenesis = ""

// AuditChainGap describes the first broken link in the audit chain.
type AuditChainGap struct {
	// EventID is the id of the row where the chain first broke.
	EventID uint   `json:"event_id"`
	Message string `json:"message"`
}

// auditChainContent is the canonical, hashable serialization of an event's
// stored content. Field order and tags are part of the hash's definition —
// changing them invalidates every existing chain, so treat this struct as
// frozen.
type auditChainContent struct {
	EntityType     string `json:"entity_type"`
	EntityID       string `json:"entity_id"`
	Operation      string `json:"operation"`
	UserID         uint   `json:"user_id"`
	BeforeSnapshot string `json:"before_snapshot"`
	CreatedAt      string `json:"created_at"`
}

// chainContent builds the canonical content bytes. CreatedAt is normalized to
// UTC microseconds so the hash is identical whether it is computed at insert
// (from an in-memory struct) or at verification (from a row re-read from
// SQLite, whose DATETIME precision is driver-dependent).
func (e *AuditEvent) chainContent() auditChainContent {
	return auditChainContent{
		EntityType:     e.EntityType,
		EntityID:       e.EntityID,
		Operation:      e.Operation,
		UserID:         e.UserID,
		BeforeSnapshot: e.BeforeSnapshot,
		CreatedAt:      e.CreatedAt.UTC().Truncate(time.Microsecond).Format(time.RFC3339Nano),
	}
}

// AuditChainHash computes the SHA-256 chain hash for an event given its
// predecessor's hash. Deterministic: the same event state always yields the
// same hash, at write time and at verify time.
func AuditChainHash(prevHash string, e *AuditEvent) string {
	content, err := json.Marshal(e.chainContent())
	if err != nil {
		// The content struct only holds strings and a uint — unmarshallable is
		// not reachable; a panic here would take the recorder goroutine down.
		return ""
	}
	h := sha256.New()
	h.Write([]byte(prevHash))
	h.Write([]byte{0}) // delimiter; prevHash is "" or exactly 64 hex chars
	h.Write(content)
	return hex.EncodeToString(h.Sum(nil))
}

// RecomputeAuditChain rewrites hash/prev_hash for every audit row, in id
// order, so the chain is complete and consistent. It is the explicit OPERATOR
// repair (cmd/audit-backfill) and is used by the sanctioned-delete helper once
// the chain has been verified intact. It is NOT called on server start any
// more: the server uses BackfillAuditChain, which refuses to touch rows that
// already carry a hash when the hashed prefix is broken (issue #3744).
//
// Idempotent and write-free when the chain is already consistent. Because the
// immutability trigger blocks UPDATE, it drops and re-creates that trigger
// around its writes, inside a single transaction — exactly the pattern
// migration 000034 itself uses. It takes the recorder's chainMu so it can
// never interleave with a live append.
//
// WARNING: this is a maintenance operation, not a verifier. It recalculates
// hashes for rows that already carry one, so running it against a tampered
// chain ERASES the evidence ("repairs" the tampering). Only an operator who has
// looked at the gap (cmd/audit-verify) should run it.
func RecomputeAuditChain(db *gorm.DB) error {
	if db == nil {
		return nil
	}
	unlock := lockAuditChain(db)
	defer unlock()
	return relinkAuditChain(db, 0)
}

func lockAuditChain(db *gorm.DB) func() {
	if rec, ok := AuditRecorderFor(db).(*auditLogger); ok {
		rec.chainMu.Lock()
		return rec.chainMu.Unlock
	}
	return func() {}
}

// relinkAuditChain rewrites the chain from the row at index `from` (in id
// order) onward, assuming rows before it are already verified. Caller holds
// chainMu. Runs its writes on db, which may itself be a transaction.
func relinkAuditChain(db *gorm.DB, from int) error {
	var events []AuditEvent
	if err := db.Order("id asc").Find(&events).Error; err != nil {
		return fmt.Errorf("audit chain: read events: %w", err)
	}
	if len(events) == 0 || from >= len(events) {
		return nil
	}

	type chainUpdate struct {
		id       uint
		prevHash string
		hash     string
	}
	var updates []chainUpdate
	prev := auditChainGenesis
	if from > 0 {
		prev = events[from-1].Hash
	}
	for _, e := range events[from:] {
		hash := AuditChainHash(prev, &e)
		if e.PrevHash != prev || e.Hash != hash {
			updates = append(updates, chainUpdate{id: e.ID, prevHash: prev, hash: hash})
		}
		prev = hash
	}
	if len(updates) == 0 {
		return nil
	}

	apply := func(tx *gorm.DB) error {
		if err := tx.Exec("DROP TRIGGER IF EXISTS audit_events_no_update").Error; err != nil {
			return fmt.Errorf("audit chain: drop immutability trigger: %w", err)
		}
		for _, u := range updates {
			if err := tx.Model(&AuditEvent{}).Where("id = ?", u.id).
				Updates(map[string]any{"hash": u.hash, "prev_hash": u.prevHash}).Error; err != nil {
				return fmt.Errorf("audit chain: update event %d: %w", u.id, err)
			}
		}
		if err := tx.Exec("CREATE TRIGGER IF NOT EXISTS audit_events_no_update " +
			"BEFORE UPDATE ON audit_events BEGIN " +
			"SELECT RAISE(ABORT, 'audit_events is append-only: UPDATE is not allowed'); END").Error; err != nil {
			return fmt.Errorf("audit chain: recreate immutability trigger: %w", err)
		}
		return nil
	}
	// gorm's Transaction on an open transaction nests as a savepoint.
	return db.Transaction(apply)
}

// BackfillAuditChain is the server-start chain step (issue #3744). It verifies
// the rows that already carry a hash, then hashes and links only the rows from
// the first empty-hash row onward (the migration-000034 backfill rows and rows
// appended unhashed by startup jobs). If the hashed prefix has a gap it writes
// NOTHING and returns the gap so the caller can report it and keep booting;
// repair is the explicit operator action (cmd/audit-backfill).
//
// It is write-free on an intact, fully-hashed chain.
func BackfillAuditChain(db *gorm.DB) (*AuditChainGap, error) {
	if db == nil {
		return nil, nil
	}
	unlock := lockAuditChain(db)
	defer unlock()

	var events []AuditEvent
	if err := db.Order("id asc").Find(&events).Error; err != nil {
		return nil, fmt.Errorf("audit chain: read events: %w", err)
	}
	n := len(events)
	for i, e := range events {
		if e.Hash == "" {
			n = i
			break
		}
	}
	if gap := firstChainGap(events[:n]); gap != nil {
		return gap, nil
	}
	return nil, relinkAuditChain(db, n)
}

// GuardedAuditDelete runs fn (a sanctioned delete of audit rows — the
// retention purge or a user-delete cascade) in one transaction under the
// recorder's chainMu. The chain is verified BEFORE fn runs: if it was intact
// (or only had unhashed rows pending) the survivors are re-linked in the same
// transaction; if it was already broken the delete still happens but nothing
// is re-hashed, and the pre-existing gap is returned so the caller reports it
// — a sanctioned delete can never launder an earlier break (issue #3744).
func GuardedAuditDelete(db *gorm.DB, fn func(tx *gorm.DB) error) (*AuditChainGap, error) {
	unlock := lockAuditChain(db)
	defer unlock()
	if rec, ok := AuditRecorderFor(db).(*auditLogger); ok && rec.sync {
		rec.guarded.Store(true)
		defer rec.guarded.Store(false)
	}

	var gap *AuditChainGap
	err := db.Transaction(func(tx *gorm.DB) error {
		var events []AuditEvent
		if err := tx.Order("id asc").Find(&events).Error; err != nil {
			return fmt.Errorf("audit chain: read events: %w", err)
		}
		n := len(events)
		for i, e := range events {
			if e.Hash == "" {
				n = i
				break
			}
		}
		gap = firstChainGap(events[:n])
		if err := fn(tx); err != nil {
			return err
		}
		if gap != nil {
			return nil
		}
		return relinkAuditChain(tx, 0)
	})
	if err != nil {
		return nil, err
	}
	return gap, nil
}

// ReportAuditChainGap logs a broken chain at error level and records a
// system_events row so it is visible in admin diagnostics. Best-effort.
// source names the code path that found it ("startup", "retention_purge",
// "user_delete").
func ReportAuditChainGap(ctx context.Context, db *gorm.DB, gap *AuditChainGap, source string) {
	if gap == nil {
		return
	}
	logger.Ctx(ctx).Error().Uint("event_id", gap.EventID).Str("source", source).
		Msg("audit chain BROKEN — tamper evidence preserved, chain NOT re-hashed; investigate, then run `make audit-backfill` to repair")
	failure := "failure"
	RecordSystemEvent(ctx, db, SystemEvent{
		EventType: SysEventIntegrationFailed,
		Severity:  "error",
		Component: "audit_chain",
		Operation: source,
		Result:    &failure,
		Error:     gap.Message,
		Detail:    fmt.Sprintf("first gap at audit event %d", gap.EventID),
	})
}

// firstChainGap verifies events (id order, all expected to carry a hash) and
// returns the first gap, or nil.
func firstChainGap(events []AuditEvent) *AuditChainGap {
	prev := auditChainGenesis
	for _, e := range events {
		if e.Hash == "" {
			return &AuditChainGap{EventID: e.ID, Message: fmt.Sprintf(
				"event %d has no hash (chain backfill pending: run the server once or `make audit-backfill`)", e.ID)}
		}
		if e.PrevHash != prev {
			return &AuditChainGap{EventID: e.ID, Message: fmt.Sprintf(
				"event %d prev_hash mismatch: stored %q, expected %q (a row was deleted, inserted, or reordered)", e.ID, e.PrevHash, prev)}
		}
		expected := AuditChainHash(prev, &e)
		if e.Hash != expected {
			return &AuditChainGap{EventID: e.ID, Message: fmt.Sprintf(
				"event %d hash mismatch: stored %q, expected %q (content was modified after recording)", e.ID, e.Hash, expected)}
		}
		prev = e.Hash
	}
	return nil
}

// VerifyAuditChain recomputes the hash chain and returns the FIRST gap, or nil
// when the chain is intact. It is read-only and never repairs anything. A gap
// message distinguishes:
//
//   - "backfill pending": a row still carries hash=” (migration 000034 applied
//     but RecomputeAuditChain has not run yet);
//   - "prev_hash mismatch": the row's stored PrevHash differs from the
//     predecessor's recomputed hash — a row was deleted, inserted, or had its
//     id/order changed;
//   - "hash mismatch": the row's stored Hash differs from a fresh
//     computation — its content was edited after recording.
func VerifyAuditChain(db *gorm.DB) ([]AuditChainGap, error) {
	if db == nil {
		return nil, nil
	}
	var events []AuditEvent
	if err := db.Order("id asc").Find(&events).Error; err != nil {
		return nil, fmt.Errorf("audit chain: read events: %w", err)
	}
	if len(events) == 0 {
		return nil, nil
	}

	if gap := firstChainGap(events); gap != nil {
		return []AuditChainGap{*gap}, nil
	}
	return nil, nil
}
