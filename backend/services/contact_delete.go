package services

import (
	"fmt"
	"reflect"
	"time"

	"mycorrhizal/models"

	"github.com/google/uuid"
	"gorm.io/gorm"
)

// Contact delete cascade (issue #1495, ADR 0035).
//
// Soft delete never fires SQL ON DELETE CASCADE (CLAUDE.md backend trap #6), so
// every table that references a contact must be cleaned by hand. That checklist
// used to be ~30 hand-written statements inside a controller; it is now the
// declarative ContactCascadeRegistry below, consumed by every contact-delete
// path (DeleteContact, the bulk "delete" action, and CommitContactMerge's loser
// cleanup) so the paths cannot drift. Each step records whether it soft- or
// hard-deletes (trap #7) and why; contact_delete_registry_test.go proves the
// registry covers every table in the real migrated schema that references a
// contact, and that each step's mode agrees with its model.

// CascadeMode is how a registry step treats the rows it matches.
type CascadeMode string

const (
	// CascadeSoft soft-deletes (user-authored content: undo + sync tombstone,
	// trap #7). The step's model must carry gorm.DeletedAt.
	CascadeSoft CascadeMode = "soft"
	// CascadeHard physically deletes (edge/join-shaped or system-generated
	// rows, trap #7). The step's model must NOT carry gorm.DeletedAt, or GORM
	// would soft-delete it.
	CascadeHard CascadeMode = "hard"
	// CascadeMutate is not a delete: the step rewrites a row that must outlive
	// the contact (a dangling pointer cleared, a credential revoked).
	CascadeMutate CascadeMode = "mutate"
)

// ContactCascadeTarget identifies the contact being deleted. References are
// either the legacy Contact.ID FK or the Contact.VCardUID string reference.
type ContactCascadeTarget struct {
	ID       uint
	VCardUID string
	UserID   uint
	// BatchID is the deletion batch id stamped on the rows of a soft step that
	// keeps a deletion_batch_id column (contact_entity_links). Generated per
	// DeleteContactAssociations call.
	BatchID string
}

// CascadeStep is one dependent table's cleanup. Steps run in registry order;
// order is load-bearing where noted on the step.
type CascadeStep struct {
	// Table is the dependent table's name in the migrated schema.
	Table string
	// NewModel returns a fresh zero model for a delete step (nil for a raw
	// join-table delete, or a CascadeMutate step that supplies Apply).
	NewModel func() any
	Mode     CascadeMode
	// Match returns the WHERE clause (and args) selecting this contact's rows,
	// always scoped by user_id (trap #5). Unused by steps that set Apply, which
	// carry their own scoped statement.
	Match func(t ContactCascadeTarget) (string, []any)
	// Apply replaces the default delete for CascadeMutate steps.
	Apply func(tx *gorm.DB, t ContactCascadeTarget, now time.Time) error
	// After runs once the step's delete succeeded.
	After func(tx *gorm.DB, t ContactCascadeTarget, now time.Time) error
	// Reason is the recorded justification for the step's mode (ADR 0004/0035).
	Reason string
	// SnapshotSkip, on a CascadeHard step, records why its rows are NOT carried
	// in the contact's deletion snapshot and so are not restored with the
	// contact (ADR 0037 decision 9). A hard step without it must have a
	// restorer in contact_trash.go; TestContactDeletionPayload_* enforces both.
	SnapshotSkip string
}

func byID(t ContactCascadeTarget) (string, []any) {
	return "contact_id = ? AND user_id = ?", []any{t.ID, t.UserID}
}

func byEntity(t ContactCascadeTarget) (string, []any) {
	return "entity_id = ? AND user_id = ?", []any{t.VCardUID, t.UserID}
}

func byMemberUID(t ContactCascadeTarget) (string, []any) {
	return "member_vcard_uid = ? AND user_id = ?", []any{t.VCardUID, t.UserID}
}

// noteUUIDsOfContact is the subquery naming every note (soft-deleted or not)
// that belongs to the contact being deleted, by its stable UUID.
const noteUUIDsOfContact = "SELECT uuid FROM notes WHERE contact_id = ? AND user_id = ?"

// revokeNoteGrantsForContact revokes the owner's live standing-share grants on
// every note of the contact (issue #2562). It runs in the delete's
// transaction, after the notes are soft-deleted, and goes through the shared
// RevokeShareGrantsForEntity helper so audit and recipient notices match a
// direct note delete.
func revokeNoteGrantsForContact(tx *gorm.DB, t ContactCascadeTarget, now time.Time) error {
	var uuids []string
	if err := tx.Model(&models.ShareGrant{}).Distinct().
		Where("from_user_id = ? AND entity_type = ? AND status IN ? AND entity_id IN ("+noteUUIDsOfContact+")",
			t.UserID, models.ShareGrantEntityNote, models.ShareGrantLiveStatuses, t.ID, t.UserID).
		Pluck("entity_id", &uuids).Error; err != nil {
		return err
	}
	for _, id := range uuids {
		if _, err := RevokeShareGrantsForEntity(tx, t.UserID, models.ShareGrantEntityNote, id, now); err != nil {
			return err
		}
	}
	return nil
}

func byContactUID(t ContactCascadeTarget) (string, []any) {
	return "contact_vcard_uid = ? AND user_id = ?", []any{t.VCardUID, t.UserID}
}

// ContactCascadeRegistry returns the ordered, declarative list of every
// contact-dependent table and how a contact delete treats it. It returns a
// fresh slice each call so callers cannot mutate the shared registry.
func ContactCascadeRegistry() []CascadeStep {
	return []CascadeStep{
		// Ordering: reminders precede life_events. LifeEvent-linked reminders
		// (life_event_id) reference life events deleted further down; if the
		// order flips, those reminders survive the cascade and dangle.
		{
			Table:    "notification_deliveries",
			NewModel: func() any { return &models.NotificationDelivery{} },
			Mode:     CascadeHard,
			Match: func(t ContactCascadeTarget) (string, []any) {
				return "reminder_id IN (SELECT id FROM reminders WHERE contact_id = ? AND user_id = ?)", []any{t.ID, t.UserID}
			},
			SnapshotSkip: "delivery state of a reminder; the scheduler recreates it",
			Reason:       "N9: delivery state is a hard-deleted accessory of its reminder; the reminder is soft-deleted so the FK cascade never fires. Must run before the reminders step",
		},
		{
			Table: "reminders", NewModel: func() any { return &models.Reminder{} },
			Mode: CascadeSoft, Match: byID,
			Reason: "user-authored content: soft delete gives undo and a sync tombstone; carries an ON DELETE CASCADE FK to contacts that never fires on a soft-deleted parent",
		},
		{
			Table: "reminder_completions", NewModel: func() any { return &models.ReminderCompletion{} },
			Mode: CascadeSoft, Match: byID,
			Reason: "user-authored history: soft delete; FK cascade to contacts never fires",
		},
		{
			// Note images must be tombstoned before their note: the contact
			// cascade soft-deletes both, and a restore brings the rows back by id.
			Table: "note_images", NewModel: func() any { return &models.NoteImage{} },
			Mode: CascadeSoft,
			Match: func(t ContactCascadeTarget) (string, []any) {
				return "note_id IN (SELECT id FROM notes WHERE contact_id = ? AND user_id = ?)", []any{t.ID, t.UserID}
			},
			Reason: "ADR 0040 slice (b): user-authored image content; soft delete with its note so trash restore revives it; files stay until purge",
		},
		{
			Table: "notes", NewModel: func() any { return &models.Note{} },
			Mode: CascadeSoft, Match: byID,
			// Bulk soft deletes skip Note.AfterDelete (it fires on a zero-value
			// model), so advance updated_at on the just-tombstoned notes or a
			// T17 change-feed cursor stored before this delete misses them.
			// Only notes need this: of the soft-deleted children, only notes
			// (with contacts and activities) expose a ?since= change feed, so a
			// stale updated_at on a cascaded gift, life event or reminder is
			// never read by a sync client (#1471 grooming item 3). Add the same
			// bump if one of them gains a change feed.
			//
			// Issue #2562, ADR 0042 decision 10: the notes are soft-deleted and
			// come back on a trash restore, so a standing-share grant on one of
			// them is revoked here (a direct note delete does the same). Without
			// it a restore would re-arm access the owner already ended.
			After: func(tx *gorm.DB, t ContactCascadeTarget, now time.Time) error {
				if err := tx.Model(&models.Note{}).Unscoped().
					Where("contact_id = ? AND user_id = ? AND deleted_at IS NOT NULL", t.ID, t.UserID).
					UpdateColumn("updated_at", now).Error; err != nil {
					return err
				}
				return revokeNoteGrantsForContact(tx, t, now)
			},
			Reason: "user-authored content: soft delete; FK cascade to contacts never fires; live standing-share grants on the notes are revoked (entity_deleted) in the After hook so a restore cannot re-arm them (issue #2562)",
		},
		{
			Table: "activity_contacts", Mode: CascadeHard,
			Match: func(t ContactCascadeTarget) (string, []any) {
				return "contact_id = ? AND activity_id IN (SELECT id FROM activities WHERE user_id = ?)", []any{t.ID, t.UserID}
			},
			Reason: "many-to-many join table without a model; the activity itself survives other attendees",
		},
		{
			Table: "relationship_edges", NewModel: func() any { return &models.RelationshipEdge{} },
			Mode: CascadeHard,
			Match: func(t ContactCascadeTarget) (string, []any) {
				return "(source_id = ? OR target_id = ?) AND user_id = ?", []any{t.VCardUID, t.VCardUID, t.UserID}
			},
			Reason: "edge-shaped (either endpoint): natural-key unique index, trap #7",
		},
		{
			Table: "household_members", NewModel: func() any { return &models.HouseholdMember{} },
			Mode: CascadeHard, Match: byMemberUID,
			Reason: "join row; the household container survives for its other members",
		},
		{
			Table: "circle_members", NewModel: func() any { return &models.CircleMember{} },
			Mode: CascadeHard, Match: byMemberUID,
			Reason: "join row; the circle container survives for its other members",
		},
		{
			Table: "contact_tags", NewModel: func() any { return &models.ContactTag{} },
			Mode: CascadeHard, Match: byContactUID,
			Reason: "join row; the tag container survives for its other contacts",
		},
		{
			Table: "life_events", NewModel: func() any { return &models.LifeEvent{} },
			Mode: CascadeSoft, Match: byEntity,
			Reason: "user-authored content: soft delete",
		},
		{
			Table: "life_event_suggestion_resolutions", NewModel: func() any { return &models.LifeEventSuggestionResolution{} },
			Mode: CascadeHard, Match: byEntity,
			SnapshotSkip: "derived review memory; suggestions regenerate",
			Reason:       "ADR 0023: system-generated, join-shaped resolution memory; nothing to remember a decision about once the contact is gone",
		},
		{
			Table: "preferences", NewModel: func() any { return &models.Preference{} },
			Mode: CascadeSoft, Match: byEntity,
			Reason: "user-authored content: soft delete",
		},
		{
			Table: "field_values", NewModel: func() any { return &models.FieldValue{} },
			Mode: CascadeHard, Match: byEntity,
			Reason: "join-shaped (field definition x entity): trap #7",
		},
		{
			Table: "reach_out_suggestions", NewModel: func() any { return &models.ReachOutSuggestion{} },
			Mode: CascadeHard, Match: byContactUID,
			SnapshotSkip: "system-generated pending suggestion; the reach-out job recomputes it",
			Reason:       "issue #177: system-generated pending suggestion; the companion reminder is removed by the reminders step",
		},
		{
			Table: "conversation_agenda", NewModel: func() any { return &models.ConversationAgenda{} },
			Mode: CascadeSoft, Match: byEntity,
			Reason: "T21: user-authored content: soft delete",
		},
		{
			Table: "gifts", NewModel: func() any { return &models.Gift{} },
			Mode: CascadeSoft, Match: byEntity,
			Reason: "T20b: user-authored content: soft delete",
		},
		{
			Table: "cadence_policies", NewModel: func() any { return &models.CadencePolicy{} },
			Mode: CascadeSoft, Match: byEntity,
			Reason: "T19: user-authored content: soft delete",
		},
		{
			Table: "data_decay_policies", NewModel: func() any { return &models.DataDecayPolicy{} },
			Mode: CascadeSoft, Match: byEntity,
			Reason: "issue #352, ADR 0027: user-authored content: soft delete",
		},
		{
			Table: "occasion_obligations", NewModel: func() any { return &models.OccasionObligation{} },
			Mode: CascadeSoft, Match: byEntity,
			Reason: "ADR 0024, issue #1222: user-authored content: soft delete",
		},
		{
			Table: "occasion_event_attendees", NewModel: func() any { return &models.OccasionEventAttendee{} },
			Mode: CascadeHard, Match: byEntity,
			Reason: "ADR 0026, issue #1228: join row; the event survives because another attendee may still be invited",
		},
		{
			Table: "contact_sync_links", Mode: CascadeMutate,
			Apply:  func(*gorm.DB, ContactCascadeTarget, time.Time) error { return nil },
			Reason: "issue #2002, ADR 0037 decision 7: deliberately retained. The link is the tombstone that stops a CardDAV pull re-importing a deleted contact as a duplicate, and it is what lets a restored contact resume syncing as the same object; the sync pull skips a link whose contact is gone, and the subscription delete removes it",
		},
		{
			Table: "contact_sync_conflicts", NewModel: func() any { return &models.ContactSyncConflict{} },
			Mode: CascadeHard, Match: byID,
			SnapshotSkip: "review-queue state of a past sync; the next sync re-detects real conflicts",
			Reason:       "issue #395: system-generated; nothing left to review once the contact is gone",
		},
		{
			Table: "external_identities", NewModel: func() any { return &models.ExternalIdentity{} },
			Mode: CascadeHard, Match: byEntity,
			Reason: "T14: integration link keyed by VCardUID; hard delete",
		},
		{
			Table: "external_activities", NewModel: func() any { return &models.ExternalActivity{} },
			Mode: CascadeHard, Match: byEntity,
			Reason: "T14: enrichment event keyed by VCardUID; hard delete",
		},
		{
			Table: "contact_images", NewModel: func() any { return &models.ContactImage{} },
			Mode: CascadeSoft, Match: byContactUID,
			Reason: "ADR 0040 slice (c): user-authored gallery content; soft delete with the contact so trash restore revives it, files stay until purge",
		},
		{
			Table: "attachments", NewModel: func() any { return &models.Attachment{} },
			Mode: CascadeSoft, Match: byContactUID,
			Reason: "N7: user-authored content: soft delete; on-disk files are removed by the caller after the transaction commits",
		},
		{
			Table: "users", Mode: CascadeMutate,
			Apply: func(tx *gorm.DB, t ContactCascadeTarget, _ time.Time) error {
				return tx.Model(&models.User{}).Where("id = ? AND self_contact_vcard_uid = ?", t.UserID, t.VCardUID).
					Updates(map[string]any{
						"self_contact_vcard_uid":   nil,
						"self_contact_ambient_set": false,
						"self_contact_initialized": true,
					}).Error
			},
			Reason: "T90: the user's \"Me\" pointer must not dangle on a soft-deleted row and the deletion consumes the one automatic self contact (issue #3987); a no-op in the merge path where the pointer was already re-pointed to the keeper",
		},
		{
			Table: "feeds", Mode: CascadeMutate,
			Apply: func(tx *gorm.DB, t ContactCascadeTarget, now time.Time) error {
				return tx.Model(&models.Feed{}).
					Where("user_id = ? AND kind = ? AND entity_id = ? AND revoked_at IS NULL", t.UserID, models.FeedKindContact, t.VCardUID).
					Update("revoked_at", now).Error
			},
			Reason: "issue #382, ADR 0030 decision 6: revoked, not deleted -- the row stays for the audit trail and undo must not silently re-arm an export; account-aggregate feeds untouched",
		},
		{
			Table: "share_grants", Mode: CascadeMutate,
			Apply: func(tx *gorm.DB, t ContactCascadeTarget, now time.Time) error {
				_, err := RevokeShareGrantsForEntity(tx, t.UserID, models.ShareGrantEntityContact, t.VCardUID, now)
				return err
			},
			SnapshotSkip: "restore does not re-arm access: a person re-issues the grant (ADR 0042 decision 10, following ADR 0030 decision 6 and ADR 0037 decision 3)",
			Reason:       "issue #2289, ADR 0042 decision 10: live grants on the deleted contact are revoked with reason entity_deleted, not deleted -- the row is the owner's history and a grant has no deleted_at; terminal rows are purged after the retention window",
		},
		{
			Table: "dismissed_duplicate_pairs", NewModel: func() any { return &models.DismissedDuplicatePair{} },
			Mode: CascadeHard,
			Match: func(t ContactCascadeTarget) (string, []any) {
				return "(uid_low = ? OR uid_high = ?) AND user_id = ?", []any{t.VCardUID, t.VCardUID, t.UserID}
			},
			SnapshotSkip: "derived dismissal memory; duplicate detection regenerates candidates",
			Reason:       "T93: join-shaped dismissal naming this contact on either side of the ordered uid pair",
		},
		{
			Table: "import_source_links", NewModel: func() any { return &models.ImportSourceLink{} },
			Mode: CascadeHard,
			Match: func(t ContactCascadeTarget) (string, []any) {
				return "entity_kind = ? AND entity_uid = ? AND user_id = ?", []any{models.ImportSourceLinkKindContact, t.VCardUID, t.UserID}
			},
			Reason: "issue #2063, ADR 0004: ledger row is join-shaped bookkeeping (hard-delete per ImportSourceLink); left behind it makes a re-import skip the deleted contact and the integrity scan report a dangling INV-D4 reference. Only the contact-kind row; child-entity links are not contact-keyed",
		},
		{
			Table: "contact_entity_links", NewModel: func() any { return &models.ContactEntityLink{} },
			Mode: CascadeSoft, Match: byContactUID,
			Apply: func(tx *gorm.DB, t ContactCascadeTarget, now time.Time) error {
				// Soft delete stamping the contact deletion's batch id (ADR 0043
				// decision 6). Only live links: one the user deleted earlier is
				// not part of this batch. RestoreContact revives the ids the
				// snapshot recorded through reviveContactEntityLinks, which
				// demotes a colliding primary and skips a deleted entity.
				return tx.Exec(`UPDATE contact_entity_links
					SET deleted_at = ?, updated_at = ?, deletion_batch_id = ?,
					    revision = revision + 1, etag = 'e-' || id || '-' || (revision + 1)
					WHERE contact_vcard_uid = ? AND user_id = ? AND deleted_at IS NULL`,
					now, now, t.BatchID, t.VCardUID, t.UserID).Error
			},
			Reason: "ADR 0043 decision 6: soft delete (a deliberate ADR 0004 join-row exception) so trash restore revives the link; the entity itself is untouched",
		},
		{
			Table: "contact_field_overrides", NewModel: func() any { return &models.ContactFieldOverride{} },
			Mode: CascadeHard, Match: byContactUID,
			Reason: "issue #1997: join-shaped per-contact display preference keyed by VCardUID; hard delete leaves no orphan rows, and the rows are carried in the deletion snapshot so a trash restore brings the user's customization back",
		},
	}
}

// DeleteContactAssociations removes every row that references contact -- the
// full cascade except the contact row itself -- by walking
// ContactCascadeRegistry in order. It must run inside an existing transaction
// (tx). now stamps the notes tombstone-touch and the feed revocation.
func DeleteContactAssociations(tx *gorm.DB, contact models.Contact, userID uint, now time.Time) error {
	target := ContactCascadeTarget{ID: contact.ID, VCardUID: contact.VCardUID, UserID: userID, BatchID: uuid.NewString()}
	for _, step := range ContactCascadeRegistry() {
		if err := runCascadeStep(tx, step, target, now); err != nil {
			return err
		}
	}
	return nil
}

// deleteCascadeRows is the default step body: delete the matched rows through
// the step's model (so soft delete and model hooks behave exactly as a direct
// tx.Delete would), or by raw SQL for a model-less join table.
//
// When the step's model is audited (models.AuditedEntity — notes, reminders,
// life events, gifts), every row it removes gets its own delete audit event,
// exactly as a single-row delete would record. These types have create and
// update events in the log, so without one their audit history would end with
// no delete, as though the row still existed (issue #1471 follow-up). The bulk
// statement's own hook fires once on a zero-value model and is dropped
// centrally, so the matched rows are loaded first and recorded explicitly —
// one extra SELECT per audited step, the delete itself stays one statement.
func deleteCascadeRows(tx *gorm.DB, step CascadeStep, target ContactCascadeTarget) error {
	query, args := step.Match(target)
	if step.NewModel == nil {
		return tx.Exec(fmt.Sprintf("DELETE FROM %s WHERE %s", step.Table, query), args...).Error
	}
	model := step.NewModel()
	if _, audited := model.(models.AuditedEntity); !audited {
		return tx.Where(query, args...).Delete(model).Error
	}

	rows := reflect.New(reflect.SliceOf(reflect.TypeOf(model).Elem())) // *[]T
	if err := tx.Where(query, args...).Find(rows.Interface()).Error; err != nil {
		return err
	}
	if err := tx.Where(query, args...).Delete(model).Error; err != nil {
		return err
	}
	list := rows.Elem()
	for i := 0; i < list.Len(); i++ {
		models.RecordCascadeDelete(tx, list.Index(i).Addr().Interface().(models.AuditedEntity))
	}
	return nil
}

func runCascadeStep(tx *gorm.DB, step CascadeStep, target ContactCascadeTarget, now time.Time) error {
	var err error
	if step.Apply != nil {
		err = step.Apply(tx, target, now)
	} else {
		err = deleteCascadeRows(tx, step, target)
	}
	if err != nil {
		return err
	}
	if step.After != nil {
		return step.After(tx, target, now)
	}
	return nil
}

// DeleteContactInTx runs the whole contact delete inside tx: the registry
// cascade, then the contact row itself (soft delete).
func DeleteContactInTx(tx *gorm.DB, contact models.Contact, userID uint, now time.Time) error {
	if err := DeleteContactAssociations(tx, contact, userID, now); err != nil {
		return err
	}
	return tx.Delete(&contact).Error
}

// DeleteContact deletes contact and everything that references it in a single
// transaction, so the cascade either completes or rolls back whole (N5 trap).
// It also writes the deletion snapshot that makes the contact restorable from
// the trash (ADR 0037) in that same transaction. Callers must NOT remove photo
// or attachment files: they stay on disk until the contact is purged.
//
// An optional If-Match value (the REST DELETE header) is re-checked as the
// transaction's first statement against the row's freshly read revision
// (issue #4073, ADR 0018 §5). Callers without a precondition omit it.
func DeleteContact(db *gorm.DB, contact models.Contact, userID uint, now time.Time, ifMatch ...string) error {
	return db.Transaction(func(tx *gorm.DB) error {
		if err := CheckDeletePrecondition(tx, firstIfMatch(ifMatch), "Contact", "contacts", contact.ID, userID); err != nil {
			return err
		}
		payload, err := captureContactDeletion(tx, contact, userID)
		if err != nil {
			return err
		}
		if err := DeleteContactInTx(tx, contact, userID, now); err != nil {
			return err
		}
		return writeContactDeletionSnapshot(tx, contact, userID, now, payload)
	})
}
