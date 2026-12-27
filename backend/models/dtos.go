package models

import (
	"encoding/json"

	"mycorrhizal/contactmodel"
	"time"
)

// ActivityInput represents the DTO for creating/updating activities
type ActivityInput struct {
	Title       string `json:"title" validate:"required,min=1,max=200"`
	Description string `json:"description" validate:"max=2000"`
	Location    string `json:"location" validate:"max=300"`
	// KeepDescription/KeepLocation are MCP-only (issue #3408): when set, an
	// update keeps the stored value instead of assigning the zero string. They
	// are never part of the REST wire or the API baseline.
	KeepDescription bool      `json:"-"`
	KeepLocation    bool      `json:"-"`
	Date            time.Time `json:"date" validate:"required"`
	// EndDate is the optional end of a multi-day activity (issue #2006), same
	// calendar-day shape as Date. On PUT an absent key keeps the stored end
	// date; an explicit null or "" clears it.
	EndDate    OptionalDate `json:"end_date,omitzero"`
	ContactIDs []uint       `json:"contact_ids"` // Accept an array of contact IDs for many-to-many association
	// Type/ExternalRef are Interaction fields (activity.go) -- open/
	// conventional, no oneof validation, matching Activity.Type's own doc
	// comment on why it's deliberately unvalidated.
	// Type is a pointer for the same reason as ExternalRef: on PUT an absent/null
	// key keeps the stored type, "" clears it.
	Type *string `json:"type,omitempty"`
	// ExternalRef is a pointer so an absent key is distinguishable from an
	// explicit "": on PUT, absent/null keeps the stored value (a web edit never
	// sends it and must not wipe a geopulse:stay:<id> dedupe key), "" clears it.
	ExternalRef *string `json:"external_ref,omitempty"`
}

// OptionalDate is a nullable, presence-aware JSON date: Set is true when the
// key was present at all, Value is nil for an explicit null or "" (clear) and
// the parsed RFC 3339 instant otherwise. It exists because a plain *time.Time
// cannot tell an absent key (keep the stored value) from null (clear it).
type OptionalDate struct {
	Set   bool
	Value *time.Time
}

// IsZero is the encoding/json omitzero hook: an unset OptionalDate is omitted.
func (o OptionalDate) IsZero() bool { return !o.Set }

// UnmarshalJSON accepts null, "" (both clear) or an RFC 3339 string.
func (o *OptionalDate) UnmarshalJSON(b []byte) error {
	o.Set = true
	o.Value = nil
	if string(b) == "null" {
		return nil
	}
	var s string
	if err := json.Unmarshal(b, &s); err != nil {
		return err
	}
	if s == "" {
		return nil
	}
	t, err := time.Parse(time.RFC3339, s)
	if err != nil {
		return err
	}
	o.Value = &t
	return nil
}

// MarshalJSON renders null for a set-but-empty value.
func (o OptionalDate) MarshalJSON() ([]byte, error) {
	if o.Value == nil {
		return []byte("null"), nil
	}
	return json.Marshal(*o.Value)
}

// CircleInput is the DTO for creating/updating a Circle (circle.go). Only
// Name is editable here -- membership lifecycle lives in its own
// AddCircleMember/RemoveCircleMember endpoints, not folded into update.
//
// Description and Color are pointers: on PUT an absent/null key keeps the
// stored value (an older client that only renames must not wipe them), ""
// clears. Color must be a models.CircleColors token; the handler checks
// membership (a validator oneof tag would reject the clearing "").
type CircleInput struct {
	Name        string  `json:"name" validate:"required,min=1,max=200"`
	Description *string `json:"description,omitempty" validate:"omitempty,max=500"`
	Color       *string `json:"color,omitempty" validate:"omitempty,max=16"`
}

// CircleMemberInput is the DTO for POST /circles/:id/members.
type CircleMemberInput struct {
	MemberVCardUID string `json:"member_vcard_uid" validate:"required,uuid4"`
}

// HouseholdInput is the DTO for creating/updating a Household (household.go).
// Membership lifecycle lives in its own AddHouseholdMember/
// RemoveHouseholdMember endpoints, not folded into update — the same split as
// CircleInput. Type is a closed switch (drives the suggestion engine), so it
// carries the same `oneof` validation as the Household model field itself.
type HouseholdInput struct {
	Name    string                `json:"name" validate:"required,min=1,max=200"`
	Type    string                `json:"type" validate:"required,oneof=family_unit roommates other"`
	Address *contactmodel.Address `json:"address,omitempty"`
	// AddressSet records whether the request body carried an "address" key at
	// all. PUT uses it to tell "absent: leave the stored address alone" from
	// an explicit "address": null ("clear it"). Never serialized.
	AddressSet bool `json:"-"`
}

// UnmarshalJSON decodes the input and records "address" key presence (#3163).
func (h *HouseholdInput) UnmarshalJSON(data []byte) error {
	type plain HouseholdInput
	var keys map[string]json.RawMessage
	if err := json.Unmarshal(data, &keys); err != nil {
		return err
	}
	if err := json.Unmarshal(data, (*plain)(h)); err != nil {
		return err
	}
	_, h.AddressSet = keys["address"]
	return nil
}

// HouseholdMemberInput is the DTO for POST /households/:id/members. Role is
// conventional, not validated (HouseholdRole* constants) — deliberately open,
// mirroring HouseholdMember.Role's own doc comment.
type HouseholdMemberInput struct {
	MemberVCardUID string `json:"member_vcard_uid" validate:"required,uuid4"`
	Role           string `json:"role,omitempty"`
	Since          string `json:"since,omitempty"`
	Until          string `json:"until,omitempty"`
}

// AcceptHouseholdSuggestionInput is the DTO for POST /households/suggestions/
// accept (T40 — T40). The suggested group is identified by its member VCardUIDs; the
// server recomputes the shared address and the dismissal hashes from the
// members' real contacts data, so a client can neither fabricate a group nor
// dismiss/accept an arbitrary hash. Name/Type are optional with server-side
// defaults.
type AcceptHouseholdSuggestionInput struct {
	MemberVCardUIDs []string `json:"member_vcard_uids" validate:"required,min=2,dive,required,uuid4"`
	Name            string   `json:"name,omitempty" validate:"omitempty,max=200"`
	Type            string   `json:"type,omitempty" validate:"omitempty,oneof=family_unit roommates other"`
}

// DismissHouseholdSuggestionInput is the DTO for POST /households/suggestions/
// dismiss (T40).
type DismissHouseholdSuggestionInput struct {
	MemberVCardUIDs []string `json:"member_vcard_uids" validate:"required,min=2,dive,required,uuid4"`
}

// ApplyHouseholdAddressInput is the DTO for POST
// /households/{id}/apply-address (ADR 0051 §3). mode defaults to fill_empty;
// an empty member_vcard_uids list means every member; dry_run previews without
// writing; acknowledge_sensitive opts into applying over an above-normal
// matching address. MemberRevisions maps a member's vCard UID to the revision
// the preview returned for it; a confirming call without an entry for a member
// treats that member as stale and writes nothing (ignored when DryRun).
type ApplyHouseholdAddressInput struct {
	Mode                 string            `json:"mode,omitempty" validate:"omitempty,oneof=fill_empty replace_home"`
	MemberVCardUIDs      []string          `json:"member_vcard_uids" validate:"omitempty,dive,required,uuid4"`
	DryRun               bool              `json:"dry_run"`
	AcknowledgeSensitive bool              `json:"acknowledge_sensitive"`
	MemberRevisions      map[string]string `json:"member_revisions,omitempty"`
}

// HouseholdApplyOutcome* are the per-member outcomes of apply-address
// (ADR 0051 §2.4/§3).
const (
	HouseholdApplyOutcomeAdded             = "added"
	HouseholdApplyOutcomeReplaced          = "replaced"
	HouseholdApplyOutcomeUnchanged         = "unchanged"
	HouseholdApplyOutcomeSkippedHasHome    = "skipped_has_home"
	HouseholdApplyOutcomeSkippedStale      = "skipped_stale"
	HouseholdApplyOutcomeSkippedNotCurrent = "skipped_not_current"
	HouseholdApplyOutcomeSkippedPet        = "skipped_pet"
	HouseholdApplyOutcomeFailed            = "failed"
)

// ApplyHouseholdAddressSensitiveSource reports whether any household member's
// address matching the household's normalized key is above normal sensitivity.
type ApplyHouseholdAddressSensitiveSource struct {
	Triggered       bool     `json:"triggered"`
	MemberVCardUIDs []string `json:"member_vcard_uids"`
}

// ApplyHouseholdAddressMember is one member's outcome in the apply-address
// response. revision is the contact's ETag (current for unchanged/skipped/
// preview, post-write for added/replaced).
type ApplyHouseholdAddressMember struct {
	MemberVCardUID  string                `json:"member_vcard_uid"`
	Outcome         string                `json:"outcome"`
	Revision        string                `json:"revision"`
	PreviousAddress *contactmodel.Address `json:"previous_address,omitempty"`
	ReasonCode      string                `json:"reason_code,omitempty"`
}

// ApplyHouseholdAddressResponse is the 200 body of POST
// /households/{id}/apply-address.
type ApplyHouseholdAddressResponse struct {
	DryRun          bool                                 `json:"dry_run"`
	Mode            string                               `json:"mode"`
	SensitiveSource ApplyHouseholdAddressSensitiveSource `json:"sensitive_source"`
	Members         []ApplyHouseholdAddressMember        `json:"members"`
}

// ApplyContactAddressSuggestionInput is the DTO for POST
// /contacts/address-suggestions/apply: it names a single address suggestion by
// its identity (the recipient contact, the source that implies the shared
// address, and the normalized address key). The server re-derives the address
// from the current graph rather than trusting the client to supply it.
type ApplyContactAddressSuggestionInput struct {
	ContactVCardUID string `json:"contact_vcard_uid" validate:"required,uuid4"`
	SourceKind      string `json:"source_kind" validate:"required,oneof=relationship household"`
	SourceID        string `json:"source_id" validate:"required"`
	AddressKey      string `json:"address_key" validate:"required"`
}

// GeocodeDraftInput is the DTO for POST /contacts/:id/addresses/geocode, the
// stateless draft lookup (ADR 0031 amendment, issue #1286 follow-up). It
// carries exactly the postal fields the geocoder reads plus the address's
// sensitivity, so the editor can resolve coordinates for an address that is
// not saved yet (or whose text has unsaved edits) without persisting anything:
// the result is returned to the client and lands on the address when the
// contact is next saved. Coordinate/ID are intentionally absent — this body
// never writes an address.
type GeocodeDraftInput struct {
	Street      string `json:"street" validate:"max=500"`
	City        string `json:"city" validate:"max=200"`
	Region      string `json:"region" validate:"max=200"`
	Postal      string `json:"postal" validate:"max=30"`
	Country     string `json:"country" validate:"max=100"`
	Sensitivity string `json:"sensitivity" validate:"omitempty,oneof=normal private secret"`
}

// ToContactAddress projects the input onto the flat address shape the geocoder
// and the sensitivity gate read. Only the postal fields are populated; no ID or
// coordinate is set.
func (in *GeocodeDraftInput) ToContactAddress() ContactAddress {
	return ContactAddress{
		Street:      in.Street,
		City:        in.City,
		Region:      in.Region,
		Postal:      in.Postal,
		Country:     in.Country,
		Sensitivity: in.Sensitivity,
	}
}

// TagInput is the DTO for creating/updating a Tag (tag.go). Only Name is
// editable here -- tagging lifecycle lives in its own AddContactTag/
// RemoveContactTag endpoints, not folded into update.
type TagInput struct {
	Name string `json:"name" validate:"required,min=1,max=200"`
}

// ContactTagInput is the DTO for POST /tags/:id/contacts.
type ContactTagInput struct {
	ContactVCardUID string `json:"contact_vcard_uid" validate:"required,uuid4"`
}

// LifeEventInput is the DTO for creating/updating a LifeEvent (life_event.go).
// Category (T36) is independently submitted, not derived server-side from
// Type — the frontend's cascading category->type picker already knows both,
// and a custom (free-text) Type has no registry entry to derive from.
type LifeEventInput struct {
	EntityID         string                    `json:"entity_id" validate:"required,uuid4"`
	Type             string                    `json:"type,omitempty"`
	Category         string                    `json:"category,omitempty" validate:"omitempty,life_event_category"`
	Date             *contactmodel.PartialDate `json:"date,omitempty"`
	EndDate          *contactmodel.PartialDate `json:"end_date,omitempty"`
	Description      string                    `json:"description,omitempty" validate:"max=2000"`
	Source           string                    `json:"source,omitempty" validate:"omitempty,oneof=user imported ai-suggested"`
	RelatedEntityIDs []string                  `json:"related_entity_ids,omitempty"`
	Remind           bool                      `json:"remind,omitempty"`
}

// ConversationAgendaInput is the DTO for creating/updating a ConversationAgenda
// (conversation_agenda.go). Only content fields; the resolved state
// (discussed_at / activity_id) is mutated by PATCH /:id/discuss, never by
// create/update — updating an item's content must not silently re-open or
// re-close it.
type ConversationAgendaInput struct {
	EntityID     string `json:"entity_id" validate:"required,uuid4"`
	Content      string `json:"content" validate:"required,min=1,max=2000"`
	ReferenceURL string `json:"reference_url,omitempty" validate:"omitempty,httpurl,max=2000"`
}

// ConversationAgendaDiscussInput is the DTO for PATCH /conversation-agenda/:id/
// discuss. ActivityID is optional: when present, the interaction that covered
// the item is linked to it (feeding the timeline); when absent, the item is
// marked discussed without a link.
type ConversationAgendaDiscussInput struct {
	ActivityID *uint `json:"activity_id,omitempty"`
}

// GiftInput is the DTO for creating/updating a Gift. Status
// defaults to "idea" server-side when omitted — a gift idea is captured
// opportunistically without choosing a state. ValueCents/Currency must be set
// together (explicit-currency rule, enforced in the controller since this
// codebase has no cross-field validator). LifeEventID/ActivityID are optional
// soft references verified to belong to the user. URL/Notes (T35) are the
// optional product link and free-text context.
type GiftInput struct {
	EntityID    string     `json:"entity_id" validate:"required,uuid4"`
	Status      string     `json:"status,omitempty" validate:"omitempty,oneof=idea purchased given received"`
	Occasion    string     `json:"occasion,omitempty" validate:"max=200"`
	Description string     `json:"description" validate:"required,min=1,max=2000"`
	URL         string     `json:"url,omitempty" validate:"omitempty,httpurl,max=2000"`
	Notes       string     `json:"notes,omitempty" validate:"omitempty,max=2000"`
	Date        *time.Time `json:"date,omitempty"`
	ValueCents  int64      `json:"value_cents,omitempty"`
	Currency    string     `json:"currency,omitempty" validate:"omitempty,len=3"`
	LifeEventID string     `json:"life_event_id,omitempty" validate:"omitempty,uuid4"`
	ActivityID  *uint      `json:"activity_id,omitempty"`
}

// CadencePolicyInput is the DTO for creating/updating a CadencePolicy
// (cadence_policy.go). QualifyingTypes is deliberately not
// `oneof`-validated: Activity.Type is an open classifier, so a policy may
// name types outside the current InteractionType* constants. An empty list
// means every default-qualifying type counts (CadencePolicy.Qualifies).
type CadencePolicyInput struct {
	EntityID           string   `json:"entity_id" validate:"required,uuid4"`
	TargetIntervalDays int      `json:"target_interval_days" validate:"required,gt=0,lte=3650"`
	QualifyingTypes    []string `json:"qualifying_types,omitempty" validate:"dive,max=100"`
}

// FieldDefinitionInput is the DTO for creating/updating a FieldDefinition
// (field_definition.go, docs/adrs/0001-neutral-hub-and-spoke-contact-model.md). Label is
// display; Key is the stable machine name and — unlike every other field —
// is immutable after creation (see UpdateFieldDefinition's doc comment in
// field_definition_controller.go). Target/Type/Projection/Sensitivity each
// default server-side when omitted (contact / the model's own default
// values), mirroring PreferenceInput's defaults-not-required convention.
// Constraints carries the type-dependent validation rules and is validated
// indirectly at FieldValue-write time by services.ValidateFieldValue, not
// here.
type FieldDefinitionInput struct {
	Label       string           `json:"label" validate:"required,max=200"`
	Key         string           `json:"key" validate:"required,max=100"`
	Target      string           `json:"target,omitempty" validate:"omitempty,oneof=contact organisation place pet"`
	Type        string           `json:"type" validate:"required,oneof=string text number boolean date datetime uri email phone enum"`
	Constraints FieldConstraints `json:"constraints,omitempty"`
	Projection  string           `json:"projection,omitempty" validate:"omitempty,fielddefprojection"`
	Sensitivity string           `json:"sensitivity,omitempty" validate:"omitempty,oneof=normal private secret"`
	// Group is the optional display-only group label (issue #1730). Trimmed by
	// the controller; "" (or whitespace-only) means ungrouped. A pointer so
	// update can tell "omitted -> keep the current group" (an older client that
	// does not know the field must not wipe groups on edit) from "" -> clear.
	Group *string `json:"group,omitempty" validate:"omitempty,max=100"`
}

// FieldValueInput is one element of ContactFieldValuesInput — a
// FieldValue to write for one FieldDefinition of one contact.
// Value is the raw JSON payload: a Multi field is a JSON array,
// a scalar is a bare JSON value (string/number/boolean). It is validated
// against the definition's Type+Constraints in the controller via
// services.ValidateFieldValue — a type mismatch is a 400, not a 500.
type FieldValueInput struct {
	FieldDefinitionID string          `json:"field_definition_id" validate:"required"`
	Value             json.RawMessage `json:"value" validate:"required"`
}

// ContactFieldValuesInput is the request body for PUT
// /contacts/:id/field-values — the full-replace value set for one contact
// (see ReplaceContactFieldValues' doc comment). An empty array clears every
// value on the contact.
type ContactFieldValuesInput struct {
	FieldValues []FieldValueInput `json:"field_values" validate:"dive"`
}

// FieldDefinitionReorderInput is the DTO for PUT /field-definitions/reorder
// (issue #1210) — the user's FieldDefinition IDs in the desired display
// order, mirroring LinkFieldTypeReorderInput. The set must be complete
// (every one of the user's definitions exactly once) and owned; the handler
// rejects anything else rather than silently reordering a subset, which
// would leave the un-listed rows colliding with the newly assigned positions.
type FieldDefinitionReorderInput struct {
	Order []string `json:"order" validate:"required,min=1,dive,uuid4"`
}

// FieldDefinitionMigrationInput is the request body for the preview/apply
// migration operation (ADR 0046 decision 2, #3348). NewDefinition describes
// the replacement schema (target is inherited from the old definition and may
// be omitted). Mapping keys are the old value's string representation (a
// string value unquoted, other scalars as their JSON text); values are the raw
// JSON value to write under the new definition. A whole-value mapping wins;
// otherwise a value is attempted unchanged ("identity") and then losslessly
// coerced for a multi/single change or a number/boolean -> string/text type
// change (#3407). Values that still do not validate under NewDefinition are
// reported as dropped, never silently written.
type FieldDefinitionMigrationInput struct {
	NewDefinition FieldDefinitionInput       `json:"new_definition" validate:"required"`
	Mapping       map[string]json.RawMessage `json:"mapping,omitempty"`
}

// FieldDefinitionMigrationPreview is the read-only result of PreviewMigration:
// counts, drop reasons, and bounded entity-id samples. It never carries stored
// values (which may be private/secret).
type FieldDefinitionMigrationPreview struct {
	OldDefinition           FieldDefinition      `json:"old_definition"`
	NewDefinition           FieldDefinitionInput `json:"new_definition"`
	TotalValues             int                  `json:"total_values"`
	Migrated                int                  `json:"migrated"`
	Dropped                 int                  `json:"dropped"`
	DropReasons             map[string]int       `json:"drop_reasons"`
	SampleMigratedEntityIDs []string             `json:"sample_migrated_entity_ids"`
	SampleDroppedEntityIDs  []string             `json:"sample_dropped_entity_ids"`
}

// FieldDefinitionMigrationResult is the result of an applied migration.
type FieldDefinitionMigrationResult struct {
	NewDefinition FieldDefinition `json:"new_definition"`
	Migrated      int             `json:"migrated"`
	Dropped       int             `json:"dropped"`
	DropReasons   map[string]int  `json:"drop_reasons"`
}

// PreferenceInput is the DTO for creating/updating a Preference
// (preference.go). Category is deliberately not `oneof`-validated —
// it is an open classifier (see Preference's doc comment). Sensitivity
// defaults to normal server-side when omitted (mirroring
// FieldValue/RelationshipEdge's own defaults), not validated as required.
type PreferenceInput struct {
	EntityID string `json:"entity_id" validate:"required,uuid4"`
	Category string `json:"category" validate:"required,max=100"`
	Key      string `json:"key,omitempty" validate:"omitempty,max=100"`
	Value    string `json:"value" validate:"required,max=1000"`
	// Level is the optional proficiency facet (issue #246). Empty means "no
	// level recorded" — it is a plain string on the wire rather than a
	// pointer, matching Source's own optional-enum shape, and the controller
	// maps "" to the model's NULL. This tag enforces the closed value set;
	// the separate rule that a level is only valid on hobby-shaped categories
	// is cross-field and lives in the controller (validatePreferenceLevel).
	Level         string     `json:"level,omitempty" validate:"omitempty,oneof=high medium low"`
	Notes         string     `json:"notes,omitempty" validate:"omitempty,max=2000"`
	Source        string     `json:"source,omitempty" validate:"omitempty,oneof=conversation_note user ai-suggested external"`
	Confidence    *float64   `json:"confidence,omitempty"`
	LastConfirmed *time.Time `json:"last_confirmed,omitempty"`
	Sensitivity   string     `json:"sensitivity,omitempty" validate:"omitempty,oneof=normal private secret"`
}

// CalendarSubscriptionInput is the DTO for creating/updating a calendar subscription.
// Credentials are optional (public/unprotected calendars). On update, an empty
// password keeps the stored one; set ClearPassword to remove it.
type CalendarSubscriptionInput struct {
	Name          string `json:"name" validate:"required,min=1,max=100"`
	URL           string `json:"url" validate:"required,url,max=2048"`
	Username      string `json:"username" validate:"omitempty,max=200"`
	Password      string `json:"password" validate:"omitempty,max=500"`
	ClearPassword bool   `json:"clear_password"`
	SyncEnabled   *bool  `json:"sync_enabled"`
	PastDays      *int   `json:"past_days" validate:"omitempty,min=0,max=3650"`
	FutureDays    *int   `json:"future_days" validate:"omitempty,min=0,max=3650"`
}

// CalendarSubscriptionResponse is the DTO returned for a calendar subscription (no password)
type CalendarSubscriptionResponse struct {
	ID             uint       `json:"id"`
	Name           string     `json:"name"`
	URL            string     `json:"url"`
	Username       string     `json:"username"`
	HasPassword    bool       `json:"has_password"`
	SyncEnabled    bool       `json:"sync_enabled"`
	PastDays       int        `json:"past_days"`
	FutureDays     int        `json:"future_days"`
	LastSyncedAt   *time.Time `json:"last_synced_at"`
	LastSyncStatus string     `json:"last_sync_status"`
	LastSyncError  string     `json:"last_sync_error"`
	CreatedAt      time.Time  `json:"created_at"`
	SyncHealthResponse
}

// ContactSubscriptionInput is the DTO for creating/updating a CardDAV
// contact subscription . Credentials are optional (some servers
// allow anonymous/public read). On update, an empty password keeps the
// stored one; set ClearPassword to remove it. Mirrors
// CalendarSubscriptionInput's shape, minus PastDays/FutureDays (no contacts
// analog).
type ContactSubscriptionInput struct {
	Name          string `json:"name" validate:"required,min=1,max=100"`
	URL           string `json:"url" validate:"required,url,max=2048"`
	Username      string `json:"username" validate:"omitempty,max=200"`
	Password      string `json:"password" validate:"omitempty,max=500"`
	ClearPassword bool   `json:"clear_password"`
	SyncEnabled   *bool  `json:"sync_enabled"`
}

// ContactSubscriptionResponse is the DTO returned for a contact subscription
// (no password, no sync token).
type ContactSubscriptionResponse struct {
	ID             uint       `json:"id"`
	Name           string     `json:"name"`
	URL            string     `json:"url"`
	Username       string     `json:"username"`
	HasPassword    bool       `json:"has_password"`
	SyncEnabled    bool       `json:"sync_enabled"`
	LastSyncedAt   *time.Time `json:"last_synced_at"`
	LastSyncStatus string     `json:"last_sync_status"`
	LastSyncError  string     `json:"last_sync_error"`
	CreatedAt      time.Time  `json:"created_at"`
	SyncHealthResponse
	// PendingConflicts is the count of unreviewed local edits this
	// subscription's syncs have overwritten (issue #395's ContactSyncConflict
	// rows, status = pending). Calendars have no analog.
	PendingConflicts int64 `json:"pending_conflicts"`
}

// NoteInput represents the DTO for creating/updating notes
//
// Content may be empty only for an image-only note (ADR 0040 decision 11): the
// controllers enforce "non-empty content, or at least one live image", so the
// tag carries only the upper bound. AwaitingImages is write-only and valid on
// create: it opens the one-hour window in which an empty note waits for its
// first upload.
type NoteInput struct {
	Content        string    `json:"content" validate:"max=5000"`
	Date           time.Time `json:"date" validate:"required"`
	ContactID      *uint     `json:"contact_id" validate:"omitempty,gt=0"`
	AwaitingImages bool      `json:"awaiting_images,omitempty"`
}

// represents the DTO for updating which extended contact fields are visible in the UI. A nil/absent list means "use the default set"
type EnabledContactFieldsInput struct {
	Fields []string `json:"fields" validate:"dive,max=50"`
}

// HideEmptyFieldsInput is the PATCH /users/hide-empty-fields body (issue
// #1997): the account-wide default for hide-empty display mode. The pointer
// makes an absent value a 400 instead of silently switching the mode off.
type HideEmptyFieldsInput struct {
	HideEmptyFields *bool `json:"hide_empty_fields" validate:"required"`
}

// FavoriteCountriesInput is the PATCH /users/favorite-countries body (issue
// #3206). The pointer makes an absent or null list a 400 instead of silently
// clearing the favourites; an explicit [] clears them.
type FavoriteCountriesInput struct {
	FavoriteCountries *[]string `json:"favorite_countries"`
}

// MaxFavoriteCountries caps the favourite-countries list.
const MaxFavoriteCountries = 20

// UserRegistrationInput represents the DTO for user registration
// This DTO intentionally excludes IsAdmin to prevent mass assignment attacks
type UserRegistrationInput struct {
	Username string `json:"username" validate:"required,min=1,max=50,no_at_sign"`
	Email    string `json:"email" validate:"required,email"`
	Password string `json:"password" validate:"required,min=8,strong_password"`
	Language string `json:"language" validate:"omitempty,oneof=en de it es fr nl"`
}

// PasswordResetRequestInput captures email for initiating password reset
type PasswordResetRequestInput struct {
	Email string `json:"email" validate:"required,email"`
}

// PasswordResetConfirmInput carries token and new password for reset flow
type PasswordResetConfirmInput struct {
	Token    string `json:"token" validate:"required,min=16"`
	Password string `json:"password" validate:"required,min=8,strong_password"`
}

// ChangePasswordInput is used by authenticated users to rotate credentials
type ChangePasswordInput struct {
	CurrentPassword string `json:"current_password" validate:"required"`
	NewPassword     string `json:"new_password" validate:"required,min=8,strong_password"`
}

// ThinContactInput creates a not-yet-existing "thin" Contact inline as one
// endpoint of a RelationshipEdge — the graph-model equivalent of the legacy
// Relationship{Name, Gender, Birthday, RelatedContactID: nil} case (the
// legacy model and its one-time migration tool are both gone;
// this comment is kept only as historical context for the field
// mapping's origin).
type ThinContactInput struct {
	Name     string `json:"name" validate:"required,min=1,max=100"`
	Gender   string `json:"gender" validate:"omitempty,max=100"`
	Birthday string `json:"birthday" validate:"omitempty,birthday"`
}

// RelationshipEdgeInput is the DTO for creating/updating a RelationshipEdge.
// Each endpoint is either an existing Contact (SourceID/TargetID, a
// Contact.VCardUID) or a not-yet-existing person described inline
// (SourceThin/TargetThin) — exactly one of the pair per endpoint, enforced
// in the controller (not via validate tags — this codebase has no existing
// precedent for required_without/excluded_with, and a controller-level
// check gives a much more precise per-field error).
//
// Directional/Source/Confidence/Status are deliberately absent: the server
// always derives Directional from Type (!IsSymmetricRelationType), and
// always sets Source/Confidence/Status itself — a client can never
// mass-assign a fabricated provenance or self-confirm a status. A
// user-created edge is always Source: user-confirmed, Confidence: 1.0,
// Status: confirmed. Status only ever changes via AcceptRelationshipEdge.
type RelationshipEdgeInput struct {
	SourceID   string            `json:"source_id,omitempty" validate:"omitempty,uuid4"`
	SourceThin *ThinContactInput `json:"source_thin,omitempty"`
	TargetID   string            `json:"target_id,omitempty" validate:"omitempty,uuid4"`
	TargetThin *ThinContactInput `json:"target_thin,omitempty"`

	Type        string                 `json:"type" validate:"required,relation_type"`
	Sensitivity string                 `json:"sensitivity,omitempty" validate:"omitempty,oneof=normal private secret"`
	Metadata    map[string]interface{} `json:"metadata,omitempty"`

	// StartDate/EndDate are the optional relationship period (issue #2001).
	// Full-replace like the rest of the DTO: omitting them on update clears
	// them. End must not precede start (validated in the controller).
	StartDate *contactmodel.PartialDate `json:"start_date,omitempty"`
	EndDate   *contactmodel.PartialDate `json:"end_date,omitempty"`
}

// ContactResponse represents the DTO returned from GET /contacts with photo thumbnail
type ContactResponse struct {
	Contact
	PhotoThumbnail string `json:"photo_thumbnail"`
}

// Birthday represents an upcoming birthday: a contact's, or (opt-in, issue
// #3839) a pet entity's. Contact items never carry the pet-only fields.
type Birthday struct {
	Type           string `json:"type"`                      // "contact", or "pet" for a derived pet item
	Name           string `json:"name"`                      // Unified display name
	Birthday       string `json:"birthday"`                  // Birthday in YYYY-MM-DD format
	PhotoThumbnail string `json:"photo_thumbnail,omitempty"` // Profile picture thumbnail (base64)
	ContactID      uint   `json:"contact_id"`                // Contact ID (0 for a pet item)
	// Pet-only, all omitted on a contact item (issue #3839). A pet birthday is
	// derived at read time from Entity core birth; nothing is stored.
	Kind     string `json:"kind,omitempty"`      // "pet"
	EntityID string `json:"entity_id,omitempty"` // the pet entity's id
	NextDate string `json:"next_date,omitempty"` // next occurrence, YYYY-MM-DD
	Age      *int   `json:"age,omitempty"`       // age turning on NextDate; only when the birth year is known
}

// GraphNode represents a node in the network visualization (contact or activity)
//
// No Circles field: it used to carry the legacy flat Contact.Circles column,
// but NetworkGraph.tsx groups and colours nodes from the real Circle entities
// (the circleNamesByUid map useCircles builds), and the frontend's own
// GraphNode type never declared `circles` at all. It was dead payload shipping
// stale legacy strings on every graph request.
type GraphNode struct {
	ID             string `json:"id"`                        // "c-{contactID}" or "a-{activityID}"
	Type           string `json:"type"`                      // "contact" or "activity"
	Label          string `json:"label"`                     // Display name or activity title
	UID            string `json:"uid,omitempty"`             // Contact.VCardUID (issue #4142); contact nodes only
	PhotoThumbnail string `json:"photo_thumbnail,omitempty"` // Profile picture for contacts (base64)
	// HealthScore/HealthBand are the relationship health score (issue #383,
	// ADR-0023) — set only for contact nodes, omitted for activity nodes.
	// Populated in bulk by services.ComputeAllContactScores, never computed
	// per-node.
	HealthScore *int   `json:"health_score,omitempty"`
	HealthBand  string `json:"health_band,omitempty"`
	// Deceased (issue #1193) is set only for contact nodes whose Card records
	// a death anniversary (Card.Anniversaries[kind=death]). Health scoring
	// (recency of interaction) is meaningless once someone has died, so the
	// frontend renders a deceased node with a dedicated neutral color instead
	// of a HealthBand-derived one, regardless of what HealthBand carries.
	Deceased bool `json:"deceased,omitempty"`
}

// GraphEdge represents an edge in the network visualization
type GraphEdge struct {
	ID     string `json:"id"`     // Unique edge ID
	Source string `json:"source"` // Source node ID
	Target string `json:"target"` // Target node ID
	Type   string `json:"type"`   // "relationship" or "activity"
	Label  string `json:"label"`  // Relationship type or activity title
}

// GraphResponse is the API response for the network graph
type GraphResponse struct {
	Nodes []GraphNode `json:"nodes"`
	Edges []GraphEdge `json:"edges"`
	// Scoped (issue #1791) is true when the graph is an ego-network -- the
	// contacts within Depth hops of FromVCardUID -- rather than the caller's
	// whole account (GET /graph?full=true, or an account with no self
	// contact to centre on).
	Scoped       bool   `json:"scoped"`
	FromVCardUID string `json:"from_vcard_uid,omitempty"`
	Depth        int    `json:"depth,omitempty"`
	// EntityNodes/EntityEdges (issue #2298, ADR 0043 decision 2) are present
	// ONLY when the request opted in with ?include_entities=true -- they are
	// pointers so an opted-in empty result is `[]` while a default response
	// omits the keys entirely and stays byte-identical. Display-only: never
	// mixed into Nodes/Edges and never fed to traversal.
	EntityNodes *[]GraphEntityNode `json:"entity_nodes,omitempty"`
	EntityEdges *[]GraphEntityEdge `json:"entity_edges,omitempty"`
}

// GraphEntityNode is a reusable entity (organisation, place or pet) rendered
// read-only in the graph. ID is "e-<entityID>". It carries no sensitivity,
// core, notes or custom fields: only normal-sensitivity entities appear.
type GraphEntityNode struct {
	ID    string `json:"id"`
	Kind  string `json:"kind"`
	Label string `json:"label"`
}

// GraphEntityEdge links a contact node to an entity node. It is display-only:
// no type, inverse, dates, status or free-text role_label (those never leave as graph
// data). Role (issue #2946) is the link's closed-vocabulary role token, additive and
// optional so clients that do not know it ignore it.
type GraphEntityEdge struct {
	ID     string `json:"id"`
	Source string `json:"source"` // contact node ID ("c-<id>")
	Target string `json:"target"` // entity node ID ("e-<entityID>")
	Role   string `json:"role,omitempty"`
}

// GraphChainStep is one hop in a traversal chain (T10). Relation is
// the *display* token describing what the NEXT contact is to the PREVIOUS
// contact in the chain — the inverse is already applied when the hop walked
// against the edge's stored direction. For "John's sister's husband" the
// chain is [{Sister, sister_of}, {Husband, spouse_of}].
type GraphChainStep struct {
	ContactID       uint   `json:"contact_id"`
	ContactVCardUID string `json:"contact_vcard_uid"`
	ContactName     string `json:"contact_name"`
	Relation        string `json:"relation"`
}

// GraphChain is one traversal result: how a target contact is reachable from
// the starting contact, as a chain of relation steps. The anchor (start)
// contact is implicit — Steps[0] is the first hop away from it.
type GraphChain struct {
	TargetID       uint             `json:"target_id"`
	TargetVCardUID string           `json:"target_vcard_uid"`
	TargetName     string           `json:"target_name"`
	Depth          int              `json:"depth"`
	Steps          []GraphChainStep `json:"steps"`
	// HealthScore/HealthBand are the target contact's relationship health
	// score (issue #383, ADR-0023). This is the ONLY health-score-bearing
	// field Android's ego-network screen ever sees — it has no canvas graph
	// and never calls GET /graph, only GET /graph/connections (this
	// response) — so this decoration is mandatory, not a nice-to-have
	// mirror of GraphNode's.
	HealthScore *int   `json:"health_score,omitempty"`
	HealthBand  string `json:"health_band,omitempty"`
	// Deceased (issue #1193) mirrors GraphNode's field, for the same reason:
	// this is Android's only surface for it, so it is decorated here
	// unconditionally rather than left for a canvas view Android doesn't have.
	Deceased bool `json:"deceased,omitempty"`
}

// GraphConnectionsResponse is the API response for GET /graph/connections.
type GraphConnectionsResponse struct {
	FromVCardUID string       `json:"from_vcard_uid"`
	FromName     string       `json:"from_name"`
	Depth        int          `json:"depth"`
	Chains       []GraphChain `json:"chains"`
}

// SelfContactInput is the DTO for PATCH /users/me/self-contact (T90) — the
// caller's "Me" contact pointer. A null, absent, or empty vcard_uid clears
// the link (omitempty lets "" through); a non-empty value must resolve to a
// non-deleted contact owned by the caller (the handler returns 404
// otherwise). uuid4 matches Contact.VCardUID's generation
// (models/contact.go BeforeCreate), and the handler's ownership lookup is the
// real gate — this tag only rejects obviously malformed input.
type SelfContactInput struct {
	VCardUID string `json:"vcard_uid" validate:"omitempty,uuid4"`
}

// AdminUserResponse - user data returned to admin (no password)
type AdminUserResponse struct {
	ID         uint      `json:"id"`
	Username   string    `json:"username"`
	Email      string    `json:"email"`
	Language   string    `json:"language"`
	DateFormat string    `json:"date_format"`
	TimeFormat string    `json:"time_format"`
	IsAdmin    bool      `json:"is_admin"`
	CreatedAt  time.Time `json:"created_at"`
	UpdatedAt  time.Time `json:"updated_at"`
}

// /users/me payload: standard user fields plus caller's UI preferences (enabled contact fields)
type CurrentUserResponse struct {
	AdminUserResponse
	EnabledContactFields []string `json:"enabled_contact_fields"`
	SelfContactVCardUID  *string  `json:"self_contact_vcard_uid,omitempty"`
	AllowDAVPassword     bool     `json:"allow_dav_password"`
	// FavoriteCountries is never null: an account that never chose gets [].
	FavoriteCountries []string `json:"favorite_countries"`
	// HasPassword is false for an account created by OIDC sign-in, which
	// confirms destructive actions by re-authenticating instead (issue #4028).
	HasPassword bool `json:"has_password"`
}

// AdminUserCreateInput - DTO for admin creating a new user. Unlike
// UserRegistrationInput (self-registration), this intentionally DOES accept
// IsAdmin: the caller already passed AdminMiddleware to reach this route, so
// setting it here isn't mass assignment by an untrusted party — the same
// trust boundary AdminUserUpdateInput's IsAdmin field relies on.
type AdminUserCreateInput struct {
	Username string `json:"username" validate:"required,min=1,max=50,no_at_sign"`
	Email    string `json:"email" validate:"required,email"`
	Password string `json:"password" validate:"required,min=8,strong_password"`
	IsAdmin  bool   `json:"is_admin"`
}

// AdminUserUpdateInput - DTO for admin updating a user
type AdminUserUpdateInput struct {
	Username *string `json:"username" validate:"omitempty,min=1,max=50,no_at_sign"`
	Email    *string `json:"email" validate:"omitempty,email"`
	Password *string `json:"password" validate:"omitempty,min=8,strong_password"`
	IsAdmin  *bool   `json:"is_admin"`
}

// AdminUsersListResponse - paginated list of users
type AdminUsersListResponse struct {
	Users      []AdminUserResponse `json:"users"`
	Total      int64               `json:"total"`
	Page       int                 `json:"page"`
	Limit      int                 `json:"limit"`
	TotalPages int                 `json:"total_pages"`
}

// DefaultApiTokenExpiryDays is used when a token is created without an explicit
// lifetime. Tokens are long-lived bearer credentials, so they get a bounded
// life by default rather than living forever until someone remembers to revoke.
const DefaultApiTokenExpiryDays = 90

// MaxApiTokenExpiryDays caps how far out a token may be dated.
const MaxApiTokenExpiryDays = 365

// DefaultApiTokenScope is used when a token is created without an explicit scope.
const DefaultApiTokenScope = "full"

// ApiTokenInput represents the DTO for creating an API token
type ApiTokenInput struct {
	Name string `json:"name" validate:"required,min=1,max=100"`
	// ExpiresInDays is optional; omitting it applies DefaultApiTokenExpiryDays.
	// A DAV-only scope set may instead set NeverExpires.
	ExpiresInDays *int `json:"expires_in_days" validate:"omitempty,min=1,max=365"`
	// Scope is the legacy single-scope field. Deprecated in v1.7.0 and removed
	// in v2.0.0 (issues #2887, #2023); Scopes is the replacement. It stays
	// accepted and unchanged for the whole deprecation window, and Scopes wins
	// when both are supplied.
	Scope string `json:"scope" validate:"omitempty,oneof=full carddav"`
	// Scopes is the explicit access set. Omit it and Scope for the legacy
	// full-access default.
	Scopes *[]string `json:"scopes" validate:"omitempty,max=5,dive,oneof=carddav caldav api:read api:write mcp"`
	// NeverExpires is allowed only for DAV-only scope sets (issue #2010).
	NeverExpires bool `json:"never_expires"`
}

// ApiTokenResponse represents the DTO returned for an API token
type ApiTokenResponse struct {
	ID         uint       `json:"id"`
	Name       string     `json:"name"`
	CreatedAt  time.Time  `json:"created_at"`
	LastUsedAt *time.Time `json:"last_used_at"`
	RevokedAt  *time.Time `json:"revoked_at"`
	ExpiresAt  *time.Time `json:"expires_at"`
	// Scope is the legacy single-scope view. Deprecated in v1.7.0 and removed in
	// v2.0.0 (issues #2887, #2023); use Scopes.
	Scope  string   `json:"scope"`
	Scopes []string `json:"scopes"`
}

// DAVPasswordPolicyInput toggles account-password authentication on
// CardDAV/CalDAV for users without a second factor (issue #2010).
type DAVPasswordPolicyInput struct {
	Allow *bool `json:"allow" validate:"required"`
}

// ApiTokenCreateResponse is returned on token creation and includes the plaintext token
type ApiTokenCreateResponse struct {
	ApiTokenResponse
	Token string `json:"token"`
}

// FeedInput is the DTO for creating a private Atom feed credential (issue
// #382, ADR 0030 decision 8). kind=contact requires entity_id to name a live
// contact the caller owns; kind=aggregate requires it to be empty. detail
// defaults to headlines server-side when omitted.
type FeedInput struct {
	Name     string `json:"name" validate:"required,min=1,max=100"`
	Kind     string `json:"kind" validate:"required,oneof=contact aggregate"`
	EntityID string `json:"entity_id" validate:"omitempty,uuid4"`
	Detail   string `json:"detail" validate:"omitempty,oneof=headlines full"`
}

// FeedCreateResponse is returned on feed creation/rotation and carries the
// one-time plaintext URL. The plaintext token appears only here; the stored
// row keeps its hash.
type FeedCreateResponse struct {
	Feed Feed   `json:"feed"`
	URL  string `json:"url"`
}

// WebhookInput is the DTO for creating/updating a webhook
type WebhookInput struct {
	Name string `json:"name" validate:"required,min=1,max=200"`
	URL  string `json:"url" validate:"required,http_url"`
	// max matches the number of oneof tokens below: the array-length bound
	// (issue #415) exists because dive/oneof alone lets a client send
	// thousands of *duplicate* valid tokens, turning one webhook into a
	// thousands-wide fan-out target on every matching event. The list must
	// stay in sync with frontend/src/components/WebhooksSettings.tsx's
	// SUPPORTED_EVENTS (frontend trap 4). Operator events: reach_out_suggested
	// (#177), db.integrity_check_failed / db.restore_drill_failed (#273/#275),
	// alert.raised / alert.cleared (#428, condition in the payload).
	Events   []string `json:"events" validate:"required,min=1,max=17,dive,oneof=contact.created contact.updated contact.deleted contact.restored note.created note.updated note.deleted activity.created activity.updated activity.deleted reminder.triggered birthday.occurred reach_out_suggested db.integrity_check_failed db.restore_drill_failed alert.raised alert.cleared"`
	IsActive bool     `json:"is_active"`
	// IncludeSensitive optionally pins whether contact payloads include
	// private/secret addresses and their coordinates. Omit it to follow the
	// server default: full fidelity in v1.x; filtered from v2.0.0 (issue
	// #2888 deprecates the default, #2071 flips it).
	IncludeSensitive *bool `json:"include_sensitive"`
}

// WebhookResponse is the DTO returned for a webhook (no secret)
type WebhookResponse struct {
	ID        uint      `json:"id"`
	Name      string    `json:"name"`
	URL       string    `json:"url"`
	Events    []string  `json:"events"`
	IsActive  bool      `json:"is_active"`
	CreatedAt time.Time `json:"created_at"`
	// IncludeSensitive is the webhook's explicit choice, or nil when it
	// follows the server default (issue #2888).
	IncludeSensitive *bool `json:"include_sensitive"`
	// DeliveryHealth is the always-visible INT-04 (#467) surface for a
	// webhook: a rollup of its most recent delivery so a receiver that has
	// permanently failed (revoked token, deleted endpoint) is visible next to
	// the webhook itself, not only inside the collapsed delivery log.
	DeliveryHealth WebhookDeliveryHealth `json:"delivery_health"`
}

// WebhookDeliveryHealth summarizes a webhook's latest delivery attempt.
// Zero-valued (all nulls/false) when the webhook has never been delivered to.
type WebhookDeliveryHealth struct {
	LastDeliveryAt    *time.Time `json:"last_delivery_at"`
	LastStatusCode    *int       `json:"last_status_code"`
	LastError         *string    `json:"last_error"`
	FailedPermanently bool       `json:"failed_permanently"`
	TerminalReason    string     `json:"terminal_reason"`
	// Retrying is true when the last delivery failed but still has a retry
	// scheduled (a transient failure working itself out).
	Retrying bool `json:"retrying"`
}

// WebhookCreateResponse is the DTO returned once after creation — includes the plaintext secret
type WebhookCreateResponse struct {
	ID        uint      `json:"id"`
	Name      string    `json:"name"`
	URL       string    `json:"url"`
	Events    []string  `json:"events"`
	IsActive  bool      `json:"is_active"`
	CreatedAt time.Time `json:"created_at"`
	// IncludeSensitive is the webhook's explicit choice, or nil when it
	// follows the server default (issue #2888).
	IncludeSensitive *bool  `json:"include_sensitive"`
	Secret           string `json:"secret"`
}

// WebhookDeliveryResponse is the DTO returned for a webhook delivery record
type WebhookDeliveryResponse struct {
	ID                uint       `json:"id"`
	WebhookID         uint       `json:"webhook_id"`
	EventType         string     `json:"event_type"`
	StatusCode        *int       `json:"status_code"`
	Error             *string    `json:"error"`
	Attempts          int        `json:"attempts"`
	NextRetryAt       *time.Time `json:"next_retry_at"`
	CreatedAt         time.Time  `json:"created_at"`
	FailedPermanently bool       `json:"failed_permanently"`
	TerminalReason    string     `json:"terminal_reason"`
}

// LinkFieldTypeInput is the DTO for creating/updating a LinkFieldType
// (link_field_type.go, T34). Protocol is validated with `safeurl` so a
// `javascript:`/`data:`/etc. scheme can't be stored as the template — see
// LinkFieldType's own doc comment for why that alone isn't sufficient once
// {value} is substituted at render time. IsDefault is deliberately absent
// here: it is never client-settable (CreateLinkFieldType always forces
// false; edits never touch it).
type LinkFieldTypeInput struct {
	Name     string `json:"name" validate:"required,min=1,max=200"`
	Protocol string `json:"protocol" validate:"max=2000,safeurl"`
	Category string `json:"category" validate:"required,oneof=messaging social other"`
	Icon     string `json:"icon,omitempty" validate:"max=100"`
	// Position is optional on create (defaults to end-of-list server-side)
	// but always sent on update (full-replace, matching CadencePolicyInput's
	// precedent of treating every DTO field as replaceable).
	Position *int `json:"position,omitempty"`
}

// LinkFieldTypeReorderInput is the DTO for PUT /link-field-types/reorder —
// the full set of the user's LinkFieldType IDs in the desired display
// order. Every ID must belong to the caller; the handler rejects the
// request otherwise rather than silently reordering a subset.
type LinkFieldTypeReorderInput struct {
	Order []string `json:"order" validate:"required,min=1,dive,uuid4"`
}

// DeviceGrantInput is the DTO for creating a device grant (issue #722's fully
// biometric login). The label is a free-form device name shown in the
// management list so the user can recognise ("Pixel 8a", "work tablet").
//
// Minting a grant enables passwordless sign-in, so it needs re-authentication:
// CurrentPassword, plus Code (a live TOTP or recovery code) or Assertion (a
// passkey assertion) when the account has any second factor — unless the
// session is inside the post-login window of a fresh interactive sign-in
// (services.FreshLoginWindow).
type DeviceGrantInput struct {
	Label           string          `json:"label" validate:"omitempty,max=100"`
	CurrentPassword string          `json:"current_password" validate:"omitempty,max=1024"`
	Code            string          `json:"code" validate:"omitempty,max=64"`
	Assertion       json.RawMessage `json:"assertion"`
}

// DeviceGrantResponse is what the management list returns — never the token.
type DeviceGrantResponse struct {
	ID         uint       `json:"id"`
	Label      string     `json:"label"`
	CreatedAt  time.Time  `json:"created_at"`
	LastUsedAt *time.Time `json:"last_used_at"`
	RevokedAt  *time.Time `json:"revoked_at"`
}

// DeviceGrantCreateResponse adds the one-time plaintext token, exactly like
// ApiTokenCreateResponse — shown once at enrollment, never returned again.
type DeviceGrantCreateResponse struct {
	DeviceGrantResponse
	Token string `json:"token"`
}

// DeviceGrantSessionInput is the public exchange request: possession of the
// plaintext grant (which only exists on the device that enrolled it, behind
// its biometric gate) is what mint a fresh session.
type DeviceGrantSessionInput struct {
	DeviceToken string `json:"device_token" validate:"required,min=32"`
}

// DeviceGrantLinkInput links the caller's current session to the device grant
// its install already holds (issue #4021). Possession of the plaintext grant
// identifies it; the server also checks it belongs to the caller.
type DeviceGrantLinkInput struct {
	DeviceToken string `json:"device_token" validate:"required,min=32"`
}

// OIDCNativeExchangeInput is the Android OIDC native-return redemption request
// (issue #965): the short-lived, PKCE-bound code delivered in the
// mycorrhizal://oidc/callback deep link plus the code verifier, which never
// travelled through the interceptable custom scheme.
type OIDCNativeExchangeInput struct {
	Code         string `json:"code" validate:"required"`
	CodeVerifier string `json:"code_verifier" validate:"required"`
}

// OIDCNativeExchangeResponse is a redeemed native OIDC login: the session JWT
// (the client's bearer credential) and the profile preferences the deep link
// used to carry.
type OIDCNativeExchangeResponse struct {
	Token      string `json:"token"`
	Language   string `json:"language"`
	DateFormat string `json:"date_format"`
	TimeFormat string `json:"time_format"`
}

// OIDCReauthStartInput starts a fresh OIDC re-authentication (issue #4028).
// The web app sends {}; a native app sends client, its own state nonce and an
// S256 PKCE challenge, and redeems the returned deep link with the verifier.
type OIDCReauthStartInput struct {
	Client              string `json:"client" validate:"omitempty,oneof=web native android"`
	State               string `json:"state" validate:"max=256"`
	CodeChallenge       string `json:"code_challenge" validate:"max=128"`
	CodeChallengeMethod string `json:"code_challenge_method" validate:"omitempty,oneof=S256"`
}

// OIDCReauthStartResponse carries the provider URL to send the user to.
type OIDCReauthStartResponse struct {
	AuthorizationURL string `json:"authorization_url"`
}

// OccasionObligationInput is the DTO for creating/updating an
// OccasionObligation (occasion_obligation.go). Kind is deliberately not
// `oneof`-validated — it is an open classifier, same reasoning as
// PreferenceInput.Category. AnchorMonth/AnchorDay must be both set or both
// omitted (enforced in the controller, same cross-field pattern
// validateGiftValueCurrency uses for Gift's ValueCents/Currency pair — this
// codebase has no cross-field struct-tag validator). Active/Sensitivity
// default server-side when omitted. Appended at EOF rather than inlined near
// PreferenceInput to avoid shifting any docs/security/*.md path:line
// citations below it (CLAUDE.md's citecheck line-shift trap).
type OccasionObligationInput struct {
	EntityID          string `json:"entity_id" validate:"required,uuid4"`
	Kind              string `json:"kind" validate:"required,max=100"`
	Label             string `json:"label" validate:"required,max=200"`
	AnchorMonth       *int   `json:"anchor_month,omitempty" validate:"omitempty,min=1,max=12"`
	AnchorDay         *int   `json:"anchor_day,omitempty" validate:"omitempty,min=1,max=31"`
	LinkedLifeEventID string `json:"linked_life_event_id,omitempty" validate:"omitempty,uuid4"`
	LeadTimeDays      int    `json:"lead_time_days,omitempty" validate:"gte=0,lte=365"`
	Active            *bool  `json:"active,omitempty"`
	Sensitivity       string `json:"sensitivity,omitempty" validate:"omitempty,oneof=normal private secret"`
	Notes             string `json:"notes,omitempty" validate:"omitempty,max=2000"`
}

// OccasionEventInput is the DTO for creating/updating an OccasionEvent
// (occasion_event.go, docs/adrs/0026-occasions-events.md). StartsAt/EndsAt are
// RFC 3339 instants; the controller enforces ends_at >= starts_at (cross-field,
// same pattern as validateOccasionAnchor — this codebase has no cross-field
// struct-tag validator). Sensitivity defaults server-side. No attendee list:
// attendee lifecycle is nested sub-resources, per CLAUDE.md's join-row
// convention (POST/PUT/DELETE /occasion-events/:id/attendees).
type OccasionEventInput struct {
	Title       string     `json:"title" validate:"required,max=200"`
	StartsAt    *time.Time `json:"starts_at" validate:"required"`
	EndsAt      *time.Time `json:"ends_at,omitempty"`
	Location    string     `json:"location,omitempty" validate:"omitempty,max=500"`
	Sensitivity string     `json:"sensitivity,omitempty" validate:"omitempty,oneof=normal private secret"`
	Notes       string     `json:"notes,omitempty" validate:"omitempty,max=2000"`
}

// OccasionEventAttendeeInput is the DTO for adding an invitee to an event.
// RSVP defaults server-side to "pending" (the user records the answer later).
type OccasionEventAttendeeInput struct {
	EntityID string `json:"entity_id" validate:"required,uuid4"`
	RSVP     string `json:"rsvp,omitempty" validate:"omitempty,oneof=pending accepted declined maybe"`
}

// OccasionEventAttendeeUpdateInput is the DTO for changing one attendee's RSVP
// status — the entity is named in the path, so only the status is bound.
type OccasionEventAttendeeUpdateInput struct {
	RSVP string `json:"rsvp" validate:"required,oneof=pending accepted declined maybe"`
}

// DataDecayPolicyInput is the DTO for creating/updating a DataDecayPolicy
// (data_decay_policy.go, issue #352). Active defaults to true server-side
// when omitted (the JSON zero value for *bool is nil, not false, so the
// controller sets it explicitly rather than trusting a Go zero value — see
// applyDataDecayInput). Appended at EOF rather than inlined near
// CadencePolicyInput to avoid shifting any docs/security/*.md path:line
// citations below it (CLAUDE.md's citecheck line-shift trap — same reasoning
// OccasionObligationInput above documents).
type DataDecayPolicyInput struct {
	EntityID     string `json:"entity_id" validate:"required,uuid4"`
	IntervalDays int    `json:"interval_days" validate:"required,gt=0,lte=3650"`
	Active       *bool  `json:"active,omitempty"`
}

// MaxContactActivitiesBatch caps how many activities one
// POST /contacts/:id/activities call may name.
const MaxContactActivitiesBatch = 100

// ContactActivitiesInput is the body of POST /contacts/:id/activities: the
// existing activities to add the path contact to. It carries only ids, so a
// client cannot overwrite an activity's title/date/other contacts with it.
type ContactActivitiesInput struct {
	ActivityIDs []uint `json:"activity_ids" validate:"required,min=1,max=100"`
}

// EntityInput is the request body of POST /entities and PUT /entities/{id}
// (issue #2296, ADR 0043 decision 10). An explicit allowlist: id, user_id,
// name_key, revision and timestamps are never client-settable. Kind is
// required on create and, when present on update, must equal the stored kind
// (it is immutable). Core is the kind-specific JSON, strictly decoded by
// ValidateEntityCore.
type EntityInput struct {
	Kind        string          `json:"kind,omitempty" validate:"omitempty,oneof=organisation place pet"`
	Name        string          `json:"name" validate:"required,max=200"`
	Core        json.RawMessage `json:"core,omitempty"`
	Sensitivity string          `json:"sensitivity,omitempty" validate:"omitempty,oneof=normal private secret"`
}

// EntityResponse is an entity as the owner's REST surface returns it. Core is
// decoded JSON (the model keeps it encrypted and json:"-"). LinkCount and
// ProjectionCount are set on detail and delete responses only.
type EntityResponse struct {
	ID          string          `json:"id"`
	Kind        string          `json:"kind"`
	Name        string          `json:"name"`
	Core        json.RawMessage `json:"core"`
	Sensitivity string          `json:"sensitivity"`
	Revision    int64           `json:"revision"`
	CreatedAt   time.Time       `json:"created_at"`
	UpdatedAt   time.Time       `json:"updated_at"`
	// LinkCount is the number of live contact links; ProjectionCount is how
	// many contacts currently receive a projected ORG/ADR from this entity
	// (live primary link, period includes today), for the delete confirmation.
	LinkCount       *int `json:"link_count,omitempty"`
	ProjectionCount *int `json:"projection_count,omitempty"`
}

// NewEntityResponse builds the response DTO for e.
func NewEntityResponse(e *Entity) EntityResponse {
	core := json.RawMessage(e.Core)
	if e.Core == "" {
		core = json.RawMessage("{}")
	}
	return EntityResponse{
		ID: e.ID, Kind: e.Kind, Name: e.Name, Core: core, Sensitivity: e.Sensitivity,
		Revision: e.Revision, CreatedAt: e.CreatedAt, UpdatedAt: e.UpdatedAt,
	}
}

// EntityListResponse is GET /entities.
type EntityListResponse struct {
	Entities   []EntityResponse `json:"entities"`
	NextCursor string           `json:"next_cursor"`
	Limit      int              `json:"limit"`
}

// EntityRestoreSkip mirrors TrashRestoreSkip for entity restore.
type EntityRestoreSkip struct {
	Table  string `json:"table"`
	Reason string `json:"reason"`
	Count  int    `json:"count"`
}

// EntityRestoreResponse is POST /entities/{id}/restore.
type EntityRestoreResponse struct {
	Entity  EntityResponse      `json:"entity"`
	Skipped []EntityRestoreSkip `json:"skipped"`
	// SameNameLive warns that another live entity of the same kind has the
	// same normalized name (names are not unique, so this is never a conflict).
	SameNameLive bool `json:"same_name_live"`
	// LinksRevived is how many links came back with the entity. MergedInto is
	// the survivor's id when the entity was a merge loser (issue #2299): then
	// only the entity is revived and its former links stay with the survivor.
	LinksRevived int    `json:"links_revived"`
	MergedInto   string `json:"merged_into,omitempty"`
}

// EntityDeleteResponse is DELETE /entities/{id}.
type EntityDeleteResponse struct {
	Message         string `json:"message"`
	LinkCount       int    `json:"link_count"`
	ProjectionCount int    `json:"projection_count"`
}

// EntityContactLink is one live link in GET /entities/{id}/contacts.
type EntityContactLink struct {
	LinkID          string                      `json:"link_id"`
	ContactID       uint                        `json:"contact_id"`
	ContactVCardUID string                      `json:"contact_vcard_uid"`
	Firstname       string                      `json:"firstname"`
	Lastname        string                      `json:"lastname"`
	Role            string                      `json:"role"`
	RoleLabel       string                      `json:"role_label"`
	IsPrimary       bool                        `json:"is_primary"`
	Period          *contactmodel.TemporalRange `json:"period,omitempty"`
	Sensitivity     string                      `json:"sensitivity"`
}

// EntityContactsResponse is GET /entities/{id}/contacts.
type EntityContactsResponse struct {
	Contacts []EntityContactLink `json:"contacts"`
}

// DeviceAuthStartInput is the RFC 8628 §3.1 device authorization request
// (issue #3440), sent form-encoded (application/x-www-form-urlencoded) as the
// RFC requires, or as the equivalent JSON object. ClientID identifies the
// public client and must be repeated on every token request. Scope is the
// space-delimited API-token scope set to request (RFC 6749 §3.3); empty means
// the default full set. Name is an optional extension parameter: the label the
// approver sees and the minted token's name, defaulting to ClientID.
// ClientSecret exists only to refuse it: these are public clients, so any
// attempt at client authentication is invalid_client.
type DeviceAuthStartInput struct {
	ClientID     string `form:"client_id" json:"client_id" validate:"omitempty,max=100,printascii"`
	Scope        string `form:"scope" json:"scope" validate:"omitempty,max=200"`
	Name         string `form:"name" json:"name" validate:"omitempty,max=100"`
	ClientSecret string `form:"client_secret" json:"client_secret" validate:"omitempty,max=1024"`
}

// DeviceAuthStartResponse is the RFC 8628 §3.2 device authorization response.
// DeviceCode is the client's polling secret and UserCode is what the user types
// on the web approval screen at VerificationURI; VerificationURIComplete
// carries the code in the URI for a QR code or link. Both codes are returned
// exactly once.
type DeviceAuthStartResponse struct {
	DeviceCode              string `json:"device_code"`
	UserCode                string `json:"user_code"`
	VerificationURI         string `json:"verification_uri"`
	VerificationURIComplete string `json:"verification_uri_complete"`
	ExpiresIn               int    `json:"expires_in"`
	Interval                int    `json:"interval"`
}

// DeviceAuthTokenInput is the client's token request (RFC 8628 §3.4), form
// encoded or the equivalent JSON. GrantType must be
// urn:ietf:params:oauth:grant-type:device_code and ClientID must match the
// flow's. Presence is checked in the handler so a missing parameter is the
// RFC's invalid_request rather than a generic validation error.
type DeviceAuthTokenInput struct {
	GrantType    string `form:"grant_type" json:"grant_type" validate:"omitempty,max=200"`
	DeviceCode   string `form:"device_code" json:"device_code" validate:"omitempty,max=128"`
	ClientID     string `form:"client_id" json:"client_id" validate:"omitempty,max=100"`
	ClientSecret string `form:"client_secret" json:"client_secret" validate:"omitempty,max=1024"`
}

// DeviceAuthTokenResponse is the RFC 6749 §5.1 access token response a
// successful poll returns: the one API token the approved flow mints. Scope is
// the granted scopes, space-delimited. AccessToken is shown exactly once;
// TokenID (an extension member) is the ApiToken it can be found and revoked
// under, and Scopes repeats Scope as an array.
type DeviceAuthTokenResponse struct {
	AccessToken string   `json:"access_token"`
	TokenType   string   `json:"token_type"`
	ExpiresIn   int64    `json:"expires_in"`
	Scope       string   `json:"scope"`
	TokenID     uint     `json:"token_id"`
	Scopes      []string `json:"scopes"`
}

// DeviceAuthOAuthError is the RFC 6749 §5.2 error response both public
// device-authorization endpoints return: Error is the RFC error code
// (invalid_request, invalid_client, invalid_scope, unsupported_grant_type,
// invalid_grant, or RFC 8628 §3.5's authorization_pending, slow_down,
// access_denied, expired_token) and ErrorDescription the English text.
// ReasonCode and ReasonParams are extension members carrying this API's
// translatable reason (ADR 0038).
type DeviceAuthOAuthError struct {
	Error            string         `json:"error"`
	ErrorDescription string         `json:"error_description"`
	ReasonCode       string         `json:"reason_code"`
	ReasonParams     map[string]any `json:"reason_params"`
}

// DeviceAuthVerifyInput looks up a pending flow by its user code so the web
// approval screen can show what is asking before the user decides.
type DeviceAuthVerifyInput struct {
	UserCode string `json:"user_code" validate:"required,max=32"`
}

// DeviceAuthVerifyResponse names the pending flow behind a user code.
type DeviceAuthVerifyResponse struct {
	Name      string    `json:"name"`
	ClientID  string    `json:"client_id"`
	Scopes    []string  `json:"scopes"`
	CreatedAt time.Time `json:"created_at"`
	ExpiresAt time.Time `json:"expires_at"`
}

// DeviceAuthApproveInput approves or denies a pending flow. Approving mints a
// long-lived credential from a session, so it needs re-authentication:
// CurrentPassword, plus Code (a live TOTP or recovery code) or Assertion (a
// passkey assertion) when the account has any second factor. Denying needs
// neither.
type DeviceAuthApproveInput struct {
	UserCode        string          `json:"user_code" validate:"required,max=32"`
	Decision        string          `json:"decision" validate:"required,oneof=approve deny"`
	CurrentPassword string          `json:"current_password" validate:"omitempty,max=1024"`
	Code            string          `json:"code" validate:"omitempty,max=64"`
	Assertion       json.RawMessage `json:"assertion"`
}

// DeviceAuthApproveResponse reports the decision recorded for the flow.
type DeviceAuthApproveResponse struct {
	Status string `json:"status"`
	Name   string `json:"name"`
}

// Birthday filter modes (issue #3441). A user's mode is all unless they chose
// otherwise, which is the behaviour before the filter existed.
const (
	BirthdayFilterModeAll     = "all"
	BirthdayFilterModeInclude = "include"
	BirthdayFilterModeExclude = "exclude"
)

// BirthdayFilterInput is the PUT /users/me/birthday-filter body: a whole-object
// replace of the mode and its circle set.
type BirthdayFilterInput struct {
	Mode      string   `json:"mode" validate:"required,oneof=all include exclude"`
	CircleIDs []string `json:"circle_ids" validate:"dive,uuid4"`
}

// BirthdayFilterResponse is the GET/PUT /users/me/birthday-filter response.
type BirthdayFilterResponse struct {
	Mode      string   `json:"mode"`
	CircleIDs []string `json:"circle_ids"`
}

// SavedContactViewInput is the POST /contact-views body (issue #3835): a view
// name plus the filters and sort it stores. Sort/order mirror the contact list's
// supported sort control. CircleID must be one of the caller's own circles.
type SavedContactViewInput struct {
	Name            string  `json:"name" validate:"required,min=1,max=100"`
	Search          string  `json:"search" validate:"max=256"`
	CircleID        *string `json:"circle_id" validate:"omitempty,max=64"`
	Favorites       bool    `json:"favorites"`
	HasContactInfo  bool    `json:"has_contact_info"`
	IncludeArchived bool    `json:"include_archived"`
	Sort            string  `json:"sort" validate:"required,oneof=name updated_at"`
	Order           string  `json:"order" validate:"required,oneof=asc desc"`
}

// SavedContactViewRenameInput is the PATCH /contact-views/{id} body. Only the
// name can change, so a view whose circle is gone can still be renamed.
type SavedContactViewRenameInput struct {
	Name string `json:"name" validate:"required,min=1,max=100"`
}

// ReminderInput is the create/update request body for reminders (issue #4064).
// It is an explicit allowlist of the six client-writable fields on
// models.Reminder: lifecycle links (life_event_id, occasion_obligation_id),
// delivery/completion state, revision, ID, timestamps and the nested contact
// association are server-managed and ignored on write. Unknown fields are
// ignored rather than rejected so clients that echo a whole reminder keep
// working.
type ReminderInput struct {
	Message               string    `json:"message" validate:"required,min=1,max=500"`
	ByMail                *bool     `json:"by_mail"`
	RemindAt              time.Time `json:"remind_at" validate:"required"`
	Recurrence            string    `json:"recurrence" validate:"required,oneof=once weekly monthly quarterly six-months yearly"`
	ReoccurFromCompletion *bool     `json:"reoccur_from_completion"`
	ContactID             *uint     `json:"contact_id" validate:"required"`
}
