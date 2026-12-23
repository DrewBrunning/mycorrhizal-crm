package database

import (
	"database/sql"
	"encoding/json"
	"fmt"
	"path/filepath"
	"testing"
	"time"

	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// TestMigrationsAddCustomFieldRetiredState covers 000099 (ADR 0046, issue
// #3343): existing definitions gain a NULL retired_at (active), the audit
// vocabulary accepts field_definition/retire, and the down migration removes
// both without touching values.
func TestMigrationsAddCustomFieldRetiredState(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "custom-field-retired.db")
	sqlDB, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer sqlDB.Close()

	m, err := newMigrator(sqlDB)
	require.NoError(t, err)
	require.NoError(t, m.Steps(98)) // everything before 000099

	_, err = sqlDB.Exec("INSERT INTO users (created_at, updated_at, username, password, email) VALUES (datetime('now'), datetime('now'), 'retired-migrate', 'x', 'retired-migrate@example.com')")
	require.NoError(t, err)
	var userID int64
	require.NoError(t, sqlDB.QueryRow("SELECT id FROM users WHERE username = 'retired-migrate'").Scan(&userID))
	_, err = sqlDB.Exec(`
		INSERT INTO field_definitions (id, created_at, updated_at, user_id, label, key, target, type, projection, sensitivity)
		VALUES ('d1', datetime('now'), datetime('now'), ?, 'Legacy', 'legacy', 'contact', 'string', 'internal-only', 'normal')`, userID)
	require.NoError(t, err)
	_, err = sqlDB.Exec(`
		INSERT INTO field_values (field_definition_id, user_id, entity_id, value)
		VALUES ('d1', ?, '11111111-1111-4111-8111-111111111111', '"kept"')`, userID)
	require.NoError(t, err)
	// A pre-0046 audit row whose chain hash the rebuild must preserve.
	_, err = sqlDB.Exec(`
		INSERT INTO audit_events (id, created_at, updated_at, entity_type, entity_id, operation, user_id, before_snapshot, hash, prev_hash)
		VALUES (7, datetime('now'), datetime('now'), 'contact', 'c-1', 'update', ?, '{"a":1}', 'h2', 'h1')`, userID)
	require.NoError(t, err)

	require.NoError(t, m.Steps(1)) // 000099

	var snap, hash, prev string
	require.NoError(t, sqlDB.QueryRow("SELECT before_snapshot, hash, prev_hash FROM audit_events WHERE id = 7").Scan(&snap, &hash, &prev))
	assert.Equal(t, `{"a":1}`, snap)
	assert.Equal(t, "h2", hash)
	assert.Equal(t, "h1", prev, "the chain hashes survive the rebuild")

	var indexCount int64
	require.NoError(t, sqlDB.QueryRow(
		"SELECT COUNT(*) FROM sqlite_master WHERE type = 'index' AND name IN ('idx_audit_events_entity','idx_audit_events_user','idx_audit_events_created')").Scan(&indexCount))
	assert.EqualValues(t, 3, indexCount, "the audit indexes are recreated")
	_, err = sqlDB.Exec("UPDATE audit_events SET entity_id = 'x' WHERE id = 7")
	require.Error(t, err, "the append-only trigger is recreated")

	var retiredAt sql.NullString
	require.NoError(t, sqlDB.QueryRow("SELECT retired_at FROM field_definitions WHERE id = 'd1'").Scan(&retiredAt))
	assert.False(t, retiredAt.Valid, "existing definitions stay active")

	_, err = sqlDB.Exec(`
		INSERT INTO audit_events (created_at, updated_at, entity_type, entity_id, operation, user_id)
		VALUES (datetime('now'), datetime('now'), 'field_definition', 'd1', 'retire', ?)`, userID)
	require.NoError(t, err, "the widened CHECK accepts field_definition/retire")

	require.NoError(t, sqlDB.Close())
	require.NoError(t, MigrateDown(dbPath)) // 000100_custom_field_search_fts
	require.NoError(t, MigrateDown(dbPath)) // 000099

	sqlDB2, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer sqlDB2.Close()
	var columnCount int64
	require.NoError(t, sqlDB2.QueryRow(
		"SELECT COUNT(*) FROM pragma_table_info('field_definitions') WHERE name = 'retired_at'",
	).Scan(&columnCount))
	assert.Zero(t, columnCount, "the down migration drops retired_at")

	// Values are not touched by either direction.
	var values int64
	require.NoError(t, sqlDB2.QueryRow("SELECT COUNT(*) FROM field_values WHERE field_definition_id = 'd1'").Scan(&values))
	assert.EqualValues(t, 1, values)
	require.NoError(t, sqlDB2.QueryRow("SELECT COUNT(*) FROM field_definitions WHERE id = 'd1'").Scan(&values))
	assert.EqualValues(t, 1, values, "dropping retired_at keeps the definition itself")

	// The down discards the now-unrepresentable retire row and keeps the rest.
	var retireRows int64
	require.NoError(t, sqlDB2.QueryRow("SELECT COUNT(*) FROM audit_events WHERE operation = 'retire'").Scan(&retireRows))
	assert.Zero(t, retireRows, "the narrowed CHECK cannot hold retire rows")
	require.NoError(t, sqlDB2.QueryRow("SELECT COUNT(*) FROM audit_events WHERE id = 7 AND hash = 'h2'").Scan(&values))
	assert.EqualValues(t, 1, values, "every other audit row survives the down")

	// The down deletes rows from the global chain (issue #3444). MigrateDown has
	// no post-step hook, so the documented follow-up is `make audit-backfill`
	// (RecomputeAuditChain); after it the chain verifies clean.
	require.NoError(t, sqlDB2.Close())
	gdb, err := OpenMigratedFile(dbPath)
	require.NoError(t, err)
	require.NoError(t, models.RecomputeAuditChain(gdb))
	gaps, err := models.VerifyAuditChain(gdb)
	require.NoError(t, err)
	assert.Empty(t, gaps, "audit-backfill after the 000099 down leaves a valid chain")
	gsql, err := gdb.DB()
	require.NoError(t, err)
	require.NoError(t, gsql.Close())

	require.NoError(t, MigrateUp(dbPath))
	sqlDB3, err := sql.Open("sqlite", openDSN(dbPath))
	require.NoError(t, err)
	defer sqlDB3.Close()
	require.NoError(t, sqlDB3.QueryRow(
		"SELECT COUNT(*) FROM pragma_table_info('field_definitions') WHERE name = 'retired_at'",
	).Scan(&columnCount))
	assert.EqualValues(t, 1, columnCount, "re-applying the migration restores the column")
}

// Rolling back 000099 makes every retired definition active again. A retired
// vcard:X-... definition therefore reappears as a projected property on every
// contact carrying a value for it; the down migration must bump those
// contacts' revision/ETag so CardDAV clients refetch (issue #3733).
func TestMigrationsAddCustomFieldRetiredState_DownBumpsProjectedContacts(t *testing.T) {
	t.Parallel()
	dbPath := filepath.Join(t.TempDir(), "custom-field-retired-bump.db")
	db, err := InitDB(dbPath)
	require.NoError(t, err)
	user := models.User{Username: "retired-bump", Password: "password123!A", Email: "retired-bump@example.com"}
	require.NoError(t, db.Create(&user).Error)
	withValue := models.Contact{UserID: user.ID, Firstname: "WithValue"}
	noValue := models.Contact{UserID: user.ID, Firstname: "NoValue"}
	internalOnly := models.Contact{UserID: user.ID, Firstname: "InternalOnly"}
	for _, c := range []*models.Contact{&withValue, &noValue, &internalOnly} {
		require.NoError(t, db.Create(c).Error)
	}
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ?", user.ID).
		UpdateColumn("updated_at", time.Now().Add(-48*time.Hour)).Error)

	retiredAt := time.Now().UTC()
	projected := models.FieldDefinition{
		UserID: user.ID, Label: "Club", Key: "club", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: "vcard:X-CLUB", Sensitivity: models.RelationshipSensitivityNormal,
		RetiredAt: &retiredAt,
	}
	hidden := models.FieldDefinition{
		UserID: user.ID, Label: "Hidden", Key: "hidden", Target: models.FieldDefinitionTargetContact,
		Type: models.FieldTypeString, Projection: "internal-only", Sensitivity: models.RelationshipSensitivityNormal,
		RetiredAt: &retiredAt,
	}
	require.NoError(t, db.Create(&projected).Error)
	require.NoError(t, db.Create(&hidden).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: projected.ID, UserID: user.ID, EntityID: withValue.VCardUID, Value: json.RawMessage(`"Member"`),
	}).Error)
	require.NoError(t, db.Create(&models.FieldValue{
		FieldDefinitionID: hidden.ID, UserID: user.ID, EntityID: internalOnly.VCardUID, Value: json.RawMessage(`"Secret"`),
	}).Error)

	type stamp struct {
		Revision int64
		ETag     string `gorm:"column:etag"`
	}
	readStamps := func(t *testing.T, queryDB interface {
		Raw(string, ...interface{}) *gorm.DB
	}) map[uint]stamp {
		t.Helper()
		out := map[uint]stamp{}
		for _, c := range []models.Contact{withValue, noValue, internalOnly} {
			var s stamp
			require.NoError(t, queryDB.Raw("SELECT revision, etag FROM contacts WHERE id = ?", c.ID).Scan(&s).Error)
			out[c.ID] = s
		}
		return out
	}
	before := readStamps(t, db)
	sqlDB, err := db.DB()
	require.NoError(t, err)
	require.NoError(t, sqlDB.Close())

	latest, err := LatestMigrationVersion()
	require.NoError(t, err)
	for version := latest; version > 98; version-- {
		require.NoError(t, MigrateDown(dbPath))
	}

	afterDB, err := OpenMigratedFile(dbPath)
	require.NoError(t, err)
	after := readStamps(t, afterDB)
	afterSQL, err := afterDB.DB()
	require.NoError(t, err)
	require.NoError(t, afterSQL.Close())

	assert.Equal(t, before[withValue.ID].Revision+1, after[withValue.ID].Revision,
		"the contact whose retired projected field reappears must be bumped once")
	assert.Equal(t, fmt.Sprintf("e-%d-%d", withValue.ID, after[withValue.ID].Revision), after[withValue.ID].ETag)
	assert.Equal(t, before[noValue.ID], after[noValue.ID], "a contact with no value is untouched")
	assert.Equal(t, before[internalOnly.ID], after[internalOnly.ID], "a non-projected retired definition does not bump")
}
