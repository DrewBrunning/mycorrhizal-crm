package models

import (
	"time"

	"mycorrhizal/contactmodel"
)

// ImportableContactFields defines the valid target fields for import
var ImportableContactFields = []string{
	// Scalars
	"firstname", "lastname", "middle_name", "prefix", "suffix", "nickname", "gender",
	"birthday", "anniversary", "organization", "department", "job_title", "role",
	"how_we_met", "work_information", "contact_information",
	// Groupings. Separate targets since T3: "circles" materializes Circle +
	// CircleMember rows, "tags" materializes Tag + ContactTag rows. Before
	// that, tag-shaped headers were folded into "circles" because Tag had no
	// destination.
	"circles", "tags",
	// Multi-value values
	"email", "phone", "url", "impp",
	"address_street", "address_city", "address_region", "address_postal", "address_country",
	// Multi-value labels/types
	"email_label", "phone_label", "url_label", "impp_label", "address_label",
}

// ColumnMapping represents how a CSV column maps to a contact field
type ColumnMapping struct {
	CSVColumn    string `json:"csv_column" validate:"required"`
	ContactField string `json:"contact_field"` // Empty means "ignore this column"
	Group        int    `json:"group"`         // Multi-value entry index (0-based); ties value+label/parts of one entry together
}

// ImportUploadResponse is returned after CSV upload
type ImportUploadResponse struct {
	SessionID         string          `json:"session_id"`
	Headers           []string        `json:"headers"`
	SuggestedMappings []ColumnMapping `json:"suggested_mappings"`
	RowCount          int             `json:"row_count"`
	SampleData        [][]string      `json:"sample_data"` // First few rows for preview

	// FileDiagnostics are file-level (not per-row) notices from reading the
	// upload, e.g. {severity:"warn", concept:"encoding"} when the file was not
	// UTF-8 and was read as Windows-1252 (issue #2669). Always present; [] when
	// there is nothing to report (frontend trap #8).
	FileDiagnostics []contactmodel.Diagnostic `json:"file_diagnostics"`
}

// ImportPreviewRequest is sent to request a preview with mappings
type ImportPreviewRequest struct {
	SessionID string          `json:"session_id" validate:"required"`
	Mappings  []ColumnMapping `json:"mappings" validate:"required,dive"`

	// AssignCircleIDs / AssignTagIDs (issue #2000) name existing Circles/Tags
	// owned by the caller that every imported contact will join, in addition
	// to any per-row circles/tags column mapping. Optional; an unknown or
	// foreign id is a 400. The preview echoes them back (with the resulting
	// membership count) as ImportPreviewResponse.FixedAssignment.
	AssignCircleIDs []string `json:"assign_circle_ids,omitempty" validate:"omitempty,max=50,dive,uuid"`
	AssignTagIDs    []string `json:"assign_tag_ids,omitempty" validate:"omitempty,max=50,dive,uuid"`
}

// ImportFixedAssignmentItem is one resolved fixed circle or tag.
type ImportFixedAssignmentItem struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

// ImportFixedAssignment is the preview of the issue #2000 fixed assignment:
// which circles/tags every imported contact will join and how many
// memberships that adds. ContactCount counts rows that default to being
// imported (suggested add/update, no validation errors); MembershipCount is
// ContactCount x (circles + tags). Counts are an upper bound: a contact that
// already holds a membership does not gain a duplicate.
type ImportFixedAssignment struct {
	Circles         []ImportFixedAssignmentItem `json:"circles"`
	Tags            []ImportFixedAssignmentItem `json:"tags"`
	ContactCount    int                         `json:"contact_count"`
	MembershipCount int                         `json:"membership_count"`
}

// DuplicateMatch describes a potential duplicate contact
type DuplicateMatch struct {
	ExistingContactID uint   `json:"existing_contact_id"`
	ExistingFirstname string `json:"existing_firstname"`
	ExistingLastname  string `json:"existing_lastname"`
	ExistingEmail     string `json:"existing_email"`
	ExistingPhone     string `json:"existing_phone"`
	MatchReason       string `json:"match_reason"` // "email", "name", or "phone"
}

// ImportScalarChange is one scalar field the "Merge" (update) action will
// overwrite on the matched existing contact, reported as a before/after pair
// (T96 — T96).
// Field is a stable camelCase key so the client can group/label by it; Label
// is the human-readable fallback the server already knows.
type ImportScalarChange struct {
	Field string `json:"field"`
	Label string `json:"label"`
	Old   string `json:"old"`
	New   string `json:"new"`
}

// The ImportAddedValue.Kind tokens. The web and Android clients carry a label
// for each (issue #4427), and their tests read these declarations.
const (
	ImportAddedKindEmail               = "email"
	ImportAddedKindPhone               = "phone"
	ImportAddedKindAddress             = "address"
	ImportAddedKindURL                 = "url"
	ImportAddedKindIMPP                = "impp"
	ImportAddedKindOnlineService       = "online_service"
	ImportAddedKindPersonalInfo        = "personal_info"
	ImportAddedKindNote                = "note"
	ImportAddedKindKeyword             = "keyword"
	ImportAddedKindAnniversary         = "anniversary"
	ImportAddedKindSpeakToAs           = "speak_to_as"
	ImportAddedKindMedia               = "media"
	ImportAddedKindVCardProperty       = "vcard_property"
	ImportAddedKindJSContactProperty   = "jscontact_property"
	ImportAddedKindRelatedTo           = "related_to"
	ImportAddedKindMembers             = "members"
	ImportAddedKindCalendars           = "calendars"
	ImportAddedKindFreeBusyURLs        = "free_busy_urls"
	ImportAddedKindSchedulingAddresses = "scheduling_addresses"
	ImportAddedKindCryptoKeys          = "crypto_keys"
	ImportAddedKindDirectories         = "directories"
	ImportAddedKindContactURIs         = "contact_uris"
	ImportAddedKindPreferredLanguages  = "preferred_languages"
	ImportAddedKindLocalizations       = "localizations"
	ImportAddedKindCardMetadata        = "card_metadata"
)

// ImportAddedKinds lists every ImportAddedValue.Kind the import can emit.
var ImportAddedKinds = []string{
	ImportAddedKindEmail,
	ImportAddedKindPhone,
	ImportAddedKindAddress,
	ImportAddedKindURL,
	ImportAddedKindIMPP,
	ImportAddedKindOnlineService,
	ImportAddedKindPersonalInfo,
	ImportAddedKindNote,
	ImportAddedKindKeyword,
	ImportAddedKindAnniversary,
	ImportAddedKindSpeakToAs,
	ImportAddedKindMedia,
	ImportAddedKindVCardProperty,
	ImportAddedKindJSContactProperty,
	ImportAddedKindRelatedTo,
	ImportAddedKindMembers,
	ImportAddedKindCalendars,
	ImportAddedKindFreeBusyURLs,
	ImportAddedKindSchedulingAddresses,
	ImportAddedKindCryptoKeys,
	ImportAddedKindDirectories,
	ImportAddedKindContactURIs,
	ImportAddedKindPreferredLanguages,
	ImportAddedKindLocalizations,
	ImportAddedKindCardMetadata,
}

// ImportConceptNotCarried is the ImportRowIssue.Concept of a warning about a
// value the merge could not carry over (issue #4427).
const ImportConceptNotCarried = "not_carried"

// ImportAddedValue is one multi-valued entry the "Merge" action will append
// to the matched existing contact — a phone/email/address/url/impp or a
// social profile / other online service the existing contact does not already
// carry. Kind is a stable lowercase token ("email", "phone", "address", "url",
// "impp", "online_service"); Value is a display rendering.
type ImportAddedValue struct {
	Kind  string `json:"kind"`
	Value string `json:"value"`
	// Sensitivity is the added personal-info entry's tier (empty means
	// normal). It keeps protected values out of the merge note (issue #4373)
	// and is not part of the wire shape.
	Sensitivity string `json:"-"`
}

// ImportMergeDiff describes, per duplicate row, exactly what the "Merge"
// (update) action will change on the matched existing contact: which scalars
// get overwritten (incoming-wins-when-non-empty, the MergeImportedContact
// policy) and which multi-valued entries get appended (additive, T49). It is
// computed by services.ComputeImportMergeDiff from the same helpers the
// confirm path applies, so the preview can never describe a merge that the
// commit would not perform. Updated and Added deliberately have no omitempty:
// absent-vs-`[]` must stay distinguishable (CLAUDE.md frontend trap #8) for
// the clients that render the diff.
type ImportMergeDiff struct {
	Updated []ImportScalarChange `json:"updated"`
	Added   []ImportAddedValue   `json:"added"`
}

// ImportRowPreview represents one row in the import preview
type ImportRowPreview struct {
	RowIndex         int                    `json:"row_index"`
	ParsedContact    map[string]interface{} `json:"parsed_contact"`    // Parsed field values
	ValidationErrors []string               `json:"validation_errors"` // Any validation issues
	DuplicateMatch   *DuplicateMatch        `json:"duplicate_match"`   // Potential duplicate, if any
	SuggestedAction  string                 `json:"suggested_action"`  // "add", "skip", or "update"

	// MergeDiff is present exactly when DuplicateMatch is: what "update"
	// would change on the matched existing contact (see ImportMergeDiff).
	// Absent (nil) for rows with no duplicate or rows whose existing contact
	// could not be loaded.
	MergeDiff *ImportMergeDiff `json:"merge_diff"`

	// BatchDuplicateOf, when non-nil, holds the row_index of an EARLIER row in
	// the SAME import file that this row duplicates (T96's within-batch
	// detection — the same person imported twice in one file). These rows
	// default to "skip"; the user may still override to Keep Both.
	BatchDuplicateOf *int `json:"batch_duplicate_of"`

	// Diagnostics surfaces contactmodel.Diagnostic events  from
	// the vcard4/vcard3/jscontact adapter that parsed this row — e.g. a
	// gracefully-dropped, no-target-home field (docs/adrs/0001-neutral-hub-and-spoke-contact-model.md
	// degradation policy). Structured, carrying the same severity/concept/message
	// shape the export loss reports use (DATA-02, issue #442) — never a
	// flattened string copy. Empty for CSV-import rows (which don't go
	// through an adapter at all).
	Diagnostics []contactmodel.Diagnostic `json:"diagnostics,omitempty"`

	// CustomFieldCandidates lists the unknown X-* vCard/JSContact properties
	// discovered in this row's passthrough that the import wizard can promote
	// to first-class custom fields (issue #514) — the "promotion" step that
	// turns opaque passthrough data into editable/searchable/merge-safe
	// FieldValues. Absent (nil) for CSV/records-import rows (no adapter
	// passthrough) and for adapter rows that carried no X-* properties.
	// Matches the Diagnostics field's omitempty convention: an absent key
	// means "no candidates".
	CustomFieldCandidates []DiscoveredProperty `json:"custom_field_candidates,omitempty"`
}

// DiscoveredProperty is one unknown X-* vCard/JSContact property found on an
// imported contact that can be promoted to a custom field (issue #514).
// Surfaced on ImportRowPreview (per row) so the import wizard can offer the
// mapping step; the mapping decision itself is sent back as an
// ImportFieldMapping on the confirm request.
type DiscoveredProperty struct {
	// Name is the vCard property name as stored in Passthrough (lowercase per
	// the vcard3/vcard4 adapters' fieldToJCardProp, e.g. "x-favorite-color").
	Name string `json:"name"`
	// Value is a human-readable rendering of the property's value (the first
	// value when the property repeats).
	Value string `json:"value"`
	// MatchedDefinitionID, when non-empty, is an existing FieldDefinition
	// whose vcard:X-<NAME> projection matches this property name
	// (case-insensitively). The wizard pre-selects "map to this definition",
	// and absent a wizard override the confirm path auto-promotes
	// (the round-trip guarantee for exported custom fields).
	MatchedDefinitionID string `json:"matched_definition_id,omitempty"`
	// MatchedDefinitionLabel is the display label of that definition.
	MatchedDefinitionLabel string `json:"matched_definition_label,omitempty"`
}

// ImportRecordsRequest is the request body for POST /contacts/import/records
// (T96): a batch of neutral Card/CRM records — the same shape the REST
// create/update endpoints accept, which is what Android's device-contacts
// import produces — to be run through the standard import preview pipeline
// (duplicate detection, per-row merge diff, within-batch detection) and then
// confirmed via the shared confirm endpoint.
type ImportRecordsRequest struct {
	Records []ContactRecordInput `json:"records" validate:"required,min=1,max=500"`
}

// ImportPreviewResponse contains the full preview data
type ImportPreviewResponse struct {
	SessionID      string             `json:"session_id"`
	Rows           []ImportRowPreview `json:"rows"`
	TotalRows      int                `json:"total_rows"`
	ValidRows      int                `json:"valid_rows"`
	DuplicateCount int                `json:"duplicate_count"`
	ErrorCount     int                `json:"error_count"`

	// FileDiagnostics are the file-level notices from reading the upload (see
	// ImportUploadResponse.FileDiagnostics). Always present; [] when none.
	FileDiagnostics []contactmodel.Diagnostic `json:"file_diagnostics"`

	// FixedAssignment is present only when the preview request carried
	// assign_circle_ids / assign_tag_ids (issue #2000).
	FixedAssignment *ImportFixedAssignment `json:"fixed_assignment,omitempty"`
}

// RowImportAction specifies what to do with each row
type RowImportAction struct {
	RowIndex int    `json:"row_index" validate:"min=0"`
	Action   string `json:"action" validate:"required,oneof=skip add update"`
}

// ImportConfirmRequest is sent to execute the import
type ImportConfirmRequest struct {
	SessionID string            `json:"session_id" validate:"required"`
	Actions   []RowImportAction `json:"actions" validate:"required,dive"`

	// FieldMappings carries the issue #514 custom-field promotion decisions for
	// this confirm — one entry per discovered X-* property, telling the
	// confirm path to promote it into an existing or newly-created
	// FieldDefinition ("map"/"create") or leave it in passthrough ("ignore").
	// Absent/empty means every discovered X-* property keeps its passthrough
	// default except those whose name matches an existing definition's vcard
	// projection, which auto-promote (the export round-trip guarantee). Only
	// VCF/JSContact/records (VCF-like) sessions consume these — CSV sessions
	// have no discovered properties and send nothing.
	FieldMappings []ImportFieldMapping `json:"field_mappings,omitempty"`

	// AssignCircleIDs / AssignTagIDs (issue #2000): circles/tags every
	// created or updated contact joins, on top of per-row mappings. Same
	// contract as ImportPreviewRequest; accepted by every confirm route that
	// takes this body (CSV, VCF, JSContact, records, shares).
	AssignCircleIDs []string `json:"assign_circle_ids,omitempty" validate:"omitempty,max=50,dive,uuid"`
	AssignTagIDs    []string `json:"assign_tag_ids,omitempty" validate:"omitempty,max=50,dive,uuid"`

	// RowEdits (issue #2186) lets the review step fix a row that failed
	// validation instead of only skipping it. Each edit applies to the named
	// row's parsed contact before the row is re-validated at confirm; a row that
	// still fails validation is skipped and reported in ImportResult.Issues. A
	// row with validation errors and no edit is never imported.
	RowEdits []ImportRowEdit `json:"row_edits,omitempty" validate:"omitempty,max=5000,dive"`
}

// ImportRowEdit is the user's correction to one preview row. A nil field means
// "leave unchanged"; a non-nil empty Email/Phone removes the offending entry.
type ImportRowEdit struct {
	RowIndex  int     `json:"row_index" validate:"min=0"`
	Firstname *string `json:"firstname,omitempty" validate:"omitempty,max=100"`
	Lastname  *string `json:"lastname,omitempty" validate:"omitempty,max=100"`
	Email     *string `json:"email,omitempty" validate:"omitempty,max=254"`
	Phone     *string `json:"phone,omitempty" validate:"omitempty,max=50"`
	// Birthday / Anniversary (issue #2720) repair or clear the row's date.
	// They are parsed like the importer's own (YYYY-MM-DD, --MM-DD, or the
	// legacy DD.MM.YYYY / DD.MM.) and an impossible date is a 400 field error
	// before anything is written. A present empty string clears the date; nil
	// leaves it unchanged. They apply to any row the user imports, not only to
	// rows with validation errors.
	Birthday    *string `json:"birthday,omitempty" validate:"omitempty,max=32"`
	Anniversary *string `json:"anniversary,omitempty" validate:"omitempty,max=32"`
}

// ImportFieldMapping is one decision from the issue #514 wizard step: what to
// do with a discovered X-* vCard/JSContact property during confirm. It
// mirrors the CSV column-mapping wizard's ColumnMapping in spirit — a
// per-property decision that either routes data into a first-class field or
// leaves it untouched — except the target is a FieldDefinition rather than a
// flat contact field, and the default ("ignore") preserves passthrough
// fidelity rather than discarding data.
type ImportFieldMapping struct {
	// PropertyName is the discovered X-* property this decision applies to
	// (matches DiscoveredProperty.Name case-insensitively).
	PropertyName string `json:"property_name" validate:"required"`
	// Action is "ignore" (keep in passthrough, the default), "map" (promote
	// into the FieldDefinition named by FieldDefinitionID), or "create"
	// (promote into a newly-created definition with Label/Type; the key and
	// vcard projection are derived from the property name).
	Action string `json:"action" validate:"required,oneof=ignore map create"`
	// FieldDefinitionID is required when Action == "map": the existing
	// definition (owned by the current user) to promote values into.
	FieldDefinitionID string `json:"field_definition_id"`
	// Label is used when Action == "create": the new definition's display
	// label. Defaults to a title-cased derivation of the property name.
	Label string `json:"label"`
	// Type is used when Action == "create": the new definition's field type.
	// Defaults to "text" (accepts any vCard value).
	Type string `json:"type" validate:"omitempty,oneof=string text number boolean date datetime uri email phone enum"`
}

// ImportResult summarizes what happened during import
type ImportResult struct {
	TotalProcessed int      `json:"total_processed"`
	Created        int      `json:"created"`
	Updated        int      `json:"updated"`
	Skipped        int      `json:"skipped"`
	Errors         []string `json:"errors"`

	// Issues (issue #2187) lists every skipped or failed row with the reason, so
	// the user can fix them without repeating the import. Never omitted: an
	// import with nothing to report returns [] (frontend trap #8).
	Issues []ImportRowIssue `json:"issues"`
}

// ImportRowIssue is one row that was not (fully) imported. Row is 1-based, the
// same numbering as the "Row N:" prefix in ImportResult.Errors. Status is
// "skipped", "failed" or (issue #2741) "warning": a row that DID import but
// lost something (an invalid birthday/anniversary was dropped); warning rows
// are counted as Created/Updated, never as Skipped or in Errors. The Contact*
// fields echo what the row held so the report can be exported as a CSV and the
// row found in the source file.
type ImportRowIssue struct {
	Row    int    `json:"row"`
	Name   string `json:"name"`
	Email  string `json:"email"`
	Phone  string `json:"phone"`
	Status string `json:"status"`
	Reason string `json:"reason"`
	// Concept is the stable key clients localize a "warning" issue by
	// ("birthday" or "anniversary", the same token as the preview
	// diagnostic's concept, or ImportConceptNotCarried). Empty (and omitted)
	// for skipped/failed issues.
	Concept string `json:"concept,omitempty"`
	// Field and Value name the value a "not_carried" warning is about. Value is
	// contact data and is never persisted (storedImportIssues).
	Field string `json:"field,omitempty"`
	Value string `json:"value,omitempty"`
}

// ImportSession stores temporary import data server-side (not persisted to DB)
type ImportSession struct {
	ID        string
	UserID    uint
	Headers   []string
	Rows      [][]string
	CreatedAt time.Time
	ExpiresAt time.Time
	// Cached preview data (set after PreviewImport is called)
	Mappings      []ColumnMapping
	PreviewRows   []ImportRowPreview
	PreviewCached bool
}

// EntityCSVRestoreIssue is one per-row outcome that was not a clean restore
// (issue #2300). Category is "skipped" (an id the account already owns, or a
// row an earlier run already restored), "unsupported" (a missing dependency: a
// contact or field definition that is not in the account) or "invalid" (a row
// that fails the same validation as a REST write).
type EntityCSVRestoreIssue struct {
	Record   string `json:"record"`
	Field    string `json:"field"`
	Category string `json:"category"`
	Message  string `json:"message"`
}

// EntityCSVRestoreResponse is returned by POST /import/entities/csv.
type EntityCSVRestoreResponse struct {
	EntitiesCreated    int                     `json:"entities_created"`
	LinksCreated       int                     `json:"links_created"`
	FieldValuesCreated int                     `json:"field_values_created"`
	Issues             []EntityCSVRestoreIssue `json:"issues"`
}

// ImportCancelRequest is the body of POST /contacts/import/cancel (issue
// #2664): discard the caller's own unconfirmed CSV/VCF/JSContact/records
// import session.
type ImportCancelRequest struct {
	SessionID string `json:"session_id" validate:"required"`
}

// DiagnosticsOrEmpty returns d, or an empty non-nil slice when d is nil, so a
// "never null" response field marshals as [] (frontend trap #8).
func DiagnosticsOrEmpty(d []contactmodel.Diagnostic) []contactmodel.Diagnostic {
	if d == nil {
		return []contactmodel.Diagnostic{}
	}
	return d
}
