package controllers

// TestDeleteCascadeCoverage is the delete-cascade completeness pin (issue
// #611): every table in the real migrated schema must have a declared deletion
// policy, in the same self-maintaining, fail-in-both-directions shape as
// routes/authorization_matrix_test.go.
//
// CLAUDE.md backend trap #6 is that cascade deletes are manual — DeleteContact
// and DeleteUser each enumerate their dependent tables explicitly, and an audit
// once found 14 tables those enumerations had missed. Nothing failed when that
// happened, because nothing compared the enumerations to the schema. This test
// closes that hole:
//
//   - the schema is the subject list (enumerated from a real
//     database.InitDB-migrated schema, never AutoMigrate — trap #1);
//   - every table must be declared in exactly one bucket, in the table below;
//   - a schema table with no declared bucket FAILS ("a new table needs a
//     declared deletion policy"), and a declared row with no matching schema
//     table FAILS as stale — so the check cannot rot in either direction;
//   - a table declared `fk-cascade-user` must actually carry an `ON DELETE
//     CASCADE` foreign key to `users` in the schema — the declaration's word
//     is not enough;
//   - a table declared `fk-cascade-*` must not rely on a cascade from a
//     soft-deleted parent (trap #6's asymmetry: soft delete never fires SQL
//     CASCADE), so a contact-scoped table declared `fk-cascade-user` fails
//     outright;
//   - a table whose schema FK cascade points at `contacts` (soft-deleted) must
//     be declared `go-cascade-contact` — the only mechanism that actually
//     cleans it on contact delete.
//
// The two behavioral sweeps below (DeleteContact / DeleteUser) then verify the
// declared contact/user-scoped enumerations actually empty every declared
// table, which is what catches a line *removed* from either function.

import (
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
	"gorm.io/gorm/logger"
)

// cascadeBucket is the declared deletion policy for a table.
type cascadeBucket int

const (
	// goCascadeUser: the table's rows are deleted by DeleteUser's enumeration.
	goCascadeUser cascadeBucket = iota
	// goCascadeContact: the table's rows are deleted by services.ContactCascadeRegistry.
	goCascadeContact
	// fkCascadeUser: the table's rows are removed by the `ON DELETE CASCADE`
	// foreign key from the hard-deleted `users` row (DeleteUser's Unscoped),
	// and the table is NOT in either manual enumeration. The FK must be
	// asserted to exist — the declaration is not the schema's word.
	fkCascadeUser
	// exempt: the table needs no deletion policy — FTS5 shadow tables,
	// infrastructure, or deliberately retained. Requires a written reason.
	exempt
)

// declaredCascadeCoverage is the authoritative table→bucket classification.
// Every key must exist in the migrated schema and every schema table must be
// keyed here (both directions enforced by the test).
//
// The `users` row itself is goCascadeUser (DeleteUser's Unscoped removes it);
// `contacts` is goCascadeUser because its rows are hard-deleted by DeleteUser
// and soft-deleted by DeleteContact — neither is "services.DeleteContactAssociations",
// which removes a contact's *associations*, never the contact row.
//
// Soft-delete note: `contacts` is the only soft-deleted parent a cascade could
// (wrongly) be attached to. Tables that genuinely carry an `ON DELETE CASCADE`
// FK to `contacts` in the schema (activity_contacts, notes, reminders,
// reminder_completions) are declared goCascadeContact below, and the test
// asserts that invariant — a cascade to a soft-deleted parent never fires.
var declaredCascadeCoverage = map[string]cascadeBucket{
	// --- user-scoped, enumerated in DeleteUser --------------------------
	"activities":                  goCascadeUser,
	"activity_images":             goCascadeUser,
	"api_tokens":                  goCascadeUser,
	"calendar_event_links":        goCascadeUser,
	"calendar_subscriptions":      goCascadeUser,
	"carddav_sync":                goCascadeUser,
	"carddav_sync_scopes":         goCascadeUser,
	"carddav_sync_scope_circles":  goCascadeUser,
	"circles":                     goCascadeUser,
	"contact_shares":              goCascadeUser,
	"contact_subscriptions":       goCascadeUser,
	"contacts":                    goCascadeUser,
	"device_authorizations":       goCascadeUser,
	"device_grants":               goCascadeUser,
	"device_registrations":        goCascadeUser,
	"feeds":                       goCascadeUser,
	"field_definitions":           goCascadeUser,
	"households":                  goCascadeUser,
	"geopulse_configs":            goCascadeUser,
	"idempotency_keys":            goCascadeUser,
	"immich_configs":              goCascadeUser,
	"import_runs":                 goCascadeUser,
	"import_source_links":         goCascadeContact,
	"contact_field_overrides":     goCascadeContact,
	"contact_images":              goCascadeContact,
	"contact_entity_links":        goCascadeContact,
	"entities":                    goCascadeUser,
	"entity_deletion_snapshots":   goCascadeUser,
	"dismissed_entity_pairs":      goCascadeUser,
	"link_field_types":            goCascadeUser,
	"mcp_tool_calls":              goCascadeUser,
	"notification_channel_health": goCascadeUser,
	"notification_configs":        goCascadeUser,
	"occasion_events":             goCascadeUser,
	"paperless_configs":           goCascadeUser,
	"push_subscriptions":          goCascadeUser,
	"reach_out_cursors":           goCascadeUser,
	"recovery_codes":              goCascadeUser,
	"saved_contact_views":         goCascadeUser,
	"seafile_configs":             goCascadeUser,
	"share_blocks":                goCascadeUser,
	"share_grants":                goCascadeUser,
	"share_grant_notifications":   goCascadeUser,
	"sessions":                    goCascadeUser,
	"tags":                        goCascadeUser,
	"users":                       goCascadeUser,
	"webauthn_credentials":        goCascadeUser,
	"webdav_configs":              goCascadeUser,
	"webhooks":                    goCascadeUser,
	"webhook_deliveries":          goCascadeUser,
	// --- contact-scoped, enumerated in services.ContactCascadeRegistry ---------
	"activity_contacts":                 goCascadeContact,
	"attachments":                       goCascadeContact,
	"cadence_policies":                  goCascadeContact,
	"circle_members":                    goCascadeContact,
	"contact_sync_conflicts":            goCascadeContact,
	"contact_sync_links":                exempt, // ADR 0037 decision 7: deliberately retained as the CardDAV tombstone (a CascadeMutate no-op step)
	"contact_deletion_snapshots":        fkCascadeUser,
	"contact_tags":                      goCascadeContact,
	"conversation_agenda":               goCascadeContact,
	"data_decay_policies":               goCascadeContact,
	"dismissed_duplicate_pairs":         goCascadeContact,
	"external_activities":               goCascadeContact,
	"external_identities":               goCascadeContact,
	"field_values":                      goCascadeContact,
	"gifts":                             goCascadeContact,
	"household_members":                 goCascadeContact,
	"life_events":                       goCascadeContact,
	"life_event_suggestion_resolutions": goCascadeContact,
	"note_images":                       goCascadeContact,
	"notes":                             goCascadeContact,
	"notification_deliveries":           goCascadeContact,
	"occasion_event_attendees":          goCascadeContact,
	"occasion_obligations":              goCascadeContact,
	"preferences":                       goCascadeContact,
	"reach_out_suggestions":             goCascadeContact,
	"relationship_edges":                goCascadeContact,
	"reminder_completions":              goCascadeContact,
	"reminders":                         goCascadeContact,
	// --- rely on FK CASCADE from the hard-deleted users row ---------------
	"audit_events":                    fkCascadeUser, // FK user_id → users CASCADE, not in DeleteUser
	"dismissed_household_suggestions": fkCascadeUser, // FK user_id → users CASCADE, not in DeleteUser
	// --- exempt: FTS5 shadow tables --------------------------------------
	"activities_fts":           exempt,
	"activities_fts_config":    exempt,
	"activities_fts_content":   exempt,
	"activities_fts_data":      exempt,
	"activities_fts_docsize":   exempt,
	"activities_fts_idx":       exempt,
	"contacts_fts":             exempt,
	"contacts_fts_config":      exempt,
	"contacts_fts_content":     exempt,
	"contacts_fts_data":        exempt,
	"contacts_fts_docsize":     exempt,
	"contacts_fts_idx":         exempt,
	"entities_fts":             exempt, // issue #2472: keyed by entity_id, cleared by the entities AFTER DELETE trigger
	"entities_fts_config":      exempt,
	"entities_fts_content":     exempt,
	"entities_fts_data":        exempt,
	"entities_fts_docsize":     exempt,
	"entities_fts_idx":         exempt,
	"field_values_fts":         exempt, // issue #3158: rowid = field_values.id, cleared by the field_values AFTER DELETE trigger
	"field_values_fts_config":  exempt,
	"field_values_fts_content": exempt,
	"field_values_fts_data":    exempt,
	"field_values_fts_docsize": exempt,
	"field_values_fts_idx":     exempt,
	"notes_fts":                exempt,
	"notes_fts_config":         exempt,
	"notes_fts_content":        exempt,
	"notes_fts_data":           exempt,
	"notes_fts_docsize":        exempt,
	"notes_fts_idx":            exempt,
	// --- exempt: infrastructure / operational, no user-data parent --------
	"alert_states":              exempt, // alerting state (issue #427/#428), no user FK
	"data_backfills":            exempt, // one-shot maintenance-backfill ledger (issue #485), no user FK, no user data
	"data_encryption_keys":      exempt, // at-rest DEK envelope (issue #380), no user FK
	"job_executions":            exempt, // scheduler bookkeeping, no user FK
	"job_runs":                  exempt, // background-job run history (issue #391), admin-only, retention-purged
	"operational_check_results": exempt, // DB-integrity diagnostics (issue #273), no user FK
	"schema_migrations":         exempt, // migration bookkeeping
	"server_settings":           exempt, // instance-wide settings, no user FK
	"storage_samples":           exempt, // storage-growth history (issue #652), no user FK, retention-purged
	"system_events":             exempt, // operational diagnostics (issue #424), admin-only, retention-purged
}

func TestDeleteCascadeCoverage(t *testing.T) {
	gin.SetMode(gin.ReleaseMode)
	db := dbtest.New(t)
	db.Logger = logger.Default.LogMode(logger.Silent)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	})

	schemaTables := schemaTables(t, db)

	// --- bidirectional completeness --------------------------------------
	var missing, stale []string
	for tb := range schemaTables {
		if _, ok := declaredCascadeCoverage[tb]; !ok {
			missing = append(missing, tb)
		}
	}
	for name := range declaredCascadeCoverage {
		if !schemaTables[name] {
			stale = append(stale, name)
		}
	}
	require.Empty(t, missing,
		"schema tables with no declared deletion policy — add a bucket to declaredCascadeCoverage:\n  %v", missing)
	require.Empty(t, stale,
		"declared deletion policies with no matching schema table:\n  %v", stale)

	// --- the soft-delete asymmetry (trap #6) ------------------------------
	// softDeletedParents are tables whose rows are soft-deleted (have a
	// deleted_at column) — a cascade to any of them never fires. users is the
	// single deliberate hard-delete exception (DeleteUser Unscoped, T26), so
	// it is the only legitimate cascade parent.
	softDeleted := map[string]bool{}
	for tb := range schemaTables {
		if tableHasColumn(t, db, tb, "deleted_at") && tb != "users" {
			softDeleted[tb] = true
		}
	}

	// fk-cascade-user tables: the FK must actually exist, and must cascade
	// only from users (never from a soft-deleted parent).
	for name, bucket := range declaredCascadeCoverage {
		if bucket != fkCascadeUser {
			continue
		}
		fks := foreignKeys(t, db, name)
		var cascadesToUsers bool
		for _, fk := range fks {
			if fk.parent == "users" && fk.onDelete == "CASCADE" {
				cascadesToUsers = true
			}
			if softDeleted[fk.parent] && fk.onDelete == "CASCADE" {
				t.Errorf("table %s is declared fk-cascade-user but carries an ON DELETE CASCADE FK to %s, which is soft-deleted — "+
					"the cascade never fires (CLAUDE.md trap #6: soft delete does not fire SQL CASCADE); "+
					"declare it go-cascade-contact instead", name, fk.parent)
			}
		}
		if !cascadesToUsers {
			t.Errorf("table %s is declared fk-cascade-user but the schema has no ON DELETE CASCADE FK to users", name)
		}
	}

	// A table whose schema FK cascade points at `contacts` (soft-deleted)
	// must be go-cascade-contact — nothing else actually cleans it on contact
	// delete. This is the mechanical form of "a contact-scoped table may not
	// rely on FK cascade".
	for tb := range schemaTables {
		for _, fk := range foreignKeys(t, db, tb) {
			if fk.parent == "contacts" && fk.onDelete == "CASCADE" {
				if got := declaredCascadeCoverage[tb]; got != goCascadeContact {
					t.Errorf("table %s has an ON DELETE CASCADE FK to contacts (soft-deleted) but is declared %v — "+
						"that cascade never fires; it must be go-cascade-contact (CLAUDE.md trap #6)", tb, got)
				}
			}
		}
	}
}

// TestDeleteCascadeCoverage_ContactBucketMatchesRegistry pins the two
// independent descriptions of the contact cascade to each other (issue #1495,
// ADR 0035): every table declared goCascadeContact here must be a delete step
// in services.ContactCascadeRegistry, and every delete step must be declared
// goCascadeContact. Dropping a table from the registry fails here even before
// the behavioral sweep runs.
func TestDeleteCascadeCoverage_ContactBucketMatchesRegistry(t *testing.T) {
	registryDeletes := map[string]bool{}
	for _, step := range services.ContactCascadeRegistry() {
		if step.Mode != services.CascadeMutate {
			registryDeletes[step.Table] = true
		}
	}
	declared := map[string]bool{}
	for tb, bucket := range declaredCascadeCoverage {
		if bucket == goCascadeContact {
			declared[tb] = true
		}
	}
	for tb := range declared {
		assert.True(t, registryDeletes[tb], "%s is declared go-cascade-contact but is not a delete step in services.ContactCascadeRegistry", tb)
	}
	for tb := range registryDeletes {
		assert.True(t, declared[tb], "%s is a ContactCascadeRegistry delete step but is not declared go-cascade-contact", tb)
	}
}

// schemaTables returns every real table in the migrated schema, excluding
// SQLite's internal sqlite_* tables.
func schemaTables(t *testing.T, db *gorm.DB) map[string]bool {
	t.Helper()
	out := map[string]bool{}
	var rows []struct{ Name string }
	require.NoError(t, db.Raw(`SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'`).Scan(&rows).Error)
	for _, r := range rows {
		out[r.Name] = true
	}
	return out
}

// fk is one row of PRAGMA foreign_key_list.
type fk struct {
	parent   string
	onDelete string
}

// foreignKeys returns every FK constraint declared on table.
func foreignKeys(t *testing.T, db *gorm.DB, table string) []fk {
	t.Helper()
	var rows []struct {
		Table    string
		OnDelete string `gorm:"column:on_delete"`
	}
	require.NoError(t, db.Raw(fmt.Sprintf("PRAGMA foreign_key_list(%q)", table)).Scan(&rows).Error)
	var out []fk
	for _, r := range rows {
		out = append(out, fk{parent: r.Table, onDelete: r.OnDelete})
	}
	return out
}

// tableHasColumn reports whether table has the named column.
func tableHasColumn(t *testing.T, db *gorm.DB, table, column string) bool {
	t.Helper()
	var rows []struct {
		Name string
	}
	require.NoError(t, db.Raw(fmt.Sprintf("PRAGMA table_info(%q)", table)).Scan(&rows).Error)
	for _, r := range rows {
		if r.Name == column {
			return true
		}
	}
	return false
}

// --- behavioral sweeps: the declared enumeration must actually empty each
// declared table ------------------------------------------------------------

// TestDeleteCascadeCoverage_DeleteContactSweepsEveryDeclaredContactTable seeds
// one contact with one row in every go-cascade-contact table, runs the real
// services.DeleteContactAssociations, and asserts every declared contact-scoped table
// is emptied. Deleting one registry step from services.ContactCascadeRegistry leaves that
// table's row behind and fails here — which is the point.
func TestDeleteCascadeCoverage_DeleteContactSweepsEveryDeclaredContactTable(t *testing.T) {
	gin.SetMode(gin.ReleaseMode)
	db := dbtest.New(t)
	db.Logger = logger.Default.LogMode(logger.Silent)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	})

	user := seedCascadeUser(t, db, "contact-sweep")
	contact := models.Contact{UserID: user.ID, Firstname: "Cascade", Lastname: "Sweep"}
	require.NoError(t, db.Create(&contact).Error)
	// A second contact owned by the same user holds an identical fixture set.
	// Deleting the first contact must leave every one of its rows alive and
	// byte-for-byte unchanged; an over-broad cascade query would empty (or
	// mutate) a row here and fail with the table name. Without it the sweep
	// passes even when a step deletes too much (issue #3492).
	bystander := models.Contact{UserID: user.ID, Firstname: "Bystander", Lastname: "Contact"}
	require.NoError(t, db.Create(&bystander).Error)

	containers := seedContactContainers(t, db, user.ID, contact)
	seeded := seedContactSweepFixtures(t, db, user, contact, containers)
	bystanderSeeded := seedContactSweepFixtures(t, db, user, bystander, containers)

	// Positive controls: every table really holds exactly one live row for the
	// second contact, and we capture its full content before the delete, so the
	// survivor assertions below cannot pass against an empty table.
	assertSeeded(t, db, seeded)
	bystanderBefore := make([]map[string]string, len(bystanderSeeded))
	for i, r := range bystanderSeeded {
		require.EqualValues(t, 1, r.run(t, db), "table %s must hold exactly one live row for the second contact before the delete", r.table)
		rows := captureRows(t, db, r.table, r.where, r.args...)
		require.Len(t, rows, 1, "table %s must hold exactly one row for the second contact before the delete", r.table)
		bystanderBefore[i] = rows[0]
	}

	require.NoError(t, db.Transaction(func(tx *gorm.DB) error {
		return services.DeleteContactAssociations(tx, contact, user.ID, time.Now())
	}))
	require.NoError(t, db.Delete(&contact).Error)

	assertContactSweepExpectations(t, db, seeded)
	assertContactRowsSurvived(t, db, bystanderSeeded, bystanderBefore, "after deleting the first contact")
}

// seedContactSweepFixtures seeds one row in every contact-scoped table the
// contact-delete registry sweeps for contact, and returns contact-scoped counts
// so the caller can prove the rows are either removed (the deleted contact) or
// preserved (an untouched contact). All container rows belong to user and are
// shared between contacts; natural keys and globally-unique columns are derived
// from contact.ID so two fixture sets can coexist.
func seedContactSweepFixtures(t *testing.T, db *gorm.DB, user models.User, contact models.Contact, containers cascadeContainers) []seedRow {
	t.Helper()
	uid := contact.VCardUID
	suffix := strconv.FormatUint(uint64(contact.ID), 10)
	fieldDef := containers.fieldDef

	require.NoError(t, db.Create(&models.ContactImage{ImageFields: models.ImageFields{UserID: user.ID, UUID: "contact-image-" + suffix, StoredName: "s", ThumbName: "t", MIMEType: "image/jpeg", ThumbMIMEType: "image/jpeg", Width: 1, Height: 1, SizeBytes: 1, ThumbSizeBytes: 1, Sensitivity: models.ImageSensitivityNormal}, ContactVCardUID: uid}).Error)

	activity := models.Activity{UserID: user.ID, Title: "cascade-" + suffix, Date: time.Now()}
	require.NoError(t, db.Create(&activity).Error)
	require.NoError(t, db.Exec("INSERT INTO activity_contacts (activity_id, contact_id) VALUES (?, ?)", activity.ID, contact.ID).Error)
	seedEntityRows(t, db, user.ID, uid)

	seeded := []seedRow{
		scopedCount("contact_entity_links", &models.ContactEntityLink{}, "user_id = ? AND contact_vcard_uid = ?", user.ID, uid),
		scopedCount("attachments", &models.Attachment{}, "user_id = ? AND contact_vcard_uid = ?", user.ID, uid),
		scopedCount("contact_images", &models.ContactImage{}, "user_id = ? AND contact_vcard_uid = ?", user.ID, uid),
		scopedCount("cadence_policies", &models.CadencePolicy{}, "user_id = ? AND entity_id = ?", user.ID, uid),
		scopedCount("circle_members", &models.CircleMember{}, "user_id = ? AND member_vcard_uid = ?", user.ID, uid),
		scopedCount("contact_sync_conflicts", &models.ContactSyncConflict{}, "user_id = ? AND contact_id = ?", user.ID, contact.ID),
		scopedCount("contact_sync_links", &models.ContactSyncLink{}, "user_id = ? AND contact_id = ?", user.ID, contact.ID),
		scopedCount("contact_tags", &models.ContactTag{}, "user_id = ? AND contact_vcard_uid = ?", user.ID, uid),
		scopedCount("conversation_agenda", &models.ConversationAgenda{}, "user_id = ? AND entity_id = ?", user.ID, uid),
		scopedCount("data_decay_policies", &models.DataDecayPolicy{}, "user_id = ? AND entity_id = ?", user.ID, uid),
		scopedCount("contact_field_overrides", &models.ContactFieldOverride{}, "user_id = ? AND contact_vcard_uid = ?", user.ID, uid),
		scopedCount("dismissed_duplicate_pairs", &models.DismissedDuplicatePair{}, "user_id = ? AND (uid_low = ? OR uid_high = ?)", user.ID, uid, uid),
		scopedCount("external_activities", &models.ExternalActivity{}, "user_id = ? AND entity_id = ?", user.ID, uid),
		scopedCount("external_identities", &models.ExternalIdentity{}, "user_id = ? AND entity_id = ?", user.ID, uid),
		scopedCount("field_values", &models.FieldValue{}, "user_id = ? AND entity_id = ?", user.ID, uid),
		scopedCount("gifts", &models.Gift{}, "user_id = ? AND entity_id = ?", user.ID, uid),
		scopedCount("household_members", &models.HouseholdMember{}, "user_id = ? AND member_vcard_uid = ?", user.ID, uid),
		scopedCount("life_events", &models.LifeEvent{}, "user_id = ? AND entity_id = ?", user.ID, uid),
		scopedCount("life_event_suggestion_resolutions", &models.LifeEventSuggestionResolution{}, "user_id = ? AND entity_id = ?", user.ID, uid),
		scopedCount("notes", &models.Note{}, "user_id = ? AND contact_id = ?", user.ID, contact.ID),
		scopedCount("note_images", &models.NoteImage{}, "note_id IN (SELECT id FROM notes WHERE user_id = ? AND contact_id = ?)", user.ID, contact.ID),
		rawCount("activity_contacts", "contact_id = ?", contact.ID),
		rawCount("notification_deliveries", "reminder_id IN (SELECT id FROM reminders WHERE user_id = ? AND contact_id = ?)", user.ID, contact.ID),
		scopedCount("occasion_obligations", &models.OccasionObligation{}, "user_id = ? AND entity_id = ?", user.ID, uid),
		scopedCount("occasion_event_attendees", &models.OccasionEventAttendee{}, "user_id = ? AND entity_id = ?", user.ID, uid),
		scopedCount("preferences", &models.Preference{}, "user_id = ? AND entity_id = ?", user.ID, uid),
		scopedCount("reach_out_suggestions", &models.ReachOutSuggestion{}, "user_id = ? AND contact_vcard_uid = ?", user.ID, uid),
		scopedCount("relationship_edges", &models.RelationshipEdge{}, "user_id = ? AND (source_id = ? OR target_id = ?)", user.ID, uid, uid),
		scopedCount("reminder_completions", &models.ReminderCompletion{}, "user_id = ? AND contact_id = ?", user.ID, contact.ID),
		scopedCount("reminders", &models.Reminder{}, "user_id = ? AND contact_id = ?", user.ID, contact.ID),
		scopedCount("import_source_links", &models.ImportSourceLink{}, "user_id = ? AND entity_kind = ? AND entity_uid = ?", user.ID, models.ImportSourceLinkKindContact, uid),
	}

	// Reminder + delivery (delivery references reminder, and reminders are
	// soft-deleted so the notification_deliveries FK cascade never fires).
	reminder := models.Reminder{UserID: user.ID, ContactID: &contact.ID, Message: "m", RemindAt: time.Now().Add(24 * time.Hour), Recurrence: "once"}
	require.NoError(t, db.Create(&reminder).Error)
	require.NoError(t, db.Create(&models.NotificationDelivery{ReminderID: reminder.ID, Channel: "email", Status: "pending"}).Error)

	// Seed one row per contact-scoped table referencing the contact. Values
	// that carry a natural key include suffix so the two contacts can share the
	// user's containers without colliding.
	require.NoError(t, db.Create(&models.Attachment{UserID: user.ID, ContactVCardUID: uid, StoredName: "s-" + suffix, OriginalName: "o-" + suffix, ContentType: "text/plain", SizeBytes: 1}).Error)
	require.NoError(t, db.Create(&models.CadencePolicy{UserID: user.ID, EntityID: uid, TargetIntervalDays: 30}).Error)
	require.NoError(t, db.Create(&models.DataDecayPolicy{UserID: user.ID, EntityID: uid, IntervalDays: 365}).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: containers.circleID, UserID: user.ID, MemberVCardUID: uid}).Error)
	require.NoError(t, db.Create(&models.ContactSyncConflict{UserID: user.ID, SubscriptionID: containers.subID, ContactID: contact.ID, Field: "firstname", LocalValue: "a", RemoteValue: "b", Status: "pending"}).Error)
	require.NoError(t, db.Create(&models.ContactSyncLink{SubscriptionID: containers.subID, UserID: user.ID, Href: "/dav/" + suffix + ".vcf", ContactID: contact.ID, ContentHash: "h"}).Error)
	require.NoError(t, db.Create(&models.ContactTag{TagID: containers.tagID, UserID: user.ID, ContactVCardUID: uid}).Error)
	require.NoError(t, db.Create(&models.ConversationAgenda{UserID: user.ID, EntityID: uid, Content: "agenda-" + suffix}).Error)
	require.NoError(t, db.Create(&models.ContactFieldOverride{UserID: user.ID, ContactVCardUID: uid, FieldKey: "emails", State: "hide"}).Error)
	require.NoError(t, db.Create(&models.DismissedDuplicatePair{UserID: user.ID, UIDLow: uid, UIDHigh: fmt.Sprintf("00000000-0000-4000-8000-%012d", contact.ID)}).Error)
	require.NoError(t, db.Create(&models.ExternalActivity{UserID: user.ID, EntityID: uid, SourceSystem: "immich", ExternalID: "asset-" + suffix, Type: "photo-appearance", OccurredAt: time.Now()}).Error)
	require.NoError(t, db.Create(&models.ExternalIdentity{UserID: user.ID, EntityID: uid, System: "immich", ExternalID: "person-" + suffix}).Error)
	require.NoError(t, db.Create(&models.FieldValue{FieldDefinitionID: fieldDef.ID, UserID: user.ID, EntityID: uid, Value: json.RawMessage(`"v"`)}).Error)
	require.NoError(t, db.Create(&models.Gift{UserID: user.ID, EntityID: uid, Description: "gift"}).Error)
	require.NoError(t, db.Create(&models.ImportSourceLink{UserID: user.ID, System: "meerkat", ExternalID: "contact/" + suffix, EntityKind: models.ImportSourceLinkKindContact, EntityUID: uid}).Error)
	require.NoError(t, db.Create(&models.LifeEventSuggestionResolution{UserID: user.ID, EntityID: uid, SourceKind: "address", SourceEntryID: "entry-" + suffix, EventType: "moved", Resolution: "dismissed"}).Error)
	require.NoError(t, db.Create(&models.OccasionObligation{UserID: user.ID, EntityID: uid, Kind: "card", Label: "occasion"}).Error)
	occasionEvent := models.OccasionEvent{UserID: user.ID, Title: "cascade event " + suffix, StartsAt: time.Now()}
	require.NoError(t, db.Create(&occasionEvent).Error)
	require.NoError(t, db.Create(&models.OccasionEventAttendee{UserID: user.ID, EventID: occasionEvent.ID, EntityID: uid, RSVP: models.OccasionEventRSVPPending}).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: containers.householdID, UserID: user.ID, MemberVCardUID: uid, Role: "adult"}).Error)
	require.NoError(t, db.Create(&models.LifeEvent{UserID: user.ID, EntityID: uid, Type: "custom"}).Error)
	note := models.Note{UserID: user.ID, ContactID: &contact.ID, Content: "n-" + suffix, Date: time.Now()}
	require.NoError(t, db.Create(&note).Error)
	require.NoError(t, db.Create(&models.NoteImage{ImageFields: models.ImageFields{UserID: user.ID, UUID: "note-image-" + suffix, StoredName: "s", ThumbName: "t", MIMEType: "image/jpeg", ThumbMIMEType: "image/jpeg", Width: 1, Height: 1, SizeBytes: 1, ThumbSizeBytes: 1, Sensitivity: models.ImageSensitivityNormal}, NoteID: note.ID}).Error)
	require.NoError(t, db.Create(&models.Preference{UserID: user.ID, EntityID: uid, Category: "food", Value: "pizza"}).Error)
	require.NoError(t, db.Create(&models.ReachOutSuggestion{UserID: user.ID, ContactVCardUID: uid, Kind: "organization", OldValue: "a", NewValue: "b", AuditEventID: 1, Status: "pending"}).Error)
	require.NoError(t, db.Create(&models.RelationshipEdge{UserID: user.ID, SourceID: uid, TargetID: uid, Type: "related_to"}).Error)
	require.NoError(t, db.Create(&models.ReminderCompletion{UserID: user.ID, ContactID: contact.ID, Message: "done", CompletedAt: time.Now()}).Error)

	return seeded
}

// contactSweepSoft names the contact-scoped tables DeleteContact must
// SOFT-delete (user-authored content: undo + sync tombstone, backend trap #7).
// Every other table in the contact sweep is edge/join-shaped and must be
// physically gone. Explicit rather than derived so a change of a table's
// policy is a reviewed edit here; assertContactSweepExpectations also proves
// each entry agrees with the model (soft <=> the model carries DeletedAt).
var contactSweepSoft = map[string]bool{
	"attachments":          true,
	"contact_images":       true,
	"contact_entity_links": true,
	"cadence_policies":     true,
	"conversation_agenda":  true,
	"data_decay_policies":  true,
	"gifts":                true,
	"life_events":          true,
	"note_images":          true,
	"notes":                true,
	"occasion_obligations": true,
	"preferences":          true,
	"reminder_completions": true,
	"reminders":            true,
}

// contactSweepRetained names the seeded contact tables DeleteContact must
// leave untouched: the CardDAV sync link is the tombstone that stops a pull
// re-importing the deleted contact and is what a restore reuses (ADR 0037).
var contactSweepRetained = map[string]bool{"contact_sync_links": true}

// assertContactSweepExpectations asserts, per table, the delete behavior it
// is declared to have — not merely "no live row remains", which a soft delete
// and a hard delete both satisfy (issue #1314):
//   - soft: no live row, but the tombstone still exists (Unscoped count > 0);
//   - hard: no row at all, even Unscoped.
func assertContactSweepExpectations(t *testing.T, db *gorm.DB, rows []seedRow) {
	t.Helper()
	for _, r := range rows {
		if contactSweepRetained[r.table] {
			assert.NotZero(t, r.run(t, db), "%s must be RETAINED by DeleteContact (ADR 0037 decision 7)", r.table)
			continue
		}
		hasDeletedAt := false
		if r.model != nil {
			stmt := &gorm.Statement{DB: db}
			require.NoError(t, stmt.Parse(r.model))
			hasDeletedAt = stmt.Schema.LookUpField("DeletedAt") != nil
		}
		soft := contactSweepSoft[r.table]
		assert.Equal(t, hasDeletedAt, soft,
			"%s: contactSweepSoft disagrees with the model (soft iff it carries gorm.DeletedAt)", r.table)

		assert.Zero(t, r.run(t, db), "%s still has a LIVE row after DeleteContact — the registry misses it", r.table)
		if n := r.hard().run(t, db); soft {
			assert.NotZero(t, n, "%s is declared soft-delete but has no tombstone — it was hard-deleted", r.table)
		} else {
			assert.Zero(t, n, "%s is declared hard-delete but %d row(s) remain (soft-deleted?)", r.table, n)
		}
	}
}

// captureRows returns every row matching where as column→raw-text, so a caller
// can compare a row's full content before and after an operation instead of
// only its count. Raw text avoids decoding (and re-encoding) encrypted/serialized
// columns, which could mask an update.
func captureRows(t *testing.T, db *gorm.DB, table, where string, args ...any) []map[string]string {
	t.Helper()
	rows, err := db.Table(table).Where(where, args...).Rows()
	require.NoError(t, err, "capturing rows from %s", table)
	defer func() {
		require.NoError(t, rows.Close(), "closing rows from %s", table)
	}()
	cols, err := rows.Columns()
	require.NoError(t, err, "columns of %s", table)
	var out []map[string]string
	for rows.Next() {
		values := make([][]byte, len(cols))
		dest := make([]any, len(cols))
		for i := range values {
			dest[i] = &values[i]
		}
		require.NoError(t, rows.Scan(dest...), "scanning a %s row", table)
		row := make(map[string]string, len(cols))
		for i, col := range cols {
			if values[i] == nil {
				row[col] = "<NULL>"
				continue
			}
			row[col] = string(values[i])
		}
		out = append(out, row)
	}
	require.NoError(t, rows.Err(), "iterating %s rows", table)
	return out
}

// assertContactRowsSurvived is the positive control for the contact delete: a
// contact that was NOT deleted must still hold exactly one live row in every
// seeded table, and every column must be unchanged. An over-broad cascade step
// fails here by table name instead of passing silently on an empty table.
func assertContactRowsSurvived(t *testing.T, db *gorm.DB, rows []seedRow, want []map[string]string, phase string) {
	t.Helper()
	require.Len(t, want, len(rows), "survivor snapshot and fixture rows disagree")
	for i, r := range rows {
		if got := r.run(t, db); got != 1 {
			t.Errorf("table %s holds %d live row(s) %s — the cascade touched the second contact", r.table, got, phase)
			continue
		}
		got := captureRows(t, db, r.table, r.where, r.args...)
		if len(got) != 1 {
			t.Errorf("table %s holds %d row(s) %s — the cascade touched the second contact", r.table, len(got), phase)
			continue
		}
		assert.Equal(t, want[i], got[0], "table %s row changed %s — the cascade modified the second contact", r.table, phase)
	}
}

// TestDeleteCascadeCoverage_DeleteUserSweepsEveryDeclaredUserTable seeds a
// user with one row in every go-cascade-user table (and the user-scoped side
// of every go-cascade-contact table), runs the real DeleteUser, and asserts
// every declared user-scoped table is emptied.
func TestDeleteCascadeCoverage_DeleteUserSweepsEveryDeclaredUserTable(t *testing.T) {
	gin.SetMode(gin.ReleaseMode)
	db := dbtest.New(t)
	db.Logger = logger.Default.LogMode(logger.Silent)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	})

	admin := seedCascadeUser(t, db, "cascade-admin")
	target := seedCascadeUser(t, db, "cascade-target")
	// A third, untouched user proves the cascade is scoped to the target: it
	// owns a full fixture set too, so a dropped user_id filter would empty its
	// rows and fail by table name instead of passing against an empty admin.
	bystander := seedCascadeUser(t, db, "cascade-bystander")
	bystanderSeeded := seedUserCascadeFixtures(t, db, admin, bystander)
	bystanderBefore := captureCounts(t, db, bystanderSeeded)
	seeded := seedUserCascadeFixtures(t, db, admin, target)

	// Drive the real DeleteUser handler.
	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", admin.ID)
		c.Next()
	})
	router.DELETE("/users/:id", DeleteUser)
	req, _ := http.NewRequest("DELETE", "/users/"+strconv.FormatUint(uint64(target.ID), 10), nil)
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, "DeleteUser: %s", w.Body.String())

	// The admin's own rows must survive — DeleteUser only sweeps the target.
	var adminCount int64
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ?", admin.ID).Count(&adminCount).Error)
	require.Zero(t, adminCount, "admin has no contacts seeded; target sweep must not touch other users")

	// The bystander's full fixture set must be untouched, table by table.
	assertCountsUnchanged(t, db, bystanderSeeded, bystanderBefore, "after DeleteUser")

	assertEmptied(t, db, seeded, "after DeleteUser")
}

// TestDeleteCascadeCoverage_DeleteOwnAccountSweepsEveryDeclaredUserTable is
// TestDeleteCascadeCoverage_DeleteUserSweepsEveryDeclaredUserTable's
// self-service counterpart (issue #972): DeleteOwnAccount shares the exact
// same deleteUserCascade helper as the admin-only DeleteUser, so the same
// completeness sweep must hold when the account deletes itself, not just
// when an admin deletes a peer. seedUserCascadeFixtures is shared with that
// test so a table added to one sweep can never silently drift from the
// other.
func TestDeleteCascadeCoverage_DeleteOwnAccountSweepsEveryDeclaredUserTable(t *testing.T) {
	gin.SetMode(gin.ReleaseMode)
	db := dbtest.New(t)
	db.Logger = logger.Default.LogMode(logger.Silent)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	})

	admin := seedCascadeUser(t, db, "cascade-own-admin")
	target := seedCascadeUser(t, db, "cascade-own-target")
	// The bystander guards the self-service path too: DeleteOwnAccount must
	// sweep only the caller, leaving another user's full fixture set intact.
	bystander := seedCascadeUser(t, db, "cascade-own-bystander")
	bystanderSeeded := seedUserCascadeFixtures(t, db, admin, bystander)
	bystanderBefore := captureCounts(t, db, bystanderSeeded)
	seeded := seedUserCascadeFixtures(t, db, admin, target)

	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("userID", target.ID)
		c.Set("cfg", config.Config{})
		c.Next()
	})
	router.DELETE("/account", func(c *gin.Context) {
		DeleteOwnAccount(c, &config.Config{})
	})
	// The fixture seeds a passkey, so self-deletion needs a live second-factor
	// proof (issue #4069): spend the seeded recovery code.
	req := sessionRequest("DELETE", "/account", map[string]string{
		"current_password": strongPassword,
		"totp_code":        sweepRecoveryCode,
	}, "")
	w := httptest.NewRecorder()
	router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, "DeleteOwnAccount: %s", w.Body.String())

	// The admin's own rows must survive — DeleteOwnAccount only sweeps the
	// caller (target), never the admin who merely happens to co-exist.
	var adminCount int64
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ?", admin.ID).Count(&adminCount).Error)
	require.Zero(t, adminCount, "admin has no contacts seeded; self-delete sweep must not touch other users")

	// The bystander's full fixture set must be untouched, table by table.
	assertCountsUnchanged(t, db, bystanderSeeded, bystanderBefore, "after DeleteOwnAccount")

	assertEmptied(t, db, seeded, "after DeleteOwnAccount")
}

const sweepRecoveryCode = "AAAAA-BBBBB-CCCCC"

// seedUserCascadeFixtures seeds one row in every table DeleteUser/
// DeleteOwnAccount must sweep for target (plus a ContactShare naming admin as
// the other party), and returns the seedRow list both sweep tests assert
// against before and after their respective delete call.
func seedUserCascadeFixtures(t *testing.T, db *gorm.DB, admin, target models.User) []seedRow {
	t.Helper()

	// A few fixture columns carry a GLOBAL unique index (image UUIDs and token
	// hashes), so the fixtures must be seeded for more than one user in a test
	// (a bystander plus the target). Deriving those values from target.ID keeps
	// them unique per user without making the rows nondeterministic.
	suffix := strconv.FormatUint(uint64(target.ID), 10)

	contact := models.Contact{UserID: target.ID, Firstname: "User", Lastname: "Sweep"}
	require.NoError(t, db.Create(&contact).Error)
	uid := contact.VCardUID

	containers := seedContactContainers(t, db, target.ID, contact)
	require.NoError(t, db.Create(&models.CardDAVSyncScope{UserID: target.ID, Mode: models.CardDAVSyncScopeModeInclude, DefaultCircleID: &containers.circleID}).Error)
	require.NoError(t, db.Create(&models.CardDAVSyncScopeCircle{UserID: target.ID, CircleID: containers.circleID}).Error)
	require.NoError(t, db.Create(&models.ContactImage{ImageFields: models.ImageFields{UserID: target.ID, UUID: "contact-image-user-" + suffix, StoredName: "s", ThumbName: "t", MIMEType: "image/jpeg", ThumbMIMEType: "image/jpeg", Width: 1, Height: 1, SizeBytes: 1, ThumbSizeBytes: 1, Sensitivity: models.ImageSensitivityNormal}, ContactVCardUID: uid}).Error)
	activity := models.Activity{UserID: target.ID, Title: "cascade", Date: time.Now()}
	require.NoError(t, db.Create(&activity).Error)
	require.NoError(t, db.Exec("INSERT INTO activity_contacts (activity_id, contact_id) VALUES (?, ?)", activity.ID, contact.ID).Error)
	fieldDef := containers.fieldDef
	seedEntityRows(t, db, target.ID, uid)

	calSub := models.CalendarSubscription{UserID: target.ID, Name: "cal", URL: "https://example.com/cal.ics"}
	require.NoError(t, db.Create(&calSub).Error)
	require.NoError(t, db.Create(&models.CalendarEventLink{SubscriptionID: calSub.ID, UserID: target.ID, UID: "evt-1", ActivityID: activity.ID, ContentHash: "h"}).Error)

	webhook := models.Webhook{UserID: target.ID, Name: "w", URL: "https://example.com/hook", Events: []string{"contact.created"}}
	require.NoError(t, db.Create(&webhook).Error)
	require.NoError(t, db.Create(&models.WebhookDelivery{WebhookID: webhook.ID, EventType: "contact.created", Payload: "{}"}).Error)

	require.NoError(t, db.Create(&models.ApiToken{UserID: target.ID, Name: "t", TokenHash: "h-" + suffix}).Error)
	require.NoError(t, db.Create(&models.DeviceGrant{UserID: target.ID, TokenHash: "dg-" + suffix, Label: "Pixel"}).Error)
	require.NoError(t, db.Create(&models.DeviceAuthorization{CreatedAt: time.Now().UTC(), UpdatedAt: time.Now().UTC(), DeviceCodeHash: "dah-" + suffix, UserCodeHash: "uch-" + suffix, ClientName: "Pixel", Status: models.DeviceAuthStatusConsumed, UserID: &target.ID, ExpiresAt: time.Now().UTC(), IntervalSeconds: 5}).Error)
	require.NoError(t, db.Create(&models.CardDAVSync{UserID: target.ID, SyncToken: "tok", LastModified: time.Now()}).Error)
	require.NoError(t, db.Create(&models.DeviceRegistration{UserID: target.ID, Token: "tok-" + suffix, Client: "fcm"}).Error)
	require.NoError(t, db.Create(&models.DismissedHouseholdSuggestion{UserID: target.ID, AddressHash: "ah", MemberHash: "mh"}).Error)
	require.NoError(t, db.Create(&models.IdempotencyKey{UserID: target.ID, Key: "sweep-key", Method: "POST", Path: "/api/v1/contacts", RequestFingerprint: "fp", State: models.IdempotencyStateCompleted, ResponseStatus: 201, CreatedAt: time.Now(), UpdatedAt: time.Now()}).Error)
	require.NoError(t, db.Create(&models.GeoPulseConfig{UserID: target.ID, BaseURL: "https://geopulse.example"}).Error)
	require.NoError(t, db.Create(&models.ImmichConfig{UserID: target.ID, BaseURL: "https://immich.example"}).Error)
	require.NoError(t, db.Create(&models.ImportRun{UserID: target.ID, Format: models.ImportFormatCSV, TotalProcessed: 3, Created: 2, Skipped: 1}).Error)
	require.NoError(t, db.Create(&models.LinkFieldType{UserID: target.ID, Name: "x", Protocol: "https://x/{value}", Category: "other"}).Error)
	require.NoError(t, db.Create(&models.SavedContactView{UserID: target.ID, Name: "sweep view", Sort: models.SavedContactViewSortName, SortOrder: models.SavedContactViewOrderAsc}).Error)
	require.NoError(t, db.Create(&models.NotificationConfig{UserID: target.ID}).Error)
	require.NoError(t, db.Create(&models.PaperlessConfig{UserID: target.ID, BaseURL: "https://paperless.example"}).Error)
	require.NoError(t, db.Create(&models.PushSubscription{UserID: target.ID, Endpoint: "https://e", P256dh: "p", Auth: "a"}).Error)
	require.NoError(t, db.Create(&models.MCPToolCall{UserID: target.ID, CredentialKind: models.MCPCredentialSession, Tool: "search_contacts", Result: models.MCPCallSucceeded, CreatedAt: time.Now().UTC()}).Error)
	require.NoError(t, db.Create(&models.NotificationChannelState{UserID: target.ID, Channel: "ntfy", ConsecutiveFailures: 2}).Error)
	require.NoError(t, db.Create(&models.ReachOutCursor{UserID: target.ID, LastAuditEventID: 1}).Error)
	require.NoError(t, db.Create(&models.RecoveryCode{UserID: target.ID, CodeHash: services.HashRecoveryCode(sweepRecoveryCode)}).Error)
	require.NoError(t, db.Create(&models.WebAuthnCredential{UserID: target.ID, CredentialID: []byte("cred"), PublicKey: []byte("pk"), Name: "YubiKey"}).Error)
	require.NoError(t, db.Create(&models.SeafileConfig{UserID: target.ID, BaseURL: "https://seafile.example"}).Error)
	require.NoError(t, db.Create(&models.WebDAVConfig{UserID: target.ID, BaseURL: "https://nc.example", Username: "u"}).Error)

	share := models.ContactShare{FromUserID: target.ID, ToUserID: admin.ID, ContactDisplayName: "x", Payload: "[]"}
	require.NoError(t, db.Create(&share).Error)

	// Standing shares (ADR 0042): one grant each way plus a block each way, so
	// the sweep must remove rows where the target is either party.
	require.NoError(t, db.Create(&models.ShareGrant{FromUserID: target.ID, ToUserID: admin.ID, EntityType: models.ShareGrantEntityContact, EntityID: uid, Status: models.ShareGrantStatusActive}).Error)
	require.NoError(t, db.Create(&models.ShareGrant{FromUserID: admin.ID, ToUserID: target.ID, EntityType: models.ShareGrantEntityContact, EntityID: "other-uid", Status: models.ShareGrantStatusPending}).Error)
	require.NoError(t, db.Create(&models.ShareBlock{BlockerUserID: target.ID, BlockedUserID: admin.ID}).Error)
	require.NoError(t, db.Create(&models.ShareBlock{BlockerUserID: admin.ID, BlockedUserID: target.ID}).Error)

	require.NoError(t, db.Create(&models.ShareGrantNotification{UserID: target.ID, FromUserID: admin.ID, Kind: models.ShareGrantNoticePending, EntityType: models.ShareGrantEntityNote}).Error)
	require.NoError(t, db.Create(&models.ShareGrantNotification{UserID: admin.ID, FromUserID: target.ID, Kind: models.ShareGrantNoticeRevoked, EntityType: models.ShareGrantEntityNote}).Error)

	seeded := []seedRow{
		scopedCount("share_grant_notifications", &models.ShareGrantNotification{}, "user_id = ? OR from_user_id = ?", target.ID, target.ID),
		scopedCount("share_grants", &models.ShareGrant{}, "from_user_id = ? OR to_user_id = ?", target.ID, target.ID),
		scopedCount("share_blocks", &models.ShareBlock{}, "blocker_user_id = ? OR blocked_user_id = ?", target.ID, target.ID),
		scopedCount("contact_entity_links", &models.ContactEntityLink{}, "user_id = ?", target.ID),
		scopedCount("entities", &models.Entity{}, "user_id = ?", target.ID),
		rawCount("entities_fts", "user_id = ?", target.ID),     // issue #2472: cleared by the entities AFTER DELETE trigger
		rawCount("field_values_fts", "user_id = ?", target.ID), // issue #3158: cleared by the field_values AFTER DELETE trigger
		scopedCount("entity_deletion_snapshots", &models.EntityDeletionSnapshot{}, "user_id = ?", target.ID),
		scopedCount("dismissed_entity_pairs", &models.DismissedEntityPair{}, "user_id = ?", target.ID),
		scopedCount("activities", &models.Activity{}, "user_id = ?", target.ID),
		scopedCount("activity_images", &models.ActivityImage{}, "user_id = ?", target.ID),
		rawCount("activity_contacts", "activity_id = ?", activity.ID),
		scopedCount("api_tokens", &models.ApiToken{}, "user_id = ?", target.ID),
		scopedCount("attachments", &models.Attachment{}, "user_id = ?", target.ID),
		scopedCount("contact_images", &models.ContactImage{}, "user_id = ?", target.ID),
		scopedCount("cadence_policies", &models.CadencePolicy{}, "user_id = ?", target.ID),
		scopedCount("calendar_event_links", &models.CalendarEventLink{}, "user_id = ?", target.ID),
		scopedCount("calendar_subscriptions", &models.CalendarSubscription{}, "user_id = ?", target.ID),
		scopedCount("carddav_sync", &models.CardDAVSync{}, "user_id = ?", target.ID),
		scopedCount("carddav_sync_scope_circles", &models.CardDAVSyncScopeCircle{}, "user_id = ?", target.ID),
		scopedCount("carddav_sync_scopes", &models.CardDAVSyncScope{}, "user_id = ?", target.ID),
		scopedCount("circle_members", &models.CircleMember{}, "user_id = ?", target.ID),
		scopedCount("circles", &models.Circle{}, "user_id = ?", target.ID),
		scopedCount("contact_shares", &models.ContactShare{}, "from_user_id = ? OR to_user_id = ?", target.ID, target.ID),
		scopedCount("contact_subscriptions", &models.ContactSubscription{}, "user_id = ?", target.ID),
		scopedCount("contact_sync_conflicts", &models.ContactSyncConflict{}, "user_id = ?", target.ID),
		scopedCount("contact_sync_links", &models.ContactSyncLink{}, "user_id = ?", target.ID),
		scopedCount("contact_tags", &models.ContactTag{}, "user_id = ?", target.ID),
		scopedCount("contacts", &models.Contact{}, "user_id = ?", target.ID),
		scopedCount("conversation_agenda", &models.ConversationAgenda{}, "user_id = ?", target.ID),
		scopedCount("data_decay_policies", &models.DataDecayPolicy{}, "user_id = ?", target.ID),
		scopedCount("device_authorizations", &models.DeviceAuthorization{}, "user_id = ?", target.ID),
		scopedCount("device_grants", &models.DeviceGrant{}, "user_id = ?", target.ID),
		scopedCount("device_registrations", &models.DeviceRegistration{}, "user_id = ?", target.ID),
		scopedCount("contact_field_overrides", &models.ContactFieldOverride{}, "user_id = ?", target.ID),
		scopedCount("dismissed_duplicate_pairs", &models.DismissedDuplicatePair{}, "user_id = ?", target.ID),
		scopedCount("dismissed_household_suggestions", &models.DismissedHouseholdSuggestion{}, "user_id = ?", target.ID),
		scopedCount("external_activities", &models.ExternalActivity{}, "user_id = ?", target.ID),
		scopedCount("external_identities", &models.ExternalIdentity{}, "user_id = ?", target.ID),
		scopedCount("field_definitions", &models.FieldDefinition{}, "user_id = ?", target.ID),
		scopedCount("field_values", &models.FieldValue{}, "user_id = ?", target.ID),
		scopedCount("gifts", &models.Gift{}, "user_id = ?", target.ID),
		scopedCount("household_members", &models.HouseholdMember{}, "user_id = ?", target.ID),
		scopedCount("households", &models.Household{}, "user_id = ?", target.ID),
		scopedCount("idempotency_keys", &models.IdempotencyKey{}, "user_id = ?", target.ID),
		scopedCount("immich_configs", &models.ImmichConfig{}, "user_id = ?", target.ID),
		scopedCount("import_runs", &models.ImportRun{}, "user_id = ?", target.ID),
		scopedCount("life_events", &models.LifeEvent{}, "user_id = ?", target.ID),
		scopedCount("link_field_types", &models.LinkFieldType{}, "user_id = ?", target.ID),
		scopedCount("saved_contact_views", &models.SavedContactView{}, "user_id = ?", target.ID),
		scopedCount("notes", &models.Note{}, "user_id = ?", target.ID),
		scopedCount("note_images", &models.NoteImage{}, "user_id = ?", target.ID),
		scopedCount("mcp_tool_calls", &models.MCPToolCall{}, "user_id = ?", target.ID),
		scopedCount("notification_channel_health", &models.NotificationChannelState{}, "user_id = ?", target.ID),
		scopedCount("notification_configs", &models.NotificationConfig{}, "user_id = ?", target.ID),
		rawCount("notification_deliveries", "reminder_id IN (SELECT id FROM reminders WHERE user_id = ?)", target.ID),
		scopedCount("occasion_obligations", &models.OccasionObligation{}, "user_id = ?", target.ID),
		scopedCount("occasion_events", &models.OccasionEvent{}, "user_id = ?", target.ID),
		scopedCount("occasion_event_attendees", &models.OccasionEventAttendee{}, "user_id = ?", target.ID),
		scopedCount("geopulse_configs", &models.GeoPulseConfig{}, "user_id = ?", target.ID),
		scopedCount("paperless_configs", &models.PaperlessConfig{}, "user_id = ?", target.ID),
		scopedCount("preferences", &models.Preference{}, "user_id = ?", target.ID),
		scopedCount("push_subscriptions", &models.PushSubscription{}, "user_id = ?", target.ID),
		scopedCount("reach_out_cursors", &models.ReachOutCursor{}, "user_id = ?", target.ID),
		scopedCount("reach_out_suggestions", &models.ReachOutSuggestion{}, "user_id = ?", target.ID),
		scopedCount("recovery_codes", &models.RecoveryCode{}, "user_id = ?", target.ID),
		scopedCount("webauthn_credentials", &models.WebAuthnCredential{}, "user_id = ?", target.ID),
		scopedCount("relationship_edges", &models.RelationshipEdge{}, "user_id = ?", target.ID),
		scopedCount("reminder_completions", &models.ReminderCompletion{}, "user_id = ?", target.ID),
		scopedCount("reminders", &models.Reminder{}, "user_id = ?", target.ID),
		scopedCount("seafile_configs", &models.SeafileConfig{}, "user_id = ?", target.ID),
		scopedCount("tags", &models.Tag{}, "user_id = ?", target.ID),
		scopedCount("webdav_configs", &models.WebDAVConfig{}, "user_id = ?", target.ID),
		rawCount("webhook_deliveries", "webhook_id = ?", webhook.ID),
		scopedCount("webhooks", &models.Webhook{}, "user_id = ?", target.ID),
	}

	// Reminder + delivery.
	reminder := models.Reminder{UserID: target.ID, ContactID: &contact.ID, Message: "m", RemindAt: time.Now().Add(24 * time.Hour), Recurrence: "once"}
	require.NoError(t, db.Create(&reminder).Error)
	require.NoError(t, db.Create(&models.NotificationDelivery{ReminderID: reminder.ID, Channel: "email", Status: "pending"}).Error)

	// Seed the user-scoped rows referencing the contact (the contact-scoped
	// side of tables that are both, so DeleteUser empties them by user_id).
	require.NoError(t, db.Create(&models.Attachment{UserID: target.ID, ContactVCardUID: uid, StoredName: "s", OriginalName: "o", ContentType: "text/plain", SizeBytes: 1}).Error)
	require.NoError(t, db.Create(&models.ActivityImage{ImageFields: models.ImageFields{UserID: target.ID, UUID: "image-1-" + suffix, StoredName: "s", ThumbName: "t", MIMEType: "image/jpeg", ThumbMIMEType: "image/jpeg", Width: 1, Height: 1, SizeBytes: 1, ThumbSizeBytes: 1, Sensitivity: models.ImageSensitivityNormal}, ActivityID: activity.ID}).Error)
	require.NoError(t, db.Create(&models.CadencePolicy{UserID: target.ID, EntityID: uid, TargetIntervalDays: 30}).Error)
	require.NoError(t, db.Create(&models.DataDecayPolicy{UserID: target.ID, EntityID: uid, IntervalDays: 365}).Error)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: containers.circleID, UserID: target.ID, MemberVCardUID: uid}).Error)
	require.NoError(t, db.Create(&models.ContactSyncConflict{UserID: target.ID, SubscriptionID: containers.subID, ContactID: contact.ID, Field: "firstname", LocalValue: "a", RemoteValue: "b", Status: "pending"}).Error)
	require.NoError(t, db.Create(&models.ContactSyncLink{SubscriptionID: containers.subID, UserID: target.ID, Href: "/dav/1.vcf", ContactID: contact.ID, ContentHash: "h"}).Error)
	require.NoError(t, db.Create(&models.ContactTag{TagID: containers.tagID, UserID: target.ID, ContactVCardUID: uid}).Error)
	require.NoError(t, db.Create(&models.ConversationAgenda{UserID: target.ID, EntityID: uid, Content: "agenda"}).Error)
	require.NoError(t, db.Create(&models.ContactFieldOverride{UserID: target.ID, ContactVCardUID: uid, FieldKey: "emails", State: "hide"}).Error)
	require.NoError(t, db.Create(&models.DismissedDuplicatePair{UserID: target.ID, UIDLow: uid, UIDHigh: "00000000-0000-4000-8000-000000000001"}).Error)
	require.NoError(t, db.Create(&models.ExternalActivity{UserID: target.ID, EntityID: uid, SourceSystem: "immich", ExternalID: "a-1", Type: "photo-appearance", OccurredAt: time.Now()}).Error)
	require.NoError(t, db.Create(&models.ExternalIdentity{UserID: target.ID, EntityID: uid, System: "immich", ExternalID: "p-1"}).Error)
	require.NoError(t, db.Create(&models.FieldValue{FieldDefinitionID: fieldDef.ID, UserID: target.ID, EntityID: uid, Value: json.RawMessage(`"v"`)}).Error)
	require.NoError(t, db.Create(&models.Gift{UserID: target.ID, EntityID: uid, Description: "gift"}).Error)
	require.NoError(t, db.Create(&models.OccasionObligation{UserID: target.ID, EntityID: uid, Kind: "card", Label: "occasion"}).Error)
	userOccasionEvent := models.OccasionEvent{UserID: target.ID, Title: "user sweep event", StartsAt: time.Now()}
	require.NoError(t, db.Create(&userOccasionEvent).Error)
	require.NoError(t, db.Create(&models.OccasionEventAttendee{UserID: target.ID, EventID: userOccasionEvent.ID, EntityID: uid, RSVP: models.OccasionEventRSVPPending}).Error)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: containers.householdID, UserID: target.ID, MemberVCardUID: uid, Role: "adult"}).Error)
	require.NoError(t, db.Create(&models.LifeEvent{UserID: target.ID, EntityID: uid, Type: "custom"}).Error)
	userNote := models.Note{UserID: target.ID, ContactID: &contact.ID, Content: "n", Date: time.Now()}
	require.NoError(t, db.Create(&userNote).Error)
	require.NoError(t, db.Create(&models.NoteImage{ImageFields: models.ImageFields{UserID: target.ID, UUID: "note-image-user-" + suffix, StoredName: "s", ThumbName: "t", MIMEType: "image/jpeg", ThumbMIMEType: "image/jpeg", Width: 1, Height: 1, SizeBytes: 1, ThumbSizeBytes: 1, Sensitivity: models.ImageSensitivityNormal}, NoteID: userNote.ID}).Error)
	require.NoError(t, db.Create(&models.Preference{UserID: target.ID, EntityID: uid, Category: "food", Value: "pizza"}).Error)
	require.NoError(t, db.Create(&models.ReachOutSuggestion{UserID: target.ID, ContactVCardUID: uid, Kind: "organization", OldValue: "a", NewValue: "b", AuditEventID: 1, Status: "pending"}).Error)
	require.NoError(t, db.Create(&models.RelationshipEdge{UserID: target.ID, SourceID: uid, TargetID: uid, Type: "related_to"}).Error)
	require.NoError(t, db.Create(&models.ReminderCompletion{UserID: target.ID, ContactID: contact.ID, Message: "done", CompletedAt: time.Now()}).Error)

	// DeleteUser / DeleteOwnAccount hard-delete (backend trap #7): assert every
	// table is PHYSICALLY empty, so a cascade that only soft-deletes a table
	// fails here instead of hiding behind the live-rows-only default scope
	// (issue #1314).
	seeded = hardAll(seeded)
	assertSeeded(t, db, seeded)

	return seeded
}

// seedRow is one table's "must be seeded before, and emptied after, deletion".
// count returns the number of seeded rows for this table.
type seedRow struct {
	table string
	count func(t *testing.T, db *gorm.DB) int64
	// model/where/args let hard() rebuild the count with Unscoped(); nil model
	// means a raw-table count (already unscoped).
	model any
	where string
	args  []any
}

func (s seedRow) run(t *testing.T, db *gorm.DB) int64 {
	t.Helper()
	return s.count(t, db)
}

func assertSeeded(t *testing.T, db *gorm.DB, rows []seedRow) {
	t.Helper()
	for _, r := range rows {
		if n := r.run(t, db); n == 0 {
			t.Errorf("table %s was not seeded — the sweep cannot prove deletion", r.table)
		}
	}
}

func assertEmptied(t *testing.T, db *gorm.DB, rows []seedRow, phase string) {
	t.Helper()
	for _, r := range rows {
		if n := r.run(t, db); n != 0 {
			t.Errorf("table %s still has %d row(s) %s — services.DeleteContactAssociations or DeleteUser misses it", r.table, n, phase)
		}
	}
}

// captureCounts snapshots each row's current count. seedUserCascadeFixtures
// returns rows that already count with Unscoped() (hardAll), so a soft delete
// cannot hide a bystander row's disappearance from a later comparison.
func captureCounts(t *testing.T, db *gorm.DB, rows []seedRow) []int64 {
	t.Helper()
	out := make([]int64, len(rows))
	for i, r := range rows {
		out[i] = r.run(t, db)
	}
	return out
}

// assertCountsUnchanged is the bystander positive control: every table must
// still hold exactly the count captured before the delete. A cascade that
// wrongly touches another user (for example a query that lost its `user_id`
// filter) empties or shrinks that user's rows and fails here, naming the table.
func assertCountsUnchanged(t *testing.T, db *gorm.DB, rows []seedRow, want []int64, phase string) {
	t.Helper()
	require.Len(t, want, len(rows), "bystander snapshot and fixture rows disagree")
	for i, r := range rows {
		if got := r.run(t, db); got != want[i] {
			t.Errorf("table %s changed from %d to %d row(s) %s — the cascade touched a bystander user's rows",
				r.table, want[i], got, phase)
		}
	}
}

// scopedCount returns a seedRow counting LIVE rows via a GORM model + where
// clause. For a model with gorm.DeletedAt this excludes soft-deleted rows, so
// it proves only "no live row remains" — right for a soft-delete expectation,
// wrong for a hard-delete claim (backend trap #6; issue #1314). Use hardCount
// (or seedRow.hard) wherever the assertion is "physically gone".
func scopedCount(table string, model any, where string, args ...any) seedRow {
	return seedRow{
		table: table,
		model: model,
		where: where,
		args:  args,
		count: func(t *testing.T, db *gorm.DB) int64 {
			t.Helper()
			var n int64
			require.NoError(t, db.Model(model).Where(where, args...).Count(&n).Error, "counting %s", table)
			return n
		},
	}
}

// hard returns the same seedRow counting with Unscoped(), so a soft-deleted
// row still counts. A model-less row (rawCount) is already unscoped.
func (s seedRow) hard() seedRow {
	if s.model == nil {
		return s
	}
	model, where, args, table := s.model, s.where, s.args, s.table
	s.count = func(t *testing.T, db *gorm.DB) int64 {
		t.Helper()
		var n int64
		require.NoError(t, db.Unscoped().Model(model).Where(where, args...).Count(&n).Error, "counting %s (unscoped)", table)
		return n
	}
	return s
}

// hardAll applies hard() to every row.
func hardAll(rows []seedRow) []seedRow {
	out := make([]seedRow, len(rows))
	for i, r := range rows {
		out[i] = r.hard()
	}
	return out
}

// rawCount returns a seedRow counting rows via a raw WHERE expression.
func rawCount(table, where string, args ...any) seedRow {
	return seedRow{
		table: table,
		where: where,
		args:  args,
		count: func(t *testing.T, db *gorm.DB) int64 {
			t.Helper()
			var n int64
			require.NoError(t, db.Table(table).Where(where, args...).Count(&n).Error, "counting %s", table)
			return n
		},
	}
}

// seedEntityRows creates one entity, a link of contact uid to it, a deletion
// snapshot and a dismissed pair for user (ADR 0043), so the sweeps can prove
// the entity tables are emptied.
func seedEntityRows(t *testing.T, db *gorm.DB, userID uint, uid string) {
	t.Helper()
	a := models.Entity{UserID: userID, Kind: models.EntityKindOrganisation, Name: "Acme", Sensitivity: "normal"}
	b := models.Entity{UserID: userID, Kind: models.EntityKindOrganisation, Name: "Acme Inc", Sensitivity: "normal"}
	require.NoError(t, db.Create(&a).Error)
	require.NoError(t, db.Create(&b).Error)
	require.NoError(t, db.Create(&models.ContactEntityLink{UserID: userID, ContactVCardUID: uid, EntityID: a.ID, Kind: a.Kind, Role: "employee", Sensitivity: "normal"}).Error)
	require.NoError(t, db.Create(&models.EntityDeletionSnapshot{UserID: userID, EntityID: b.ID, DeletionBatchID: "batch", TrashedAt: time.Now(), PayloadVersion: 1, Payload: "{}"}).Error)
	lo, hi := a.ID, b.ID
	if lo > hi {
		lo, hi = hi, lo
	}
	require.NoError(t, db.Create(&models.DismissedEntityPair{UserID: userID, IDLow: lo, IDHigh: hi}).Error)
}

// cascadeContainers holds the parent rows a contact-scoped table references.
type cascadeContainers struct {
	householdID string
	circleID    string
	tagID       string
	subID       uint
	fieldDef    models.FieldDefinition
}

// seedContactContainers creates one of each container (household, circle, tag,
// contact subscription, field definition) owned by user, so the dependent
// contact-scoped tables have a parent to reference.
func seedContactContainers(t *testing.T, db *gorm.DB, userID uint, contact models.Contact) cascadeContainers {
	t.Helper()

	household := models.Household{UserID: userID, Name: "h", Type: models.HouseholdTypeOther}
	require.NoError(t, db.Create(&household).Error)
	circle := models.Circle{UserID: userID, Name: "c"}
	require.NoError(t, db.Create(&circle).Error)
	tag := models.Tag{UserID: userID, Name: "t"}
	require.NoError(t, db.Create(&tag).Error)
	sub := models.ContactSubscription{UserID: userID, Name: "sub", URL: "https://example.com/dav"}
	require.NoError(t, db.Create(&sub).Error)
	fieldDef := models.FieldDefinition{UserID: userID, Label: "f", Key: "f", Target: "contact", Type: "string"}
	require.NoError(t, db.Create(&fieldDef).Error)

	return cascadeContainers{
		householdID: household.ID,
		circleID:    circle.ID,
		tagID:       tag.ID,
		subID:       sub.ID,
		fieldDef:    fieldDef,
	}
}

// seedCascadeUser creates one user with a hashed password, username derived
// from tag so distinct sweep tests don't collide on the account rate limiter.
func seedCascadeUser(t *testing.T, db *gorm.DB, tag string) models.User {
	t.Helper()
	hashed, err := services.HashPassword(strongPassword)
	require.NoError(t, err)
	username := "cascade_" + strings.ToLower(strings.ReplaceAll(tag, "-", "_"))
	u := models.User{Username: username, Email: username + "@example.com", Password: hashed}
	require.NoError(t, db.Create(&u).Error)
	return u
}
