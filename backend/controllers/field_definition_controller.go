package controllers

import (
	"errors"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/middleware"
	"mycorrhizal/models"
	"mycorrhizal/services"
	"net/http"
	"strconv"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"
)

// This file is T6: the
// CRUD routes that make the already-built FieldDefinition/FieldValue model
// reachable. Endpoint shape follows circle_controller.go's idiom (the newer
// controllers use), ownership is by user_id everywhere, and every FieldValue
// write is validated against its definition by services.ValidateFieldValue.
//
// Endpoint-shape decision (documented per the ticket's instruction to pick
// one and say why): FieldValues live NESTED under the contact --
// GET/PUT /contacts/:id/field-values -- rather than flat
// /field-values?entity_id=. Two reasons: (1) values are inherently
// per-contact, and /contacts/:id/<subresource> is the established idiom this
// codebase already uses for notes/activities/reminders, so a client editing
// one contact needs exactly one consistent address; (2) the frontend's
// add-contact flow creates the contact first and then sets values, which a
// contact-scoped resource expresses naturally. The flat /field-values list
// is not needed today -- there is no cross-contact field-values screen, and
// adding it later is trivial (life_event_controller.go's ?entity_id= filter
// is the template).
//
// Sensitivity on the internal API: ALL sensitivities are returned (and
// accepted) here, because this is the owner's own CRM surface -- the same
// stance export_controller.go documents for the full-data CSV backup. The
// "exclude non-normal from anything that leaves the instance" rule is
// enforced where it actually matters, in the projection path: projectCustomFields
// (models/contact_record.go) filters sensitivity='normal' in the query for
// vCard/JSContact export. Filtering here too would make private/secret
// custom fields impossible to view or edit at all, defeating their purpose.

// CreateFieldDefinition creates a new FieldDefinition (field_definition.go)
// for the authenticated user. The lifecycle/service boundary owns duplicate
// detection, position and the audit event (ADR 0046 decision 5).
func CreateFieldDefinition(c *gin.Context) {
	input, err := middleware.GetValidated[models.FieldDefinitionInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	def, appErr := services.NewCustomFieldService(db).Create(c.Request.Context(), userID, *input)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	c.JSON(http.StatusCreated, gin.H{"message": "Field definition created successfully", "field_definition": def})
}

// GetFieldDefinition returns one FieldDefinition owned by the authenticated user.
func GetFieldDefinition(c *gin.Context) {
	id := c.Param("id")
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	var def models.FieldDefinition
	if err := db.Where("id = ? AND user_id = ?", id, userID).First(&def).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Field definition").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve field definition").WithError(err))
		}
		return
	}

	c.JSON(http.StatusOK, def)
}

// ListFieldDefinitions returns the authenticated user's FieldDefinitions,
// paginated, ordered by the user's custom display order (position, then id).
// The ?cursor= resume token carries that (position, id) pair (issue #1210);
// ?order= defaults to asc because a display order reads front-to-back, unlike
// the newest-first default of the time-cursored endpoints.
func ListFieldDefinitions(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	params, err := GetCursorParamsForPosition(c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	var defs []models.FieldDefinition
	var total int64

	// Active definitions only by default (ADR 0046 decision 6); the owner's
	// Settings/restore view opts in to retired rows. GetFieldDefinition still
	// returns one by id.
	includeRetired := false
	if raw := c.Query("include_retired"); raw != "" {
		parsed, parseErr := strconv.ParseBool(raw)
		if parseErr != nil {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("include_retired", "must be a boolean").
				WithReason(apperrors.ReasonValidationInvalid, map[string]any{"field": "include_retired"}))
			return
		}
		includeRetired = parsed
	}

	baseQuery := models.ActiveFieldDefinitionsForUser(db.Model(&models.FieldDefinition{}), userID)
	if includeRetired {
		baseQuery = db.Model(&models.FieldDefinition{}).Where("user_id = ?", userID)
	}
	if err := baseQuery.Session(&gorm.Session{}).Count(&total).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to count field definitions").WithError(err))
		return
	}

	desc := params.Order == "desc"
	if params.PositionCursor != nil {
		pred, p, idv := positionCursorPredicate("field_definitions", params.PositionCursor, params.PositionCursor.ID, desc)
		baseQuery = baseQuery.Where(pred, p, idv)
	}

	if err := positionCursorOrderBy(baseQuery, "field_definitions", desc).
		Limit(params.Limit + 1).
		Find(&defs).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve field definitions").WithError(err))
		return
	}
	nextCursor := ""
	if len(defs) > params.Limit {
		defs = defs[:params.Limit]
		nextCursor = EncodePositionCursor(defs[len(defs)-1].Position, defs[len(defs)-1].ID)
	}

	c.JSON(http.StatusOK, gin.H{
		"field_definitions": defs,
		"total":             total,
		"next_cursor":       nextCursor,
		"limit":             params.Limit,
		"sync":              buildSyncMeta(SyncModeFullResync),
	})
}

// UpdateFieldDefinition replaces a FieldDefinition's editable fields through
// the lifecycle service. Key and target stay immutable; type/multi and
// constraint changes are guarded against existing values (ADR 0046
// decision 2).
func UpdateFieldDefinition(c *gin.Context) {
	id := c.Param("id")
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	input, err := middleware.GetValidated[models.FieldDefinitionInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	def, appErr := services.NewCustomFieldService(db).Update(c.Request.Context(), userID, id, *input)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	c.JSON(http.StatusOK, def)
}

// DeleteFieldDefinition retires a FieldDefinition (ADR 0046 decision 3). This
// is a deliberate semantic change from the old hard delete: the definition and
// every FieldValue stay, and the row can be restored or purged explicitly.
func DeleteFieldDefinition(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	def, appErr := services.NewCustomFieldService(db).Retire(c.Request.Context(), userID, c.Param("id"))
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	c.JSON(http.StatusOK, gin.H{"message": "Field definition retired", "field_definition": def})
}

// RestoreFieldDefinition clears a retired definition's retired_at and appends
// it to the end of the active display order (POST /field-definitions/:id/restore).
func RestoreFieldDefinition(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	def, appErr := services.NewCustomFieldService(db).Restore(c.Request.Context(), userID, c.Param("id"))
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	c.JSON(http.StatusOK, gin.H{"message": "Field definition restored", "field_definition": def})
}

// PurgeFieldDefinition permanently deletes a retired definition and its
// values. The caller must echo the machine key in ?confirm= (ADR 0046
// decision 3); the response reports the purged value count.
func PurgeFieldDefinition(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	valueCount, appErr := services.NewCustomFieldService(db).
		Purge(c.Request.Context(), userID, c.Param("id"), c.Query("confirm"))
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	c.JSON(http.StatusOK, gin.H{"message": "Field definition purged", "values_deleted": valueCount})
}

// ReorderFieldDefinitions persists a new display order for the user's active
// FieldDefinitions (issue #1210, ADR 0046 decision 6). The payload must
// contain every active definition exactly once; retired rows are outside the
// set. The service owns validation and the transaction.
func ReorderFieldDefinitions(c *gin.Context) {
	input, err := middleware.GetValidated[models.FieldDefinitionReorderInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	defs, appErr := services.NewCustomFieldService(db).Reorder(c.Request.Context(), userID, input.Order)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	c.JSON(http.StatusOK, gin.H{"field_definitions": defs})
}

// ListContactFieldValues returns the contact's FieldValues. By default it
// returns values of active definitions only; ?include_retired=true is the
// owner's Settings/restore view (ADR 0046 decision 6).
func ListContactFieldValues(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	contact, ok := resolveOwnedContactByID(c, db, userID, c.Param("id"))
	if !ok {
		return
	}

	includeRetired, appErr := includeRetiredParam(c)
	if appErr != nil {
		apperrors.AbortWithError(c, appErr)
		return
	}

	q := db.Where("entity_id = ? AND user_id = ?", contact.VCardUID, userID)
	if !includeRetired {
		q = q.Where("field_definition_id IN (?)",
			models.ActiveFieldDefinitionsForUser(db.Model(&models.FieldDefinition{}), userID).Select("id"))
	}
	var values []models.FieldValue
	if err := q.Find(&values).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve field values").WithError(err))
		return
	}

	c.JSON(http.StatusOK, gin.H{"field_values": values})
}

// ReplaceContactFieldValues is the write side of the nested field-values
// surface: full-replace of the contact's FieldValues for the authenticated
// user's definitions. The request body carries the complete desired set; any
// existing value on this contact for a definition NOT in the payload is
// deleted, matching the "CardDAV/REST writes are full-overwrite by design"
// convention this codebase already pins for contact writes (and the merge
// service's FieldValue handling, contact_merge_service.go). Runs in a
// transaction so the delete/upsert set commits atomically.
//
// Every value is validated against its definition via
// services.ValidateFieldValue before any write: a type mismatch (e.g. a
// number value for a string field, an element outside an enum's allowed
// values) is a 400 with the definition's key and the specific failure, never
// a 500. A FieldDefinitionID that is not one of the user's own definitions is
// rejected as invalid input (never silently accepted -- ownership scoping,
// the same rule every handler in this codebase follows).
func ReplaceContactFieldValues(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}

	contact, ok := resolveOwnedContactByID(c, db, userID, c.Param("id"))
	if !ok {
		return
	}

	input, err := middleware.GetValidated[models.ContactFieldValuesInput](c)
	if err != nil {
		apperrors.AbortWithError(c, err)
		return
	}

	// Load the user's definitions once, keyed by ID, so ownership checking
	// and value validation share a single lookup instead of N+1 queries.
	var defs []models.FieldDefinition
	if err := db.Where("user_id = ?", userID).Find(&defs).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve field definitions").WithError(err))
		return
	}
	defByID := make(map[string]models.FieldDefinition, len(defs))
	for _, d := range defs {
		defByID[d.ID] = d
	}

	incoming := make([]models.FieldValueInput, len(input.FieldValues))
	for i, fv := range input.FieldValues {
		def, ok := defByID[fv.FieldDefinitionID]
		if !ok {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("field_definition_id", "unknown or not-owned field definition").WithReason(apperrors.ReasonContactFieldDefinitionUnknown, nil))
			return
		}
		if def.Target != models.FieldDefinitionTargetContact {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("field_definition_id", "field definition does not target contacts").WithReason(apperrors.ReasonContactFieldDefinitionTargetMismatch, nil))
			return
		}
		if err := services.ValidateFieldValue(def, fv.Value); err != nil {
			apperrors.AbortWithError(c, apperrors.ErrInvalidInput("value", err.Error()).WithReason(apperrors.ReasonContactFieldValueInvalid, map[string]any{"reason": err.Error()}))
			return
		}
		incoming[i] = fv
	}

	txErr := db.Transaction(func(tx *gorm.DB) error {
		// Remove values whose definition is no longer in the payload. When
		// the payload is empty, every existing value is out-of-set, so
		// delete all values for the contact — the explicit WHERE catches
		// this case rather than relying on NOT IN () semantics, which GORM
		// does not support (it replaces empty slices with NULL).
		if len(incoming) == 0 {
			if err := tx.Where(
				"entity_id = ? AND user_id = ?",
				contact.VCardUID, userID,
			).Delete(&models.FieldValue{}).Error; err != nil {
				return err
			}
		} else {
			if err := tx.Where(
				"entity_id = ? AND user_id = ? AND field_definition_id NOT IN ?",
				contact.VCardUID, userID,
				incomingDefIDs(incoming),
			).Delete(&models.FieldValue{}).Error; err != nil {
				return err
			}
		}

		for _, fv := range incoming {
			var existing models.FieldValue
			err := tx.Where(
				"field_definition_id = ? AND entity_id = ?",
				fv.FieldDefinitionID, contact.VCardUID,
			).First(&existing).Error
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
					EntityID:          contact.VCardUID,
					Value:             fv.Value,
				}).Error; err != nil {
					return err
				}
			default:
				return err
			}
		}
		return nil
	})
	if txErr != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to save field values").WithError(txErr))
		return
	}

	var values []models.FieldValue
	if err := db.Where("entity_id = ? AND user_id = ?", contact.VCardUID, userID).Find(&values).Error; err != nil {
		apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve field values").WithError(err))
		return
	}
	c.JSON(http.StatusOK, gin.H{"message": "Field values saved successfully", "field_values": values})
}

// incomingDefIDs returns the definition IDs in a payload set; used by
// ReplaceContactFieldValues' delete-absent clause. Returns a non-nil empty
// slice so the NOT IN (...) query still parses when the payload is empty.
func incomingDefIDs(incoming []models.FieldValueInput) []string {
	ids := make([]string, len(incoming))
	for i, fv := range incoming {
		ids[i] = fv.FieldDefinitionID
	}
	return ids
}

// resolveOwnedContactByID loads the Contact with the given numeric ID owned
// by userID, aborting with 404/500 as appropriate. Returns false when it
// aborted. This is the same contact-resolution idiom CreateNote uses
// (note_controller.go) for /contacts/:id/<subresource> routes.
func resolveOwnedContactByID(c *gin.Context, db *gorm.DB, userID uint, id string) (*models.Contact, bool) {
	// A non-integer/out-of-range id (Schemathesis fuzzes "null,null", huge
	// ints, strings) makes GORM's First(&contact, id) return a non-NotFound
	// driver error, which the else-branch below turns into a 500 instead of
	// the correct 400 (issue #524). Validate first so every caller of this
	// shared resolver — detail, timeline, field-values GET/PUT — gets the fix.
	if _, err := strconv.ParseUint(id, 10, 64); err != nil {
		apperrors.AbortWithError(c, apperrors.ErrInvalidInput("id", "must be a positive integer").WithReason(apperrors.ReasonIntegrationIdInvalid, nil).WithDetails("id", id))
		return nil, false
	}
	var contact models.Contact
	if err := db.Where("user_id = ?", userID).First(&contact, id).Error; err != nil {
		if errors.Is(err, gorm.ErrRecordNotFound) {
			apperrors.AbortWithError(c, apperrors.ErrNotFound("Contact").WithDetails("id", id))
		} else {
			apperrors.AbortWithError(c, apperrors.ErrDatabase("Failed to retrieve contact").WithError(err))
		}
		return nil, false
	}
	return &contact, true
}

func includeRetiredParam(c *gin.Context) (bool, *apperrors.AppError) {
	raw := c.Query("include_retired")
	if raw == "" {
		return false, nil
	}
	parsed, err := strconv.ParseBool(raw)
	if err != nil {
		return false, apperrors.ErrInvalidInput("include_retired", "must be a boolean").
			WithReason(apperrors.ReasonValidationInvalid, map[string]any{"field": "include_retired"})
	}
	return parsed, nil
}

// orDefault returns def when s is empty, else s -- the defaults-on-omitted
// DTO fields use it.
func orDefault(s, def string) string {
	if s == "" {
		return def
	}
	return s
}
