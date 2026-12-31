package models

import (
	"encoding/json"
	"time"

	"mycorrhizal/contactmodel"
)

// The account bundle (issue #1259, ADR 0028 Decision 3) is the full-fidelity,
// re-importable, per-user export of everything the app stores, shaped after
// services.ImportSourcePlan so the same import engine can land it. It is the
// user's own data going to the user's own destination (another server, a fresh
// local profile, a file), so — like the flat CSV export (issue #861) — it
// includes every sensitivity level and `status: suggested` rows with no
// include_sensitive opt-in. Withholding there would be silent data loss.
//
// Every entity carries its stable portable ID: contacts by vcard_uid, UUID-PK
// entities by their UUID primary key, activities by Activity.UUID, and
// notes/reminders/reminder_completions by their uuid column (migration 000067,
// issue #1260). Cross-entity references use those stable IDs, never uint PKs,
// so the bundle is independent of the destination's row ids.
const (
	// AccountBundleFormat is the `format` discriminator a client must check
	// before treating a file as a bundle.
	AccountBundleFormat = "mycorrhizal-account"
	// AccountBundleVersion is the only bundle version `mycorrhizal` import
	// accepts; any other value is rejected 422.
	AccountBundleVersion = 1
)

// AccountBundle is the top-level wire document. The response body carries the
// same shape written to a file by the Android "Export account bundle" flow.
type AccountBundle struct {
	Format     string    `json:"format"`
	Version    int       `json:"version"`
	ExportedAt time.Time `json:"exported_at"`
	// SelfContactUID is the vcard_uid of the account's "Me" self contact
	// (users.self_contact_vcard_uid, T90; issue #1375), which is also one of
	// plan.contacts. Additive and optional: absent when the source had no self
	// contact, and on any bundle written before the field existed. Import lands
	// that contact ONTO the destination's own self contact rather than creating
	// a second "Me". Top level rather than inside plan because plan holds only
	// entity collections.
	SelfContactUID string `json:"self_contact_uid,omitempty"`
	// TimeFormat is the account's 12/24-hour preference (users.time_format,
	// issue #1830). Additive and optional: absent on a bundle written before
	// the field existed (the importer then leaves the destination alone, i.e.
	// auto for a fresh account). Import applies it only while the destination
	// is still on auto, so it never overwrites a choice made on the destination.
	TimeFormat string `json:"time_format,omitempty"`
	// HideEmptyFields is the account-wide hide-empty display default
	// (users.hide_empty_fields, issue #1997). Additive and optional: absent
	// (false) on a bundle written before the field existed. Import adopts a
	// true value only while the destination is still on the default (off), so
	// it never overwrites a choice made on the destination.
	HideEmptyFields bool `json:"hide_empty_fields,omitempty"`
	// BirthdayFilterMode is the account's upcoming-birthdays filter mode
	// (users.birthday_filter_mode, issue #3441): include or exclude; absent
	// for "all" and on any bundle written before the field existed. The
	// selected circles are the plan.circles entries with birthday_filter set.
	// Import adopts it only while the destination is still on "all", so it
	// never overwrites a filter chosen on the destination.
	BirthdayFilterMode string `json:"birthday_filter_mode,omitempty"`
	// ContactsUnprojected says plan.contacts carry stored cards only, with no
	// read-time projections baked in (issue #4415). Additive: absent on older
	// bundles, whose projected copies import strips. Without it, import cannot
	// tell a copy from a value the user wrote that says the same thing.
	ContactsUnprojected bool                      `json:"contacts_unprojected,omitempty"`
	Plan                AccountBundlePlan         `json:"plan"`
	Attachments         []AccountBundleAttachment `json:"attachments"`
	// Images carries every gallery image (activity, note and contact) as its
	// full variant, base64 (ADR 0040 decision 3, issue #2004). Additive to
	// version 1 like self_contact_uid; absent on a bundle written before the
	// field existed. Never omitempty: a client must see [] (frontend trap #8).
	Images  []AccountBundleImage   `json:"images"`
	Omitted AccountBundleOmissions `json:"omitted"`
}

// AccountBundleImage is one gallery image. Owner is the portable id of the
// owning entity: the contact's vcard_uid, or the note's / activity's uuid
// (never a uint primary key). Only the full variant is embedded; the thumbnail
// is regenerated on import. Sensitivity travels as-is: the bundle is the
// owner's full-fidelity export.
type AccountBundleImage struct {
	UUID        string     `json:"uuid"`
	OwnerKind   string     `json:"owner_kind"` // contact | note | activity
	Owner       string     `json:"owner"`
	MIMEType    string     `json:"mime_type"`
	Width       int        `json:"width"`
	Height      int        `json:"height"`
	TakenAt     *time.Time `json:"taken_at"`
	TakenDate   *string    `json:"taken_date"`
	Sensitivity string     `json:"sensitivity"`
	Crop        *ImageCrop `json:"crop"`
	CreatedAt   time.Time  `json:"created_at"`
	// Data is the base64 of the stored full variant. Import never trusts the
	// declared mime_type/width/height: the bytes are re-decoded and re-encoded.
	Data string `json:"data"`
}

// AccountBundleOmissions records what the bundle deliberately did not carry,
// so nothing is dropped silently.
type AccountBundleOmissions struct {
	// Attachments is always true in v1: attachment bytes are not embedded,
	// only their metadata (above) travels.
	Attachments bool `json:"attachments"`
	// PhotosOmitted counts profile photos dropped for exceeding the size cap.
	PhotosOmitted int `json:"photos_omitted"`
	// ImagesOmitted / ImageBytesOmitted count gallery images that did not fit
	// the bundle's size budget (or whose file was missing), so nothing is
	// dropped silently (ADR 0040 decision 3).
	ImagesOmitted     int   `json:"images_omitted"`
	ImageBytesOmitted int64 `json:"image_bytes_omitted"`
}

// AccountBundleAttachment is attachment metadata only — the bytes live on
// disk and are not embedded (ADR 0028 Decision 3).
type AccountBundleAttachment struct {
	ID              uint      `json:"id"`
	ContactVCardUID string    `json:"contact_vcard_uid"`
	OriginalName    string    `json:"original_name"`
	ContentType     string    `json:"content_type"`
	SizeBytes       int64     `json:"size_bytes"`
	CreatedAt       time.Time `json:"created_at"`
}

// AccountBundlePlan is the entity payload, mirroring services.ImportSourcePlan
// and extending it to every user-authored entity the plan did not yet cover.
// Collections are deliberately never nil when marshalled (the DTOs are built
// with make), because the import mapper distinguishes an absent section from
// an empty one nowhere — it just reads zero rows (CLAUDE.md frontend trap #8).
type AccountBundlePlan struct {
	Contacts               []AccountBundleContact            `json:"contacts"`
	Relationships          []AccountBundleRelationship       `json:"relationships"`
	Notes                  []AccountBundleNote               `json:"notes"`
	Reminders              []AccountBundleReminder           `json:"reminders"`
	ReminderCompletions    []AccountBundleReminderCompletion `json:"reminder_completions"`
	Activities             []AccountBundleActivity           `json:"activities"`
	LifeEvents             []AccountBundleLifeEvent          `json:"life_events"`
	Gifts                  []AccountBundleGift               `json:"gifts"`
	Preferences            []AccountBundlePreference         `json:"preferences"`
	ConversationAgenda     []AccountBundleAgendaItem         `json:"conversation_agenda"`
	CadencePolicies        []AccountBundleCadencePolicy      `json:"cadence_policies"`
	DataDecayPolicies      []AccountBundleDataDecayPolicy    `json:"data_decay_policies"`
	Households             []AccountBundleHousehold          `json:"households"`
	Circles                []AccountBundleCircle             `json:"circles"`
	Tags                   []AccountBundleTag                `json:"tags"`
	CustomFieldDefinitions []AccountBundleFieldDefinition    `json:"custom_field_definitions"`
	CustomFieldValues      []AccountBundleFieldValue         `json:"custom_field_values"`
	Occasions              []AccountBundleOccasion           `json:"occasions"`
	OccasionEvents         []AccountBundleOccasionEvent      `json:"occasion_events"`
	// Entities, EntityLinks and EntityFieldValues carry the reusable
	// organisations, places and pets (ADR 0043 decision 7, issue #2300). They
	// are additive to bundle version 1: absent on a bundle written before 1.7
	// (read as none), always written as arrays by the exporter. Live rows
	// only; sensitivity travels as-is (owner backup).
	Entities          []AccountBundleEntity           `json:"entities"`
	EntityLinks       []AccountBundleEntityLink       `json:"entity_links"`
	EntityFieldValues []AccountBundleEntityFieldValue `json:"entity_field_values"`
}

// AccountBundleContact carries the neutral Record (via RecordForContact, never
// RecordFromContact — CLAUDE.md backend trap 3) plus the CRM-local flags with
// no neutral home.
type AccountBundleContact struct {
	UID          string                   `json:"uid"`
	ETag         string                   `json:"etag,omitempty"`
	Gender       string                   `json:"gender,omitempty"`
	Card         contactmodel.Card        `json:"card"`
	CRM          contactmodel.CRMEnvelope `json:"crm"`
	Passthrough  contactmodel.Passthrough `json:"passthrough,omitempty"`
	Archived     bool                     `json:"archived"`
	IsFavorite   bool                     `json:"is_favorite"`
	PhotoOmitted bool                     `json:"photo_omitted,omitempty"`
	// MainImage is the uuid of the contact's main gallery image (the entry in
	// AccountBundle.Images whose owner is this contact); applied after every
	// image lands on import.
	MainImage string `json:"main_image,omitempty"`
	// FieldOverrides / HideEmptyOverride are the owner's per-contact field
	// visibility preferences for this contact (contact_field_overrides, issue
	// #1997): field key -> "show"/"hide", and the per-contact hide-empty
	// override ("show"/"hide"). Cosmetic owner preference data kept OUTSIDE the
	// neutral Card (so never in vCard/JSContact/CardDAV); the bundle is the
	// full-fidelity owner export, so it travels here. Omitted when the contact
	// inherits everything; import validates against the allowlist and drops
	// anything unrecognised.
	FieldOverrides    map[string]string `json:"field_overrides,omitempty"`
	HideEmptyOverride string            `json:"hide_empty_override,omitempty"`
}

// AccountBundleRelationship is one directed edge; the stable IDs are contact
// vcard_uids and the edge keeps its own UUID primary key.
type AccountBundleRelationship struct {
	ID          string                 `json:"id"`
	SourceID    string                 `json:"source_id"`
	TargetID    string                 `json:"target_id"`
	Type        string                 `json:"type"`
	Directional bool                   `json:"directional"`
	Metadata    map[string]interface{} `json:"metadata,omitempty"`
	// StartDate/EndDate carry the edge's period (issue #2001); absent on a
	// bundle exported before then.
	StartDate   *contactmodel.PartialDate `json:"start_date,omitempty"`
	EndDate     *contactmodel.PartialDate `json:"end_date,omitempty"`
	Source      string                    `json:"source"`
	Confidence  float64                   `json:"confidence"`
	Status      string                    `json:"status"`
	Sensitivity string                    `json:"sensitivity"`
}

// AccountBundleNote is one note; contact_uid is the owning contact's vcard_uid
// (Nullable in the model, so optional here).
type AccountBundleNote struct {
	UUID       string    `json:"uuid"`
	ContactUID string    `json:"contact_uid,omitempty"`
	Content    string    `json:"content"`
	Date       time.Time `json:"date"`
}

// AccountBundleReminder is one reminder. ReminderUUID is its own stable ID;
// LifeEventID / OccasionID reference stable IDs of those entities.
type AccountBundleReminder struct {
	UUID                  string     `json:"uuid"`
	ContactUID            string     `json:"contact_uid"`
	Message               string     `json:"message"`
	ByMail                *bool      `json:"by_mail,omitempty"`
	RemindAt              time.Time  `json:"remind_at"`
	Recurrence            string     `json:"recurrence"`
	ReoccurFromCompletion *bool      `json:"reoccur_from_completion,omitempty"`
	Completed             bool       `json:"completed"`
	LastSent              *time.Time `json:"last_sent,omitempty"`
	LifeEventID           *string    `json:"life_event_id,omitempty"`
	OccasionObligationID  *string    `json:"occasion_obligation_id,omitempty"`
}

// AccountBundleReminderCompletion is one completion. ReminderUUID references
// the reminder's stable UUID; ContactUID the subject contact.
type AccountBundleReminderCompletion struct {
	UUID         string    `json:"uuid"`
	ReminderUUID string    `json:"reminder_uuid,omitempty"`
	ContactUID   string    `json:"contact_uid"`
	Message      string    `json:"message"`
	CompletedAt  time.Time `json:"completed_at"`
}

// AccountBundleActivity is one shared activity; attendee_uids are contact
// vcard_uids.
type AccountBundleActivity struct {
	UUID        string    `json:"uuid"`
	Title       string    `json:"title"`
	Description string    `json:"description,omitempty"`
	Location    string    `json:"location,omitempty"`
	Date        time.Time `json:"date"`
	// EndDate is the inclusive last day of a multi-day activity (issue #2006);
	// omitted for a single-day one, so older bundles round-trip unchanged.
	EndDate      *time.Time `json:"end_date,omitempty"`
	Type         string     `json:"type,omitempty"`
	ExternalRef  string     `json:"external_ref,omitempty"`
	AttendeeUIDs []string   `json:"attendee_uids"`
}

// AccountBundleLifeEvent is one life event keyed by its UUID primary key.
type AccountBundleLifeEvent struct {
	ID               string                    `json:"id"`
	EntityID         string                    `json:"entity_id"`
	Type             string                    `json:"type,omitempty"`
	Category         string                    `json:"category,omitempty"`
	Date             *contactmodel.PartialDate `json:"date,omitempty"`
	EndDate          *contactmodel.PartialDate `json:"end_date,omitempty"`
	Description      string                    `json:"description,omitempty"`
	Source           string                    `json:"source,omitempty"`
	RelatedEntityIDs []string                  `json:"related_entity_ids,omitempty"`
	Remind           bool                      `json:"remind"`
}

// AccountBundleGift is one gift keyed by its UUID primary key.
type AccountBundleGift struct {
	ID           string     `json:"id"`
	EntityID     string     `json:"entity_id"`
	Status       string     `json:"status"`
	Occasion     string     `json:"occasion,omitempty"`
	Description  string     `json:"description"`
	URL          string     `json:"url,omitempty"`
	Notes        string     `json:"notes,omitempty"`
	Date         *time.Time `json:"date,omitempty"`
	ValueCents   int64      `json:"value_cents,omitempty"`
	Currency     string     `json:"currency,omitempty"`
	LifeEventID  string     `json:"life_event_id,omitempty"`
	ActivityUUID string     `json:"activity_uuid,omitempty"`
}

// AccountBundlePreference is one preference keyed by its UUID primary key.
type AccountBundlePreference struct {
	ID            string     `json:"id"`
	EntityID      string     `json:"entity_id"`
	Category      string     `json:"category"`
	Key           string     `json:"key,omitempty"`
	Value         string     `json:"value"`
	Level         *string    `json:"level,omitempty"`
	Notes         string     `json:"notes,omitempty"`
	Source        string     `json:"source,omitempty"`
	Confidence    *float64   `json:"confidence,omitempty"`
	LastConfirmed *time.Time `json:"last_confirmed,omitempty"`
	Sensitivity   string     `json:"sensitivity"`
}

// AccountBundleAgendaItem is one conversation-agenda item keyed by its UUID.
type AccountBundleAgendaItem struct {
	ID           string     `json:"id"`
	EntityID     string     `json:"entity_id"`
	Content      string     `json:"content"`
	ReferenceURL string     `json:"reference_url,omitempty"`
	DiscussedAt  *time.Time `json:"discussed_at,omitempty"`
	ActivityUUID string     `json:"activity_uuid,omitempty"`
}

// AccountBundleCadencePolicy is one cadence policy keyed by its UUID.
type AccountBundleCadencePolicy struct {
	ID                 string   `json:"id"`
	EntityID           string   `json:"entity_id"`
	TargetIntervalDays int      `json:"target_interval_days"`
	QualifyingTypes    []string `json:"qualifying_types,omitempty"`
}

// AccountBundleDataDecayPolicy is one data-decay policy keyed by its UUID.
type AccountBundleDataDecayPolicy struct {
	ID             string     `json:"id"`
	EntityID       string     `json:"entity_id"`
	IntervalDays   int        `json:"interval_days"`
	LastVerifiedAt *time.Time `json:"last_verified_at,omitempty"`
	Active         bool       `json:"active"`
}

// AccountBundleHousehold is one household keyed by its UUID, with members keyed
// by contact vcard_uid.
type AccountBundleHousehold struct {
	ID      string                         `json:"id"`
	Name    string                         `json:"name"`
	Type    string                         `json:"type"`
	Address *contactmodel.Address          `json:"address,omitempty"`
	Members []AccountBundleHouseholdMember `json:"members"`
}

// AccountBundleHouseholdMember is one membership in a household.
type AccountBundleHouseholdMember struct {
	MemberVCardUID string `json:"member_vcard_uid"`
	Role           string `json:"role,omitempty"`
	Since          string `json:"since,omitempty"`
	Until          string `json:"until,omitempty"`
}

// AccountBundleCircle is one circle keyed by its UUID, with member vcard_uids.
type AccountBundleCircle struct {
	ID          string   `json:"id"`
	Name        string   `json:"name"`
	Description string   `json:"description"`
	Color       string   `json:"color"`
	MemberUIDs  []string `json:"member_uids"`
	// BirthdayFilter marks the circle as selected in the birthday filter
	// (issue #3441). Additive; absent (false) on older bundles.
	BirthdayFilter bool `json:"birthday_filter,omitempty"`
}

// AccountBundleTag is one tag keyed by its UUID, with tagged contact uid.
type AccountBundleTag struct {
	ID          string   `json:"id"`
	Name        string   `json:"name"`
	ContactUIDs []string `json:"contact_uids"`
}

// AccountBundleFieldDefinition is the custom-field schema half, keyed by its
// UUID. Carried so an imported bundle re-creates the same typed definitions
// rather than inventing an internal-only one per value (the source-import
// engine's default).
type AccountBundleFieldDefinition struct {
	ID          string           `json:"id"`
	Label       string           `json:"label"`
	Key         string           `json:"key"`
	Target      string           `json:"target"`
	Type        string           `json:"type"`
	Constraints FieldConstraints `json:"constraints,omitempty"`
	Projection  string           `json:"projection"`
	Sensitivity string           `json:"sensitivity"`
	Position    int              `json:"position"`
	Group       string           `json:"group"`
	// RetiredAt preserves ADR 0046 retirement state across a bundle restore.
	// Absent (nil) means active, so bundles written before the field existed
	// import as active.
	RetiredAt *time.Time `json:"retired_at,omitempty"`
}

// AccountBundleFieldValue is one custom-field value; the definition is
// referenced by stable ID and the entity by contact vcard_uid.
type AccountBundleFieldValue struct {
	FieldDefinitionID string          `json:"field_definition_id"`
	EntityID          string          `json:"entity_id"`
	Value             json.RawMessage `json:"value"`
}

// AccountBundleOccasion is one occasion obligation keyed by its UUID.
type AccountBundleOccasion struct {
	ID                string `json:"id"`
	EntityID          string `json:"entity_id"`
	Kind              string `json:"kind"`
	Label             string `json:"label"`
	AnchorMonth       *int   `json:"anchor_month,omitempty"`
	AnchorDay         *int   `json:"anchor_day,omitempty"`
	LinkedLifeEventID string `json:"linked_life_event_id,omitempty"`
	LeadTimeDays      int    `json:"lead_time_days"`
	Active            bool   `json:"active"`
	Sensitivity       string `json:"sensitivity"`
	Notes             string `json:"notes,omitempty"`
}

// AccountBundleOccasionEvent is one occasion event keyed by its UUID, with
// attendees keyed by contact vcard_uid.
type AccountBundleOccasionEvent struct {
	ID          string                  `json:"id"`
	Title       string                  `json:"title"`
	StartsAt    time.Time               `json:"starts_at"`
	EndsAt      *time.Time              `json:"ends_at,omitempty"`
	Location    string                  `json:"location,omitempty"`
	Sensitivity string                  `json:"sensitivity"`
	Notes       string                  `json:"notes,omitempty"`
	Attendees   []AccountBundleAttendee `json:"attendees"`
}

// AccountBundleAttendee is one occasion-event attendee.
type AccountBundleAttendee struct {
	EntityID string `json:"entity_id"`
	RSVP     string `json:"rsvp"`
}

// AccountBundleEntity is one reusable entity keyed by its UUID primary key.
// Core is the kind-specific JSON (models.OrganisationCore / PlaceCore /
// PetCore), carried verbatim and re-validated on import.
type AccountBundleEntity struct {
	ID          string          `json:"id"`
	Kind        string          `json:"kind"`
	Name        string          `json:"name"`
	Sensitivity string          `json:"sensitivity"`
	Core        json.RawMessage `json:"core"`
	CreatedAt   time.Time       `json:"created_at"`
	UpdatedAt   time.Time       `json:"updated_at"`
}

// AccountBundleEntityLink is one contact-to-entity link keyed by its UUID. The
// contact is referenced by vcard_uid and the entity by its UUID, never by a
// uint primary key. Start/End are the optional period (ADR 0015/0025).
type AccountBundleEntityLink struct {
	ID              string                    `json:"id"`
	ContactVCardUID string                    `json:"contact_vcard_uid"`
	EntityID        string                    `json:"entity_id"`
	Kind            string                    `json:"kind"`
	Role            string                    `json:"role"`
	RoleLabel       string                    `json:"role_label,omitempty"`
	IsPrimary       bool                      `json:"is_primary"`
	Start           *contactmodel.PartialDate `json:"start,omitempty"`
	End             *contactmodel.PartialDate `json:"end,omitempty"`
	Sensitivity     string                    `json:"sensitivity"`
}

// AccountBundleEntityFieldValue is one custom-field value of an entity; the
// definition (an entity-target FieldDefinition) and the entity are both
// referenced by UUID.
type AccountBundleEntityFieldValue struct {
	FieldDefinitionID string          `json:"field_definition_id"`
	EntityID          string          `json:"entity_id"`
	Value             json.RawMessage `json:"value"`
}
