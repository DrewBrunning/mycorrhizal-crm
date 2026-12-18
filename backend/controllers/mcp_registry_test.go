package controllers

import (
	"context"
	"errors"
	"fmt"
	"os"
	"regexp"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/models"
	"mycorrhizal/services"

	"github.com/getkin/kin-openapi/openapi3"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// mcpSpecProblems is the correspondence check (ADR 0047 section 6). It returns
// one message per violation so the negative tests can assert a mismatched spec
// is caught by the very same function the real registry is held to.
func mcpSpecProblems(specs []ToolSpec, doc *openapi3.T) []string {
	var problems []string
	seen := map[string]bool{}
	nameRe := regexp.MustCompile(`^[a-z][a-z0-9_]*$`)
	for _, s := range specs {
		bad := func(format string, args ...any) {
			problems = append(problems, s.Name+": "+fmt.Sprintf(format, args...))
		}
		if !nameRe.MatchString(s.Name) {
			bad("name is not snake_case")
		}
		if seen[s.Name] {
			bad("duplicate tool name")
		}
		seen[s.Name] = true
		if len(s.Operations) == 0 {
			bad("no OpenAPI operation")
		}
		for _, o := range s.Operations {
			item := doc.Paths.Value(o.Path)
			var found *openapi3.Operation
			if item != nil {
				found = item.GetOperation(o.Method)
			}
			switch {
			case found == nil:
				bad("%s %s does not exist in openapi.yaml", o.Method, o.Path)
			case found.OperationID != o.ID:
				bad("%s %s has operationId %q, spec says %q", o.Method, o.Path, found.OperationID, o.ID)
			}
		}
		hasScope := func(scope string) bool {
			for _, r := range s.RequiredScopes {
				if r == scope {
					return true
				}
			}
			return false
		}
		if !hasScope(models.TokenScopeMCP) {
			bad("must require the mcp scope")
		}
		switch s.Kind {
		case MCPToolWrite:
			if !hasScope(models.TokenScopeAPIWrite) {
				bad("write tool must require api:write")
			}
		case MCPToolRead:
			if hasScope(models.TokenScopeAPIWrite) {
				bad("read tool must not require api:write")
			}
			for _, o := range s.Operations {
				if o.Method != "GET" {
					bad("read tool maps non-GET operation %s", o.ID)
				}
			}
		default:
			bad("unknown kind %q", s.Kind)
		}
		if s.Input == nil || s.Output == nil || s.Invoke == nil || s.register == nil {
			bad("Input, Output and Invoke must be set (use newMCPToolSpec)")
		}
		if s.Sensitivity == "" {
			bad("sensitivity policy must be declared")
		}
	}
	return problems
}

func loadMCPOpenAPI(t *testing.T) *openapi3.T {
	t.Helper()
	doc, err := openapi3.NewLoader().LoadFromFile("../openapi.yaml")
	require.NoError(t, err)
	return doc
}

func TestMCPRegistry_CorrespondsToOpenAPI(t *testing.T) {
	assert.Empty(t, mcpSpecProblems(mcpToolRegistry(), loadMCPOpenAPI(t)))
}

func TestMCPRegistry_ServedSet(t *testing.T) {
	assert.Equal(t, []string{"search_contacts", "get_contact", "list_timeline", "run_cadence_report", "export_contact_markdown", "list_contacts",
		"create_contact", "update_contact", "favourite_contact", "unfavourite_contact",
		"create_note", "update_note", "create_activity", "update_activity"},
		mcpServedToolNames(mcpToolRegistry()))
	var names []string
	for _, s := range mcpToolRegistry() {
		names = append(names, s.Name)
	}
	assert.Equal(t, []string{
		"search_contacts", "get_contact", "list_timeline", "run_cadence_report", "export_contact_markdown", "list_contacts",
		"create_contact", "update_contact", "favourite_contact", "unfavourite_contact",
		"create_note", "update_note", "create_activity", "update_activity",
	}, names)
	for _, s := range mcpToolRegistry() {
		// Every write tool ships with the note/activity slice (issue #3353).
		if s.Kind == MCPToolWrite {
			assert.Truef(t, s.Served, "%s must be served", s.Name)
		}
	}
}

func TestMCPRegistry_MarkdownExportCeiling(t *testing.T) {
	for _, s := range mcpToolRegistry() {
		if s.Name == "export_contact_markdown" {
			assert.Equal(t, MCPSensitivityPrivateCeiling, s.Sensitivity)
			assert.True(t, s.Served)
			// include_sensitive raises the ceiling to private only; no field
			// may name the secret tier.
			for i := 0; i < s.Input.NumField(); i++ {
				assert.NotContains(t, strings.ToLower(s.Input.Field(i).Name), "secret")
			}
			return
		}
	}
	t.Fatal("export_contact_markdown not registered")
}

// A deliberately mismatched spec must fail the suite (issue #3350 acceptance).
func TestMCPRegistry_MismatchedSpecsAreCaught(t *testing.T) {
	doc := loadMCPOpenAPI(t)
	noop := func(context.Context, MCPToolEnv, mcpGetContactInput) (any, *MCPToolError) { return nil, nil }
	base := func() ToolSpec {
		return newMCPToolSpec(ToolSpec{
			Name: "x_tool", Kind: MCPToolRead, RequiredScopes: mcpScopesRead, Sensitivity: MCPSensitivityNone,
			Operations: []MCPOperation{{ID: "getContactDetail", Method: "GET", Path: "/contacts/{id}/detail"}},
		}, noop)
	}
	require.Empty(t, mcpSpecProblems([]ToolSpec{base()}, doc), "control spec must be valid")

	cases := map[string]func(*ToolSpec){
		"unknown operation":   func(s *ToolSpec) { s.Operations = []MCPOperation{{ID: "nope", Method: "GET", Path: "/nope"}} },
		"wrong operation id":  func(s *ToolSpec) { s.Operations[0].ID = "getContactTimeline" },
		"wrong method":        func(s *ToolSpec) { s.Operations[0].Method = "POST" },
		"no operations":       func(s *ToolSpec) { s.Operations = nil },
		"write without write": func(s *ToolSpec) { s.Kind = MCPToolWrite },
		"read with write":     func(s *ToolSpec) { s.RequiredScopes = mcpScopesWrite },
		"missing mcp scope":   func(s *ToolSpec) { s.RequiredScopes = nil },
		"no sensitivity":      func(s *ToolSpec) { s.Sensitivity = "" },
		"bad name":            func(s *ToolSpec) { s.Name = "Bad-Name" },
		"hand-built spec":     func(s *ToolSpec) { s.Invoke = nil },
	}
	for name, mutate := range cases {
		t.Run(name, func(t *testing.T) {
			s := base()
			s.Operations = append([]MCPOperation(nil), s.Operations...)
			mutate(&s)
			assert.NotEmpty(t, mcpSpecProblems([]ToolSpec{s}, doc))
		})
	}
	t.Run("duplicate name", func(t *testing.T) {
		assert.NotEmpty(t, mcpSpecProblems([]ToolSpec{base(), base()}, doc))
	})
}

// --- docs drift ---------------------------------------------------------

// mcpDocsTableRows renders the registry as the docs/mcp.md tool-table rows.
func mcpDocsTableRows(specs []ToolSpec) []string {
	var rows []string
	for _, s := range specs {
		status := "planned"
		if s.Served {
			status = "served"
		}
		var ids []string
		for _, o := range s.Operations {
			ids = append(ids, "`"+o.ID+"`")
		}
		rows = append(rows, fmt.Sprintf("| `%s` | %s | %s | %s |", s.Name, s.Kind, status, strings.Join(ids, ", ")))
	}
	return rows
}

func mcpDocsTable(t *testing.T) []string {
	t.Helper()
	raw, err := os.ReadFile("../../docs/mcp.md")
	require.NoError(t, err)
	var rows []string
	for _, line := range strings.Split(string(raw), "\n") {
		if strings.HasPrefix(line, "| `") {
			rows = append(rows, strings.TrimSpace(line))
		}
	}
	return rows
}

func TestMCPRegistry_DocsToolTableMatchesRegistry(t *testing.T) {
	assert.Equal(t, mcpDocsTableRows(mcpToolRegistry()), mcpDocsTable(t),
		"docs/mcp.md tool table must list exactly the registry (name, kind, served/planned, operationIds)")
}

func TestMCPRegistry_DocsDriftIsDetected(t *testing.T) {
	specs := mcpToolRegistry()
	specs[0].Served = false
	assert.NotEqual(t, mcpDocsTableRows(specs), mcpDocsTable(t))
}

// --- invocation through a fake service ------------------------------------

type fakeMCPServices struct {
	calls   []string
	userIDs []uint
	search  struct {
		term          string
		limit, offset int
		include       bool
	}
	timeline  services.TimelineQuery
	detailInc bool
	detailExc []string
	failWith  error
	overdue   []services.OverdueCadence
	mdPrivate bool
	write     fakeContactWrites
	noteWrite fakeNoteActivityWrites

	listContacts struct {
		includeArchived bool
		limit           int
	}
}

func (f *fakeMCPServices) rec(name string, uid uint) {
	f.calls = append(f.calls, name)
	f.userIDs = append(f.userIDs, uid)
}

func (f *fakeMCPServices) SearchPage(uid uint, term string, limit, offset int, inc bool) (*services.SearchResult, error) {
	f.rec("SearchPage", uid)
	f.search.term, f.search.limit, f.search.offset, f.search.include = term, limit, offset, inc
	if f.failWith != nil {
		return nil, f.failWith
	}
	return &services.SearchResult{Query: term, Contacts: []services.SearchContactHit{}}, nil
}

func (f *fakeMCPServices) OwnedContact(uid uint, id int) (*models.Contact, bool) {
	f.rec("OwnedContact", uid)
	if id != 7 {
		return nil, false
	}
	c := &models.Contact{UserID: uid, Firstname: "Fake"}
	c.ID = 7
	return c, true
}

func (f *fakeMCPServices) ContactDetail(_ context.Context, uid uint, c *models.Contact, _ config.Config, inc bool, exc []string) (*models.ContactDetailResponse, error) {
	f.rec("ContactDetail", uid)
	f.detailInc, f.detailExc = inc, exc
	if f.failWith != nil {
		return nil, f.failWith
	}
	return &models.ContactDetailResponse{}, nil
}

func (f *fakeMCPServices) ComposeTimeline(uid uint, q services.TimelineQuery) ([]models.TimelineItem, error) {
	f.rec("ComposeTimeline", uid)
	f.timeline = q
	return []models.TimelineItem{}, f.failWith
}

func (f *fakeMCPServices) OverdueCadences(uid uint, _ time.Time) ([]services.OverdueCadence, error) {
	f.rec("OverdueCadences", uid)
	return f.overdue, f.failWith
}

func (f *fakeMCPServices) ExportContactMarkdown(uid uint, _ *models.Contact, _ string, priv bool) (*services.ContactMarkdownExport, error) {
	f.rec("ExportContactMarkdown", uid)
	f.mdPrivate = priv
	if f.failWith != nil {
		return nil, f.failWith
	}
	return &services.ContactMarkdownExport{Markdown: "# Fake\n"}, nil
}

func (f *fakeMCPServices) ListContacts(uid uint, includeArchived bool, _ *Cursor, limit int) ([]models.ContactSummary, string, error) {
	f.rec("ListContacts", uid)
	f.listContacts.includeArchived, f.listContacts.limit = includeArchived, limit
	if f.failWith != nil {
		return nil, "", f.failWith
	}
	return []models.ContactSummary{}, "", nil
}

func mcpSpecByName(t *testing.T, name string) ToolSpec {
	t.Helper()
	for _, s := range mcpToolRegistry() {
		if s.Name == name {
			return s
		}
	}
	t.Fatalf("no spec %s", name)
	return ToolSpec{}
}

func fakeEnv(f *fakeMCPServices) MCPToolEnv {
	return MCPToolEnv{UserID: 42, Cfg: config.Config{ReminderTimezone: "UTC"}, Services: f,
		Now: func() time.Time { return time.Date(2026, 1, 15, 0, 0, 0, 0, time.UTC) }}
}

// Each served tool reaches data only through MCPServices (the env has no
// *gorm.DB) and passes the owner and the caller's input through.
func TestMCPRegistry_ServedToolsInvokeSharedServicesAsOwner(t *testing.T) {
	ctx := context.Background()
	cases := []struct {
		tool string
		in   any
		want []string
	}{
		{"search_contacts", mcpSearchContactsInput{Query: " ada ", Limit: 500, Offset: 3, IncludeSensitive: true}, []string{"SearchPage"}},
		{"get_contact", mcpGetContactInput{ID: 7}, []string{"OwnedContact", "ContactDetail"}},
		{"list_timeline", mcpListTimelineInput{ContactID: 7, Limit: 5}, []string{"OwnedContact", "ComposeTimeline"}},
		{"run_cadence_report", mcpRunCadenceReportInput{}, []string{"OverdueCadences"}},
	}
	for _, tc := range cases {
		t.Run(tc.tool, func(t *testing.T) {
			f := &fakeMCPServices{}
			out, terr := mcpSpecByName(t, tc.tool).Invoke(ctx, fakeEnv(f), tc.in)
			require.Nil(t, terr)
			require.NotNil(t, out)
			assert.Equal(t, tc.want, f.calls)
			for _, uid := range f.userIDs {
				assert.Equal(t, uint(42), uid, "service must be called with the owner")
			}
		})
	}

	t.Run("search passes trimmed term and clamped limit", func(t *testing.T) {
		f := &fakeMCPServices{}
		_, terr := mcpSpecByName(t, "search_contacts").Invoke(ctx, fakeEnv(f), mcpSearchContactsInput{Query: " ada ", Limit: 500, Offset: 3, IncludeSensitive: true})
		require.Nil(t, terr)
		assert.Equal(t, "ada", f.search.term)
		assert.Equal(t, mcpSearchMaxLimit, f.search.limit)
		assert.Equal(t, 3, f.search.offset)
		assert.True(t, f.search.include)
	})
	t.Run("detail default withholds private and secret edges", func(t *testing.T) {
		f := &fakeMCPServices{}
		_, terr := mcpSpecByName(t, "get_contact").Invoke(ctx, fakeEnv(f), mcpGetContactInput{ID: 7})
		require.Nil(t, terr)
		assert.False(t, f.detailInc)
		assert.Len(t, f.detailExc, 2)
		f = &fakeMCPServices{}
		_, terr = mcpSpecByName(t, "get_contact").Invoke(ctx, fakeEnv(f), mcpGetContactInput{ID: 7, IncludeSensitive: true})
		require.Nil(t, terr)
		assert.True(t, f.detailInc)
		assert.Nil(t, f.detailExc)
	})
	t.Run("timeline filters sensitivity by default", func(t *testing.T) {
		f := &fakeMCPServices{}
		_, terr := mcpSpecByName(t, "list_timeline").Invoke(ctx, fakeEnv(f), mcpListTimelineInput{ContactID: 7})
		require.Nil(t, terr)
		assert.True(t, f.timeline.FilterSensitivity)
		require.NotNil(t, f.timeline.ContactID)
		assert.Equal(t, uint(7), *f.timeline.ContactID)
	})
	t.Run("not found and failures become tool errors", func(t *testing.T) {
		f := &fakeMCPServices{}
		_, terr := mcpSpecByName(t, "get_contact").Invoke(ctx, fakeEnv(f), mcpGetContactInput{ID: 99})
		require.NotNil(t, terr)
		assert.Equal(t, "contact 99 not found", terr.Message)
		assert.Equal(t, []string{"OwnedContact"}, f.calls, "an unowned contact stops before the detail builder")

		boom := errors.New("boom")
		for tool, in := range map[string]any{
			"search_contacts":    mcpSearchContactsInput{Query: "ada"},
			"get_contact":        mcpGetContactInput{ID: 7},
			"list_timeline":      mcpListTimelineInput{ContactID: 7},
			"run_cadence_report": mcpRunCadenceReportInput{},
		} {
			_, terr := mcpSpecByName(t, tool).Invoke(ctx, fakeEnv(&fakeMCPServices{failWith: boom}), in)
			require.NotNilf(t, terr, tool)
			assert.NotContains(t, terr.Message, "boom", "internal errors are not leaked")
		}
	})
	t.Run("validation", func(t *testing.T) {
		f := &fakeMCPServices{}
		_, terr := mcpSpecByName(t, "search_contacts").Invoke(ctx, fakeEnv(f), mcpSearchContactsInput{Query: "  "})
		require.NotNil(t, terr)
		_, terr = mcpSpecByName(t, "search_contacts").Invoke(ctx, fakeEnv(f), mcpSearchContactsInput{Query: strings.Repeat("a", services.MaxSearchTermLen+1)})
		require.NotNil(t, terr)
		_, terr = mcpSpecByName(t, "list_timeline").Invoke(ctx, fakeEnv(f), mcpListTimelineInput{ContactID: 7, Since: "garbage"})
		require.NotNil(t, terr)
		assert.Empty(t, f.search.term, "validation precedes the service call")
	})
	t.Run("cadence pages the report", func(t *testing.T) {
		f := &fakeMCPServices{overdue: make([]services.OverdueCadence, 3)}
		out, terr := mcpSpecByName(t, "run_cadence_report").Invoke(ctx, fakeEnv(f), mcpRunCadenceReportInput{Limit: 2, Offset: 1})
		require.Nil(t, terr)
		m := out.(mcpJSONObject)
		assert.Equal(t, 3, m["total"])
		assert.Len(t, m["overdue"], 2)
		out, _ = mcpSpecByName(t, "run_cadence_report").Invoke(ctx, fakeEnv(f), mcpRunCadenceReportInput{Offset: 10})
		assert.Len(t, out.(mcpJSONObject)["overdue"], 0)
	})
}

// Every registered-but-unserved spec has an invocation test too: it must
// refuse to run, call no service, and a wrong input type is rejected.
func TestMCPRegistry_UnservedSpecsRefuseToInvoke(t *testing.T) {
	inputs := map[string]any{
		// Every registered tool is served; add an entry when one is registered unserved.
	}
	n := 0
	for _, s := range mcpToolRegistry() {
		if s.Served {
			continue
		}
		n++
		in, ok := inputs[s.Name]
		require.Truef(t, ok, "add an invocation input for %s", s.Name)
		f := &fakeMCPServices{}
		out, terr := s.Invoke(context.Background(), fakeEnv(f), in)
		assert.Nil(t, out)
		assert.Same(t, errMCPToolNotServed, terr, s.Name)
		assert.Empty(t, f.calls, s.Name)
		_, terr = s.Invoke(context.Background(), fakeEnv(f), struct{}{})
		require.NotNil(t, terr)
		assert.Contains(t, terr.Message, "input must be")
	}
	assert.Equal(t, len(inputs), n)
}

// Every registered tool is served now, so the placeholder mechanism that
// future planned specs rely on (a nil fn) is pinned with a synthetic spec: it
// must refuse to run without calling a service, reject a wrong input type, and
// the tool error is a plain error carrying its message.
func TestMCPRegistry_PlaceholderSpecMechanism(t *testing.T) {
	type in struct{}
	spec := newMCPToolSpec(ToolSpec{Name: "x_planned", Kind: MCPToolWrite, RequiredScopes: mcpScopesWrite, Sensitivity: MCPSensitivityNone},
		(func(context.Context, MCPToolEnv, in) (any, *MCPToolError))(nil))
	f := &fakeMCPServices{}
	out, terr := spec.Invoke(context.Background(), fakeEnv(f), in{})
	assert.Nil(t, out)
	assert.Same(t, errMCPToolNotServed, terr)
	assert.Empty(t, f.calls)

	_, terr = spec.Invoke(context.Background(), fakeEnv(f), "not an input")
	require.NotNil(t, terr)
	assert.Contains(t, terr.Message, "x_planned: input must be")
	assert.Equal(t, terr.Message, terr.Error())
	var asErr error = terr
	assert.EqualError(t, asErr, terr.Message)
	assert.Empty(t, f.calls)
}

// Unserved tools are neither listed nor callable through the real endpoint.
func TestMCP_UnservedRegisteredToolsAreNotCallable(t *testing.T) {
	f := newMCPFixture(t)
	for _, name := range []string(nil) {
		status, out := f.rpc(t, f.alice.ID, "tools/call", map[string]any{"name": name, "arguments": map[string]any{}})
		require.Equal(t, 200, status)
		assert.Contains(t, out, "error", name)
	}
}

func TestMCPRegistry_WriteInputsSerialiseFlat(t *testing.T) {
	// The embedded REST body must stay flat next to the MCP-only options.
	_, ok := mcpSpecByName(t, "update_note").Input.FieldByName("IfMatch")
	assert.True(t, ok)
	_, ok = mcpSpecByName(t, "create_contact").Input.FieldByName("IdempotencyKey")
	assert.True(t, ok)
}
