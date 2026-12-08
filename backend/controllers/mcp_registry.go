package controllers

import (
	"context"
	"fmt"
	"reflect"
	"strings"
	"time"

	"mycorrhizal/config"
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
	// MCPSensitivityPrivateCeiling: the output never contains secret data and
	// contains private data only when the token scope allows it. There is no
	// include_sensitive input; the ceiling is derived from the credential.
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
}

// MCPToolEnv is the per-request context handed to Invoke: the already
// authenticated owner and the services to act through. It carries no
// *gorm.DB on purpose.
type MCPToolEnv struct {
	UserID   uint
	Cfg      config.Config
	Now      func() time.Time
	Services MCPServices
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

// Planned write-tool inputs (ADR 0047 section 3): the REST body plus
// idempotency_key on creates, if_match on updates and include_sensitive on
// all. They are provisional until the phase that serves each tool finalises
// them; they are not published while Served is false.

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

type mcpCreateContactInput struct {
	mcpCreateOptions
	models.ContactRecordInput
}

type mcpUpdateContactInput struct {
	mcpUpdateOptions
	ID int `json:"id" audit:"id" jsonschema:"numeric contact id (required)"`
	models.ContactRecordInput
}

type mcpContactStateInput struct {
	mcpWriteOptions
	ID int `json:"id" audit:"id" jsonschema:"numeric contact id (required)"`
}

type mcpCreateNoteInput struct {
	mcpCreateOptions
	models.NoteInput
}

type mcpUpdateNoteInput struct {
	mcpUpdateOptions
	ID int `json:"id" audit:"id" jsonschema:"numeric note id (required)"`
	models.NoteInput
}

type mcpCreateActivityInput struct {
	mcpCreateOptions
	models.ActivityInput
}

type mcpUpdateActivityInput struct {
	mcpUpdateOptions
	ID int `json:"id" audit:"id" jsonschema:"numeric activity id (required)"`
	models.ActivityInput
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

		// Planned write tools (ADR 0047 section 1). Not served until the
		// write phases complete.
		newMCPToolSpec(planned("create_contact", "Create a contact (same as POST /contacts).", op("createContact", "POST", "/contacts")),
			(func(context.Context, MCPToolEnv, mcpCreateContactInput) (any, *MCPToolError))(nil)),
		newMCPToolSpec(planned("update_contact", "Replace a contact, preserving hidden private/secret data (same as PUT /contacts/:id).", op("updateContact", "PUT", "/contacts/{id}")),
			(func(context.Context, MCPToolEnv, mcpUpdateContactInput) (any, *MCPToolError))(nil)),
		newMCPToolSpec(planned("favourite_contact", "Mark a contact as a favourite (same as POST /contacts/:id/favorite).", op("favoriteContact", "POST", "/contacts/{id}/favorite")),
			(func(context.Context, MCPToolEnv, mcpContactStateInput) (any, *MCPToolError))(nil)),
		newMCPToolSpec(planned("unfavourite_contact", "Remove a contact's favourite mark (same as POST /contacts/:id/unfavorite).", op("unfavoriteContact", "POST", "/contacts/{id}/unfavorite")),
			(func(context.Context, MCPToolEnv, mcpContactStateInput) (any, *MCPToolError))(nil)),
		newMCPToolSpec(planned("create_note", "Create a note, optionally attached to a contact.", []MCPOperation{
			{ID: "createContactNote", Method: "POST", Path: "/contacts/{id}/notes"},
			{ID: "createUnassignedNote", Method: "POST", Path: "/notes"},
		}), (func(context.Context, MCPToolEnv, mcpCreateNoteInput) (any, *MCPToolError))(nil)),
		newMCPToolSpec(planned("update_note", "Update a note (same as PUT /notes/:id).", op("updateNote", "PUT", "/notes/{id}")),
			(func(context.Context, MCPToolEnv, mcpUpdateNoteInput) (any, *MCPToolError))(nil)),
		newMCPToolSpec(planned("create_activity", "Create an activity on a contact (same as POST /activities).", op("createActivity", "POST", "/activities")),
			(func(context.Context, MCPToolEnv, mcpCreateActivityInput) (any, *MCPToolError))(nil)),
		newMCPToolSpec(planned("update_activity", "Update an activity (same as PUT /activities/:id).", op("updateActivity", "PUT", "/activities/{id}")),
			(func(context.Context, MCPToolEnv, mcpUpdateActivityInput) (any, *MCPToolError))(nil)),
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
		detail.Contact.Card.Addresses = models.FilterSensitiveAddresses(detail.Contact.Card.Addresses)
		// The owner-facing detail record also keeps every personalInfo entry
		// (and its CRM metadata). MCP is a copy out, so apply the same
		// default-deny here (issue #2053).
		detail.Contact.Card.PersonalInfo, detail.Contact.CRM.PersonalInfoMeta =
			models.FilterSensitivePersonalInfo(detail.Contact.Card.PersonalInfo, detail.Contact.CRM.PersonalInfoMeta)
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
		return nil, mcpErrorf("contact %d not found", in.ID)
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
	return buildContactDetailScoped(ctx, s.db, userID, contact, cfg, includeSensitive, excluded)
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
