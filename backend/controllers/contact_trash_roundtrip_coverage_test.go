package controllers

// TestContactTrashRoundTrip_AllColumns is the all-column delete->restore
// round-trip pin for every step of services.ContactCascadeRegistry (issue
// #3490, part of #3462; ADR 0037).
//
// services/contact_trash_test.go proves the restorable *set* comes back; it
// counts rows. Counting cannot see a column silently rewritten. This test
// captures every column of every matched row as raw SQLite text before the
// delete and again after the restore, and requires the two to be byte-identical
// except for the columns a delete/restore is allowed to move (deleted_at,
// updated_at, revision, etag).
//
// Raw text, not typed Go values, is the point: the sqlite driver converts a
// DATETIME column to time.Time on read, so comparing typed values hides a
// storage-format change. quote(<col>) asks SQLite for the literal it stores.
// That is exactly what exposes issue #3449 (restore rewrote
// "2025-06-01 15:30:00-04:00" as "2025-06-01T15:30:00-04:00", which sorts
// after a space and broke range queries/cursor pagination on restored rows).
//
// Coverage is positive in both directions: every registry step must have a
// seeded fixture (the test fails if a step has none), and a delete step must
// actually match the row it seeded before the delete and leave no live row
// afterwards. So the test cannot silently pass by covering a subset.

import (
	"database/sql"
	"encoding/json"
	"fmt"
	"sort"
	"strings"
	"testing"
	"time"

	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
	"gorm.io/gorm/logger"
)

// trashRoundTripNow is a fixed instant so seeded rows are deterministic.
var trashRoundTripNow = time.Date(2025, 6, 1, 15, 30, 0, 0, time.FixedZone("EDT", -4*60*60))

// trashRoundTripExcludedColumns are the only columns whose value may change
// across a delete -> restore. Everything else must be byte-identical.
var trashRoundTripExcludedColumns = map[string]bool{
	"deleted_at": true, // NULL before and after; excluded per the issue
	"updated_at": true, // restore stamps it
	"revision":   true, // restore/revive bumps it (ADR 0006)
	"etag":       true, // derived from revision
}

func TestContactTrashRoundTrip_AllColumns(t *testing.T) {
	gin.SetMode(gin.ReleaseMode)
	db := dbtest.New(t)
	db.Logger = logger.Default.LogMode(logger.Silent)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	})

	user := seedCascadeUser(t, db, "trash-roundtrip")
	contact := models.Contact{UserID: user.ID, Firstname: "Round", Lastname: "Trip"}
	require.NoError(t, db.Create(&contact).Error)
	other := models.Contact{UserID: user.ID, Firstname: "Keep", Lastname: "Me"}
	require.NoError(t, db.Create(&other).Error)
	containers := seedContactContainers(t, db, user.ID, contact)

	seeded := seedTrashRoundTripFixtures(t, db, user, contact, other, containers)

	// Positive coverage: every registry step must have a fixture. A new step
	// (or one whose fixture rots) fails here by name.
	registry := services.ContactCascadeRegistry()
	for _, step := range registry {
		assert.True(t, seeded[step.Table],
			"registry step %q has no fixture — add one to seedTrashRoundTripFixtures so the round trip covers it", step.Table)
	}

	target := services.ContactCascadeTarget{ID: contact.ID, VCardUID: contact.VCardUID, UserID: user.ID}

	// Capture every matched row as raw text before the delete.
	before := map[string][]map[string]string{}
	for _, step := range registry {
		if step.Mode == services.CascadeMutate {
			continue // handled by assertTrashRoundTripMutateSteps below
		}
		require.NotNil(t, step.Match, "delete step %q has no Match", step.Table)
		where, args := step.Match(target)
		rows := trashRoundTripRawRows(t, db, step.Table, where, args...)
		require.Len(t, rows, 1,
			"step %q matched %d rows before the delete — the fixture must seed exactly one row the step's own Match finds",
			step.Table, len(rows))
		before[step.Table] = rows
	}
	mutateBefore := captureTrashRoundTripMutateRows(t, db, user.ID, contact.ID)

	require.NoError(t, services.DeleteContact(db, contact, user.ID, trashRoundTripNow))

	// Prove the delete actually ran each step, not just that the fixture was
	// there: a soft step must have tombstoned its row, a hard step must have
	// removed it. Without this a missing registry step could pass the
	// before/after comparison by never touching the row.
	for _, step := range registry {
		if step.Mode == services.CascadeMutate {
			continue
		}
		where, args := step.Match(target)
		if step.Mode == services.CascadeSoft {
			assert.Zero(t, trashRoundTripCount(t, db, step.Table, where+" AND deleted_at IS NULL", args...),
				"step %q left its seeded row live after DeleteContact — the cascade did not run", step.Table)
			assert.EqualValues(t, 1, trashRoundTripCount(t, db, step.Table, where, args...),
				"step %q lost its soft-deleted tombstone", step.Table)
			continue
		}
		assert.Zero(t, trashRoundTripCount(t, db, step.Table, where, args...),
			"step %q left its hard-deleted row behind after DeleteContact", step.Table)
	}

	res, err := services.RestoreContact(db, user.ID, contact.ID, trashRoundTripNow.Add(time.Hour))
	require.NoError(t, err)
	require.Empty(t, res.Skipped, "every restorable row's referent is still present")

	// Every non-skipped step's raw columns must be byte-identical, and every
	// SnapshotSkip step must be absent (restore does not bring it back).
	for _, step := range registry {
		if step.Mode == services.CascadeMutate {
			continue
		}
		where, args := step.Match(target)
		after := trashRoundTripRawRows(t, db, step.Table, where, args...)
		if step.SnapshotSkip != "" {
			assert.Empty(t, after,
				"step %q is SnapshotSkip (%s) but a row came back on restore", step.Table, step.SnapshotSkip)
			continue
		}
		require.Len(t, after, 1, "step %q did not restore its row", step.Table)
		assertTrashRoundTripColumnsEqual(t, step.Table, before[step.Table][0], after[0])
	}

	assertTrashRoundTripMutateSteps(t, db, user.ID, contact.ID, mutateBefore)

	// Acceptance for #3449: a range query on the restored occurred_at still
	// finds the row. With the old "T" text the comparison sorted the restored
	// row outside its own window and this returned 0.
	var inRange int64
	require.NoError(t, db.Model(&models.ExternalActivity{}).
		Where("user_id = ? AND occurred_at >= ? AND occurred_at < ?",
			user.ID, trashRoundTripNow.Add(-2*time.Hour), trashRoundTripNow.Add(2*time.Hour)).
		Count(&inRange).Error)
	assert.EqualValues(t, 1, inRange,
		"a range query on the restored external_activities.occurred_at must still find the row (issue #3449)")
}

// seedTrashRoundTripFixtures seeds exactly one row for every
// ContactCascadeRegistry step, referencing the contact being deleted. The
// returned set is the positive-coverage declaration the test checks the live
// registry against.
func seedTrashRoundTripFixtures(t *testing.T, db *gorm.DB, user models.User, contact, other models.Contact, containers cascadeContainers) map[string]bool {
	t.Helper()
	uid := contact.VCardUID
	seeded := map[string]bool{}

	// 1. notification_deliveries (hard, SnapshotSkip)
	reminder := models.Reminder{
		UserID: user.ID, ContactID: &contact.ID, Message: "m",
		RemindAt: trashRoundTripNow.Add(24 * time.Hour), Recurrence: "once",
	}
	require.NoError(t, db.Create(&reminder).Error)
	require.NoError(t, db.Create(&models.NotificationDelivery{ReminderID: reminder.ID, Channel: "email", Status: "pending"}).Error)
	seeded["notification_deliveries"] = true

	// 2. reminders (soft)
	seeded["reminders"] = true

	// 3. reminder_completions (soft)
	require.NoError(t, db.Create(&models.ReminderCompletion{
		UserID: user.ID, ContactID: contact.ID, Message: "done", CompletedAt: trashRoundTripNow,
	}).Error)
	seeded["reminder_completions"] = true

	// 4. note_images (soft) and 5. notes (soft)
	note := models.Note{UserID: user.ID, ContactID: &contact.ID, Content: "n", Date: trashRoundTripNow}
	require.NoError(t, db.Create(&note).Error)
	require.NoError(t, db.Create(&models.NoteImage{
		NoteID: note.ID,
		ImageFields: models.ImageFields{
			UserID: user.ID, UUID: "roundtrip-note-image", StoredName: "n.jpg", ThumbName: "n_t.jpg",
			MIMEType: "image/jpeg", ThumbMIMEType: "image/jpeg", Width: 1, Height: 1,
			SizeBytes: 1, ThumbSizeBytes: 1, Sensitivity: models.ImageSensitivityNormal,
		},
	}).Error)
	seeded["note_images"] = true
	seeded["notes"] = true

	// 6. activity_contacts (hard, model-less join table)
	activity := models.Activity{UserID: user.ID, Title: "roundtrip", Date: trashRoundTripNow}
	require.NoError(t, db.Create(&activity).Error)
	require.NoError(t, db.Exec("INSERT INTO activity_contacts (activity_id, contact_id) VALUES (?, ?)", activity.ID, contact.ID).Error)
	seeded["activity_contacts"] = true

	// 7. relationship_edges (hard, restorable). created_at is a DATETIME too,
	// so this is a second #3449 surface.
	require.NoError(t, db.Create(&models.RelationshipEdge{
		UserID: user.ID, SourceID: uid, TargetID: other.VCardUID, Type: "related_to",
		CreatedAt: trashRoundTripNow,
	}).Error)
	seeded["relationship_edges"] = true

	// 8. household_members (hard, restorable)
	require.NoError(t, db.Create(&models.HouseholdMember{HouseholdID: containers.householdID, UserID: user.ID, MemberVCardUID: uid, Role: "adult"}).Error)
	seeded["household_members"] = true

	// 9. circle_members (hard, restorable)
	require.NoError(t, db.Create(&models.CircleMember{CircleID: containers.circleID, UserID: user.ID, MemberVCardUID: uid}).Error)
	seeded["circle_members"] = true

	// 10. contact_tags (hard, restorable)
	require.NoError(t, db.Create(&models.ContactTag{TagID: containers.tagID, UserID: user.ID, ContactVCardUID: uid}).Error)
	seeded["contact_tags"] = true

	// 11. life_events (soft)
	require.NoError(t, db.Create(&models.LifeEvent{UserID: user.ID, EntityID: uid, Type: "custom"}).Error)
	seeded["life_events"] = true

	// 12. life_event_suggestion_resolutions (hard, SnapshotSkip)
	require.NoError(t, db.Create(&models.LifeEventSuggestionResolution{
		UserID: user.ID, EntityID: uid, SourceKind: "address",
		SourceEntryID: "entry-1", EventType: "moved", Resolution: "dismissed",
	}).Error)
	seeded["life_event_suggestion_resolutions"] = true

	// 13. preferences (soft)
	require.NoError(t, db.Create(&models.Preference{UserID: user.ID, EntityID: uid, Category: "food", Value: "pizza"}).Error)
	seeded["preferences"] = true

	// 14. field_values (hard, restorable)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: containers.fieldDef.ID, UserID: user.ID, EntityID: uid,
		Value: json.RawMessage(`"v"`),
	}).Error)
	seeded["field_values"] = true

	// 15. reach_out_suggestions (hard, SnapshotSkip)
	require.NoError(t, db.Create(&models.ReachOutSuggestion{
		UserID: user.ID, ContactVCardUID: uid, Kind: "organization",
		OldValue: "a", NewValue: "b", AuditEventID: 1, Status: "pending",
	}).Error)
	seeded["reach_out_suggestions"] = true

	// 16. conversation_agenda (soft)
	require.NoError(t, db.Create(&models.ConversationAgenda{UserID: user.ID, EntityID: uid, Content: "agenda"}).Error)
	seeded["conversation_agenda"] = true

	// 17. gifts (soft)
	require.NoError(t, db.Create(&models.Gift{UserID: user.ID, EntityID: uid, Description: "gift"}).Error)
	seeded["gifts"] = true

	// 18. cadence_policies (soft)
	require.NoError(t, db.Create(&models.CadencePolicy{UserID: user.ID, EntityID: uid, TargetIntervalDays: 30}).Error)
	seeded["cadence_policies"] = true

	// 19. data_decay_policies (soft)
	require.NoError(t, db.Create(&models.DataDecayPolicy{UserID: user.ID, EntityID: uid, IntervalDays: 365}).Error)
	seeded["data_decay_policies"] = true

	// 20. occasion_obligations (soft)
	require.NoError(t, db.Create(&models.OccasionObligation{UserID: user.ID, EntityID: uid, Kind: "card", Label: "occasion"}).Error)
	seeded["occasion_obligations"] = true

	// 21. occasion_event_attendees (hard, restorable); the event survives.
	occasionEvent := models.OccasionEvent{UserID: user.ID, Title: "roundtrip event", StartsAt: trashRoundTripNow}
	require.NoError(t, db.Create(&occasionEvent).Error)
	require.NoError(t, db.Create(&models.OccasionEventAttendee{
		UserID: user.ID, EventID: occasionEvent.ID, EntityID: uid, RSVP: models.OccasionEventRSVPPending,
	}).Error)
	seeded["occasion_event_attendees"] = true

	// 22. contact_sync_links (mutate: deliberately retained as the CardDAV
	// tombstone, ADR 0037 decision 7)
	require.NoError(t, db.Create(&models.ContactSyncLink{
		SubscriptionID: containers.subID, UserID: user.ID,
		Href: "/dav/roundtrip.vcf", ContactID: contact.ID, ContentHash: "h",
	}).Error)
	seeded["contact_sync_links"] = true

	// 23. contact_sync_conflicts (hard, SnapshotSkip)
	require.NoError(t, db.Create(&models.ContactSyncConflict{
		UserID: user.ID, SubscriptionID: containers.subID, ContactID: contact.ID,
		Field: "firstname", LocalValue: "a", RemoteValue: "b", Status: "pending",
	}).Error)
	seeded["contact_sync_conflicts"] = true

	// 24. external_identities (hard, restorable)
	require.NoError(t, db.Create(&models.ExternalIdentity{
		UserID: user.ID, EntityID: uid, System: "immich", ExternalID: "person-1",
	}).Error)
	seeded["external_identities"] = true

	// 25. external_activities (hard, restorable). occurred_at is the #3449
	// reproducer; a fixed non-UTC offset makes the stored text deterministic.
	require.NoError(t, db.Create(&models.ExternalActivity{
		UserID: user.ID, EntityID: uid, SourceSystem: "immich",
		ExternalID: "asset-1", Type: "photo-appearance",
		OccurredAt: trashRoundTripNow, CreatedAt: trashRoundTripNow,
	}).Error)
	seeded["external_activities"] = true

	// 26. contact_images (soft)
	require.NoError(t, db.Create(&models.ContactImage{
		ContactVCardUID: uid,
		ImageFields: models.ImageFields{
			UserID: user.ID, UUID: "roundtrip-contact-image", StoredName: "c.jpg", ThumbName: "c_t.jpg",
			MIMEType: "image/jpeg", ThumbMIMEType: "image/jpeg", Width: 1, Height: 1,
			SizeBytes: 1, ThumbSizeBytes: 1, Sensitivity: models.ImageSensitivityNormal,
		},
	}).Error)
	seeded["contact_images"] = true

	// 27. attachments (soft)
	require.NoError(t, db.Create(&models.Attachment{
		UserID: user.ID, ContactVCardUID: uid, StoredName: "a.bin",
		OriginalName: "a.bin", ContentType: "application/octet-stream", SizeBytes: 1,
	}).Error)
	seeded["attachments"] = true

	// 28. users (mutate: the "Me" pointer must not dangle).
	// Marked the way the app does it, so every self_contact_* column holds a
	// state an account can really be in (issue #3987).
	require.NoError(t, services.ApplySelfContact(db, user.ID, uid))
	seeded["users"] = true

	// 29. feeds (mutate: revoked, never re-armed)
	feed := models.Feed{
		UserID: user.ID, Name: "roundtrip", Kind: models.FeedKindContact,
		EntityID: uid, Detail: models.FeedDetailFull, TokenHash: "roundtrip-feed-token",
	}
	require.NoError(t, db.Create(&feed).Error)
	seeded["feeds"] = true

	// 30. share_grants (mutate: live grant revoked, never re-armed)
	recipient := seedCascadeUser(t, db, "trash-roundtrip-recipient")
	require.NoError(t, db.Create(&models.ShareGrant{
		FromUserID: user.ID, ToUserID: recipient.ID,
		EntityType: models.ShareGrantEntityContact, EntityID: uid,
		Status: models.ShareGrantStatusActive,
	}).Error)
	seeded["share_grants"] = true

	// 31. dismissed_duplicate_pairs (hard, SnapshotSkip)
	low, high := uid, other.VCardUID
	if low > high {
		low, high = high, low
	}
	require.NoError(t, db.Create(&models.DismissedDuplicatePair{UserID: user.ID, UIDLow: low, UIDHigh: high}).Error)
	seeded["dismissed_duplicate_pairs"] = true

	// 32. import_source_links (hard, restorable)
	require.NoError(t, db.Create(&models.ImportSourceLink{
		UserID: user.ID, System: "meerkat", ExternalID: "contact/1",
		EntityKind: models.ImportSourceLinkKindContact, EntityUID: uid,
	}).Error)
	seeded["import_source_links"] = true

	// 33. contact_entity_links (soft, batch-stamped) and its entity container.
	seedEntityRows(t, db, user.ID, uid)
	seeded["contact_entity_links"] = true

	// 34. contact_field_overrides (hard, restorable)
	require.NoError(t, db.Create(&models.ContactFieldOverride{
		UserID: user.ID, ContactVCardUID: uid, FieldKey: "emails", State: "hide",
	}).Error)
	seeded["contact_field_overrides"] = true

	return seeded
}

// trashRoundTripMutateBefore is the raw pre-delete snapshot of the mutate
// steps' rows, which are retained (and deliberately changed) rather than
// deleted.
type trashRoundTripMutateBefore struct {
	syncLink map[string]string
	user     map[string]string
	feed     map[string]string
	grant    map[string]string
}

func captureTrashRoundTripMutateRows(t *testing.T, db *gorm.DB, userID, contactID uint) trashRoundTripMutateBefore {
	t.Helper()
	one := func(table, where string, args ...any) map[string]string {
		rows := trashRoundTripRawRows(t, db, table, where, args...)
		require.Len(t, rows, 1, "mutate step %q must have exactly one seeded row", table)
		return rows[0]
	}
	return trashRoundTripMutateBefore{
		syncLink: one("contact_sync_links", "contact_id = ? AND user_id = ?", contactID, userID),
		user:     one("users", "id = ?", userID),
		feed:     one("feeds", "user_id = ? AND kind = ?", userID, models.FeedKindContact),
		grant:    one("share_grants", "from_user_id = ? AND entity_type = ?", userID, models.ShareGrantEntityContact),
	}
}

// assertTrashRoundTripMutateSteps pins the four CascadeMutate steps: they are
// not deletes, so the all-column rule does not apply, but each has a
// documented post-restore state the round trip must honour.
func assertTrashRoundTripMutateSteps(t *testing.T, db *gorm.DB, userID, contactID uint, before trashRoundTripMutateBefore) {
	t.Helper()
	one := func(table, where string, args ...any) map[string]string {
		rows := trashRoundTripRawRows(t, db, table, where, args...)
		require.Len(t, rows, 1, "mutate step %q lost its retained row", table)
		return rows[0]
	}

	// contact_sync_links: retained untouched as the CardDAV tombstone.
	link := one("contact_sync_links", "contact_id = ? AND user_id = ?", contactID, userID)
	assertTrashRoundTripColumnsEqual(t, "contact_sync_links", before.syncLink, link)

	// users: the self-contact pointer is cleared on delete and comes back on
	// restore, with its ambient provenance.
	userRow := one("users", "id = ?", userID)
	assertTrashRoundTripColumnsEqual(t, "users", before.user, userRow)
	assert.Equal(t, before.user["self_contact_vcard_uid"], userRow["self_contact_vcard_uid"],
		"users.self_contact_vcard_uid must be restored")
	assert.Equal(t, before.user["self_contact_ambient_set"], userRow["self_contact_ambient_set"],
		"users.self_contact_ambient_set must be restored")

	// feeds: revoked, and a restore must not silently re-arm an export.
	feed := one("feeds", "user_id = ? AND kind = ?", userID, models.FeedKindContact)
	assert.NotEqual(t, "<sql-null>", feed["revoked_at"], "the contact feed must stay revoked after restore")
	assertTrashRoundTripColumnsEqualExcept(t, "feeds", before.feed, feed, "revoked_at")

	// share_grants: revoked with reason entity_deleted, never re-armed.
	grant := one("share_grants", "from_user_id = ? AND entity_type = ?", userID, models.ShareGrantEntityContact)
	assert.Equal(t, quoteText(models.ShareGrantStatusRevoked), grant["status"], "the grant must stay revoked after restore")
	assert.Equal(t, quoteText(models.ShareGrantReasonEntityDeleted), grant["revoked_reason"], "the revoke reason must survive restore")
	assert.NotEqual(t, "<sql-null>", grant["revoked_at"], "the grant must carry its revoke instant")
	assertTrashRoundTripColumnsEqualExcept(t, "share_grants", before.grant, grant,
		"status", "revoked_reason", "revoked_at", "revision")
}

// assertTrashRoundTripColumnsEqual compares every column, skipping the
// allowed-to-move set.
func assertTrashRoundTripColumnsEqual(t *testing.T, table string, before, after map[string]string) {
	t.Helper()
	assertTrashRoundTripColumnsEqualExcept(t, table, before, after)
}

// assertTrashRoundTripColumnsEqualExcept is assertTrashRoundTripColumnsEqual
// plus extra columns a specific step is documented to change beyond the
// standard excluded set.
func assertTrashRoundTripColumnsEqualExcept(t *testing.T, table string, before, after map[string]string, extra ...string) {
	t.Helper()
	skip := map[string]bool{}
	for col, v := range trashRoundTripExcludedColumns {
		skip[col] = v
	}
	for _, col := range extra {
		skip[col] = true
	}
	require.Equal(t, len(before), len(after), "%s: restored row has a different column set", table)
	for col, want := range before {
		if skip[col] {
			continue
		}
		got, ok := after[col]
		require.True(t, ok, "%s: restored row is missing column %q", table, col)
		assert.Equal(t, want, got,
			"%s.%s changed across delete→restore; raw SQLite text must be byte-identical (issue #3449 class)", table, col)
	}
}

// trashRoundTripRawRows reads the rows matching where as SQLite literal text,
// one entry per column, using quote() so the driver's DATETIME->time.Time
// conversion cannot hide a storage-format change. Raw SQL is inherently
// unscoped; Unscoped() states that a soft-deleted row must still be visible.
func trashRoundTripRawRows(t *testing.T, db *gorm.DB, table, where string, args ...any) []map[string]string {
	t.Helper()
	cols := trashRoundTripColumns(t, db, table)
	exprs := make([]string, len(cols))
	for i, col := range cols {
		exprs[i] = fmt.Sprintf("quote(%s) AS %s", trashRoundTripIdent(col), trashRoundTripIdent(col))
	}
	query := fmt.Sprintf("SELECT %s FROM %s WHERE %s",
		strings.Join(exprs, ", "), trashRoundTripIdent(table), where)
	rows, err := db.Unscoped().Raw(query, args...).Rows()
	require.NoError(t, err)
	defer func() { _ = rows.Close() }()

	out := make([]map[string]string, 0, 1)
	for rows.Next() {
		vals := make([]sql.NullString, len(cols))
		dest := make([]any, len(cols))
		for i := range vals {
			dest[i] = &vals[i]
		}
		require.NoError(t, rows.Scan(dest...))
		row := make(map[string]string, len(cols))
		for i, col := range cols {
			if vals[i].Valid {
				row[col] = vals[i].String
			} else {
				row[col] = "<sql-null>"
			}
		}
		out = append(out, row)
	}
	require.NoError(t, rows.Err())
	return out
}

// trashRoundTripColumns returns the table's columns in schema order.
func trashRoundTripColumns(t *testing.T, db *gorm.DB, table string) []string {
	t.Helper()
	var info []struct {
		Name string
	}
	require.NoError(t, db.Raw(fmt.Sprintf("PRAGMA table_info(%s)", trashRoundTripIdent(table))).Scan(&info).Error)
	require.NotEmpty(t, info, "table %q has no columns — is it in the migrated schema?", table)
	cols := make([]string, len(info))
	for i, c := range info {
		cols[i] = c.Name
	}
	sort.Strings(cols)
	return cols
}

// trashRoundTripCount counts rows matching where (raw, so it can express a
// deleted_at filter without a model's default scope).
func trashRoundTripCount(t *testing.T, db *gorm.DB, table, where string, args ...any) int64 {
	t.Helper()
	var n int64
	require.NoError(t, db.Table(table).Where(where, args...).Count(&n).Error)
	return n
}

// trashRoundTripIdent quotes a SQLite identifier.
func trashRoundTripIdent(name string) string {
	return `"` + strings.ReplaceAll(name, `"`, `""`) + `"`
}

// quoteText mirrors SQLite's quote() for a text literal, so a test can compare
// against a captured raw value.
func quoteText(s string) string {
	return "'" + strings.ReplaceAll(s, "'", "''") + "'"
}
