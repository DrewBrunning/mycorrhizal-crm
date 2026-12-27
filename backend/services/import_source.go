package services

import (
	"context"
	"encoding/json"
	"fmt"
	"maps"
	"slices"
	"strings"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/faults"
	"mycorrhizal/models"
	"mycorrhizal/photostore"

	"github.com/google/uuid"
	"github.com/rs/zerolog/log"
	"gorm.io/gorm"
)

// faultImportSource is the failure-injection seam (issue #434 / #498) for the
// shared source-import engine (Meerkat, Monica, any future mapper). Armed via
// the faults package, it fails the whole import at the transaction boundary:
// every contact and graph entity rolls back, no source-link row survives, and
// a retry re-runs cleanly. The injection test asserts that fail-closed
// outcome. See docs/development/fault-injection.md.
const faultImportSource = "services.import.source"

// This file is the shared source-import framework (issues #351 + #353): one
// transactional engine that applies a mapped ImportSourcePlan — contacts and
// graph entities alike — into the local schema, so a third importer (Monica
// v3, a future Nextcloud/OSM export, ...) is a mapper, not a third pipeline.
//
// Design rules this framework exists to enforce, each pinned by a test:
//
//  1. Contacts land through ApplyRecordToContact (CLAUDE.md backend trap #2:
//     direct field mutation before Create skips BeforeSave and silently drops
//     data). The mappers produce neutral contactmodel.Record values; only the
//     CRM-local flags with no neutral home (Archived/IsFavorite) are set
//     directly afterwards.
//  2. Nothing is dropped silently. Every mapped record that cannot land — or
//     that lands degraded — is named in ImportReport.Issues with its record,
//     field, and category (the #442 diagnostic shape over ADR-0002's tiers).
//  3. A failing record leaves no partial contact: the whole import runs in one
//     transaction, and a contact that fails validation or creation is skipped
//     whole — its dependent graph entities are dropped with a named issue, not
//     silently orphaned.
//  4. Re-running the same import does not duplicate (CON-04 / #459): every
//     row produced is recorded in models.ImportSourceLink keyed by its source
//     identity, and an already-imported row is skipped on re-run.
//
// The existing session-based wizard (import_session.go) is the UI surface for
// CSV/VCF/JSContact/records; source imports bypass it by design (a Meerkat DB
// or Monica snapshot is not a file upload with per-row merge previews yet —
// that is the deferred assistant tickets #549/#550). A future wizard can wrap
// this engine, or feed a plan's contacts through the records pipeline.

// ImportIssue categories — the #442 "which contact, which field, why" shape
// over ADR-0002's two degradation tiers. "invalid" is a record rejected at
// validation (input is not a valid instance), matching ADR-0002's rule that
// error is reserved for non-instances. "skipped" is a deliberate policy
// skip (soft-deleted source row, already imported) — not a fidelity loss,
// and reported distinctly so it is never read as one (#442 item 7's policy
// exclusion).
const (
	ImportIssueCategoryUnsupported = "unsupported" // genuinely unmappable, preserved nowhere
	ImportIssueCategoryLossy       = "lossy"       // mapped but degraded (e.g. a value truncated or flattened)
	ImportIssueCategoryTransformed = "transformed" // mapped with a semantic transformation (e.g. date normalized)
	ImportIssueCategoryInvalid     = "invalid"     // record rejected — cannot be represented at all
	ImportIssueCategorySkipped     = "skipped"     // deliberately not imported (deleted source row, already imported)
)

// ImportIssue is one per-record loss/degradation report. Record names the
// source record ("contact 7 (Jane Doe)"), Field names the source field or
// concept, Category is one of the ImportIssueCategory* tokens.
type ImportIssue struct {
	Record   string `json:"record"`
	Field    string `json:"field"`
	Category string `json:"category"`
	Message  string `json:"message"`
}

// SourceRef identifies one source-system row: System is the source
// ("meerkat", "monica"), ExternalID is the row's identity in that system,
// namespaced per entity kind ("contact/7", "note/12") so kinds never collide
// in the import_source_links ledger.
type SourceRef struct {
	System     string
	ExternalID string
}

// String renders a human-readable record label for issues.
func (s SourceRef) String() string {
	if s.ExternalID == "" {
		return s.System
	}
	return fmt.Sprintf("%s %s", s.System, s.ExternalID)
}

// MappedContact is one mapped source contact: its neutral Record (the
// full-fidelity Card/CRM/Passthrough to land via ApplyRecordToContact) plus
// the CRM-local flags that have no neutral home. PhotoURL/PhotoSource carry an
// external avatar to fetch later (Monica photo/gravatar); the mapping records
// it here because the assistant (#549) is what actually fetches — the backend
// mapping never makes network calls.
type MappedContact struct {
	Ref         SourceRef
	Record      *contactmodel.Record
	Archived    bool
	Favorite    bool
	PhotoURL    string
	PhotoSource string // "photo" | "gravatar" | "" (deferred to the assistant)
	// TargetCloseness (issue #1796): ApplyRecordToContact never writes the
	// target, so a source that carries one (the account bundle) sets it here,
	// already validated against models.TargetClosenessTiers(). nil = none.
	TargetCloseness *string
	// FieldOverrides / HideEmptyOverride (issue #1997; account bundle only) are
	// the owner's per-contact field visibility preferences. Applied only to a
	// contact that is newly created by this import (never onto a merge target,
	// whose own choices stand), after validation against the allowlist: an
	// unrecognised key or state is dropped.
	FieldOverrides    map[string]string
	HideEmptyOverride string
}

// MappedRelationship is one directed relationship edge. Source/Target are the
// SourceRefs of the plan's contacts — direction matters: Type describes the
// source's role relative to the target and only one direction is stored
// (CLAUDE.md domain note). Status defaults to confirmed, Sensitivity to
// normal.
type MappedRelationship struct {
	Ref SourceRef
	// ID, when set, preserves the source's stable edge UUID (the account
	// bundle). Empty for external sources, letting BeforeCreate mint one.
	ID          string
	Source      SourceRef
	Target      SourceRef
	Type        string
	Directional bool
	Status      string
	Sensitivity string
	// Provenance and Confidence preserve the edge's provenance token and score
	// when the source supplies them (the account bundle); empty/zero falls
	// back to the import defaults.
	Provenance string
	Confidence float64
	// Metadata is the edge's free-form metadata (since/until, kind, ...) when
	// the source supplies it (the account bundle, issue #1307). Other sources
	// leave it nil.
	Metadata map[string]interface{}
	// StartDate/EndDate are the edge's period (issue #2001) when the source
	// supplies it (the account bundle).
	StartDate *contactmodel.PartialDate
	EndDate   *contactmodel.PartialDate
}

// MappedNote is one note on a plan contact. UUID, when set, preserves the
// source's stable note identity (the account bundle uses it so a re-export is
// comparable).
type MappedNote struct {
	Ref     SourceRef
	UUID    string
	Contact SourceRef
	Content string
	Date    string // RFC3339-ish; parsed by the engine into the Note's time.Time
}

// MappedActivity is one shared activity with a set of plan contacts.
type MappedActivity struct {
	Ref SourceRef
	// UUID, when set, preserves the source's stable activity identity.
	UUID        string
	Contacts    []SourceRef
	Title       string
	Description string
	Location    string
	Date        string
	// EndDate is the optional inclusive end of a multi-day activity (issue
	// #2006), RFC3339-ish like Date; empty for a single-day activity.
	EndDate     string
	Type        string // Activity.Type (InteractionType*), best-effort
	ExternalRef string
}

// MappedReminder is one reminder on a plan contact. Recurrence uses the local
// vocabulary (once|weekly|monthly|quarterly|six-months|yearly). RemindAt is
// RFC3339-ish.
type MappedReminder struct {
	Ref                   SourceRef
	UUID                  string
	Contact               SourceRef
	Message               string
	RemindAt              string
	Recurrence            string
	ByMail                *bool
	ReoccurFromCompletion *bool
	Completed             bool
	LastSent              *time.Time
	LifeEventID           string
	OccasionObligationID  string
}

// MappedGift is one gift record on a plan contact.
type MappedGift struct {
	Ref         SourceRef
	ID          string
	Contact     SourceRef
	Status      string // idea|purchased|given|received
	Occasion    string
	Description string
	URL         string
	Notes       string
	Date        string
	ValueCents  int64
	Currency    string
	LifeEventID string
	// ActivityUUID references a MappedActivity by its stable UUID.
	ActivityUUID string
}

// MappedPreference is one preference on a plan contact.
type MappedPreference struct {
	Ref           SourceRef
	ID            string
	Contact       SourceRef
	Category      string
	Key           string
	Value         string
	Notes         string
	Level         *string
	Source        string
	Confidence    *float64
	LastConfirmed *time.Time
	Sensitivity   string
}

// MappedHouseholdMember is one membership of a plan contact in a household.
type MappedHouseholdMember struct {
	Contact SourceRef
	Role    string
	Since   string
	Until   string
}

// MappedHousehold is one co-residence grouping.
type MappedHousehold struct {
	Ref     SourceRef
	ID      string
	Name    string
	Type    string // family_unit|roommates|other
	Address *contactmodel.Address
	Members []MappedHouseholdMember
}

// MappedCircle is one social grouping with member plan contacts.
type MappedCircle struct {
	Ref     SourceRef
	ID      string
	Name    string
	Members []SourceRef
	// Description and Color are carried only by the account bundle (issue
	// #1995); other sources leave them empty.
	Description string
	Color       string
	// BirthdayFilter is the account bundle's "selected in the birthday filter"
	// flag (issue #3441); other sources leave it false.
	BirthdayFilter bool
}

// MappedTag is one attribute with tagged plan contacts.
type MappedTag struct {
	Ref      SourceRef
	ID       string
	Name     string
	Contacts []SourceRef
}

// MappedCustomField is one custom-field value on a plan contact. Key is the
// field's stable machine name (a FieldDefinition is created per unique key,
// Label is the human label, Value the contact's value).
type MappedCustomField struct {
	Ref     SourceRef
	Contact SourceRef
	Key     string
	Label   string
	Value   string
	// RawValue, when set, is the already-JSON-encoded value (the account
	// bundle stores typed values as JSON, not a string); it takes precedence
	// over Value.
	RawValue json.RawMessage
	// FieldDefinitionID, when set, is the source's stable definition ID (the
	// account bundle), preserved so the definition round-trips.
	FieldDefinitionID string
}

// ImportSourcePlan is the complete mapped output of one source: every record
// to import plus, implicitly, the issues its mapping produced (mappers append
// to report before returning). All contact references inside are SourceRefs
// the engine resolves to local VCardUIDs.
type ImportSourcePlan struct {
	System   string
	Contacts []MappedContact
	// SelfContact, when its ExternalID is non-empty, names the plan contact
	// that is the source account's "Me" (issue #1375). The engine lands it onto
	// the destination user's own self contact instead of creating a second one.
	SelfContact SourceRef
	// TimeFormat, when non-empty, is the source account's time-format
	// preference (issue #1830; account bundle only). The engine applies it
	// only while the destination user is still on "auto".
	TimeFormat string
	// HideEmptyFields is the source account's hide-empty display default
	// (issue #1997; account bundle only). The engine adopts true only while the
	// destination user is still on the default (off).
	HideEmptyFields bool
	// BirthdayFilterMode is the source account's upcoming-birthdays filter mode
	// (issue #3441; account bundle only): include or exclude, else empty. The
	// engine adopts it, with the circles flagged BirthdayFilter, only while the
	// destination is still on "all".
	BirthdayFilterMode string
	Relationships      []MappedRelationship
	Notes              []MappedNote
	Activities         []MappedActivity
	Reminders          []MappedReminder
	Gifts              []MappedGift
	Preferences        []MappedPreference
	Households         []MappedHousehold
	Circles            []MappedCircle
	Tags               []MappedTag
	CustomFields       []MappedCustomField

	// The account bundle (issue #1259) extends the plan to the remaining
	// user-authored entities the original Meerkat/Monica mappings did not
	// cover. External sources leave these empty.
	FieldDefinitions    []MappedFieldDefinition
	ReminderCompletions []MappedReminderCompletion
	LifeEvents          []MappedLifeEvent
	ConversationAgenda  []MappedConversationAgenda
	CadencePolicies     []MappedCadencePolicy
	DataDecayPolicies   []MappedDataDecayPolicy
	Occasions           []MappedOccasion
	OccasionEvents      []MappedOccasionEvent

	// Reusable entities (issue #2300, ADR 0043 decision 7): bundle-only.
	// Monica and Meerkat leave these empty -- no import path creates or
	// matches an entity from a source's strings.
	Entities          []MappedEntity
	EntityLinks       []MappedEntityLink
	EntityFieldValues []MappedEntityFieldValue

	// Report carries every issue the mapping and the execution produced.
	Report ImportReport
}

// ImportReport is the per-record outcome: created/skipped/failed counts per
// entity kind plus the named issue list (record, field, category).
type ImportReport struct {
	ContactsCreated int
	ContactsUpdated int // merged into an existing local contact (assistant "update" action)
	ContactsSkipped int

	RelationshipsCreated int
	NotesCreated         int
	ActivitiesCreated    int
	RemindersCreated     int
	GiftsCreated         int
	PreferencesCreated   int
	HouseholdsCreated    int
	CirclesCreated       int
	TagsCreated          int
	CustomFieldsCreated  int

	Issues []ImportIssue

	// earlier holds the local ids of contacts this run resolved from an earlier
	// one; deferred photo and main-image work must leave them as they are.
	earlier map[uint]bool
}

// appendIssue records one issue, deduplicating exact repeats within one run
// (the same source row can surface in both the mapping and the execution
// passes).
func (r *ImportReport) appendIssue(issue ImportIssue) {
	for _, existing := range r.Issues {
		if existing == issue {
			return
		}
	}
	r.Issues = append(r.Issues, issue)
}

// SourceContactAction is a per-contact decision from an import assistant's
// review step (issues #549/#550), keyed in the actions map by the plan
// contact's SourceRef.ExternalID. The zero value (Action == "") means "add",
// so a plan with no actions map imports every contact — the behaviour
// ExecuteSourceImport keeps.
type SourceContactAction struct {
	// Action is "" / SourceActionAdd (create), SourceActionSkip (exclude, and
	// drop its dependent graph entities with a named issue), or
	// SourceActionMerge (merge the mapped record into an existing local
	// contact identified by MergeTargetUID).
	Action string
	// MergeTargetUID is the local Contact.VCardUID to merge into; required
	// when Action == SourceActionMerge, ignored otherwise.
	MergeTargetUID string
}

const (
	SourceActionAdd   = "add"
	SourceActionSkip  = "skip"
	SourceActionMerge = "merge"
)

// ExecuteSourceImport applies a mapped plan into a real migrated schema
// (database.InitDB — CLAUDE.md backend trap #1) in one transaction. It
// returns a report with per-record outcomes; a record that fails is named
// with its field and category and leaves nothing behind, and re-running the
// same plan never duplicates (#459). Every contact in the plan is created;
// callers that need per-contact skip/merge decisions use
// ExecuteSourceImportWithActions.
func ExecuteSourceImport(db *gorm.DB, userID uint, plan *ImportSourcePlan) (*ImportReport, error) {
	report, _, err := ExecuteSourceImportWithActions(context.Background(), db, userID, plan, nil, nil)
	return report, err
}

// ExecuteSourceImportWithActions is ExecuteSourceImport plus a per-contact
// action map (SourceRef.ExternalID → SourceContactAction) from an assistant's
// review step. It also returns externalID → local contact ID for every
// contact created or merged, or imported by an earlier run and still there, so
// the caller can attach deferred work (images) to the right rows. Deferred
// work that would change a contact must filter with report.createdOrMerged.
// A nil or empty actions map is identical to ExecuteSourceImport.
//
// ctx cancels the whole import: the run happens in one transaction bound to
// ctx, so cancelling it fails the next statement and rolls everything back —
// the assistants use this for an in-flight "Cancel import" with no partial
// result. progress, when non-nil, is called as the run advances (once per
// contact in pass 1, once per graph entity-kind in pass 2) with a running
// (done, total) so the UI can show a bar.
func ExecuteSourceImportWithActions(ctx context.Context, db *gorm.DB, userID uint, plan *ImportSourcePlan, actions map[string]SourceContactAction, progress func(done, total int)) (*ImportReport, map[string]uint, error) {
	if plan == nil || plan.System == "" {
		return &ImportReport{}, map[string]uint{}, nil
	}
	// Seed the outcome with the mapping's issues so a mapper's named losses
	// (dangling relationships, skipped deleted rows, unmappable photos) are
	// part of the returned report — the execution pass appends to the same
	// list, and appendIssue deduplicates.
	report := &ImportReport{Issues: append([]ImportIssue(nil), plan.Report.Issues...), earlier: map[uint]bool{}}
	refToID := make(map[string]uint, len(plan.Contacts))

	// total = one tick per contact + one per pass-2 entity kind (importGraphKinds).
	total := len(plan.Contacts) + importGraphKinds
	done := 0
	tick := func() {
		done++
		if progress != nil {
			progress(done, total)
		}
	}

	// Issue #498: disk preflight before the one big transaction, so a
	// too-full disk is a clear refusal with the local data untouched rather
	// than an ENOSPC deep in pass 1.
	if spaceErr := preflightImportDiskSpace(db, len(plan.Contacts)); spaceErr != nil {
		return nil, nil, spaceErr
	}

	// Issue #1341: profile-photo files are written to disk inside the
	// transaction (before the owning row's Create), and a rollback cannot
	// unwrite them. Track every file written and, if the transaction does
	// not commit, remove them all — otherwise a failed or cancelled import
	// leaves unreferenced personal photos with no owner row.
	written := &importedPhotoFiles{dir: models.DefaultPhotoDir}
	err := db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		return executeSourceImport(ctx, tx, userID, plan, actions, report, refToID, tick, written)
	})
	if err != nil {
		written.removeAll()
		return nil, nil, err
	}
	// The merged outcome is the return value only — we deliberately do not
	// write it back onto the caller's plan. The async assistants keep running
	// this on a *ImportSourcePlan that a still-finishing fetch goroutine (and
	// a late Preview) may still be reading; mutating it here is a data race
	// (caught by -race in TestMonicaImport_FullControllerFlow). plan.Report
	// stays exactly what the mapper produced.
	return report, refToID, nil
}

// importGraphKinds is the number of pass-2 entity-kind import calls in
// executeSourceImport — used only to size the progress bar's total. Keep in
// sync with the graphKinds slice below.
const importGraphKinds = 19

func executeSourceImport(ctx context.Context, tx *gorm.DB, userID uint, plan *ImportSourcePlan, actions map[string]SourceContactAction, report *ImportReport, refToID map[string]uint, tick func(), written *importedPhotoFiles) error {
	// Issue #434/#498 failure-injection seam: an armed fault fails the whole
	// source import at the transaction boundary — everything rolls back, no
	// partial state, a retry re-runs cleanly. Unarmed this is a nil return.
	if err := faults.Hook(faultImportSource); err != nil {
		return err
	}

	links := loadSourceLinkRows(tx, userID, plan.System)
	imported := linkedRefs(links)
	// ids maps a source row's ExternalID ("life_event/<sourceID>", ...) to the
	// local primary key it landed as (issue #1355). UUID primary keys are
	// globally unique, so a row is never inserted under its source's key --
	// that collided when a bundle was imported into a second account on the
	// same instance.
	ids := importIDMap{}
	if err := rememberEarlierRows(tx, userID, plan, links, ids); err != nil {
		return err
	}
	earlier, err := earlierContacts(tx, userID, plan, links)
	if err != nil {
		return err
	}

	// Pass 1: contacts. refToUID maps each plan contact's SourceRef to the
	// local VCardUID it landed as; graph entities resolve through it.
	// refToID carries the flat contact ID for the entities that key on it
	// (notes, reminders).
	refToUID := make(map[string]string, len(plan.Contacts))
	for i := range plan.Contacts {
		if err := ctx.Err(); err != nil {
			return err
		}
		tick()
		mc := &plan.Contacts[i]
		if imported[mc.Ref.ExternalID] {
			report.ContactsSkipped++
			report.appendIssue(ImportIssue{
				Record:   mc.Ref.String(),
				Field:    "contact",
				Category: ImportIssueCategorySkipped,
				Message:  "already imported in an earlier run",
			})
			// The contact stays as it is, but resolves so that its new notes,
			// images and so on attach.
			if c, ok := earlier[mc.Ref.ExternalID]; ok && actions[mc.Ref.ExternalID].Action != SourceActionSkip {
				refToUID[mc.Ref.ExternalID] = c.VCardUID
				refToID[mc.Ref.ExternalID] = c.ID
				report.earlier[c.ID] = true
			}
			continue
		}

		action := actions[mc.Ref.ExternalID]
		if action.Action == SourceActionSkip {
			report.ContactsSkipped++
			report.appendIssue(ImportIssue{
				Record:   mc.Ref.String(),
				Field:    "contact",
				Category: ImportIssueCategorySkipped,
				Message:  "excluded in the import review step",
			})
			continue
		}

		contact := &models.Contact{UserID: userID}
		models.ApplyRecordToContact(contact, mc.Record, "")
		if contact.VCardUID == "" {
			contact.VCardUID = uuid.New().String()
		}
		contact.Archived = mc.Archived
		contact.IsFavorite = mc.Favorite
		contact.TargetCloseness = mc.TargetCloseness

		if issues := validateMappedContact(contact); len(issues) > 0 {
			report.appendIssue(ImportIssue{
				Record:   mc.Ref.String(),
				Field:    "name",
				Category: ImportIssueCategoryInvalid,
				Message:  strings.Join(issues, "; "),
			})
			continue
		}

		// Issue #1375: the source account's "Me" lands ONTO the destination's
		// own self contact, whatever action the client sent (the Android
		// restore flow forwards suggested actions blindly, so an "add" here
		// must not mint a second "Me"). Only an explicit skip is honoured
		// (above). With no destination self contact the row is created below
		// and becomes the destination's "Me".
		isSelf := plan.SelfContact.ExternalID != "" && mc.Ref.ExternalID == plan.SelfContact.ExternalID
		if isSelf {
			if dest := loadDestinationSelfContact(tx, userID); dest != nil {
				action = SourceContactAction{Action: SourceActionMerge, MergeTargetUID: dest.VCardUID}
				if dest.Photo == "" {
					// The merge path carries no photo, so land the bundle's
					// "Me" photo now; a destination photo is never replaced.
					written.track(persistEmbeddedPhoto(contact, mc, report))
				}
			}
		}

		if action.Action == SourceActionMerge {
			uid, localID, err := mergeSourceContact(tx, userID, plan.System, mc, contact, action.MergeTargetUID, isSelf, report)
			if err != nil {
				return err
			}
			if uid == "" {
				continue // merge target missing/invalid — named on the report
			}
			refToUID[mc.Ref.ExternalID] = uid
			refToID[mc.Ref.ExternalID] = localID
			imported[mc.Ref.ExternalID] = true
			continue
		}

		photoFile := persistEmbeddedPhoto(contact, mc, report)
		written.track(photoFile)

		if err := tx.Create(contact).Error; err != nil {
			// The row did not land, so neither may its photo (issue #1341).
			written.discard(photoFile)
			report.appendIssue(writeFailureIssue(mc.Ref.String(), "contact", err))
			continue
		}
		if err := recordSourceLink(tx, userID, plan.System, mc.Ref.ExternalID,
			models.ImportSourceLinkKindContact, contact.VCardUID); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
		report.ContactsCreated++
		if err := persistImportedFieldOverrides(tx, userID, contact.VCardUID, mc); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
		if isSelf {
			// Importing a bundle that names a self contact counts as marking
			// one (issue #3987): the pointer and the initialized flag move
			// together.
			if err := tx.Model(&models.User{}).Where("id = ?", userID).
				Updates(map[string]any{
					"self_contact_vcard_uid":   contact.VCardUID,
					"self_contact_initialized": true,
				}).Error; err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
				return err
			}
		}
		refToUID[mc.Ref.ExternalID] = contact.VCardUID
		refToID[mc.Ref.ExternalID] = contact.ID
		imported[mc.Ref.ExternalID] = true

		if mc.PhotoURL != "" {
			report.appendIssue(ImportIssue{
				Record:   mc.Ref.String(),
				Field:    "photo",
				Category: ImportIssueCategoryTransformed,
				Message:  "avatar (" + mc.PhotoSource + ") not fetched — the import assistant performs photo downloads",
			})
		}
	}

	// Pass 2: graph entities, resolved through refToUID.
	uidOf := func(record string, ref SourceRef) (string, bool) {
		uid, ok := refToUID[ref.ExternalID]
		if !ok {
			report.appendIssue(ImportIssue{
				Record:   record,
				Field:    ref.ExternalID,
				Category: ImportIssueCategoryUnsupported,
				Message:  "references a contact that was not imported",
			})
			return "", false
		}
		return uid, true
	}
	skipImported := func(record string, ref SourceRef) bool {
		if imported[ref.ExternalID] {
			report.appendIssue(ImportIssue{
				Record:   record,
				Field:    ref.String(),
				Category: ImportIssueCategorySkipped,
				Message:  "already imported in an earlier run",
			})
			return true
		}
		return false
	}

	// Pass 2: graph entity kinds, one per importGraphKinds. Each advances the
	// progress bar; ctx is re-checked between kinds so a cancel rolls back
	// promptly on a large graph.
	graphKinds := []func() error{
		func() error { return importRelationships(tx, userID, plan, imported, uidOf, ids, skipImported, report) },
		func() error {
			return importFieldDefinitions(tx, userID, plan, imported, ids, skipImported, report)
		},
		func() error { return importHouseholds(tx, userID, plan, imported, uidOf, ids, skipImported, report) },
		func() error { return importCircles(tx, userID, plan, imported, uidOf, ids, skipImported, report) },
		func() error { return importTags(tx, userID, plan, imported, uidOf, ids, skipImported, report) },
		func() error { return importPreferences(tx, userID, plan, imported, uidOf, ids, skipImported, report) },
		func() error { return importNotes(tx, userID, plan, imported, refToID, skipImported, report) },
		// Activities before gifts/agenda (both resolve an activity by UUID).
		func() error { return importActivities(tx, userID, plan, imported, uidOf, skipImported, report) },
		func() error {
			return importLifeEvents(tx, userID, plan, imported, uidOf, refToUID, ids, skipImported, report)
		},
		func() error { return importOccasions(tx, userID, plan, imported, uidOf, ids, skipImported, report) },
		// Reminders after life events and occasions: they reference both by
		// (remapped) ID.
		func() error { return importReminders(tx, userID, plan, imported, refToID, ids, skipImported, report) },
		func() error {
			return importOccasionEvents(tx, userID, plan, imported, uidOf, ids, skipImported, report)
		},
		func() error { return importGifts(tx, userID, plan, imported, uidOf, ids, skipImported, report) },
		func() error {
			return importConversationAgenda(tx, userID, plan, imported, uidOf, ids, skipImported, report)
		},
		func() error {
			return importCadencePolicies(tx, userID, plan, imported, uidOf, ids, skipImported, report)
		},
		func() error {
			return importDataDecayPolicies(tx, userID, plan, imported, uidOf, ids, skipImported, report)
		},
		func() error {
			return importReminderCompletions(tx, userID, plan, imported, uidOf, refToID, skipImported, report)
		},
		func() error {
			return importCustomFields(tx, userID, plan, imported, refToUID, ids, skipImported, report)
		},
		// Entities last: links need the contacts (refToUID) and entity field
		// values need the definitions imported above.
		func() error {
			return importEntities(tx, userID, plan, imported, uidOf, ids, skipImported, report)
		},
	}
	for _, importKind := range graphKinds {
		if err := ctx.Err(); err != nil {
			return err
		}
		if err := importKind(); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
		tick()
	}

	// Account-level preference (issue #1830): carry the bundle's time format
	// onto the destination user, but never overwrite a choice the destination
	// already made -- only an account still on "auto" adopts it.
	if plan.TimeFormat != "" && plan.TimeFormat != "auto" {
		if err := tx.Model(&models.User{}).Where("id = ? AND time_format = ?", userID, "auto").
			Update("time_format", plan.TimeFormat).Error; err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
	}

	// Account-level hide-empty default (issue #1997): adopted only while the
	// destination is still on the default, so an import never switches off a
	// choice the destination made.
	if plan.HideEmptyFields {
		if err := tx.Model(&models.User{}).Where("id = ? AND hide_empty_fields = ?", userID, false).
			Update("hide_empty_fields", true).Error; err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
	}

	return nil
}

// persistImportedFieldOverrides stores a newly created contact's bundled field
// visibility overrides (issue #1997). Only entries that pass the same
// allowlist the API enforces are kept -- the importer only ever persists a
// value it validates -- and "inherit" is simply not stored.
func persistImportedFieldOverrides(tx *gorm.DB, userID uint, contactUID string, mc *MappedContact) error {
	in := models.ContactFieldVisibilityInput{Overrides: map[string]string{}}
	for key, state := range mc.FieldOverrides {
		if models.IsContactFieldKey(key) && (state == models.FieldStateShow || state == models.FieldStateHide) {
			in.Overrides[key] = state
		}
	}
	if mc.HideEmptyOverride == models.FieldStateShow || mc.HideEmptyOverride == models.FieldStateHide {
		in.HideEmpty = mc.HideEmptyOverride
	}
	if len(in.Overrides) == 0 && in.HideEmpty == "" {
		return nil
	}
	return ReplaceContactFieldOverrides(tx, userID, contactUID, in)
}

// validateMappedContact runs the shared flat validation after
// ApplyRecordToContact, so a plan contact that cannot exist locally is
// rejected whole with a named issue instead of being half-created.
func validateMappedContact(contact *models.Contact) []string {
	if strings.TrimSpace(contact.Firstname) == "" &&
		strings.TrimSpace(contact.Lastname) == "" &&
		strings.TrimSpace(contact.Nickname) == "" {
		return []string{"contact has no usable name"}
	}
	return ValidateImportedContact(contact)
}

// mergeSourceContact applies a mapped source contact onto an existing local
// contact (the assistant's "update" action). It reuses the same flat and
// Card-only merge machinery every file-based import "update" runs
// (MergeImportedContact / MergeCardOnlyMembers + CreateMergeNote, see
// import_session.go), so a source import merges the way the rest of the app
// does: Card-only content (PersonalInfo + metadata, notes, keywords,
// anniversaries, pronouns, media, passthrough) is carried by the shared
// function, and only values it could not carry are reported as lossy
// (issues #4091, #4092, #4095).
//
// Returns the existing contact's VCardUID and local ID on success so pass 2
// resolves graph entities onto it; returns "" (with a named issue, no error)
// when the merge target cannot be found or saved, so the row is skipped and
// the transaction continues.
func mergeSourceContact(tx *gorm.DB, userID uint, system string, mc *MappedContact, incoming *models.Contact, targetUID string, self bool, report *ImportReport) (string, uint, error) {
	targetUID = strings.TrimSpace(targetUID)
	if targetUID == "" {
		report.appendIssue(ImportIssue{
			Record:   mc.Ref.String(),
			Field:    "contact",
			Category: ImportIssueCategoryInvalid,
			Message:  "update requested but no existing contact was identified",
		})
		return "", 0, nil
	}

	var existing models.Contact
	if err := tx.Where("user_id = ? AND vcard_uid = ?", userID, targetUID).First(&existing).Error; err != nil {
		report.appendIssue(ImportIssue{
			Record:   mc.Ref.String(),
			Field:    "contact",
			Category: ImportIssueCategoryInvalid,
			Message:  "update target contact was not found",
		})
		return "", 0, nil //nolint:nilerr // a missing target is a row-level import issue, not a fatal transaction error
	}

	var notCarried []models.ContactMergeNotCarried
	if self {
		// The bundle's "Me" is the user's own full-fidelity record. Its
		// Card-only members merge through the shared function (once; the flat
		// merge below does not call it again), and no audit note is written
		// for what is a restore rather than a dedupe decision.
		notCarried = carrySelfNeutralMembers(&existing, incoming)
	}

	label := system
	if len(label) > 0 {
		label = strings.ToUpper(label[:1]) + label[1:]
	}
	if self {
		existing.IsFavorite = existing.IsFavorite || mc.Favorite
	} else if err := CreateMergeNote(tx, userID, existing.ID, &existing, incoming, label); err != nil { // # pragma: no cover — defensive: a healthy notes table does not fail this insert
		log.Error().Err(err).Str("record", mc.Ref.String()).Msg("import: merge note could not be recorded")
		report.appendIssue(ImportIssue{
			Record:   mc.Ref.String(),
			Field:    "contact",
			Category: ImportIssueCategoryLossy,
			Message:  "merge note could not be recorded",
		})
	}

	// Issue #1796: ApplyRecordToContact never writes the target, so a merge fills
	// it only when the existing contact has none.
	if existing.TargetCloseness == nil {
		existing.TargetCloseness = mc.TargetCloseness
	}

	if self {
		// Card-only merge already ran above via carrySelfNeutralMembers; only
		// the flat merge remains so the shared function runs exactly once.
		mergeImportedFlatFields(&existing, incoming)
	} else {
		notCarried = MergeImportedContact(&existing, incoming)
	}
	if err := tx.Save(&existing).Error; err != nil { // # pragma: no cover — defensive: the row was just loaded from a healthy migrated schema
		report.appendIssue(writeFailureIssue(mc.Ref.String(), "contact", err))
		return "", 0, nil
	}
	for _, item := range notCarried {
		report.appendIssue(ImportIssue{
			Record:   mc.Ref.String(),
			Field:    item.Field,
			Category: ImportIssueCategoryLossy,
			Message:  item.Field + " not carried over: " + item.Value,
		})
	}

	if err := recordSourceLink(tx, userID, system, mc.Ref.ExternalID,
		models.ImportSourceLinkKindContact, existing.VCardUID); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
		return "", 0, err
	}
	report.ContactsUpdated++
	return existing.VCardUID, existing.ID, nil
}

// loadDestinationSelfContact returns the user's live "Me" contact (the row
// users.self_contact_vcard_uid names), or nil when the pointer is unset or
// dangling (soft-deleted or foreign).
func loadDestinationSelfContact(tx *gorm.DB, userID uint) *models.Contact {
	var user models.User
	if err := tx.Select("id", "self_contact_vcard_uid").First(&user, userID).Error; err != nil || user.SelfContactVCardUID == nil || *user.SelfContactVCardUID == "" {
		return nil
	}
	var contact models.Contact
	if err := tx.Where("user_id = ? AND vcard_uid = ?", userID, *user.SelfContactVCardUID).First(&contact).Error; err != nil {
		return nil
	}
	return &contact
}

// carrySelfNeutralMembers merges the bundle self contact's Card-only members
// onto the destination's "Me" through the shared Card-only merge (issues #4091,
// #4095), so PersonalInfo metadata (sensitivity/favorite/notes/provenance),
// notes, keywords, anniversaries, pronouns, media and passthrough travel with
// their entries and nothing the destination holds is overwritten. It also
// keeps the existing profile-photo rule: adopt the bundle's photo only when
// the destination has none. Returns the conflicting values not carried so the
// caller can report them as lossy.
func carrySelfNeutralMembers(existing, incoming *models.Contact) []models.ContactMergeNotCarried {
	notCarried := MergeCardOnlyMembers(existing, incoming)
	if existing.Photo == "" && incoming.Photo != "" {
		existing.Photo, existing.PhotoThumbnail = incoming.Photo, incoming.PhotoThumbnail
	}
	return notCarried
}

// persistEmbeddedPhoto lands a plan contact's embedded (`data:` URI) profile
// photo on disk and in the flat photo/photo_thumbnail columns (issue #1308).
//
// ApplyRecordToContact is called with photoDir "" by the import engine, which
// skips photo persistence; without this step the photo survives only as a
// data: entry inside the stored Card, the list/thumbnail views (which read the
// flat columns) show nothing, and Contact.mergeMedia deliberately drops that
// entry on the next plain save — permanent loss (CLAUDE.md backend trap #3,
// ADR 0012 INV-D8). Same pipeline as ConfirmVCF: extractPhotoFromRecord +
// photostore.SaveContactPhoto into the configured profile-photo directory.
//
// A remote http(s) photo URI is left alone: it is the transient reference the
// ingesting caller downloads later (INV-D8), and this pass never makes network
// calls. An embedded photo that cannot be persisted is named on the report as
// a transformed field rather than dropped silently.
//
// It returns the photo file name it wrote (relative to the photo directory),
// or "" when nothing was written, so the caller can remove it if the owning
// row is never committed (issue #1341).
func persistEmbeddedPhoto(contact *models.Contact, mc *MappedContact, report *ImportReport) string {
	if mc.Record == nil {
		return ""
	}
	var uri string
	for _, m := range mc.Record.Card.Media {
		if m.Kind == "photo" {
			uri = m.URI
			break
		}
	}
	if !strings.HasPrefix(uri, "data:") {
		return ""
	}
	issue := func(msg string) {
		report.appendIssue(ImportIssue{
			Record:   mc.Ref.String(),
			Field:    "photo",
			Category: ImportIssueCategoryTransformed,
			Message:  msg,
		})
	}
	data, mediaType, _ := extractPhotoFromRecord(mc.Record)
	if len(data) == 0 {
		issue("embedded photo could not be decoded and was not imported")
		return ""
	}
	photoDir := models.DefaultPhotoDir
	if photoDir == "" {
		issue("embedded photo was not imported: no profile-photo directory is configured")
		return ""
	}
	path, thumbnail, err := photostore.SaveContactPhoto(data, mediaType, photoDir)
	if err != nil {
		issue("embedded photo could not be saved and was not imported: " + err.Error())
		return ""
	}
	contact.Photo = path
	contact.PhotoThumbnail = thumbnail
	return path
}

// importedPhotoFiles records the profile-photo files an import wrote so they
// can be removed when the transaction that owns them does not commit
// (issue #1341).
type importedPhotoFiles struct {
	dir   string
	files []string
}

func (w *importedPhotoFiles) track(name string) {
	if name != "" {
		w.files = append(w.files, name)
	}
}

// discard removes one tracked file (its row failed to insert).
func (w *importedPhotoFiles) discard(name string) {
	if name == "" {
		return
	}
	w.remove(name)
	for i, f := range w.files {
		if f == name {
			w.files = append(w.files[:i], w.files[i+1:]...)
			break
		}
	}
}

// removeAll removes every tracked file (the transaction rolled back).
func (w *importedPhotoFiles) removeAll() {
	for _, f := range w.files {
		w.remove(f)
	}
	w.files = nil
}

func (w *importedPhotoFiles) remove(name string) {
	if err := photostore.RemoveContactPhoto(w.dir, name); err != nil { // # pragma: no cover — removing a file this process just wrote; a failure is a filesystem fault
		log.Warn().Err(err).Str("file", name).Msg("could not remove orphaned import photo")
	}
}

// loadSourceLinks returns the set of already-imported external IDs for a
// system and user, so the import can skip without a per-row query.
func loadSourceLinks(tx *gorm.DB, userID uint, system string) map[string]bool {
	return linkedRefs(loadSourceLinkRows(tx, userID, system))
}

// loadSourceLinkRows returns the user's ledger rows for a system.
func loadSourceLinkRows(tx *gorm.DB, userID uint, system string) []models.ImportSourceLink {
	var links []models.ImportSourceLink
	if err := tx.Where("user_id = ? AND system = ?", userID, system).Find(&links).Error; err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
		return nil
	}
	return links
}

func linkedRefs(links []models.ImportSourceLink) map[string]bool {
	out := make(map[string]bool, len(links))
	for _, l := range links {
		out[l.ExternalID] = true
	}
	return out
}

func recordSourceLink(tx *gorm.DB, userID uint, system, externalID, kind, uid string) error {
	return tx.Create(&models.ImportSourceLink{
		UserID:     userID,
		System:     system,
		ExternalID: externalID,
		EntityKind: kind,
		EntityUID:  uid,
	}).Error
}

func importCustomFields(tx *gorm.DB, userID uint, plan *ImportSourcePlan, imported map[string]bool,
	refToUID map[string]string, ids importIDMap, skipImported func(string, SourceRef) bool, report *ImportReport,
) error {
	// One FieldDefinition per unique key; later values reuse it (values key on
	// the definition's ID, and the unique (user, key) index forbids duplicates).
	defByKey := map[string]models.FieldDefinition{}
	for _, f := range plan.CustomFields {
		record := f.Ref.String()
		if skipImported(record, f.Ref) {
			continue
		}
		uid, ok := refToUID[f.Contact.ExternalID]
		if !ok {
			report.appendIssue(ImportIssue{
				Record:   record,
				Field:    f.Contact.ExternalID,
				Category: ImportIssueCategoryUnsupported,
				Message:  "references a contact that was not imported",
			})
			continue
		}
		cacheKey := f.FieldDefinitionID
		if cacheKey == "" {
			cacheKey = "key:" + f.Key
		}
		def, ok := defByKey[cacheKey]
		if !ok {
			// A bundle supplies the definition's stable ID and the definition
			// rows are imported up front; reuse it. External sources leave the
			// ID empty and get one FieldDefinition per unique key, as before.
			if f.FieldDefinitionID != "" {
				resolvedID, ok := ids.resolve(sourceKindFieldDefinition, f.FieldDefinitionID)
				if !ok {
					report.appendIssue(ImportIssue{Record: record, Field: "custom_field." + f.Key, Category: ImportIssueCategoryUnsupported, Message: "references a field definition that was not imported"})
					continue
				}
				if err := tx.Where("user_id = ? AND id = ?", userID, resolvedID).First(&def).Error; err != nil {
					report.appendIssue(ImportIssue{Record: record, Field: "custom_field." + f.Key, Category: ImportIssueCategoryUnsupported, Message: "references a field definition that was not imported"})
					continue
				}
			} else {
				def = models.FieldDefinition{
					UserID:      userID,
					Label:       f.Label,
					Key:         f.Key,
					Target:      models.FieldDefinitionTargetContact,
					Type:        models.FieldTypeText,
					Projection:  "internal-only",
					Sensitivity: models.RelationshipSensitivityNormal,
				}
				if err := tx.Create(&def).Error; err != nil {
					report.appendIssue(writeFailureIssue(record, "custom_field."+f.Key, err))
					continue
				}
			}
			defByKey[cacheKey] = def
		}
		rawValue := f.RawValue
		if len(rawValue) == 0 {
			rawValue, _ = json.Marshal(f.Value)
		}
		fv := models.FieldValue{FieldDefinitionID: def.ID, UserID: userID, EntityID: uid, Value: rawValue}
		if err := tx.Create(&fv).Error; err != nil {
			report.appendIssue(writeFailureIssue(record, "custom_field."+f.Key, err))
			continue
		}
		if err := recordSourceLink(tx, userID, plan.System, f.Ref.ExternalID,
			models.ImportSourceLinkKindCustomField, fmt.Sprintf("id:%d", fv.ID)); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
		report.CustomFieldsCreated++
		imported[f.Ref.ExternalID] = true
	}
	return nil
}

// parseSourceTime parses the timestamp formats the source systems write.
// Meerkat stores DATETIME columns as RFC3339 or "2006-01-02 15:04:05" (its
// gorm/sqlite serialization changed over time); Monica uses RFC3339, with
// date-only strings for events. Returns a zero-time error for anything else,
// which the callers report as an invalid field rather than guessing.
//
// Zone-less assumption (docs/adrs/0015-temporal-semantics.md): time.Parse
// (not ParseInLocation) interprets the two naive layouts — "2006-01-02
// 15:04:05" and the date-only "2006-01-02" — as UTC. That is a stated
// assumption about an import source's missing zone, not a verified fact about
// the source's writer.
func parseSourceTime(s string) (time.Time, error) {
	s = strings.TrimSpace(s)
	if s == "" {
		return time.Time{}, fmt.Errorf("empty time")
	}
	for _, layout := range []string{time.RFC3339, "2006-01-02 15:04:05", "2006-01-02"} {
		if t, err := time.Parse(layout, s); err == nil {
			return t, nil
		}
	}
	return time.Time{}, fmt.Errorf("unrecognized time format %q", s)
}

// -- graph entity importers --------------------------------------------------

// isRelationshipEdgeNaturalKeyConflict reports whether err is the SQLite
// unique-constraint violation of relationship_edges' current-key index: the
// partial index added by migration 000098 (issue #3308), replacing the
// full-tuple index from 000055 (issue #928). Only open-ended duplicates
// collide now.
func isRelationshipEdgeNaturalKeyConflict(err error) bool {
	return strings.Contains(err.Error(), "UNIQUE constraint failed: relationship_edges")
}

func importRelationships(tx *gorm.DB, userID uint, plan *ImportSourcePlan, imported map[string]bool,
	uidOf func(string, SourceRef) (string, bool), ids importIDMap, skipImported func(string, SourceRef) bool, report *ImportReport,
) error {
	for _, rel := range plan.Relationships {
		record := rel.Ref.String()
		if skipImported(record, rel.Ref) {
			continue
		}
		sourceUID, ok := uidOf(record, rel.Source)
		if !ok {
			continue
		}
		targetUID, ok := uidOf(record, rel.Target)
		if !ok {
			continue
		}
		status := rel.Status
		if status == "" {
			status = models.RelationshipStatusConfirmed
		}
		sensitivity := rel.Sensitivity
		if sensitivity == "" {
			sensitivity = models.RelationshipSensitivityNormal
		}
		provenance := rel.Provenance
		if provenance == "" {
			provenance = models.RelationshipSourceImported
		}
		confidence := rel.Confidence
		if confidence == 0 {
			confidence = 1
		}
		edge := models.RelationshipEdge{
			UserID:      userID,
			SourceID:    sourceUID,
			TargetID:    targetUID,
			Type:        rel.Type,
			Directional: rel.Directional,
			Source:      provenance,
			Confidence:  confidence,
			Status:      status,
			Sensitivity: sensitivity,
			Metadata:    rel.Metadata,
			StartDate:   rel.StartDate,
			EndDate:     rel.EndDate,
		}
		if err := tx.Create(&edge).Error; err != nil {
			// A duplicate open-ended edge (same source/target/type already
			// current, whether from an earlier import row or a user-created
			// edge) is not an import failure — the fact is already present, so
			// the extra source row is skipped. The partial unique index is
			// migration 000098 (issue #3308); an ended period does not collide,
			// so a later period imports as its own edge.
			if isRelationshipEdgeNaturalKeyConflict(err) {
				report.appendIssue(ImportIssue{
					Record:   record,
					Field:    "relationship",
					Category: ImportIssueCategorySkipped,
					Message:  "relationship already exists for these contacts",
				})
				continue
			}
			report.appendIssue(writeFailureIssue(record, "relationship", err))
			continue
		}
		if err := recordSourceLink(tx, userID, plan.System, rel.Ref.ExternalID,
			models.ImportSourceLinkKindRelationship, edge.ID); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
		ids.remember(rel.Ref, edge.ID)
		report.RelationshipsCreated++
		imported[rel.Ref.ExternalID] = true
	}
	return nil
}

func importHouseholds(tx *gorm.DB, userID uint, plan *ImportSourcePlan, imported map[string]bool,
	uidOf func(string, SourceRef) (string, bool), ids importIDMap, skipImported func(string, SourceRef) bool, report *ImportReport,
) error {
	for _, hh := range plan.Households {
		record := hh.Ref.String()
		if skipImported(record, hh.Ref) {
			continue
		}
		household := models.Household{
			UserID:  userID,
			Name:    hh.Name,
			Type:    hh.Type,
			Address: hh.Address,
		}
		if err := tx.Create(&household).Error; err != nil {
			report.appendIssue(writeFailureIssue(record, "household", err))
			continue
		}
		for _, member := range hh.Members {
			memberUID, ok := uidOf(record+" member", member.Contact)
			if !ok {
				continue
			}
			if err := tx.Create(&models.HouseholdMember{
				HouseholdID:    household.ID,
				UserID:         userID,
				MemberVCardUID: memberUID,
				Role:           member.Role,
				Since:          member.Since,
				Until:          member.Until,
			}).Error; err != nil {
				report.appendIssue(writeFailureIssue(record, "household.member", err))
			}
		}
		if err := recordSourceLink(tx, userID, plan.System, hh.Ref.ExternalID,
			models.ImportSourceLinkKindHousehold, household.ID); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
		ids.remember(hh.Ref, household.ID)
		report.HouseholdsCreated++
		imported[hh.Ref.ExternalID] = true
	}
	return nil
}

func importCircles(tx *gorm.DB, userID uint, plan *ImportSourcePlan, imported map[string]bool,
	uidOf func(string, SourceRef) (string, bool), ids importIDMap, skipImported func(string, SourceRef) bool, report *ImportReport,
) error {
	// Birthday filter (issue #3441): adopted only while the destination is
	// still on "all", so an import never changes a filter chosen there. The
	// circles are new rows here, so the flag is set as each is created.
	adoptFilter := false
	if plan.BirthdayFilterMode == models.BirthdayFilterModeInclude || plan.BirthdayFilterMode == models.BirthdayFilterModeExclude {
		var destMode string
		if err := tx.Model(&models.User{}).Where("id = ?", userID).Select("birthday_filter_mode").Scan(&destMode).Error; err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
		adoptFilter = destMode == models.BirthdayFilterModeAll
	}
	flagged := 0
	for _, c := range plan.Circles {
		record := c.Ref.String()
		if skipImported(record, c.Ref) {
			continue
		}
		circle := models.Circle{UserID: userID, Name: c.Name, Description: c.Description, BirthdayFilter: adoptFilter && c.BirthdayFilter}
		if models.IsValidCircleColor(c.Color) {
			circle.Color = c.Color
		}
		if err := tx.Create(&circle).Error; err != nil {
			report.appendIssue(writeFailureIssue(record, "circle", err))
			continue
		}
		for _, member := range c.Members {
			memberUID, ok := uidOf(record+" member", member)
			if !ok {
				continue
			}
			if err := tx.Create(&models.CircleMember{CircleID: circle.ID, UserID: userID, MemberVCardUID: memberUID}).Error; err != nil {
				report.appendIssue(writeFailureIssue(record, "circle.member", err))
			}
		}
		if err := recordSourceLink(tx, userID, plan.System, c.Ref.ExternalID,
			models.ImportSourceLinkKindCircle, circle.ID); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
		ids.remember(c.Ref, circle.ID)
		report.CirclesCreated++
		imported[c.Ref.ExternalID] = true
		if circle.BirthdayFilter {
			flagged++
		}
	}
	// Adopt the mode only when at least one selected circle landed, so an
	// "only these circles" filter can never silently hide everyone.
	if adoptFilter && flagged > 0 {
		if err := tx.Model(&models.User{}).Where("id = ? AND birthday_filter_mode = ?", userID, models.BirthdayFilterModeAll).
			UpdateColumn("birthday_filter_mode", plan.BirthdayFilterMode).Error; err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
	}
	return nil
}

func importTags(tx *gorm.DB, userID uint, plan *ImportSourcePlan, imported map[string]bool,
	uidOf func(string, SourceRef) (string, bool), ids importIDMap, skipImported func(string, SourceRef) bool, report *ImportReport,
) error {
	for _, t := range plan.Tags {
		record := t.Ref.String()
		if skipImported(record, t.Ref) {
			continue
		}
		tag := models.Tag{UserID: userID, Name: t.Name}
		if err := tx.Create(&tag).Error; err != nil {
			report.appendIssue(writeFailureIssue(record, "tag", err))
			continue
		}
		for _, contact := range t.Contacts {
			uid, ok := uidOf(record+" contact", contact)
			if !ok {
				continue
			}
			if err := tx.Create(&models.ContactTag{TagID: tag.ID, UserID: userID, ContactVCardUID: uid}).Error; err != nil {
				report.appendIssue(writeFailureIssue(record, "tag.contact", err))
			}
		}
		if err := recordSourceLink(tx, userID, plan.System, t.Ref.ExternalID,
			models.ImportSourceLinkKindTag, tag.ID); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
		ids.remember(t.Ref, tag.ID)
		report.TagsCreated++
		imported[t.Ref.ExternalID] = true
	}
	return nil
}

func importGifts(tx *gorm.DB, userID uint, plan *ImportSourcePlan, imported map[string]bool,
	uidOf func(string, SourceRef) (string, bool), ids importIDMap, skipImported func(string, SourceRef) bool, report *ImportReport,
) error {
	for _, g := range plan.Gifts {
		record := g.Ref.String()
		if skipImported(record, g.Ref) {
			continue
		}
		uid, ok := uidOf(record, g.Contact)
		if !ok {
			continue
		}
		giftLifeEventID := ""
		if g.LifeEventID != "" {
			giftLifeEventID = ids.resolveOrReport(report, record, "gift.life_event_id", sourceKindLifeEvent, g.LifeEventID)
		}
		gift := models.Gift{
			UserID:      userID,
			EntityID:    uid,
			Status:      g.Status,
			Occasion:    g.Occasion,
			Description: g.Description,
			URL:         g.URL,
			Notes:       g.Notes,
			ValueCents:  g.ValueCents,
			Currency:    g.Currency,
			LifeEventID: giftLifeEventID,
			ActivityID:  activityIDByUUID(tx, userID, g.ActivityUUID),
		}
		if g.Date != "" {
			if t, err := parseSourceTime(g.Date); err == nil {
				// A gift date is a calendar day (ADR 0015 amendment): an RFC 3339
				// source value is read in its own offset.
				gift.Date = models.GiftCalendarDayPtr(&t, nil)
			} else {
				report.appendIssue(ImportIssue{
					Record:   record,
					Field:    "gift.date",
					Category: ImportIssueCategoryLossy,
					Message:  "unparseable date dropped, gift imported without it: " + g.Date,
				})
			}
		}
		if err := tx.Create(&gift).Error; err != nil {
			report.appendIssue(writeFailureIssue(record, "gift", err))
			continue
		}
		if err := recordSourceLink(tx, userID, plan.System, g.Ref.ExternalID,
			models.ImportSourceLinkKindGift, gift.ID); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
		ids.remember(g.Ref, gift.ID)
		report.GiftsCreated++
		imported[g.Ref.ExternalID] = true
	}
	return nil
}

func importPreferences(tx *gorm.DB, userID uint, plan *ImportSourcePlan, imported map[string]bool,
	uidOf func(string, SourceRef) (string, bool), ids importIDMap, skipImported func(string, SourceRef) bool, report *ImportReport,
) error {
	for _, p := range plan.Preferences {
		record := p.Ref.String()
		if skipImported(record, p.Ref) {
			continue
		}
		uid, ok := uidOf(record, p.Contact)
		if !ok {
			continue
		}
		source := p.Source
		if source == "" {
			source = models.PreferenceSourceExternal
		}
		sensitivity := p.Sensitivity
		if sensitivity == "" {
			sensitivity = models.RelationshipSensitivityNormal
		}
		pref := models.Preference{
			UserID:        userID,
			EntityID:      uid,
			Category:      p.Category,
			Key:           p.Key,
			Value:         p.Value,
			Level:         p.Level,
			Notes:         p.Notes,
			Source:        source,
			Confidence:    p.Confidence,
			LastConfirmed: p.LastConfirmed,
			Sensitivity:   sensitivity,
		}
		if err := tx.Create(&pref).Error; err != nil {
			report.appendIssue(writeFailureIssue(record, "preference", err))
			continue
		}
		if err := recordSourceLink(tx, userID, plan.System, p.Ref.ExternalID,
			models.ImportSourceLinkKindPreference, pref.ID); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
		ids.remember(p.Ref, pref.ID)
		report.PreferencesCreated++
		imported[p.Ref.ExternalID] = true
	}
	return nil
}

func importNotes(tx *gorm.DB, userID uint, plan *ImportSourcePlan, imported map[string]bool,
	refToID map[string]uint, skipImported func(string, SourceRef) bool, report *ImportReport,
) error {
	for _, n := range plan.Notes {
		record := n.Ref.String()
		if skipImported(record, n.Ref) {
			continue
		}
		contactID, ok := refToID[n.Contact.ExternalID]
		if !ok {
			report.appendIssue(ImportIssue{
				Record:   record,
				Field:    n.Contact.ExternalID,
				Category: ImportIssueCategoryUnsupported,
				Message:  "references a contact that was not imported",
			})
			continue
		}
		date, err := parseSourceTime(n.Date)
		if err != nil {
			report.appendIssue(ImportIssue{Record: record, Field: "note.date", Category: ImportIssueCategoryInvalid, Message: "unparseable date: " + n.Date})
			continue
		}
		note := models.Note{UUID: n.UUID, UserID: userID, Content: n.Content, Date: date, ContactID: &contactID}
		if err := tx.Create(&note).Error; err != nil {
			report.appendIssue(writeFailureIssue(record, "note", err))
			continue
		}
		if err := recordSourceLink(tx, userID, plan.System, n.Ref.ExternalID,
			models.ImportSourceLinkKindNote, fmt.Sprintf("id:%d", note.ID)); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
		report.NotesCreated++
		imported[n.Ref.ExternalID] = true
	}
	return nil
}

// parseActivityEnd resolves a mapped activity's optional end date. An empty
// value is a single-day activity. An unparseable end, or one before the start,
// is reported and the activity imports without a range rather than failing the
// whole record (issue #2006).
func parseActivityEnd(report *ImportReport, record, raw string, start time.Time) *time.Time {
	if raw == "" {
		return nil
	}
	end, err := parseSourceTime(raw)
	if err != nil {
		report.appendIssue(ImportIssue{Record: record, Field: "activity.end_date", Category: ImportIssueCategoryInvalid, Message: "unparseable end date: " + raw})
		return nil
	}
	if models.ActivityEndBeforeStart(start, &end) {
		report.appendIssue(ImportIssue{Record: record, Field: "activity.end_date", Category: ImportIssueCategoryInvalid, Message: "end date precedes the start date: " + raw})
		return nil
	}
	return &end
}

func importActivities(tx *gorm.DB, userID uint, plan *ImportSourcePlan, imported map[string]bool,
	uidOf func(string, SourceRef) (string, bool), skipImported func(string, SourceRef) bool, report *ImportReport,
) error {
	for _, a := range plan.Activities {
		record := a.Ref.String()
		if skipImported(record, a.Ref) {
			continue
		}
		date, err := parseSourceTime(a.Date)
		if err != nil {
			report.appendIssue(ImportIssue{Record: record, Field: "activity.date", Category: ImportIssueCategoryInvalid, Message: "unparseable date: " + a.Date})
			continue
		}
		endDate := parseActivityEnd(report, record, a.EndDate, date)
		var contacts []models.Contact
		for _, ref := range a.Contacts {
			uid, ok := uidOf(record+" attendee", ref)
			if !ok {
				continue
			}
			var c models.Contact
			if err := tx.Where("user_id = ? AND vcard_uid = ?", userID, uid).First(&c).Error; err == nil {
				contacts = append(contacts, c)
			}
		}
		if len(contacts) == 0 {
			report.appendIssue(ImportIssue{Record: record, Field: "activity.attendees", Category: ImportIssueCategoryUnsupported, Message: "no attendee was imported"})
			continue
		}
		activity := models.Activity{
			UUID:        a.UUID,
			UserID:      userID,
			Title:       a.Title,
			Description: a.Description,
			Location:    a.Location,
			Date:        date,
			EndDate:     endDate,
			Type:        a.Type,
			ExternalRef: a.ExternalRef,
		}
		if err := tx.Create(&activity).Error; err != nil {
			report.appendIssue(writeFailureIssue(record, "activity", err))
			continue
		}
		if err := tx.Model(&activity).Association("Contacts").Replace(&contacts); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			report.appendIssue(writeFailureIssue(record, "activity.attendees", err))
		}
		if err := recordSourceLink(tx, userID, plan.System, a.Ref.ExternalID,
			models.ImportSourceLinkKindActivity, activity.UUID); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
		report.ActivitiesCreated++
		imported[a.Ref.ExternalID] = true
	}
	return nil
}

func importReminders(tx *gorm.DB, userID uint, plan *ImportSourcePlan, imported map[string]bool,
	refToID map[string]uint, ids importIDMap, skipImported func(string, SourceRef) bool, report *ImportReport,
) error {
	for _, r := range plan.Reminders {
		record := r.Ref.String()
		if skipImported(record, r.Ref) {
			continue
		}
		contactID, ok := refToID[r.Contact.ExternalID]
		if !ok {
			report.appendIssue(ImportIssue{
				Record:   record,
				Field:    r.Contact.ExternalID,
				Category: ImportIssueCategoryUnsupported,
				Message:  "references a contact that was not imported",
			})
			continue
		}
		remindAt, err := parseSourceTime(r.RemindAt)
		if err != nil {
			report.appendIssue(ImportIssue{Record: record, Field: "reminder.remind_at", Category: ImportIssueCategoryInvalid, Message: "unparseable date: " + r.RemindAt})
			continue
		}
		var lifeEventID, occasionID *string
		if r.LifeEventID != "" {
			if id := ids.resolveOrReport(report, record, "reminder.life_event_id", sourceKindLifeEvent, r.LifeEventID); id != "" {
				lifeEventID = &id
			}
		}
		if r.OccasionObligationID != "" {
			if id := ids.resolveOrReport(report, record, "reminder.occasion_obligation_id", sourceKindOccasion, r.OccasionObligationID); id != "" {
				occasionID = &id
			}
		}
		reminder := models.Reminder{
			UUID:                  r.UUID,
			UserID:                userID,
			Message:               r.Message,
			RemindAt:              remindAt,
			Recurrence:            r.Recurrence,
			ByMail:                r.ByMail,
			ReoccurFromCompletion: r.ReoccurFromCompletion,
			Completed:             r.Completed,
			LastSent:              r.LastSent,
			LifeEventID:           lifeEventID,
			OccasionObligationID:  occasionID,
			ContactID:             &contactID,
		}
		if err := tx.Create(&reminder).Error; err != nil {
			report.appendIssue(writeFailureIssue(record, "reminder", err))
			continue
		}
		if err := recordSourceLink(tx, userID, plan.System, r.Ref.ExternalID,
			models.ImportSourceLinkKindReminder, fmt.Sprintf("id:%d", reminder.ID)); err != nil { // # pragma: no cover — defensive error handling, unreachable in a healthy migrated schema
			return err
		}
		report.RemindersCreated++
		imported[r.Ref.ExternalID] = true
	}
	return nil
}

// removeOrphanedPhoto deletes a photo file that was saved but never attached to
// a contact row (issue #1341), so a failed attach leaves nothing on disk.
func removeOrphanedPhoto(photoDir, name string) {
	if err := photostore.RemoveContactPhoto(photoDir, name); err != nil { // # pragma: no cover — removing a file this process just wrote; failure is a filesystem fault
		log.Warn().Err(err).Str("file", name).Msg("could not remove orphaned import photo")
	}
}

// -- repeated imports ----------------------------------------------------------

// What a repeated import needs from earlier runs (issue #4337, ADR 0053
// decision 2): the rows they created, so that new rows can attach to them.
// Nothing here writes, and nothing deleted is resolved.

// importLookupChunk bounds one IN-list below SQLite's bound-variable limit.
const importLookupChunk = 500

// earlierContacts maps the external id of each plan contact an earlier run
// imported to its live local contact (id and vcard_uid only).
func earlierContacts(tx *gorm.DB, userID uint, plan *ImportSourcePlan, links []models.ImportSourceLink) (map[string]models.Contact, error) {
	uidByRef := ledgerUIDs(links, models.ImportSourceLinkKindContact)
	var uids []string
	for _, mc := range plan.Contacts {
		if uid, ok := uidByRef[mc.Ref.ExternalID]; ok {
			uids = append(uids, uid)
		}
	}
	byUID := make(map[string]models.Contact, len(uids))
	for chunk := range slices.Chunk(uids, importLookupChunk) {
		var found []models.Contact
		if err := tx.Select("id", "vcard_uid").Where("user_id = ? AND vcard_uid IN ?", userID, chunk).Find(&found).Error; err != nil {
			return nil, err
		}
		for _, c := range found {
			byUID[c.VCardUID] = c
		}
	}
	out := make(map[string]models.Contact, len(byUID))
	for ref, uid := range uidByRef {
		if c, ok := byUID[uid]; ok {
			out[ref] = c
		}
	}
	return out, nil
}

// rememberEarlierRows puts into ids the life events, occasions and field
// definitions of this plan that an earlier run created and that still exist, so
// a new gift, reminder or custom-field value can link to them.
func rememberEarlierRows(tx *gorm.DB, userID uint, plan *ImportSourcePlan, links []models.ImportSourceLink, ids importIDMap) error {
	var lifeEvents, occasions, definitions []SourceRef
	for _, r := range plan.LifeEvents {
		lifeEvents = append(lifeEvents, r.Ref)
	}
	for _, r := range plan.Occasions {
		occasions = append(occasions, r.Ref)
	}
	for _, r := range plan.FieldDefinitions {
		definitions = append(definitions, r.Ref)
	}
	for _, kind := range []struct {
		name  string
		model any
		refs  []SourceRef
	}{
		{models.ImportSourceLinkKindLifeEvent, &models.LifeEvent{}, lifeEvents},
		{models.ImportSourceLinkKindOccasion, &models.OccasionObligation{}, occasions},
		{models.ImportSourceLinkKindFieldDefinition, &models.FieldDefinition{}, definitions},
	} {
		uidByRef := ledgerUIDs(links, kind.name)
		var uids []string
		for _, ref := range kind.refs {
			if uid, ok := uidByRef[ref.ExternalID]; ok {
				uids = append(uids, uid)
			}
		}
		live := make(map[string]bool, len(uids))
		for chunk := range slices.Chunk(uids, importLookupChunk) {
			var found []string
			if err := tx.Model(kind.model).Where("user_id = ? AND id IN ?", userID, chunk).Pluck("id", &found).Error; err != nil {
				return err
			}
			for _, id := range found {
				live[id] = true
			}
		}
		for _, ref := range kind.refs {
			if uid := uidByRef[ref.ExternalID]; live[uid] {
				ids.remember(ref, uid)
			}
		}
	}
	return nil
}

// ledgerUIDs maps external id to local key for one ledger kind.
func ledgerUIDs(links []models.ImportSourceLink, kind string) map[string]string {
	out := map[string]string{}
	for _, l := range links {
		if l.EntityKind == kind {
			out[l.ExternalID] = l.EntityUID
		}
	}
	return out
}

// fromEarlierRun reports whether an earlier run imported this contact, so
// deferred work must not change it. A nil report knows of none.
func (r *ImportReport) fromEarlierRun(contactID uint) bool {
	return r != nil && r.earlier[contactID]
}

// createdOrMerged is refToID without the contacts an earlier run imported.
func (r *ImportReport) createdOrMerged(refToID map[string]uint) map[string]uint {
	out := maps.Clone(refToID)
	maps.DeleteFunc(out, func(_ string, id uint) bool { return r.fromEarlierRun(id) })
	return out
}
