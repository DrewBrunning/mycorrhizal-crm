package controllers

import (
	"context"
	"os"

	"mycorrhizal/attachments"
	"mycorrhizal/imaging"
	"mycorrhizal/logger"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// deleteUserCascade removes every row owned by userID across the tables this
// project's delete-cascade checklist enumerates (backend trap #6). It is
// shared by the admin-only DeleteUser and the self-service DeleteOwnAccount,
// which differ only in their guards, audit handling, and response shape —
// the cascade mechanics themselves are the same regardless of who triggers
// them. Callers must run this inside a transaction and pre-load the deleted
// user's attachment stored names beforehand (deleteUserAttachmentFiles removes
// the actual files afterward, once the transaction has committed).
//
// SkipHooks is deliberate, extending the reasoning DeleteOwnAccount's
// "issue #972 decision 3" comment already applies to the top-level
// self-delete audit event to every per-entity CRUD audit hook (Contact,
// Note, Activity, Circle, Tag, Household, Reminder, ...) these deletes would
// otherwise fire: audit_events.user_id is a NOT NULL FK to users.id with ON
// DELETE CASCADE, and this transaction always ends by hard-deleting the user
// row, so any per-entity delete-audit row would either be cascade-deleted
// the instant that happens (if it landed earlier in this same transaction)
// or fail its FK and be dropped by the fire-and-forget audit logger (it
// always writes through a separate DB session — see models/audit.go's
// auditLogger doc comment — so ordering against this transaction's commit is
// never guaranteed). Recording it is pointless either way, and without
// SkipHooks it isn't even harmless: several of these hooks (Circle, Tag,
// Household, Reminder) have no soft-delete guard, so they fire once per bulk
// Delete call here regardless of how many rows actually matched — on an
// account with none of that entity type, they still fire with a zero-value
// model (empty entity ID, user_id 0), which can never satisfy the FK and
// logs a spurious warning on every single account deletion. SkipHooks
// removes the futile write (and its log noise) at the source instead of
// papering over it downstream; it is safe here because no model in this
// cascade has a BeforeDelete hook, and the only BeforeSave use above
// (promoting another user to admin in DeleteOwnAccount) runs before this
// call, not through it.
//
// Every per-table `return err` below is exercised by the DB-fault sweep
// (routes/db_fault_sweep_test.go, issue #1476), which fails each statement of
// DELETE /account in turn and asserts the transaction rolled back and the
// response leaks no SQL — so these arms carry no coverage pragma. A failure
// here only ever means a genuine SQLite/disk-level error, never an orphaned
// reference: every FK from another table to `users` is either swept here or
// carries `ON DELETE CASCADE`, which controllers/delete_cascade_coverage_test.go
// proves structurally.
//
// Every model here that carries gorm.DeletedAt is deleted with Unscoped()
// (backend trap #7: DeleteUser is a hard delete). A plain Delete would only
// tombstone the row and leave it to the `users` FK's ON DELETE CASCADE to
// remove it; the coverage sweep counts Unscoped, so a regression fails there.
func deleteUserCascade(tx *gorm.DB, userID uint) error {
	tx = tx.Session(&gorm.Session{SkipHooks: true})

	// Delete attachments (N7 — hard: account gone, no tombstoning needed).
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.Attachment{}).Error; err != nil {
		return err
	}

	// Delete reminders (hard — user account gone, no tombstoning needed).
	// N9: their notification delivery state is hard-deleted first (the
	// reminder rows are Unscoped()-removed here, so the FK cascade would
	// cover it — this explicit pass keeps the manual-cascade checklist
	// complete rather than relying on the constraint).
	if err := tx.Where("reminder_id IN (SELECT id FROM reminders WHERE user_id = ?)", userID).Delete(&models.NotificationDelivery{}).Error; err != nil {
		return err
	}
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.Reminder{}).Error; err != nil {
		return err
	}

	// Delete contact shares where the user is either party (hard —
	// payload could carry data about the other party's contacts; no
	// tombstoning once the account is gone). ContactShare has no soft
	// delete of its own, so no Unscoped() needed here.
	if err := tx.Where("from_user_id = ? OR to_user_id = ?", userID, userID).Delete(&models.ContactShare{}).Error; err != nil {
		return err
	}

	// Delete standing-share grants where the user is either party, and share
	// blocks naming them on either side (ADR 0042 decision 13). Hard: a grant
	// has no deleted_at (its status is the lifecycle), and an outgoing grant
	// must stop authorizing reads the moment its owner is gone while an
	// incoming one has no recipient left. Both tables also carry ON DELETE
	// CASCADE FKs; the explicit pass keeps the manual checklist complete.
	//
	// Before that delete, each live incoming grant writes a `revoke` audit
	// event with reason `recipient_deleted` on the OWNER's trail so the
	// owner's list does not silently lose rows (ADR 0042 decision 10, issue
	// #2291). The owner is another user, so the audit FK is satisfied; both
	// DeleteUser and DeleteOwnAccount run this cascade.
	if err := services.AuditRecipientDeletion(tx, userID, services.Now()); err != nil {
		return err
	}
	if err := tx.Where("from_user_id = ? OR to_user_id = ?", userID, userID).Delete(&models.ShareGrant{}).Error; err != nil {
		return err
	}
	// In-app share notices naming the user on either side (issue #2291).
	if err := tx.Where("user_id = ? OR from_user_id = ?", userID, userID).Delete(&models.ShareGrantNotification{}).Error; err != nil {
		return err
	}
	if err := tx.Where("blocker_user_id = ? OR blocked_user_id = ?", userID, userID).Delete(&models.ShareBlock{}).Error; err != nil {
		return err
	}

	// Delete note images (hard — account gone, no tombstoning needed; ADR 0040).
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.NoteImage{}).Error; err != nil {
		return err
	}

	// Delete notes (hard)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.Note{}).Error; err != nil {
		return err
	}

	// Delete activity_contacts associations (many-to-many)
	if err := tx.Exec("DELETE FROM activity_contacts WHERE activity_id IN (SELECT id FROM activities WHERE user_id = ?)", userID).Error; err != nil {
		return err
	}

	// Delete activity images (hard — account gone, no tombstoning needed;
	// ADR 0040). Files are removed by the caller after this transaction commits.
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.ActivityImage{}).Error; err != nil {
		return err
	}

	// Delete activities (hard)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.Activity{}).Error; err != nil {
		return err
	}

	// Delete webhook deliveries, then webhooks (child before parent;
	// WebhookDelivery has no direct UserID, only WebhookID)
	if err := tx.Exec("DELETE FROM webhook_deliveries WHERE webhook_id IN (SELECT id FROM webhooks WHERE user_id = ?)", userID).Error; err != nil {
		return err
	}
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.Webhook{}).Error; err != nil {
		return err
	}

	// Delete CardDAV contact sync links, then subscriptions (child before parent)
	if err := tx.Where("user_id = ?", userID).Delete(&models.ContactSyncLink{}).Error; err != nil {
		return err
	}
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.ContactSubscription{}).Error; err != nil {
		return err
	}

	// Delete household memberships, then households (child before parent)
	if err := tx.Where("user_id = ?", userID).Delete(&models.HouseholdMember{}).Error; err != nil {
		return err
	}
	if err := tx.Where("user_id = ?", userID).Delete(&models.Household{}).Error; err != nil {
		return err
	}

	// Delete CardDAV sync scope rows, then circles (child before parent;
	// the scope's default_circle_id FK is ON DELETE SET NULL, but the rows
	// die with the account anyway -- ADR 0041).
	if err := tx.Where("user_id = ?", userID).Delete(&models.CardDAVSyncScopeCircle{}).Error; err != nil {
		return err
	}
	if err := tx.Where("user_id = ?", userID).Delete(&models.CardDAVSyncScope{}).Error; err != nil {
		return err
	}

	// Delete circle memberships, then circles (child before parent)
	if err := tx.Where("user_id = ?", userID).Delete(&models.CircleMember{}).Error; err != nil {
		return err
	}
	if err := tx.Where("user_id = ?", userID).Delete(&models.Circle{}).Error; err != nil {
		return err
	}

	// Delete contact tags, then tags (child before parent)
	if err := tx.Where("user_id = ?", userID).Delete(&models.ContactTag{}).Error; err != nil {
		return err
	}
	if err := tx.Where("user_id = ?", userID).Delete(&models.Tag{}).Error; err != nil {
		return err
	}

	// Delete custom field values, then field definitions (child before parent)
	if err := tx.Where("user_id = ?", userID).Delete(&models.FieldValue{}).Error; err != nil {
		return err
	}
	if err := tx.Where("user_id = ?", userID).Delete(&models.FieldDefinition{}).Error; err != nil {
		return err
	}

	// Delete CardDAV sync token
	if err := tx.Where("user_id = ?", userID).Delete(&models.CardDAVSync{}).Error; err != nil {
		return err
	}

	// Delete API tokens
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.ApiToken{}).Error; err != nil {
		return err
	}

	// Delete private feed credentials (issue #382, ADR 0030 decision 6) —
	// hard delete, because token_hash is unique and a lingering row would
	// block nothing but serves no audit purpose once the owner is gone.
	if err := tx.Where("user_id = ?", userID).Delete(&models.Feed{}).Error; err != nil {
		return err
	}

	// Delete device grants (issue #722) — the biometric-login credentials
	// die with the account, exactly like API tokens.
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.DeviceGrant{}).Error; err != nil {
		return err
	}

	// Delete session rows (issue #866) — hard delete; the FK is ON DELETE
	// CASCADE but the manual enumeration is the convention (backend trap #6).
	if err := tx.Where("user_id = ?", userID).Delete(&models.Session{}).Error; err != nil {
		return err
	}

	// Delete reminder completions
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.ReminderCompletion{}).Error; err != nil {
		return err
	}

	// Delete calendar event links, then calendar subscriptions (child before parent)
	if err := tx.Where("user_id = ?", userID).Delete(&models.CalendarEventLink{}).Error; err != nil {
		return err
	}
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.CalendarSubscription{}).Error; err != nil {
		return err
	}

	// Delete relationship-graph edges
	if err := tx.Where("user_id = ?", userID).Delete(&models.RelationshipEdge{}).Error; err != nil {
		return err
	}

	// Delete life events (hard)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.LifeEvent{}).Error; err != nil {
		return err
	}

	// Delete life-event-suggestion resolution memory (ADR 0023, hard)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.LifeEventSuggestionResolution{}).Error; err != nil {
		return err
	}

	// Delete preferences (hard)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.Preference{}).Error; err != nil {
		return err
	}

	// Delete cadence policies (hard)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.CadencePolicy{}).Error; err != nil {
		return err
	}

	// Delete data decay policies (hard) — issue #352, docs/adrs/0027-data-decay.md
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.DataDecayPolicy{}).Error; err != nil {
		return err
	}

	// Delete conversation agenda items (hard)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.ConversationAgenda{}).Error; err != nil {
		return err
	}

	// Delete gift records (hard)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.Gift{}).Error; err != nil {
		return err
	}

	// Delete occasion obligations (hard) — docs/adrs/0024-occasions.md, issue #387, ticket #1222
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.OccasionObligation{}).Error; err != nil {
		return err
	}

	// Delete occasion event attendees, then occasion events (child before
	// parent) — docs/adrs/0026-occasions-events.md, issue #1228. Events are
	// soft-deleted content, so the FK cascade from the hard-deleted user row
	// never fires for them; the manual enumeration is the convention.
	if err := tx.Where("user_id = ?", userID).Delete(&models.OccasionEventAttendee{}).Error; err != nil {
		return err
	}
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.OccasionEvent{}).Error; err != nil {
		return err
	}

	// Delete external integration links and enrichment events (T14 —
	// hard delete, edge/join-shaped)
	if err := tx.Where("user_id = ?", userID).Delete(&models.ExternalIdentity{}).Error; err != nil {
		return err
	}
	if err := tx.Where("user_id = ?", userID).Delete(&models.ExternalActivity{}).Error; err != nil {
		return err
	}

	// Delete reach-out suggestions and the detection watermark (issue
	// #177 — hard delete, system-generated/cursor-shaped)
	if err := tx.Where("user_id = ?", userID).Delete(&models.ReachOutSuggestion{}).Error; err != nil {
		return err
	}
	if err := tx.Where("user_id = ?", userID).Delete(&models.ReachOutCursor{}).Error; err != nil {
		return err
	}

	// Delete CardDAV sync conflicts (issue #395 — hard delete,
	// system-generated; nothing left to review once the account is gone)
	if err := tx.Where("user_id = ?", userID).Delete(&models.ContactSyncConflict{}).Error; err != nil {
		return err
	}

	// Delete the user's Immich connection config (T15/T16)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.ImmichConfig{}).Error; err != nil {
		return err
	}

	// Delete the user's file-integration connection configs (P2a/P2b/P2c —
	// Paperless-ngx, Seafile, Nextcloud/ownCloud WebDAV)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.PaperlessConfig{}).Error; err != nil {
		return err
	}
	// GeoPulse location-history connection config (issue #160, ADR 0033)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.GeoPulseConfig{}).Error; err != nil {
		return err
	}
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.SeafileConfig{}).Error; err != nil {
		return err
	}
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.WebDAVConfig{}).Error; err != nil {
		return err
	}

	// Delete the user's notification channel config and push device
	// subscriptions (N9 — hard: account gone, no tombstoning needed)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.NotificationConfig{}).Error; err != nil {
		return err
	}
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.PushSubscription{}).Error; err != nil {
		return err
	}

	// Per-channel delivery health (issue #3157 — counters and error classes
	// only; hard, account gone).
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.NotificationChannelState{}).Error; err != nil {
		return err
	}

	// RFC 8628 device-authorization flows the user decided (issue #3440 —
	// short-lived operational rows; hard, account gone). Unowned pending flows
	// belong to no account and age out on their own.
	if err := tx.Where("user_id = ?", userID).Delete(&models.DeviceAuthorization{}).Error; err != nil {
		return err
	}

	// MCP call history (issue #3351 — masked audit summaries; hard, account gone).
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.MCPToolCall{}).Error; err != nil {
		return err
	}

	// Mobile push device registrations (M2 — account gone, no tombstoning
	// needed; matches PushSubscription above)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.DeviceRegistration{}).Error; err != nil {
		return err
	}

	// Delete link field types (hard — user account gone, no
	// tombstoning needed; matches the other DeletedAt-bearing entities
	// above, e.g. CadencePolicy/Preference/LifeEvent)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.LinkFieldType{}).Error; err != nil {
		return err
	}

	// Saved contact-list views (issue #3835 — hard, including soft-deleted
	// rows: the account is gone)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.SavedContactView{}).Error; err != nil {
		return err
	}

	// T93: duplicate-pair dismissal memory (hard, edge/join-shaped — account
	// gone, no tombstoning needed)
	if err := tx.Where("user_id = ?", userID).Delete(&models.DismissedDuplicatePair{}).Error; err != nil {
		return err
	}

	// Issue #1997: per-contact field visibility overrides (hard, join-shaped
	// display preference — account gone, no tombstoning needed; the FK cascade
	// would cover it, but the manual checklist stays complete)
	if err := tx.Where("user_id = ?", userID).Delete(&models.ContactFieldOverride{}).Error; err != nil {
		return err
	}

	// N8: hashed 2FA recovery codes (hard, join-shaped — a code is its
	// hash; the FK cascade on recovery_codes.user_id would cover it, but
	// the manual-cascade checklist stays complete rather than relying on
	// the constraint)
	if err := tx.Where("user_id = ?", userID).Delete(&models.RecoveryCode{}).Error; err != nil {
		return err
	}

	// Issue #593: WebAuthn passkeys (hard, join-shaped — natural key
	// (user_id, credential_id); FK cascade would cover it, but the manual
	// checklist stays complete rather than relying on the constraint)
	if err := tx.Where("user_id = ?", userID).Delete(&models.WebAuthnCredential{}).Error; err != nil {
		return err
	}

	// Delete import run history (issue #651 — hard, user-scoped
	// operational bookkeeping; the account is gone, nothing to keep).
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.ImportRun{}).Error; err != nil {
		return err
	}

	// Delete idempotency-key replay records (issue #459, CON-04 — hard,
	// user-scoped, transient dedup bookkeeping).
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.IdempotencyKey{}).Error; err != nil {
		return err
	}

	// Delete contact gallery images (hard — account gone, no tombstoning).
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.ContactImage{}).Error; err != nil {
		return err
	}

	// Reusable entities (issue #2295, ADR 0043): all four tables, hard, before
	// contacts. Links first, then their entities; field values of entities were
	// removed with the user's field values above.
	for _, model := range []any{&models.ContactEntityLink{}, &models.EntityDeletionSnapshot{}, &models.DismissedEntityPair{}, &models.Entity{}} {
		if err := tx.Unscoped().Where("user_id = ?", userID).Delete(model).Error; err != nil {
			return err
		}
	}

	// Delete contacts (hard)
	if err := tx.Unscoped().Where("user_id = ?", userID).Delete(&models.Contact{}).Error; err != nil {
		return err
	}

	// Delete the user row itself (hard — accounts must be re-registerable, T26)
	if err := tx.Unscoped().Delete(&models.User{}, userID).Error; err != nil {
		return err
	}

	return nil
}

// loadUserImageNames collects both variants' stored names for the given image
// models, so account deletion can remove files after the rows are gone.
func loadUserImageNames(db *gorm.DB, userID uint, imageModels ...any) ([]string, error) {
	var names []string
	for _, model := range imageModels {
		var stored, thumbs []string
		if err := db.Model(model).Where("user_id = ?", userID).Pluck("stored_name", &stored).Error; err != nil {
			return nil, err
		}
		if err := db.Model(model).Where("user_id = ?", userID).Pluck("thumb_name", &thumbs).Error; err != nil {
			return nil, err
		}
		names = append(names, stored...)
		names = append(names, thumbs...)
	}
	return names, nil
}

// deleteUserImageFiles removes gallery image files owned by a deleted user.
// storedNames were captured before the transaction deleted the rows.
func deleteUserImageFiles(c *gin.Context, userID uint, storedNames []string) {
	dir := currentConfig(c).ImagesDir
	if dir == "" || len(storedNames) == 0 {
		return
	}
	store := imaging.Store{Dir: dir}
	log := logger.FromContext(c)
	for _, name := range storedNames {
		if err := store.Remove(userID, name); err != nil {
			log.Warn().Err(err).Str("stored_name", name).Msg("Failed to delete user image file")
		}
	}
}

// deleteUserAttachmentFiles removes attachment files owned by a deleted user
// from disk (N7). storedNames were captured before the transaction deleted the
// rows.
func deleteUserAttachmentFiles(c *gin.Context, storedNames []string) {
	dir := currentConfig(c).AttachmentsDir
	if dir == "" || len(storedNames) == 0 {
		return
	}
	log := logger.FromContext(c)
	for _, name := range storedNames {
		path, err := attachments.StoredPath(dir, name)
		if err != nil {
			log.Warn().Err(err).Str("stored_name", name).Msg("Failed to resolve attachment path for user cleanup")
			continue
		}
		if err := os.Remove(path); err != nil && !os.IsNotExist(err) {
			log.Warn().Err(err).Str("path", path).Msg("Failed to delete user attachment file")
		}
	}
}

// flushAuditBeforeUserDelete drains the async audit recorder before a user is
// hard-deleted (issue #1693). Events queued for that user are persisted first
// and then removed by the audit_events ON DELETE CASCADE FK, instead of racing
// the delete and failing the FK. Waits for all in-flight audit writes (short
// single-row inserts). Call outside any transaction. An event queued after
// this flush but before the delete commits is tolerated in
// models.auditLogger.persist.
func flushAuditBeforeUserDelete(db *gorm.DB, userID uint) {
	if rec := models.AuditRecorderFor(db); rec != nil {
		models.NoteUserDeletion(rec, userID)
		rec.Flush()
	}
}

// deleteUserWithAuditChain runs the user-delete cascade inside
// models.GuardedAuditDelete (issues #3444, #3744). The audit_events ON DELETE
// CASCADE FK removes the deleted user's rows from the middle of a chain that
// spans every user; the chain is verified before the cascade, under the
// recorder's chain lock and in the same transaction, and re-linked only if it
// was intact. An already-broken chain is not re-hashed (the gap is reported),
// so deleting a user cannot launder an earlier tamper.
func deleteUserWithAuditChain(db *gorm.DB, fn func(tx *gorm.DB) error) error {
	gap, err := models.GuardedAuditDelete(db, fn)
	if err != nil {
		return err
	}
	models.ReportAuditChainGap(context.Background(), db, gap, "user_delete")
	return nil
}
