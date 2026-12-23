package controllers

import (
	"context"
	"fmt"
	"reflect"
	"strings"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/modelcontextprotocol/go-sdk/mcp"
	"gorm.io/gorm"
)

// MCP tool registry (issue #3350, ADR 0047 section 6).
//
// Every MCP tool is one ToolSpec in mcpToolRegistry(). newMCPServer registers
// tools from that slice and nowhere else, so the set of tools, their scopes
// and the REST operations they mirror are reviewable in one place and
// enforced by mcp_registry_test.go:
//
//   - every Operations entry must exist in backend/openapi.yaml with the
//     declared method and path;
//   - a write spec requires api:write (in addition to mcp), a read spec must
//     not;
//   - every spec has an invocation test that drives Invoke against a fake
//     MCPServices and asserts it was called with the owner and input, so a
//     tool that reaches for *gorm.DB directly cannot pass;
//   - docs/mcp.md's tool table must match the registry (names, kind, served
//     state and operations);
//   - a deliberately mismatched spec fails the suite.
//
// # Adding or serving a tool
//
//  1. Add (or find) the spec below. Declare Operations with the exact
//     OpenAPI operationId, HTTP method and path; RequiredScopes is mcp plus
//     api:write for a write.
//  2. Build it with newMCPToolSpec[In], which derives Input from In (the
//     struct tags are the published JSON schema) and type-erases fn.
//  3. Make fn reach data only through env.Services (extend MCPServices with
//     the shared service the REST controller also calls) and env.UserID.
//  4. Flip Served to true, add the invocation test, and update the docs/mcp.md
//     table row. Until Served is true the spec is registered but is neither
//     listed by tools/list nor callable.
//
// Scope is enforced once per request by the /mcp route (mcp scope) and, for a
// write spec, by the write phase's call wrapper using RequiredScopes; the
// registry only declares it. Sensitivity is declared per spec in Sensitivity.

// MCPToolKind distinguishes a read tool from a write tool.
type MCPToolKind string

const (
	MCPToolRead  MCPToolKind = "read"
	MCPToolWrite MCPToolKind = "write"
)

// MCPSensitivityPolicy declares how a tool treats private/secret data.
type MCPSensitivityPolicy string

const (
	// MCPSensitivityNone: the tool carries no sensitivity-tiered fields.
	MCPSensitivityNone MCPSensitivityPolicy = "none"
	// MCPSensitivityOptIn: private/secret data is withheld unless the input's
	// include_sensitive is true (the REST ?include_sensitive=true contract).
	// For a write tool it governs the response projection only (ADR 0047 s3).
	MCPSensitivityOptIn MCPSensitivityPolicy = "opt_in"
	// MCPSensitivityPrivateCeiling: the output never contains secret data;
	// private data is included only when the input's include_sensitive is true
	// (it raises the ceiling to private, never to secret).
	MCPSensitivityPrivateCeiling MCPSensitivityPolicy = "private_ceiling"
)

// MCPOperation is one REST operation a tool mirrors. Method is upper-case;
// Path is relative to the OpenAPI server URL (/api/v1) and uses {param}
// templating, exactly as written in openapi.yaml.
type MCPOperation struct {
	ID     string
	Method string
	Path   string
}

// MCPToolError is a tool-level failure, reported as an IsError tool result.
// A write phase may attach the REST reason code here (ADR 0047 section 3).
type MCPToolError struct {
	Message string
	// Result and Reason classify the failure in the call history (issue
	// #3351): Result is a models.MCPCall* value ("" records an error) and
	// Reason a stable machine code ("" records tool_error). The Message is
	// never stored. Construct with mcpRefusedf / mcpInvalidf.
	Result string
	Reason string
}

func (e *MCPToolError) Error() string { return e.Message }

func mcpErrorf(format string, args ...any) *MCPToolError {
	return &MCPToolError{Message: fmt.Sprintf(format, args...)}
}

// errMCPToolNotServed is what Invoke returns for a registered-but-unserved
// spec.
var errMCPToolNotServed = mcpErrorf("this tool is not served yet")

// MCPServices is the seam every tool reaches data through: the shared
// services the REST controllers also call. Production uses dbMCPServices; the
// invocation tests inject a fake that records calls. Later phases add the
// shared write services (ADR 0047 section 3) here.
type MCPServices interface {
	SearchPage(userID uint, term string, limit, offset int, includeSensitive bool) (*services.SearchResult, error)
	OwnedContact(userID uint, id int) (*models.Contact, bool)
	ContactDetail(ctx context.Context, userID uint, contact *models.Contact, cfg config.Config, includeSensitive bool, excludedEdgeSensitivities []string) (*models.ContactDetailResponse, error)
	ComposeTimeline(userID uint, q services.TimelineQuery) ([]models.TimelineItem, error)
	OverdueCadences(userID uint, now time.Time) ([]services.OverdueCadence, error)
	// ExportContactMarkdown renders the contact through the shared Markdown
	// renderer. Its signature cannot express the secret tier (issue #3154).
	ExportContactMarkdown(userID uint, contact *models.Contact, photoDir string, includePrivate bool) (*services.ContactMarkdownExport, error)

	// ListContacts is one page of the slim contact list in the REST default
	// (updated_at, id) order, newest first, scoped by userID. next is "" on the
	// last page.
	ListContacts(userID uint, includeArchived bool, cursor *Cursor, limit int) (items []models.ContactSummary, next string, err error)

	// Contact write tools (issue #3352). Each calls the shared write service
	// the REST controller also calls; every one is scoped by userID.
	CreateContact(ctx context.Context, userID uint, cfg config.Config, in models.ContactRecordInput) (*models.Contact, *apperrors.AppError)
	UpdateContact(ctx context.Context, userID uint, cfg config.Config, id uint, ifMatch string, in models.ContactRecordInput) (*models.Contact, *apperrors.AppError)
	SetContactFavorite(userID, id uint, favourite bool) (*models.Contact, *apperrors.AppError)
	// ContactRecord is the REST contact entity shape, projected by
	// includeSensitive (default-deny of private/secret copies).
	ContactRecord(contact *models.Contact, cfg config.Config, includeSensitive bool) models.ContactRecordResponse
	// RunIdempotent is the shared ADR 0010 claim/replay/settle service.
	// Note and activity write tools (issue #3353): the shared note/activity
	// services (services/note_write.go, activity_write.go), scoped by userID.
	CreateNote(ctx context.Context, userID uint, cfg config.Config, in models.NoteInput) (*models.Note, *apperrors.AppError)
	UpdateNote(ctx context.Context, userID uint, cfg config.Config, id uint, ifMatch string, in models.NoteInput) (*models.Note, *apperrors.AppError)
	CreateActivity(ctx context.Context, userID uint, cfg config.Config, in models.ActivityInput) (*models.Activity, *apperrors.AppError)
	UpdateActivity(ctx context.Context, userID uint, cfg config.Config, id uint, ifMatch string, in models.ActivityInput) (*models.Activity, *apperrors.AppError)
	RunIdempotent(now func() time.Time, userID uint, key, tool string, input []byte, fn func() (string, error)) (result string, replayed bool, err error)
}

// MCPToolEnv is the per-request context handed to Invoke: the already
// authenticated owner and the services to act through. It carries no
// *gorm.DB on purpose.
type MCPToolEnv struct {
	UserID   uint
	Cfg      config.Config
	Now      func() time.Time
	Services MCPServices
	// HasScope reports whether the calling credential holds a scope. nil means
	// a session credential, which passes like REST's cookie sessions do.
	HasScope func(scope string) bool
}

// mcpMissingScope returns the first required scope the credential lacks, or "".
func (e MCPToolEnv) mcpMissingScope(required []string) string {
	if e.HasScope == nil {
		return ""
	}
	for _, scope := range required {
		if !e.HasScope(scope) {
			return scope
		}
	}
	return ""
}

// ToolSpec describes one MCP tool. Construct with newMCPToolSpec.
type ToolSpec struct {
	Name        string
	Description string
	Kind        MCPToolKind
	// Operations are the REST operations this capability mirrors. A tool may
	// name more than one when each is documented (create_note).
	Operations []MCPOperation
	// RequiredScopes: mcp for every tool, plus api:write for a write.
	RequiredScopes []string
	Sensitivity    MCPSensitivityPolicy
	// Input is the tool's input struct type; its tags are the JSON schema.
	Input reflect.Type
	// Output is the documented output type; map[string]any for a tool that
	// returns the REST body as a generic JSON object.
	Output reflect.Type
	// Served reports whether the server lists and serves the tool. Unserved
	// specs are registered so the correspondence suite already covers them.
	Served bool
	// Invoke runs the tool for env.UserID. in is a value of type Input.
	Invoke func(ctx context.Context, env MCPToolEnv, in any) (any, *MCPToolError)

	register func(server *mcp.Server, spec ToolSpec, env MCPToolEnv)
}

// newMCPToolSpec derives Input and the type-erased Invoke/registration from
// fn's input type. A nil fn yields a spec whose Invoke reports "not served".
func newMCPToolSpec[In any](s ToolSpec, fn func(ctx context.Context, env MCPToolEnv, in In) (any, *MCPToolError)) ToolSpec {
	s.Input = reflect.TypeFor[In]()
	if s.Output == nil {
		s.Output = reflect.TypeFor[map[string]any]()
	}
	s.Invoke = func(ctx context.Context, env MCPToolEnv, in any) (any, *MCPToolError) {
		typed, ok := in.(In)
		if !ok {
			return nil, mcpErrorf("%s: input must be %s", s.Name, s.Input)
		}
		if fn == nil {
			return nil, errMCPToolNotServed
		}
		return fn(ctx, env, typed)
	}
	s.register = func(server *mcp.Server, spec ToolSpec, env MCPToolEnv) {
		mcp.AddTool(server, &mcp.Tool{Name: spec.Name, Description: spec.Description},
			func(ctx context.Context, _ *mcp.CallToolRequest, in In) (*mcp.CallToolResult, any, error) {
				// The /mcp route enforces only the mcp scope; a write tool also
				// needs api:write (ADR 0047 section 2). Checked here, before
				// the tool runs, so a refusal is recorded as such.
				if missing := env.mcpMissingScope(spec.RequiredScopes); missing != "" {
					terr := mcpRefusedf(MCPReasonScope, "this token does not have the %s scope required for %s", missing, spec.Name)
					mcpNoteToolOutcome(ctx, nil, terr)
					return mcpToolError("%s", terr.Message)
				}
				out, terr := spec.Invoke(ctx, env, in)
				mcpNoteToolOutcome(ctx, out, terr) // call history (issue #3351)
				if terr != nil {
					return mcpToolError("%s", terr.Message)
				}
				if text, ok := out.(mcpMarkdownText); ok {
					return &mcp.CallToolResult{Content: []mcp.Content{&mcp.TextContent{Text: string(text)}}}, nil, nil
				}
				return mcpJSONResult(out)
			})
	}
	return s
}

// registerMCPTools adds every served spec to server. It is the only place a
// tool reaches the server.
func registerMCPTools(server *mcp.Server, specs []ToolSpec, env MCPToolEnv) {
	for _, spec := range specs {
		if spec.Served {
			spec.register(server, spec, env)
		}
	}
}

// mcpServedToolNames lists the served tool names in registry order.
func mcpServedToolNames(specs []ToolSpec) []string {
	var names []string
	for _, s := range specs {
		if s.Served {
			names = append(names, s.Name)
		}
	}
	return names
}

var (
	mcpScopesRead  = []string{models.TokenScopeMCP}
	mcpScopesWrite = []string{models.TokenScopeMCP, models.TokenScopeAPIWrite}
)

// Write-tool inputs (ADR 0047 section 3): the REST body plus idempotency_key
// on creates, if_match on updates and include_sensitive on all. The note and
// activity inputs are provisional until the phase that serves those tools
// finalises them; they are not published while Served is false.

type mcpWriteOptions struct {
	IncludeSensitive bool `json:"include_sensitive,omitempty" audit:"flag" jsonschema:"include private/secret data in the response projection; default false. Does not change the write rules"`
}

type mcpCreateOptions struct {
	mcpWriteOptions
	IdempotencyKey string `json:"idempotency_key,omitempty" jsonschema:"optional key making a retried create replay instead of duplicating"`
}

type mcpUpdateOptions struct {
	mcpWriteOptions
	IfMatch string `json:"if_match,omitempty" jsonschema:"expected revision (ADR 0008); a stale value is refused with the REST 412 reason"`
}

// mcpContactRecordBody is models.ContactRecordInput with every key optional in
// the published schema: the REST body's keys have no omitempty, which the SDK
// would publish as "required" (gender, crm, passthrough), but REST accepts a
// body with only card. The JSON wire shape is identical.
type mcpContactRecordBody struct {
	Gender      string                   `json:"gender,omitempty" jsonschema:"legacy top-level gender sibling; max 100 characters"`
	Card        contactmodel.Card        `json:"card,omitempty" jsonschema:"the neutral contact card (RFC 9553 shape); at least one given name or name.full is required"`
	CRM         contactmodel.CRMEnvelope `json:"crm,omitempty" jsonschema:"CRM-only fields (circles, how we met, periods, ...)"`
	Passthrough contactmodel.Passthrough `json:"passthrough,omitempty" jsonschema:"lossless carry-through of unmapped vCard/JSContact properties"`
}

// record converts the body to the REST input the shared service takes.
func (b mcpContactRecordBody) record() models.ContactRecordInput {
	return models.ContactRecordInput{Gender: b.Gender, Card: b.Card, CRM: b.CRM, Passthrough: b.Passthrough}
}

type mcpCreateContactInput struct {
	mcpCreateOptions
	mcpContactRecordBody
}

type mcpUpdateContactInput struct {
	mcpUpdateOptions
	ID int `json:"id" audit:"id" jsonschema:"numeric contact id (required)"`
	mcpContactRecordBody
}

type mcpContactStateInput struct {
	mcpWriteOptions
	ID int `json:"id" audit:"id" jsonschema:"numeric contact id (required)"`
}

// mcpNoteBody is the REST note body without awaiting_images (the image flow is
// out of scope for MCP). Notes carry no sensitivity tier (ADR 0047 section 4).
// content is free text: untagged, so call history records the name only.
type mcpNoteBody struct {
	Content   string    `json:"content" jsonschema:"the note text, 1-5000 characters (required)"`
	Date      time.Time `json:"date" jsonschema:"RFC 3339 timestamp the note is dated (required)"`
	ContactID *int      `json:"contact_id,omitempty" audit:"id" jsonschema:"numeric id of the contact to attach the note to; omit for an unassigned note. On update an omitted contact_id UNLINKS the note, as PUT does"`
}

type mcpCreateNoteInput struct {
	mcpCreateOptions
	mcpNoteBody
}

type mcpUpdateNoteInput struct {
	mcpUpdateOptions
	ID int `json:"id" audit:"id" jsonschema:"numeric note id (required)"`
	mcpNoteBody
}

// mcpActivityBody is the REST activity body. description, location, end_date
// and type are pointers so the published schema is plain: absent keeps the
// stored value on update, "" clears it. external_ref is not exposed (it is an
// integration dedupe key).
type mcpActivityBody struct {
	Title       string    `json:"title" jsonschema:"activity title, 1-200 characters (required)"`
	Description *string   `json:"description,omitempty" jsonschema:"up to 2000 characters; on update omit to keep the stored value, \"\" to clear it"`
	Location    *string   `json:"location,omitempty" jsonschema:"up to 300 characters; on update omit to keep the stored value, \"\" to clear it"`
	Date        time.Time `json:"date" jsonschema:"RFC 3339 timestamp the activity starts (required)"`
	EndDate     *string   `json:"end_date,omitempty" jsonschema:"RFC 3339 end of a multi-day activity; on update omit to keep the stored value, \"\" to clear it"`
	ContactIDs  []uint    `json:"contact_ids,omitempty" jsonschema:"ids of the contacts the activity is with; on update omit to keep the current links, [] to unlink all"`
	Type        *string   `json:"type,omitempty" jsonschema:"open label such as call, meeting or note; on update omit to keep the stored type, \"\" to clear it"`
}

type mcpCreateActivityInput struct {
	mcpCreateOptions
	mcpActivityBody
}

type mcpUpdateActivityInput struct {
	mcpUpdateOptions
	ID int `json:"id" audit:"id" jsonschema:"numeric activity id (required)"`
	mcpActivityBody
}

// mcpExportContactMarkdownInput: include_sensitive is the same opt-in the other
// read tools use, but here it raises the ceiling to private only. No input can
// reach the secret tier.
type mcpExportContactMarkdownInput struct {
	ID               int  `json:"id" audit:"id" jsonschema:"numeric contact id (required)"`
	IncludeSensitive bool `json:"include_sensitive,omitempty" audit:"flag" jsonschema:"include private data; default false. Secret data is never returned by this tool"`
}

// mcpMarkdownText is a tool result returned as raw text (not JSON-encoded), so
// the content is byte-identical to the REST body.
type mcpMarkdownText string

// mcpToolRegistry returns the complete capability registry in served order.
// It is a function, not a package variable, so a test can build variants.
func mcpToolRegistry() []ToolSpec {
	op := func(id, method, path string) []MCPOperation {
		return []MCPOperation{{ID: id, Method: method, Path: path}}
	}
	planned := func(name, desc string, ops []MCPOperation) ToolSpec {
		return ToolSpec{Name: name, Description: desc, Kind: MCPToolWrite, Operations: ops, RequiredScopes: mcpScopesWrite, Sensitivity: MCPSensitivityOptIn}
	}
	// writeSpec is a served write tool; planned (below) is not served yet.
	writeSpec := func(name, desc string, ops []MCPOperation) ToolSpec {
		s := planned(name, desc, ops)
		s.Served = true
		return s
	}
	return []ToolSpec{
		newMCPToolSpec(ToolSpec{
			Name:           "search_contacts",
			Description:    "Full-text search across the user's contacts, notes and interactions (same as GET /search). Results are grouped into contacts, notes and activities.",
			Kind:           MCPToolRead,
			Operations:     op("searchAll", "GET", "/search"),
			RequiredScopes: mcpScopesRead,
			Sensitivity:    MCPSensitivityOptIn,
			Output:         reflect.TypeFor[mcpSearchResult](),
			Served:         true,
		}, invokeSearchContacts),
		newMCPToolSpec(ToolSpec{
			Name:           "get_contact",
			Description:    "Everything known about one contact in a single call (same as GET /contacts/:id/detail): the record plus notes, activities, reminders, relationships, life events, gifts and more.",
			Kind:           MCPToolRead,
			Operations:     op("getContactDetail", "GET", "/contacts/{id}/detail"),
			RequiredScopes: mcpScopesRead,
			Sensitivity:    MCPSensitivityOptIn,
			Output:         reflect.TypeFor[models.ContactDetailResponse](),
			Served:         true,
		}, invokeGetContact),
		newMCPToolSpec(ToolSpec{
			Name:           "list_timeline",
			Description:    "A page of one contact's merged timeline — notes, activities, completions, external activities, gifts and life events — newest first (same as GET /contacts/:id/timeline).",
			Kind:           MCPToolRead,
			Operations:     op("getContactTimeline", "GET", "/contacts/{id}/timeline"),
			RequiredScopes: mcpScopesRead,
			Sensitivity:    MCPSensitivityOptIn,
			Served:         true,
		}, invokeListTimeline),
		newMCPToolSpec(ToolSpec{
			Name:           "run_cadence_report",
			Description:    "Contacts the user is overdue to reach out to, most overdue first (same as GET /cadence-policies/overdue). \"Overdue\" is evaluated as of now.",
			Kind:           MCPToolRead,
			Operations:     op("listOverdueCadences", "GET", "/cadence-policies/overdue"),
			RequiredScopes: mcpScopesRead,
			Sensitivity:    MCPSensitivityNone,
			Served:         true,
		}, invokeRunCadenceReport),

		newMCPToolSpec(ToolSpec{
			Name:           "export_contact_markdown",
			Description:    "One contact as a single readable Markdown document (same text as GET /contacts/:id/export.md): names, details, custom fields, relationships, timeline, reminders, gifts and attachment names (names only, never file contents). Use it to hand one person's whole record to an assistant. Private data is left out unless include_sensitive is true; secret data is never returned by this tool.",
			Kind:           MCPToolRead,
			Operations:     op("exportContactMarkdown", "GET", "/contacts/{id}/export.md"),
			RequiredScopes: mcpScopesRead,
			Sensitivity:    MCPSensitivityPrivateCeiling,
			Output:         reflect.TypeFor[mcpMarkdownText](),
			Served:         true,
		}, invokeExportContactMarkdown),
		newMCPToolSpec(ToolSpec{
			Name:           "list_contacts",
			Description:    "A page of the user's contacts as slim summaries — id, uid, names, primary email and phone, organisation, archived and favourite, never the full record (same as GET /contacts). Most recently changed first; pass next_cursor back as cursor for the next page. Archived contacts are left out unless include_archived is true. Use get_contact for one person's full record.",
			Kind:           MCPToolRead,
			Operations:     op("listContacts", "GET", "/contacts"),
			RequiredScopes: mcpScopesRead,
			Sensitivity:    MCPSensitivityNone,
			Output:         reflect.TypeFor[mcpListContactsResult](),
			Served:         true,
		}, invokeListContacts),

		// Planned write tools (ADR 0047 section 1). Not served until the
		// write phases complete.
		newMCPToolSpec(writeSpec("create_contact",
			"Create a contact (same as POST /contacts; body is the REST card/crm record, at least one given name or card.name.full is required). "+
				"Pass idempotency_key so a retried call replays instead of creating a duplicate. Does not check for existing duplicates: search_contacts first. "+
				"Only write what the user asked for; do not store speculation or sensitive details they did not ask you to record. "+
				"include_sensitive only changes what the response shows, not what is written.",
			op("createContact", "POST", "/contacts")), invokeCreateContact),
		newMCPToolSpec(writeSpec("update_contact",
			"Replace a contact (same as PUT /contacts/:id): send the whole record, so omitted ordinary fields are cleared; read the contact with get_contact first and send back what should stay. "+
				"Hidden private/secret addresses and personal info you did not send are preserved, and this tool can never delete a private/secret element (use the web app). "+
				"Pass if_match (the contact's revision, as a string such as \"3\") to refuse the write if the contact changed since you read it. "+
				"There is no delete or merge tool. Only change what the user asked for.",
			op("updateContact", "PUT", "/contacts/{id}")), invokeUpdateContact),
		newMCPToolSpec(writeSpec("favourite_contact",
			"Mark a contact as a favourite (same as POST /contacts/:id/favorite). Idempotent; only when the user asks.",
			op("favoriteContact", "POST", "/contacts/{id}/favorite")), invokeSetFavourite(true)),
		newMCPToolSpec(writeSpec("unfavourite_contact",
			"Remove a contact's favourite mark (same as POST /contacts/:id/unfavorite). Idempotent; only when the user asks.",
			op("unfavoriteContact", "POST", "/contacts/{id}/unfavorite")), invokeSetFavourite(false)),
		newMCPToolSpec(writeSpec("create_note",
			"Create a note, optionally attached to a contact (same as POST /contacts/:id/notes, or POST /notes without contact_id). "+
				"Pass idempotency_key so a retried call replays instead of creating a duplicate. "+
				"Write only what the user asked you to record, in their words; do not log your own speculation or sensitive details they did not ask to store. "+
				"Notes and activities have no private/secret tier. Text up to 5000 characters; no images or attachments; there is no delete tool.",
			[]MCPOperation{
				{ID: "createContactNote", Method: "POST", Path: "/contacts/{id}/notes"},
				{ID: "createUnassignedNote", Method: "POST", Path: "/notes"},
			}), invokeCreateNote),
		newMCPToolSpec(writeSpec("update_note",
			"Replace a note (same as PUT /notes/:id): send the whole note; an omitted contact_id unlinks it. "+
				"Pass if_match (the note's revision, as a string such as \"3\") to refuse the write if it changed since you read it. "+
				"Only edit a note the user asked you to change. There is no delete tool.",
			op("updateNote", "PUT", "/notes/{id}")), invokeUpdateNote),
		newMCPToolSpec(writeSpec("create_activity",
			"Create an activity (a call, meeting, lunch...) linked to the contacts in contact_ids (same as POST /activities). "+
				"Pass idempotency_key so a retried call replays instead of creating a duplicate. "+
				"Only log what the user told you happened; do not invent interactions, which would also reset cadence reminders. There is no delete tool.",
			op("createActivity", "POST", "/activities")), invokeCreateActivity),
		newMCPToolSpec(writeSpec("update_activity",
			"Update an activity (same as PUT /activities/:id): title and date are required; omitted description, location, end_date, type and contact_ids keep their stored values. "+
				"Pass if_match (the activity's revision, as a string) to refuse the write if it changed since you read it. "+
				"Only change what the user asked for. There is no delete tool.",
			op("updateActivity", "PUT", "/activities/{id}")), invokeUpdateActivity),
	}
}

// invoke wrappers for the four served read tools. Behaviour and messages are
// identical to the pre-registry inline handlers.

func invokeSearchContacts(_ context.Context, env MCPToolEnv, in mcpSearchContactsInput) (any, *MCPToolError) {
	term := strings.TrimSpace(in.Query)
	if term == "" {
		return nil, mcpInvalidf("query (a search term) is required")
	}
	if len([]rune(term)) > services.MaxSearchTermLen {
		return nil, mcpInvalidf("query must be at most %d characters", services.MaxSearchTermLen)
	}
	limit := mcpClampLimit(in.Limit, mcpSearchDefaultLimit, mcpSearchMaxLimit)
	result, err := env.Services.SearchPage(env.UserID, term, limit, mcpClampOffset(in.Offset), in.IncludeSensitive)
	if err != nil {
		return nil, mcpErrorf("search failed")
	}
	// Entities are not an MCP surface (ADR 0043 section 4): copy the three
	// sections the tool has always returned, leaving the entities key out.
	return mcpSearchResult{
		Query: result.Query, ResolvedRelation: result.ResolvedRelation,
		Contacts: result.Contacts, Notes: result.Notes, Activities: result.Activities,
	}, nil
}

func invokeGetContact(ctx context.Context, env MCPToolEnv, in mcpGetContactInput) (any, *MCPToolError) {
	contact, ok := env.Services.OwnedContact(env.UserID, in.ID)
	if !ok {
		return nil, mcpRefusedf(MCPReasonNotFound, "contact %d not found", in.ID)
	}
	excluded := []string{models.RelationshipSensitivityPrivate, models.RelationshipSensitivitySecret}
	if in.IncludeSensitive {
		excluded = nil
	}
	detail, err := env.Services.ContactDetail(ctx, env.UserID, contact, env.Cfg, in.IncludeSensitive, excluded)
	if err != nil {
		return nil, mcpErrorf("failed to compose contact detail")
	}
	// The detail builder returns the owner-facing record, which keeps postal
	// addresses (the REST detail needs them so a full-overwrite edit cannot
	// drop them). MCP is a copy out to the caller's model, so the default
	// include_sensitive=false must withhold an above-normal address and its
	// geo: coordinate just as the export/sync surfaces do, and opt in to them
	// with the same flag (issue #1433).
	if !in.IncludeSensitive {
		mcpWithholdSensitive(&detail.Contact)
	}
	return detail, nil
}

func invokeListTimeline(_ context.Context, env MCPToolEnv, in mcpListTimelineInput) (any, *MCPToolError) {
	contact, ok := env.Services.OwnedContact(env.UserID, in.ContactID)
	if !ok {
		return nil, mcpRefusedf(MCPReasonNotFound, "contact %d not found", in.ContactID)
	}
	current := env.Now()
	cutoff, notAfter, err := mcpTimelineWindow(in.Since, in.Until, current)
	if err != nil {
		return nil, mcpInvalidf("%v", err)
	}
	limit := mcpClampLimit(in.Limit, mcpTimelineDefaultLimit, mcpTimelineMaxLimit)
	offset := mcpClampOffset(in.Offset)

	contactID := contact.ID
	items, err := env.Services.ComposeTimeline(env.UserID, services.TimelineQuery{
		ContactID:         &contactID,
		Limit:             offset + limit,
		Desc:              true,
		Types:             models.TimelineTypes,
		Cutoff:            &cutoff,
		NotAfter:          &notAfter,
		FilterSensitivity: !in.IncludeSensitive,
		Now:               current,
	})
	if err != nil {
		return nil, mcpErrorf("failed to retrieve contact timeline")
	}
	if offset >= len(items) {
		items = []models.TimelineItem{}
	} else {
		items = items[offset:]
	}
	return mcpJSONObject{"items": items, "limit": limit, "offset": offset}, nil
}

func invokeExportContactMarkdown(_ context.Context, env MCPToolEnv, in mcpExportContactMarkdownInput) (any, *MCPToolError) {
	contact, ok := env.Services.OwnedContact(env.UserID, in.ID)
	if !ok {
		return nil, mcpRefusedf(MCPReasonNotFound, "contact %d not found", in.ID)
	}
	doc, err := env.Services.ExportContactMarkdown(env.UserID, contact, env.Cfg.ProfilePhotoDir, in.IncludeSensitive)
	if err != nil {
		return nil, mcpErrorf("failed to build the Markdown export")
	}
	return mcpMarkdownText(doc.Markdown), nil
}

func invokeRunCadenceReport(_ context.Context, env MCPToolEnv, in mcpRunCadenceReportInput) (any, *MCPToolError) {
	overdue, err := env.Services.OverdueCadences(env.UserID, env.Now())
	if err != nil {
		return nil, mcpErrorf("failed to compute overdue cadences")
	}
	limit := mcpClampLimit(in.Limit, mcpCadenceDefaultLimit, mcpCadenceMaxLimit)
	offset := mcpClampOffset(in.Offset)
	page := []services.OverdueCadence{}
	if offset < len(overdue) {
		end := offset + limit
		if end > len(overdue) {
			end = len(overdue)
		}
		page = overdue[offset:end]
	}
	return mcpJSONObject{"overdue": page, "total": len(overdue), "limit": limit, "offset": offset}, nil
}

func invokeListContacts(_ context.Context, env MCPToolEnv, in mcpListContactsInput) (any, *MCPToolError) {
	var cursor *Cursor
	if in.Cursor != "" {
		cur, err := DecodeCursor(in.Cursor)
		if err != nil {
			return nil, mcpInvalidf("cursor is not valid; pass the next_cursor value from the previous page")
		}
		if _, ok := parseCursorID(cur); !ok {
			return nil, mcpInvalidf("cursor is not valid; pass the next_cursor value from the previous page")
		}
		cursor = cur
	}
	limit := mcpClampLimit(in.Limit, mcpListContactsDefaultLimit, mcpListContactsMaxLimit)
	items, next, err := env.Services.ListContacts(env.UserID, in.IncludeArchived, cursor, limit)
	if err != nil {
		return nil, mcpErrorf("failed to list contacts")
	}
	return mcpListContactsResult{Contacts: items, NextCursor: next, Limit: limit}, nil
}

// mcpJSONObject is a generic JSON-object tool result (gin.H-equivalent, so
// the serialised bytes are unchanged from the pre-registry handlers).
type mcpJSONObject = map[string]any

// dbMCPServices is the production MCPServices: the same service and builder
// functions the REST handlers call, bound to one request's database handle.
type dbMCPServices struct{ db *gorm.DB }

func (s dbMCPServices) SearchPage(userID uint, term string, limit, offset int, includeSensitive bool) (*services.SearchResult, error) {
	return services.SearchPageScoped(s.db, userID, term, limit, offset, nil, includeSensitive)
}

func (s dbMCPServices) OwnedContact(userID uint, id int) (*models.Contact, bool) {
	return mcpOwnedContact(s.db, userID, id)
}

func (s dbMCPServices) ContactDetail(ctx context.Context, userID uint, contact *models.Contact, cfg config.Config, includeSensitive bool, excluded []string) (*models.ContactDetailResponse, error) {
	detail, err := buildContactDetailScoped(ctx, s.db, userID, contact, cfg, includeSensitive, excluded)
	if err != nil || includeSensitive {
		return detail, err
	}
	detail.FieldValues, err = mcpWithholdSensitiveFieldValues(s.db, userID, detail.FieldValues)
	if err != nil {
		return nil, err
	}
	return detail, nil
}

func (s dbMCPServices) ComposeTimeline(userID uint, q services.TimelineQuery) ([]models.TimelineItem, error) {
	items, _, err := services.ComposeTimeline(s.db, userID, q)
	return items, err
}

func (s dbMCPServices) OverdueCadences(userID uint, now time.Time) ([]services.OverdueCadence, error) {
	return services.ListOverdueCadences(s.db, userID, now)
}

func (s dbMCPServices) ExportContactMarkdown(userID uint, contact *models.Contact, photoDir string, includePrivate bool) (*services.ContactMarkdownExport, error) {
	return services.BuildContactMarkdownForMCP(s.db, userID, contact, photoDir, includePrivate)
}

// ListContacts runs the same filter, order and cursor helpers as GetContacts
// (default sort, no ?since= feed) and scopes by user_id in the query.
func (s dbMCPServices) ListContacts(userID uint, includeArchived bool, cursor *Cursor, limit int) ([]models.ContactSummary, string, error) {
	query := applyContactBaseFilters(
		s.db.Model(&models.Contact{}).Where("user_id = ?", userID).Select(contactListColumns),
		userID,
		contactListFilters{includeArchived: includeArchived},
	)
	if cursor != nil {
		id, _ := parseCursorID(cursor) // validated by the caller
		pred, t, idv := cursorPredicate("contacts", cursor, id, true)
		query = query.Where(pred, t, idv)
	}
	var contacts []models.Contact
	if err := cursorOrderBy(query, "contacts", true).Limit(limit + 1).Find(&contacts).Error; err != nil {
		return nil, "", err
	}
	next := ""
	if len(contacts) > limit {
		contacts = contacts[:limit]
		last := contacts[len(contacts)-1]
		next = EncodeCursor(last.UpdatedAt, last.ID)
	}
	items := make([]models.ContactSummary, len(contacts))
	for i := range contacts {
		items[i] = models.NewContactSummary(&contacts[i])
	}
	return items, next, nil
}
