package models

import (
	"encoding/json"
	"time"

	"github.com/google/uuid"
	"gorm.io/gorm"
)

// Target values stored on FieldDefinition.Target -- which entity kind a
// custom field attaches to. docs/adrs/0001-neutral-hub-and-spoke-contact-model.md: "contact
// initially; model allows relationship/household/... later." A closed,
// single-value enum today, widened when a second target actually ships.
const (
	FieldDefinitionTargetContact      = "contact"
	FieldDefinitionTargetOrganisation = EntityKindOrganisation
	FieldDefinitionTargetPlace        = EntityKindPlace
	FieldDefinitionTargetPet          = EntityKindPet
)

// FieldDefinitionTargetIsEntity reports whether target names a reusable-entity
// kind (ADR 0043 decision 5) rather than the contact.
func FieldDefinitionTargetIsEntity(target string) bool {
	return target == FieldDefinitionTargetOrganisation || target == FieldDefinitionTargetPlace || target == FieldDefinitionTargetPet
}

// Type values stored on FieldDefinition.Type -- a closed set. Note
// there is no separate "list<T>" token: describes list-of-T as "a
// multi-valued variant of any scalar type above ({multi:true})", so
// multi-valuedness is FieldConstraints.Multi on any of these nine, not a
// tenth Type value.
const (
	FieldTypeString   = "string"
	FieldTypeText     = "text"
	FieldTypeNumber   = "number"
	FieldTypeBoolean  = "boolean"
	FieldTypeDate     = "date"
	FieldTypeDateTime = "datetime"
	FieldTypeURI      = "uri"
	FieldTypeEmail    = "email"
	FieldTypePhone    = "phone"
	FieldTypeEnum     = "enum"
)

// FieldConstraints holds the type-dependent validation rules for a
// FieldDefinition ("constraints" row: "JSON, type-dependent").
// A concrete typed struct rather than a free-form map -- unlike
// RelationshipEdge.Metadata (a genuine passthrough value bag), every field
// here is actually read and enforced by services.ValidateFieldValue, so a
// real Go type per constraint is more self-documenting and less error-prone
// than interface{} type-assertions at validation time.
type FieldConstraints struct {
	Min       *float64 `json:"min,omitempty"`
	Max       *float64 `json:"max,omitempty"`
	MaxLength *int     `json:"maxLength,omitempty"`
	Pattern   string   `json:"pattern,omitempty"`
	// Values is the allowed-value list for FieldTypeEnum.
	Values []string `json:"values,omitempty"`
	// Multi marks this field as list-of-<Type> rather than a single scalar
	// (list<T>) -- FieldValue.Value is then a JSON array, each
	// element validated against the same scalar rule.
	Multi bool `json:"multi,omitempty"`
}

// FieldDefinition is the schema half  custom-fields system
// (docs/adrs/0001-neutral-hub-and-spoke-contact-model.md) -- a user-defined, typed,
// optionally validated and standards-projected property, generalizing the
// retired untyped v1. Distinct from native
// contactmodel.Card fields: this is the user's escape hatch for concepts the
// standards don't define, not a reimplementation of ones they do .
//
// UUID-string-primary-key entity, following Household's exact template
// (household.go): ID generated in BeforeCreate, no soft-delete.
type FieldDefinition struct {
	ID        string    `gorm:"primarykey" json:"id"`
	CreatedAt time.Time `json:"created_at"`
	UpdatedAt time.Time `json:"updated_at"`

	UserID uint   `gorm:"not null;index;uniqueIndex:idx_field_definitions_user_key,priority:1" json:"-"`
	Label  string `gorm:"not null" json:"label" validate:"required,max=200"`

	// Key is the stable machine name (the map key / API field name) -- unique
	// per user (see UserID's matching uniqueIndex tag above), since two
	// definitions with the same key would be ambiguous to reference.
	Key string `gorm:"not null;uniqueIndex:idx_field_definitions_user_key,priority:3" json:"key" validate:"required,max=100"`

	Target string `gorm:"not null;uniqueIndex:idx_field_definitions_user_key,priority:2" json:"target" validate:"required,oneof=contact organisation place pet"`
	Type   string `gorm:"not null" json:"type" validate:"required,oneof=string text number boolean date datetime uri email phone enum"`

	Constraints FieldConstraints `gorm:"type:text;serializer:json" json:"constraints,omitempty"`

	// Projection is "internal-only" (default) or "vcard:X-<NAME>" -- see
	// middleware.validateFieldDefinitionProjection and
	// models.projectCustomFields (contact_record.go).
	Projection string `gorm:"not null;default:internal-only" json:"projection" validate:"required,fielddefprojection"`

	// Sensitivity reuses RelationshipEdge's three-value set directly rather
	// than a duplicate local const block — this is framed as
	// "the cross-cutting sensitivity rule ", not an entity-specific
	// classifier like Type/Target above.
	Sensitivity string `gorm:"not null;default:normal;index" json:"sensitivity" validate:"required,oneof=normal private secret"`

	// Position orders the list for display/reorder (issue #1210; Settings
	// up/down controls, the same no-drag-library approach LinkFieldType.Position
	// takes). It is per-user display state: CreateFieldDefinition appends at
	// end-of-list and ReorderFieldDefinitions renumbers 0..N-1.
	Position int `gorm:"not null;default:0" json:"position"`

	// RetiredAt is the lifecycle marker from ADR 0046 decision 1: nil means
	// active, a timestamp means retired. It is deliberately a nullable column
	// rather than gorm.DeletedAt -- a retired definition keeps its key and its
	// FieldValue rows and can be restored by clearing this field. Normal list,
	// projection, export and search queries use the active helpers below.
	RetiredAt *time.Time `gorm:"column:retired_at" json:"retired_at,omitempty"`

	// Group is an optional, display-only label clients bucket definitions by
	// (issue #1730), e.g. "Travel profile". Empty string means ungrouped. It is
	// just a shared string -- no group entity, no rename cascade -- and is never
	// projected to vCard/sync/exports. The column is group_label (GROUP is an
	// SQL keyword); the JSON name stays `group` and is deliberately not
	// omitempty so clients always see it.
	Group string `gorm:"column:group_label;not null" json:"group" validate:"max=100"`

	// priorSensitivity is the stored sensitivity captured by BeforeSave for the
	// share-grant re-confirmation check in AfterSave (issue #2578). It lives on
	// the struct because GORM hands each hook a fresh session.
	priorSensitivity string
}

// BeforeCreate generates a UUID for new FieldDefinitions, mirroring
// Household's own BeforeCreate.
func (fd *FieldDefinition) BeforeCreate(tx *gorm.DB) error {
	if fd.ID == "" {
		fd.ID = uuid.New().String()
	}
	return nil
}

// IsRetired reports whether the definition is outside the active set. A nil
// retired_at is active, including rows migrated from before ADR 0046.
func (fd *FieldDefinition) IsRetired() bool {
	return fd.RetiredAt != nil
}

// ActiveFieldDefinitions scopes a FieldDefinition query to active rows. ADR
// 0046 decision 5 puts the shared "which definitions are active" query on the
// custom-field service; this is the predicate it is built from. Projections,
// exports, search, reorder and value writers must use the service helper, not
// spell "retired_at IS NULL" themselves.
func ActiveFieldDefinitions(db *gorm.DB) *gorm.DB {
	return db.Where("retired_at IS NULL")
}

// RetiredFieldDefinitions scopes a query to retired rows (the Settings retired
// section and purge paths).
func RetiredFieldDefinitions(db *gorm.DB) *gorm.DB {
	return db.Where("retired_at IS NOT NULL")
}

// ActiveFieldDefinitionsForUser is the user-scoped form of the active helper.
func ActiveFieldDefinitionsForUser(db *gorm.DB, userID uint) *gorm.DB {
	return ActiveFieldDefinitions(db.Where("user_id = ?", userID))
}

// RetiredFieldDefinitionsForUser is the user-scoped form of the retired helper.
func RetiredFieldDefinitionsForUser(db *gorm.DB, userID uint) *gorm.DB {
	return RetiredFieldDefinitions(db.Where("user_id = ?", userID))
}

// FieldValue is the data half  -- one typed value of a FieldDefinition
// for one entity. Value is stored as json.RawMessage (matching
// RelationshipEdge.Metadata/contactmodel.JCardProp.Value's existing
// precedent for a JSON column holding a variably-typed value) so
// number/bool/array/string values round-trip in their real JSON shape
// rather than being stringified or re-decoded through interface{} (which
// would turn every number into float64).
//
// uint primary key, no soft-delete -- mirrors HouseholdMember/CircleMember/
// ContactTag's precedent for join-shaped rows.
type FieldValue struct {
	ID        uint      `gorm:"primarykey" json:"id"`
	CreatedAt time.Time `json:"created_at"`
	UpdatedAt time.Time `json:"updated_at"`

	FieldDefinitionID string `gorm:"not null;index;uniqueIndex:idx_field_value_definition_entity,priority:1" json:"field_definition_id"`
	UserID            uint   `gorm:"not null;index" json:"-"`

	// EntityID is a Contact.VCardUID -- the graph invariant every join
	// entity has followed since (never a bare Contact.ID).
	EntityID string `gorm:"column:entity_id;not null;index;uniqueIndex:idx_field_value_definition_entity,priority:2" json:"entity_id" validate:"required,uuid4"`

	// Value is plaintext JSON for normal/private definitions and at-rest
	// ciphertext (encv1:...) for secret definitions; FieldValue.BeforeSave seals
	// it and the passthrough serializer decrypts on read (issue #3728).
	Value json.RawMessage `gorm:"type:text;serializer:encryptedjsonpassthrough" json:"value"`
}
