package models

import "mycorrhizal/contactmodel"

// ContactMergeFieldConflict is one field where the keep and merge contacts
// disagree and a user decision is required. Covers three kinds of conflict:
// a scalar Contact field (Field is the fixed snake_case key from
// contact_merge_service.go's mergeScalarFields, e.g. "firstname"); a typed
// custom-field value (Field is the FieldDefinition.ID UUID, since FieldValue
// rows -- unlike every other association -- cannot be unioned: the schema
// allows only one value per field per contact); or a CadencePolicy (T107,
// Field is the fixed key "cadence_policy", for the same one-per-contact
// reason as FieldValue). The first two are disambiguated by kind via
// separate slices on ContactMergeResolution (Conflicts vs
// FieldValueConflicts); CadencePolicy's is appended into Conflicts itself
// (services.ComputeCadencePolicyConflict) rather than getting a third slice,
// specifically so the frontend's existing generic conflict UI renders it
// with no changes -- Field's value, not which slice it's in, is what
// actually distinguishes a CadencePolicy conflict from a scalar one.
// ContactMergeNotCarried is one value from the merged-away contact that the
// merge could not carry onto the keeper because the keeper already holds a
// conflicting value. Field is the stable field key (for example
// "pronouns" or "passthrough.vcard.X-CLUB"); Value is the loser's value.
type ContactMergeNotCarried struct {
	Field string `json:"field"`
	Value string `json:"value"`
}

type ContactMergeFieldConflict struct {
	Field       string `json:"field"`
	Label       string `json:"label"`
	KeeperValue string `json:"keeper_value"`
	LoserValue  string `json:"loser_value"`
	// Sensitivity is the custom field definition's tier (FieldValue conflicts
	// only; empty means normal). It keeps protected values out of the merge
	// note (issue #4373) and is not part of the wire shape.
	Sensitivity string `json:"-"`
}

// ContactMergeResolution is the pure (no DB access, beyond FieldValueConflicts
// which is computed separately -- see ComputeFieldValueConflicts) computed
// outcome of merging two contacts' field-level data: the multi-valued unions
// (deduplicated), the non-conflicting scalar outcomes, and the conflict sets
// the user must resolve. Produced by services.ComputeContactMergeResolution
// and shared verbatim by the preview and commit endpoints so they can never
// compute a different answer for the same pair.
type ContactMergeResolution struct {
	Emails    []ContactEmail   `json:"emails"`
	Phones    []ContactPhone   `json:"phones"`
	Addresses []ContactAddress `json:"addresses"`
	URLs      []ContactURL     `json:"urls"`
	IMPPs     []ContactIMPP    `json:"impps"`
	Circles   []string         `json:"circles"`

	// CardAddresses holds the Card entry for each of Addresses, index for
	// index, so components with no flat column survive the merge (issue
	// #4444). Hidden from the preview JSON.
	CardAddresses []contactmodel.Address `json:"-"`

	// ImppAddresses is the row-aware form of IMPPs (issue #3942): it carries
	// the Card-specific username, contexts, label and preference that the flat
	// ContactIMPP projection cannot express. Hidden from the preview JSON so
	// the wire shape does not change; IMPPs remains the projected flat view.
	ImppAddresses []contactmodel.OnlineService `json:"-"`

	// SocialProfiles and OtherOnlineServices are the merged row arrays for
	// the two Card-only online-service collections (issue #3946). Each is
	// merged only with the same array on the other contact. Hidden from the
	// preview JSON; ApplyContactMergeResolution assigns them to keeper.Card.
	SocialProfiles      []contactmodel.OnlineService `json:"-"`
	OtherOnlineServices []contactmodel.OnlineService `json:"-"`

	// AddedOnlineServices records the rows copied from the merged-away
	// contact into SocialProfiles/OtherOnlineServices, so the merge note can
	// name them without re-deriving provenance. Hidden from the preview JSON.
	AddedOnlineServices []contactmodel.OnlineService `json:"-"`

	// ResolvedScalars holds every scalar field's outcome that did NOT need a
	// user decision: keyed same as Conflicts[i].Field. Includes fields where
	// both sides already agreed (value unchanged) so the map is a complete
	// record of every scalar's post-merge value, not just the changed ones.
	ResolvedScalars map[string]string `json:"resolved_scalars"`

	// Conflicts is empty when nothing needs a user decision -- in a real
	// duplicate pair this is typically a handful of fields and often zero,
	// since duplicates usually arise from one sparse record and one full one.
	Conflicts []ContactMergeFieldConflict `json:"conflicts"`

	// FieldValueConflicts is the FieldValue-specific conflict set (see
	// ContactMergeFieldConflict's doc comment). Computed separately by
	// services.ComputeFieldValueConflicts since it requires a DB read, unlike
	// every other part of this struct.
	FieldValueConflicts []ContactMergeFieldConflict `json:"field_value_conflicts"`

	// NotCarried lists Card-only loser values that could not be merged because
	// the keeper holds a conflicting value (issue #4091). Surfaced as the
	// top-level not_carried array on the preview and merge responses so the
	// preview response's resolution object stays unchanged.
	NotCarried []ContactMergeNotCarried `json:"-"`
}

// NormalizeNilSlices replaces every nil list with an empty one so the wire form
// is always `[]`, never `null` (Go nil slices marshal as null; issue #2604 --
// strict clients such as the Android Moshi adapter reject null for a list).
// Call it on the response copy only: Apply paths keep their own nil semantics.
func (r *ContactMergeResolution) NormalizeNilSlices() {
	if r.Emails == nil {
		r.Emails = []ContactEmail{}
	}
	if r.Phones == nil {
		r.Phones = []ContactPhone{}
	}
	if r.Addresses == nil {
		r.Addresses = []ContactAddress{}
	}
	if r.URLs == nil {
		r.URLs = []ContactURL{}
	}
	if r.IMPPs == nil {
		r.IMPPs = []ContactIMPP{}
	}
	if r.Circles == nil {
		r.Circles = []string{}
	}
	if r.Conflicts == nil {
		r.Conflicts = []ContactMergeFieldConflict{}
	}
	if r.FieldValueConflicts == nil {
		r.FieldValueConflicts = []ContactMergeFieldConflict{}
	}
	if r.NotCarried == nil {
		r.NotCarried = []ContactMergeNotCarried{}
	}
}

// ContactMergeAssociationCounts is how many rows of each association type the
// loser contact holds. Used two ways: the preview response ("this will merge
// N notes, M edges, ...", computed pre-merge) and the commit audit note
// (computed pre-merge inside the same transaction, so it reflects exactly
// what RepointContactAssociations is about to move).
type ContactMergeAssociationCounts struct {
	Notes                   int64 `json:"notes"`
	Activities              int64 `json:"activities"`
	Reminders               int64 `json:"reminders"`
	ReminderCompletions     int64 `json:"reminder_completions"`
	RelationshipEdges       int64 `json:"relationship_edges"`
	HouseholdMemberships    int64 `json:"household_memberships"`
	CircleMemberships       int64 `json:"circle_memberships"`
	Tags                    int64 `json:"tags"`
	LifeEvents              int64 `json:"life_events"`               // loser is the subject (entity_id)
	LifeEventReferences     int64 `json:"life_event_references"`     // loser appears in someone else's RelatedEntityIDs
	ConversationAgendaItems int64 `json:"conversation_agenda_items"` // agenda items keyed to the loser (entity_id)
	GiftItems               int64 `json:"gift_items"`                // gift records keyed to the loser (entity_id)
	FieldValues             int64 `json:"field_values"`
	ContactSyncLinks        int64 `json:"contact_sync_links"` // discarded, not re-pointed

	// T107: previously fell through services.DeleteContactAssociations and were
	// silently destroyed on every merge -- now all re-pointed (or, for
	// CadencePolicies, adopted/resolved as a conflict). See
	// services.RepointContactAssociations.
	Attachments         int64 `json:"attachments"`
	Preferences         int64 `json:"preferences"`
	ExternalIdentities  int64 `json:"external_identities"`
	ExternalActivities  int64 `json:"external_activities"`
	CadencePolicies     int64 `json:"cadence_policies"`      // 0 or 1 -- at most one per contact
	ReachOutSuggestions int64 `json:"reach_out_suggestions"` // issue #177

	// DataDecayPolicies (issue #352): same one-per-contact shape and conflict
	// handling as CadencePolicies (data_decay_policies' partial unique index
	// on (user_id, entity_id) is the identical constraint) -- see
	// services.ComputeDataDecayPolicyConflict/repointDataDecayPolicy.
	DataDecayPolicies int64 `json:"data_decay_policies"` // 0 or 1 -- at most one per contact
}

// ContactMergeRequest is the DTO for both merge endpoints. KeepID survives;
// MergeID is absorbed and (commit only) soft-deleted. Resolutions is read
// only by the commit endpoint (POST /contacts/merge) -- a field->chosen-value
// map covering both scalar conflicts (keyed by fixed field name) and
// FieldValue conflicts (keyed by FieldDefinition.ID); the two key spaces
// don't collide in practice, so one flat map keeps the frontend simple.
// Ignored (may be omitted) on the preview endpoint.
//
// KeepID == MergeID is checked in the controller, not via a validate tag --
// same reasoning RelationshipEdgeInput's doc comment gives: this codebase has
// no existing precedent for required_without/excluded_with/nefield, and a
// controller-level check gives a much more precise per-field error.
type ContactMergeRequest struct {
	KeepID      uint              `json:"keep_id" validate:"required,gt=0"`
	MergeID     uint              `json:"merge_id" validate:"required,gt=0"`
	Resolutions map[string]string `json:"resolutions,omitempty"`
}

// ContactMergePreviewResponse is the response for POST /contacts/merge/preview.
type ContactMergePreviewResponse struct {
	KeepID            uint                          `json:"keep_id"`
	MergeID           uint                          `json:"merge_id"`
	Resolution        ContactMergeResolution        `json:"resolution"`
	AssociationCounts ContactMergeAssociationCounts `json:"association_counts"`
	// NotCarried is the additive array of Card-only loser values that could not
	// be merged (issue #4091). Always an array, never null.
	NotCarried []ContactMergeNotCarried `json:"not_carried"`
}
