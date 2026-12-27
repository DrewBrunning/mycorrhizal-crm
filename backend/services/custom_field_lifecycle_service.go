package services

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"strconv"
	"strings"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/models"

	"gorm.io/gorm"
)

// CustomFieldService is the single lifecycle boundary for custom-field
// definitions (ADR 0046 decision 5). Controllers validate request shape and
// translate HTTP; this service owns ownership scoping, guarded edits,
// transactions and audit recording.
type CustomFieldService struct {
	db *gorm.DB
}

// NewCustomFieldService builds the service over the caller's request DB.
func NewCustomFieldService(db *gorm.DB) *CustomFieldService {
	return &CustomFieldService{db: db}
}

// Create appends a new definition at the end of the active display order. A
// key held by a retired definition is a checked conflict naming that
// definition (ADR 0046 decision 1): the caller can restore or purge it.
func (s *CustomFieldService) Create(ctx context.Context, userID uint, input models.FieldDefinitionInput) (*models.FieldDefinition, *apperrors.AppError) {
	db := s.db.WithContext(ctx)
	target := input.Target
	if target == "" {
		target = models.FieldDefinitionTargetContact
	}
	if err := validateFieldDefinitionTargetProjection(target, input.Projection); err != nil {
		return nil, err
	}

	var existing models.FieldDefinition
	lookupErr := db.Where("user_id = ? AND target = ? AND key = ?", userID, target, input.Key).First(&existing).Error
	switch {
	case lookupErr == nil:
		appErr := apperrors.ErrAlreadyExists("Field definition").
			WithDetails("key", input.Key).
			WithDetails("target", target)
		if existing.IsRetired() {
			appErr = appErr.
				WithDetails("retired", true).
				WithDetails("retired_definition_id", existing.ID)
		}
		return nil, appErr
	case !errors.Is(lookupErr, gorm.ErrRecordNotFound):
		return nil, apperrors.ErrDatabase("Failed to check existing field definition").WithError(lookupErr)
	}

	position, posErr := nextActiveFieldDefinitionPosition(db, userID)
	if posErr != nil {
		return nil, apperrors.ErrDatabase("Failed to compute field definition position").WithError(posErr)
	}

	def := models.FieldDefinition{
		UserID:      userID,
		Label:       input.Label,
		Key:         input.Key,
		Target:      target,
		Type:        input.Type,
		Constraints: input.Constraints,
		Projection:  orDefault(input.Projection, "internal-only"),
		Sensitivity: orDefault(input.Sensitivity, models.RelationshipSensitivityNormal),
		Position:    position,
		Group:       trimmedGroup(input.Group),
	}
	txErr := db.Transaction(func(tx *gorm.DB) error {
		if err := tx.Create(&def).Error; err != nil {
			return err
		}
		models.RecordAuditEvent(tx, models.AuditEntityFieldDefinition, def.ID, models.AuditOpCreate, userID)
		return nil
	})
	if txErr != nil {
		return nil, apperrors.ErrDatabase("Failed to save field definition").WithError(txErr)
	}
	return &def, nil
}

// Update applies a guarded edit (ADR 0046 decision 2). Key and target are
// immutable; type and multi are immutable once values exist; after every
// accepted change every existing value must still validate. A refusal names
// the incompatible count and a bounded sample of entity ids, never values.
func (s *CustomFieldService) Update(ctx context.Context, userID uint, id string, input models.FieldDefinitionInput) (*models.FieldDefinition, *apperrors.AppError) {
	db := s.db.WithContext(ctx)
	def, appErr := loadOwnedFieldDefinition(db, userID, id)
	if appErr != nil {
		return nil, appErr
	}
	if def.IsRetired() {
		return nil, apperrors.ErrConflict("This field definition is retired; restore it before editing").
			WithReason(apperrors.ReasonContactFieldDefinitionRetired, nil)
	}
	if input.Target != "" && input.Target != def.Target {
		return nil, apperrors.ErrInvalidInput("target", "a field definition's target cannot be changed").
			WithReason(apperrors.ReasonContactFieldDefinitionTargetImmutable, nil)
	}
	if err := validateFieldDefinitionTargetProjection(def.Target, input.Projection); err != nil {
		return nil, err
	}
	// Key is the stable machine name and is deliberately never assigned.

	updated := *def
	updated.Label = input.Label
	updated.Type = input.Type
	updated.Constraints = input.Constraints
	if input.Projection != "" {
		updated.Projection = input.Projection
	}
	if input.Sensitivity != "" {
		updated.Sensitivity = input.Sensitivity
	}
	if input.Group != nil {
		updated.Group = trimmedGroup(input.Group)
	}

	before := *def
	// The value count, shape check and revalidation run in the same
	// transaction as the save, so a value written concurrently cannot slip
	// between the check and the save (issue #3410; _txlock=immediate takes the
	// write lock at BEGIN, backend trap 9). Refusals are typed AppErrors
	// returned from the closure and unwrapped below (trap 8).
	txErr := db.Transaction(func(tx *gorm.DB) error {
		valueCount, countErr := fieldValueCount(tx, def.ID)
		if countErr != nil {
			return apperrors.ErrDatabase("Failed to count field values").WithError(countErr)
		}
		if valueCount > 0 && (input.Type != def.Type || input.Constraints.Multi != def.Constraints.Multi) {
			return apperrors.ErrInvalidInput("type", "a field definition's type and multi setting cannot be changed once values exist").
				WithReason(apperrors.ReasonContactFieldDefinitionShapeImmutable, nil).
				WithDetails("value_count", valueCount)
		}
		if err := revalidateFieldValues(tx, updated); err != nil {
			return err
		}
		var projSnap *models.FieldDefinitionProjectionSnapshot
		if before.Projection != updated.Projection || before.Sensitivity != updated.Sensitivity {
			var snapErr *apperrors.AppError
			projSnap, snapErr = snapshotFieldProjection(tx, userID, def.ID)
			if snapErr != nil {
				return snapErr
			}
		}
		// Sensitivity transitions and the at-rest representation of
		// field_values.value are one transaction (issue #3728). Leaving secret
		// decrypts the values BEFORE the definition update because
		// field_definitions_fts_au re-derives the index text from the rows on
		// that UPDATE; entering secret updates the definition first (the view
		// already excludes secret, so the trigger drops the index rows), then
		// seals the values.
		enteringSecret := before.Sensitivity != models.RelationshipSensitivitySecret && updated.Sensitivity == models.RelationshipSensitivitySecret
		leavingSecret := before.Sensitivity == models.RelationshipSensitivitySecret && updated.Sensitivity != models.RelationshipSensitivitySecret
		if leavingSecret {
			if _, err := models.DecryptFieldValuesForDefinition(tx, userID, def.ID); err != nil {
				return apperrors.ErrDatabase("Failed to decrypt field values for at-rest storage").WithError(err)
			}
		}
		if err := tx.Save(&updated).Error; err != nil {
			return apperrors.ErrDatabase("Failed to save field definition").WithError(err)
		}
		if enteringSecret {
			if _, err := models.SealFieldValuesForDefinition(tx, userID, def.ID); err != nil {
				return apperrors.ErrDatabase("Failed to encrypt field values for at-rest storage").WithError(err)
			}
		}
		if bumpErr := bumpFieldProjection(tx, projSnap); bumpErr != nil {
			return bumpErr
		}
		models.RecordAuditEventWithSnapshot(tx, models.AuditEntityFieldDefinition, updated.ID, models.AuditOpUpdate, userID, &before)
		return nil
	})
	if txErr != nil {
		var ae *apperrors.AppError
		if errors.As(txErr, &ae) {
			return nil, ae
		}
		return nil, apperrors.ErrDatabase("Failed to save field definition").WithError(txErr)
	}
	return &updated, nil
}

// Retire hides the definition from the active set without touching its
// FieldValue rows (ADR 0046 decisions 1 and 3).
func (s *CustomFieldService) Retire(ctx context.Context, userID uint, id string) (*models.FieldDefinition, *apperrors.AppError) {
	db := s.db.WithContext(ctx)
	def, appErr := loadOwnedFieldDefinition(db, userID, id)
	if appErr != nil {
		return nil, appErr
	}
	if def.IsRetired() {
		return def, nil
	}
	before := *def
	retiredAt := Now().UTC()
	txErr := db.Transaction(func(tx *gorm.DB) error {
		var projSnap *models.FieldDefinitionProjectionSnapshot
		if definitionProjectsToVCard(def.Projection) {
			var snapErr *apperrors.AppError
			projSnap, snapErr = snapshotFieldProjection(tx, userID, def.ID)
			if snapErr != nil {
				return snapErr
			}
		}
		if err := tx.Model(&models.FieldDefinition{}).
			Where("id = ? AND user_id = ?", def.ID, userID).
			Update("retired_at", retiredAt).Error; err != nil {
			return err
		}
		if bumpErr := bumpFieldProjection(tx, projSnap); bumpErr != nil {
			return bumpErr
		}
		models.RecordAuditEventWithSnapshot(tx, models.AuditEntityFieldDefinition, def.ID, models.AuditOpRetire, userID, &before)
		return nil
	})
	if txErr != nil {
		return nil, apperrors.ErrDatabase("Failed to retire field definition").WithError(txErr)
	}
	def.RetiredAt = &retiredAt
	return def, nil
}

// Restore clears retired_at and appends the definition to the end of the
// active display order (ADR 0046 decision 1).
func (s *CustomFieldService) Restore(ctx context.Context, userID uint, id string) (*models.FieldDefinition, *apperrors.AppError) {
	db := s.db.WithContext(ctx)
	def, appErr := loadOwnedFieldDefinition(db, userID, id)
	if appErr != nil {
		return nil, appErr
	}
	if !def.IsRetired() {
		return def, nil
	}
	position, posErr := nextActiveFieldDefinitionPosition(db, userID)
	if posErr != nil {
		return nil, apperrors.ErrDatabase("Failed to compute field definition position").WithError(posErr)
	}
	before := *def
	txErr := db.Transaction(func(tx *gorm.DB) error {
		var projSnap *models.FieldDefinitionProjectionSnapshot
		if definitionProjectsToVCard(def.Projection) {
			var snapErr *apperrors.AppError
			projSnap, snapErr = snapshotFieldProjection(tx, userID, def.ID)
			if snapErr != nil {
				return snapErr
			}
		}
		if err := tx.Model(&models.FieldDefinition{}).
			Where("id = ? AND user_id = ?", def.ID, userID).
			Updates(map[string]any{"retired_at": nil, "position": position}).Error; err != nil {
			return err
		}
		if bumpErr := bumpFieldProjection(tx, projSnap); bumpErr != nil {
			return bumpErr
		}
		models.RecordAuditEventWithSnapshot(tx, models.AuditEntityFieldDefinition, def.ID, models.AuditOpRestore, userID, &before)
		return nil
	})
	if txErr != nil {
		return nil, apperrors.ErrDatabase("Failed to restore field definition").WithError(txErr)
	}
	def.RetiredAt = nil
	def.Position = position
	return def, nil
}

// Purge permanently deletes a retired definition and its values. It is a
// checked conflict on an active definition, requires confirm == key, and
// records the value count in the audit snapshot (ADR 0046 decision 3).
func (s *CustomFieldService) Purge(ctx context.Context, userID uint, id, confirm string) (int64, *apperrors.AppError) {
	db := s.db.WithContext(ctx)
	def, appErr := loadOwnedFieldDefinition(db, userID, id)
	if appErr != nil {
		return 0, appErr
	}
	if !def.IsRetired() {
		return 0, apperrors.ErrConflict("Only a retired field definition can be purged; retire it first").
			WithReason(apperrors.ReasonContactFieldDefinitionNotRetired, nil)
	}
	if confirm != def.Key {
		return 0, apperrors.ErrInvalidInput("confirm", "must match the field definition's key").
			WithReason(apperrors.ReasonContactFieldDefinitionConfirmMismatch, nil)
	}

	valueCount, countErr := fieldValueCount(db, def.ID)
	if countErr != nil {
		return 0, apperrors.ErrDatabase("Failed to count field values").WithError(countErr)
	}
	snapshot := map[string]any{
		"field_definition_id": def.ID,
		"key":                 def.Key,
		"target":              def.Target,
		"value_count":         valueCount,
	}
	txErr := db.Transaction(func(tx *gorm.DB) error {
		models.RecordAuditEventWithSnapshot(tx, models.AuditEntityFieldDefinition, def.ID, models.AuditOpPurge, userID, snapshot)
		return tx.Delete(&models.FieldDefinition{}, "id = ? AND user_id = ?", def.ID, userID).Error
	})
	if txErr != nil {
		return 0, apperrors.ErrDatabase("Failed to purge field definition").WithError(txErr)
	}
	return valueCount, nil
}

// Reorder renumbers the user's active definitions 0..N-1. The payload must
// contain every active definition exactly once; retired rows are outside the
// set (ADR 0046 decision 6).
func (s *CustomFieldService) Reorder(ctx context.Context, userID uint, order []string) ([]models.FieldDefinition, *apperrors.AppError) {
	db := s.db.WithContext(ctx)
	var total int64
	if err := models.ActiveFieldDefinitionsForUser(db.Model(&models.FieldDefinition{}), userID).Count(&total).Error; err != nil {
		return nil, apperrors.ErrDatabase("Failed to verify field definitions").WithError(err)
	}
	var count int64
	if err := models.ActiveFieldDefinitionsForUser(db.Model(&models.FieldDefinition{}), userID).
		Where("id IN ?", order).Count(&count).Error; err != nil {
		return nil, apperrors.ErrDatabase("Failed to verify field definitions").WithError(err)
	}
	if int(count) != len(order) || int(total) != len(order) {
		return nil, apperrors.ErrInvalidInput("order", "must include every one of the user's active field definitions exactly once, with no duplicates").
			WithReason(apperrors.ReasonContactFieldOrderIncomplete, nil)
	}

	txErr := db.Transaction(func(tx *gorm.DB) error {
		for i, id := range order {
			if err := tx.Model(&models.FieldDefinition{}).
				Where("id = ? AND user_id = ? AND retired_at IS NULL", id, userID).
				Update("position", i).Error; err != nil {
				return err
			}
		}
		return nil
	})
	if txErr != nil {
		return nil, apperrors.ErrDatabase("Failed to reorder field definitions").WithError(txErr)
	}

	var defs []models.FieldDefinition
	if err := models.ActiveFieldDefinitionsForUser(db, userID).Order("position, id").Find(&defs).Error; err != nil {
		return nil, apperrors.ErrDatabase("Failed to retrieve field definitions").WithError(err)
	}
	return defs, nil
}

// ReplaceFieldValues is the shared full-replace value writer (ADR 0046
// decision 5). It may delete values only for ACTIVE definitions of this
// target that are absent from the payload; a retired definition's values are
// preserved untouched. Every incoming value must reference an active,
// owned definition of the matching target.
func (s *CustomFieldService) ReplaceFieldValues(ctx context.Context, userID uint, entityID, target string, input []models.FieldValueInput) ([]models.FieldValue, *apperrors.AppError) {
	db := s.db.WithContext(ctx)
	var defs []models.FieldDefinition
	if err := db.Where("user_id = ?", userID).Find(&defs).Error; err != nil {
		return nil, apperrors.ErrDatabase("Failed to retrieve field definitions").WithError(err)
	}
	defByID := make(map[string]models.FieldDefinition, len(defs))
	for _, d := range defs {
		defByID[d.ID] = d
	}

	seen := make(map[string]bool, len(input))
	incoming := make([]models.FieldValueInput, len(input))
	for i, fv := range input {
		def, ok := defByID[fv.FieldDefinitionID]
		if !ok {
			return nil, apperrors.ErrInvalidInput("field_definition_id", "unknown or not-owned field definition").
				WithReason(apperrors.ReasonContactFieldDefinitionUnknown, nil)
		}
		if def.Target != target {
			return nil, apperrors.ErrInvalidInput("field_definition_id", "field definition does not target this kind of record").
				WithReason(apperrors.ReasonContactFieldDefinitionTargetMismatch, nil)
		}
		if def.IsRetired() {
			return nil, apperrors.ErrInvalidInput("field_definition_id", "this field definition is retired; restore it before writing values").
				WithReason(apperrors.ReasonContactFieldDefinitionRetired, nil)
		}
		if seen[fv.FieldDefinitionID] {
			return nil, apperrors.ErrInvalidInput("field_definition_id", "duplicate field definition").
				WithReason(apperrors.ReasonContactFieldValueInvalid, map[string]any{"reason": "duplicate field definition"})
		}
		seen[fv.FieldDefinitionID] = true
		if err := ValidateFieldValue(def, fv.Value); err != nil {
			return nil, apperrors.ErrInvalidInput("value", err.Error()).
				WithReason(apperrors.ReasonContactFieldValueInvalid, map[string]any{"reason": err.Error()})
		}
		incoming[i] = fv
	}

	txErr := db.Transaction(func(tx *gorm.DB) error {
		var contactSnap *models.FieldDefinitionProjectionSnapshot
		if target == models.FieldDefinitionTargetContact {
			snap, err := models.SnapshotContactFieldProjection(tx, userID, []string{entityID})
			if err != nil {
				return apperrors.ErrDatabase("Failed to snapshot contact field projection").WithError(err)
			}
			contactSnap = snap
		}
		// Scope the delete to active definitions of this target. Retired
		// definitions are never in this set, so their values survive even
		// when the client (which renders active fields only) omits them.
		del := tx.Where("entity_id = ? AND user_id = ? AND field_definition_id IN (?)",
			entityID, userID,
			models.ActiveFieldDefinitions(tx.Model(&models.FieldDefinition{})).
				Where("user_id = ? AND target = ?", userID, target).
				Select("id"))
		if len(incoming) > 0 {
			del = del.Where("field_definition_id NOT IN ?", incomingDefinitionIDs(incoming))
		}
		if err := del.Delete(&models.FieldValue{}).Error; err != nil {
			return err
		}

		for _, fv := range incoming {
			var existing models.FieldValue
			err := tx.Where("field_definition_id = ? AND entity_id = ? AND user_id = ?", fv.FieldDefinitionID, entityID, userID).
				First(&existing).Error
			switch {
			case err == nil:
				existing.Value = fv.Value
				if err := tx.Save(&existing).Error; err != nil {
					return err
				}
			case errors.Is(err, gorm.ErrRecordNotFound):
				if err := tx.Create(&models.FieldValue{
					FieldDefinitionID: fv.FieldDefinitionID,
					UserID:            userID,
					EntityID:          entityID,
					Value:             fv.Value,
				}).Error; err != nil {
					return err
				}
			default:
				return err
			}
		}
		if bumpErr := bumpFieldProjection(tx, contactSnap); bumpErr != nil {
			return bumpErr
		}
		return nil
	})
	if txErr != nil {
		var appErr *apperrors.AppError
		if errors.As(txErr, &appErr) {
			return nil, appErr
		}
		return nil, apperrors.ErrDatabase("Failed to save field values").WithError(txErr)
	}

	var values []models.FieldValue
	if err := db.Where("entity_id = ? AND user_id = ?", entityID, userID).Find(&values).Error; err != nil {
		return nil, apperrors.ErrDatabase("Failed to retrieve field values").WithError(err)
	}
	return values, nil
}

func incomingDefinitionIDs(incoming []models.FieldValueInput) []string {
	ids := make([]string, len(incoming))
	for i, fv := range incoming {
		ids[i] = fv.FieldDefinitionID
	}
	return ids
}

// PreviewMigration computes the migrate/drop plan for a breaking schema
// change without writing anything (ADR 0046 decision 2). The response carries
// counts, reason buckets and bounded entity-id samples, never stored values.
func (s *CustomFieldService) PreviewMigration(ctx context.Context, userID uint, oldID string, input models.FieldDefinitionMigrationInput) (*models.FieldDefinitionMigrationPreview, *apperrors.AppError) {
	plan, appErr := s.buildMigrationPlan(s.db.WithContext(ctx), userID, oldID, input)
	if appErr != nil {
		return nil, appErr
	}
	return &models.FieldDefinitionMigrationPreview{
		OldDefinition:           plan.old,
		NewDefinition:           input.NewDefinition,
		TotalValues:             plan.total,
		Migrated:                len(plan.entries),
		Dropped:                 plan.dropped,
		DropReasons:             plan.dropReasons,
		SampleMigratedEntityIDs: plan.sampleMigrated,
		SampleDroppedEntityIDs:  plan.sampleDropped,
	}, nil
}

// MigrateValues creates the new definition and writes the mapped values in one
// transaction, then records an audit event. The old definition and its values
// are untouched; retire it separately once the result is accepted.
func (s *CustomFieldService) MigrateValues(ctx context.Context, userID uint, oldID string, input models.FieldDefinitionMigrationInput) (*models.FieldDefinitionMigrationResult, *apperrors.AppError) {
	db := s.db.WithContext(ctx)
	var result models.FieldDefinitionMigrationResult
	txErr := db.Transaction(func(tx *gorm.DB) error {
		plan, appErr := s.buildMigrationPlan(tx, userID, oldID, input)
		if appErr != nil {
			return appErr
		}
		if err := tx.Create(&plan.newDefinition).Error; err != nil {
			return err
		}
		for _, entry := range plan.entries {
			if err := tx.Create(&models.FieldValue{
				FieldDefinitionID: plan.newDefinition.ID,
				UserID:            userID,
				EntityID:          entry.EntityID,
				Value:             entry.Value,
			}).Error; err != nil {
				return err
			}
		}
		snapshot := map[string]any{
			"migration":               true,
			"old_field_definition_id": plan.old.ID,
			"new_field_definition_id": plan.newDefinition.ID,
			"old_key":                 plan.old.Key,
			"new_key":                 plan.newDefinition.Key,
			"migrated":                len(plan.entries),
			"dropped":                 plan.dropped,
			"drop_reasons":            plan.dropReasons,
		}
		models.RecordAuditEventWithSnapshot(tx, models.AuditEntityFieldDefinition, plan.old.ID, models.AuditOpUpdate, userID, snapshot)
		result = models.FieldDefinitionMigrationResult{
			NewDefinition: plan.newDefinition,
			Migrated:      len(plan.entries),
			Dropped:       plan.dropped,
			DropReasons:   plan.dropReasons,
		}
		return nil
	})
	if txErr != nil {
		var appErr *apperrors.AppError
		if errors.As(txErr, &appErr) {
			return nil, appErr
		}
		return nil, apperrors.ErrDatabase("Failed to migrate field values").WithError(txErr)
	}
	return &result, nil
}

type migrationEntry struct {
	EntityID string
	Value    json.RawMessage
}

type migrationPlan struct {
	old            models.FieldDefinition
	newDefinition  models.FieldDefinition
	entries        []migrationEntry
	total          int
	dropped        int
	dropReasons    map[string]int
	sampleMigrated []string
	sampleDropped  []string
}

func (s *CustomFieldService) buildMigrationPlan(db *gorm.DB, userID uint, oldID string, input models.FieldDefinitionMigrationInput) (*migrationPlan, *apperrors.AppError) {
	old, appErr := loadOwnedFieldDefinition(db, userID, oldID)
	if appErr != nil {
		return nil, appErr
	}
	if old.IsRetired() {
		return nil, apperrors.ErrConflict("This field definition is retired; restore it before migrating values").
			WithReason(apperrors.ReasonContactFieldDefinitionRetired, nil)
	}
	if input.NewDefinition.Target != "" && input.NewDefinition.Target != old.Target {
		return nil, apperrors.ErrInvalidInput("new_definition.target", "must match the old definition's target").
			WithReason(apperrors.ReasonContactFieldDefinitionTargetMismatch, nil)
	}
	if err := validateFieldDefinitionTargetProjection(old.Target, input.NewDefinition.Projection); err != nil {
		return nil, err
	}

	var existing models.FieldDefinition
	lookupErr := db.Where("user_id = ? AND target = ? AND key = ?", userID, old.Target, input.NewDefinition.Key).First(&existing).Error
	switch {
	case lookupErr == nil:
		appErr := apperrors.ErrAlreadyExists("Field definition").WithDetails("key", input.NewDefinition.Key)
		if existing.IsRetired() {
			appErr = appErr.WithDetails("retired", true).WithDetails("retired_definition_id", existing.ID)
		}
		return nil, appErr
	case !errors.Is(lookupErr, gorm.ErrRecordNotFound):
		return nil, apperrors.ErrDatabase("Failed to check the new field definition key").WithError(lookupErr)
	}

	position, posErr := nextActiveFieldDefinitionPosition(db, userID)
	if posErr != nil {
		return nil, apperrors.ErrDatabase("Failed to compute field definition position").WithError(posErr)
	}
	plan := &migrationPlan{
		old: *old,
		newDefinition: models.FieldDefinition{
			UserID:      userID,
			Label:       input.NewDefinition.Label,
			Key:         input.NewDefinition.Key,
			Target:      old.Target,
			Type:        input.NewDefinition.Type,
			Constraints: input.NewDefinition.Constraints,
			Projection:  orDefault(input.NewDefinition.Projection, "internal-only"),
			Sensitivity: orDefault(input.NewDefinition.Sensitivity, models.RelationshipSensitivityNormal),
			Position:    position,
			Group:       trimmedGroup(input.NewDefinition.Group),
		},
		dropReasons:    map[string]int{},
		sampleMigrated: []string{},
		sampleDropped:  []string{},
	}

	var values []models.FieldValue
	if err := db.Where("field_definition_id = ?", old.ID).Order("entity_id").Find(&values).Error; err != nil {
		return nil, apperrors.ErrDatabase("Failed to load field values for migration").WithError(err)
	}
	for _, value := range values {
		plan.total++
		mapped, dropReason := coerceMigrationValue(value.Value, plan.newDefinition, input.Mapping)
		if dropReason != "" {
			plan.dropped++
			plan.dropReasons[dropReason]++
			if len(plan.sampleDropped) < 5 {
				plan.sampleDropped = append(plan.sampleDropped, value.EntityID)
			}
			continue
		}
		if err := ValidateFieldValue(plan.newDefinition, mapped); err != nil {
			plan.dropped++
			plan.dropReasons[migrationDropInvalidValue]++
			if len(plan.sampleDropped) < 5 {
				plan.sampleDropped = append(plan.sampleDropped, value.EntityID)
			}
			continue
		}
		plan.entries = append(plan.entries, migrationEntry{EntityID: value.EntityID, Value: mapped})
		if len(plan.sampleMigrated) < 5 {
			plan.sampleMigrated = append(plan.sampleMigrated, value.EntityID)
		}
	}
	return plan, nil
}

const (
	migrationDropInvalidValue   = "invalid_value"
	migrationDropMultipleValues = "multiple_values"
)

// coerceMigrationValue applies the lossless shape coercions that let a stored
// value survive a change to multi-ness or a widening type change (#3407). An
// explicit whole-value mapping always wins and is written exactly as supplied;
// otherwise array sources are mapped per element, a scalar is wrapped for a
// multi target, a one-element list is unwrapped for a single target, and a
// number/boolean is rendered as JSON text for string/text targets. It returns a
// drop reason when the value cannot be carried over losslessly.
func coerceMigrationValue(raw json.RawMessage, def models.FieldDefinition, mapping map[string]json.RawMessage) (json.RawMessage, string) {
	if mapped, ok := mapping[migrationValueKey(raw)]; ok {
		return mapped, ""
	}

	elements, isArray := decodeJSONArray(raw)
	if !isArray {
		widened := widenMigrationValue(raw, def.Type)
		if def.Constraints.Multi {
			return encodeJSONArray([]json.RawMessage{widened}), ""
		}
		return widened, ""
	}

	elements = mapMigrationElements(elements, mapping)
	if !def.Constraints.Multi {
		if len(elements) != 1 {
			return nil, migrationDropMultipleValues
		}
		return widenMigrationValue(elements[0], def.Type), ""
	}
	widened := make([]json.RawMessage, 0, len(elements))
	for _, element := range elements {
		widened = append(widened, widenMigrationValue(element, def.Type))
	}
	return encodeJSONArray(widened), ""
}

// decodeJSONArray reports whether raw is a JSON array and returns its elements.
// Checking the first byte keeps `null` (which unmarshals into a nil slice) from
// being mistaken for an empty list.
func decodeJSONArray(raw json.RawMessage) ([]json.RawMessage, bool) {
	trimmed := bytes.TrimSpace(raw)
	if len(trimmed) == 0 || trimmed[0] != '[' {
		return nil, false
	}
	var elements []json.RawMessage
	if err := json.Unmarshal(trimmed, &elements); err != nil {
		return nil, false
	}
	return elements, true
}

// mapMigrationElements applies per-element mapping keys. A mapped element is
// replaced by its target; an array target is spliced in so one source element
// can expand to several, and a scalar target is used as-is.
func mapMigrationElements(elements []json.RawMessage, mapping map[string]json.RawMessage) []json.RawMessage {
	mapped := make([]json.RawMessage, 0, len(elements))
	for _, element := range elements {
		target, ok := mapping[migrationValueKey(element)]
		if !ok {
			mapped = append(mapped, element)
			continue
		}
		if nested, isArray := decodeJSONArray(target); isArray {
			mapped = append(mapped, nested...)
			continue
		}
		mapped = append(mapped, target)
	}
	return mapped
}

// widenMigrationValue renders a JSON number or boolean as JSON text when the
// new type is string/text, so widening a number field to text is lossless.
func widenMigrationValue(raw json.RawMessage, fieldType string) json.RawMessage {
	if fieldType != models.FieldTypeString && fieldType != models.FieldTypeText {
		return raw
	}
	trimmed := bytes.TrimSpace(raw)
	if len(trimmed) == 0 {
		return raw
	}
	var text string
	switch trimmed[0] {
	case '-', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9':
		var number json.Number
		if err := json.Unmarshal(trimmed, &number); err != nil {
			return raw
		}
		text = number.String()
	case 't', 'f':
		var boolean bool
		if err := json.Unmarshal(trimmed, &boolean); err != nil {
			return raw
		}
		text = strconv.FormatBool(boolean)
	default:
		return raw
	}
	return json.RawMessage(strconv.Quote(text))
}

func encodeJSONArray(elements []json.RawMessage) json.RawMessage {
	encoded, err := json.Marshal(elements)
	if err != nil {
		return nil
	}
	return encoded
}

// migrationValueKey is the stable mapping key for a stored value: strings use
// their unquoted form (what a user types in the UI), every other JSON shape
// uses its compact text.
func migrationValueKey(raw json.RawMessage) string {
	var s string
	if err := json.Unmarshal(raw, &s); err == nil {
		return s
	}
	return strings.TrimSpace(string(raw))
}

func loadOwnedFieldDefinition(db *gorm.DB, userID uint, id string) (*models.FieldDefinition, *apperrors.AppError) {
	var def models.FieldDefinition
	if err := db.Where("id = ? AND user_id = ?", id, userID).First(&def).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			return nil, apperrors.ErrNotFound("Field definition").WithDetails("id", id)
		}
		return nil, apperrors.ErrDatabase("Failed to retrieve field definition").WithError(err)
	}
	return &def, nil
}

func fieldValueCount(db *gorm.DB, definitionID string) (int64, error) {
	var count int64
	err := db.Model(&models.FieldValue{}).Where("field_definition_id = ?", definitionID).Count(&count).Error
	return count, err
}

// revalidateFieldValues applies the invariant "after any change, every
// existing value must validate against the new definition". A breaking change
// returns a 400 with the count and up to five affected entity ids (never the
// values).
func revalidateFieldValues(db *gorm.DB, def models.FieldDefinition) *apperrors.AppError {
	var values []models.FieldValue
	if err := db.Where("field_definition_id = ?", def.ID).Order("entity_id").Find(&values).Error; err != nil {
		return apperrors.ErrDatabase("Failed to revalidate field values").WithError(err)
	}
	var incompatible []string
	total := 0
	for _, v := range values {
		if err := ValidateFieldValue(def, v.Value); err != nil {
			total++
			if len(incompatible) < 5 {
				incompatible = append(incompatible, v.EntityID)
			}
		}
	}
	if total == 0 {
		return nil
	}
	return apperrors.ErrInvalidInput("constraints", "existing values would no longer be valid under the new constraints").
		WithReason(apperrors.ReasonContactFieldDefinitionConstraintsIncompatible, map[string]any{"count": total}).
		WithDetails("incompatible_count", total).
		WithDetails("incompatible_entity_ids", incompatible)
}

// definitionProjectsToVCard reports whether def can add a property to a
// contact card (the same "vcard:X-..." shape projectCustomFields matches).
func definitionProjectsToVCard(projection string) bool {
	if !strings.HasPrefix(projection, "vcard:") {
		return false
	}
	return strings.TrimPrefix(projection, "vcard:") != ""
}

// snapshotFieldProjection captures the card projection of every contact that
// has a value for defID before a definition change, so the change can bump the
// contacts whose served card moved (issue #3733).
func snapshotFieldProjection(tx *gorm.DB, userID uint, definitionID string) (*models.FieldDefinitionProjectionSnapshot, *apperrors.AppError) {
	snap, err := models.SnapshotFieldDefinitionProjection(tx, userID, definitionID)
	if err != nil {
		return nil, apperrors.ErrDatabase("Failed to snapshot field projection").WithError(err)
	}
	return snap, nil
}

// bumpFieldProjection bumps the revision/ETag of every snapshotted contact
// whose projection actually changed. A nil snapshot is a no-op.
func bumpFieldProjection(tx *gorm.DB, snap *models.FieldDefinitionProjectionSnapshot) *apperrors.AppError {
	if snap == nil {
		return nil
	}
	if _, err := snap.BumpChanged(tx); err != nil {
		return apperrors.ErrDatabase("Failed to bump contact revisions for changed field projection").WithError(err)
	}
	return nil
}

func nextActiveFieldDefinitionPosition(db *gorm.DB, userID uint) (int, error) {
	var result struct {
		MaxPosition *int
	}
	if err := models.ActiveFieldDefinitions(db.Model(&models.FieldDefinition{})).
		Where("user_id = ?", userID).
		Select("MAX(position) as max_position").Scan(&result).Error; err != nil {
		return 0, err
	}
	if result.MaxPosition == nil {
		return 0, nil
	}
	return *result.MaxPosition + 1, nil
}

// validateFieldDefinitionTargetProjection enforces ADR 0043 decision 5: only a
// contact definition may project into a vCard (vcard:X-...); an entity-target
// definition must be internal-only (an omitted projection defaults to it).
func validateFieldDefinitionTargetProjection(target, projection string) *apperrors.AppError {
	if models.FieldDefinitionTargetIsEntity(target) && projection != "" && projection != "internal-only" {
		return apperrors.ErrInvalidInput("projection", "only contact field definitions can use a vcard projection").
			WithReason(apperrors.ReasonContactFieldDefinitionProjectionTargetInvalid, nil)
	}
	return nil
}

// orDefault returns def when s is empty, else s.
func orDefault(s, def string) string {
	if s == "" {
		return def
	}
	return s
}

// trimmedGroup normalises the optional group label: nil and whitespace-only
// both mean ungrouped ("").
func trimmedGroup(g *string) string {
	if g == nil {
		return ""
	}
	return strings.TrimSpace(*g)
}
