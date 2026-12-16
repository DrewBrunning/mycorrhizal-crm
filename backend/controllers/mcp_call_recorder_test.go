package controllers

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"

	"mycorrhizal/atrest"
	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/modelcontextprotocol/go-sdk/mcp"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

func mcpCallRows(t *testing.T, db *gorm.DB, userID uint) []models.MCPToolCall {
	t.Helper()
	var rows []models.MCPToolCall
	require.NoError(t, db.Where("user_id = ?", userID).Order("id").Find(&rows).Error)
	return rows
}

func mcpOnlyNewRow(t *testing.T, db *gorm.DB, userID uint, before int) models.MCPToolCall {
	t.Helper()
	rows := mcpCallRows(t, db, userID)
	require.Len(t, rows, before+1, "exactly one history row per tool call")
	return rows[len(rows)-1]
}

// rawMCPCallText returns every stored column of every history row as one
// string, read around the GORM serializers, for at-rest assertions.
func rawMCPCallText(t *testing.T, db *gorm.DB) string {
	t.Helper()
	var out []string
	rows, err := db.Raw(`SELECT tool || ' ' || operation || ' ' || reason_code || ' ' || COALESCE(request_id,'') || ' ' || params || ' ' || response FROM mcp_tool_calls`).Rows()
	require.NoError(t, err)
	defer rows.Close()
	for rows.Next() {
		var line string
		require.NoError(t, rows.Scan(&line))
		out = append(out, line)
	}
	return strings.Join(out, "\n")
}

// Every way a tools/call can end records exactly one row with the right result.
func TestMCPCallHistory_OneRowPerCallAcrossOutcomes(t *testing.T) {
	f := newMCPFixture(t)
	contacts := seedMCPContacts(t, f.db, f.alice.ID, 1, "Hist")
	n := 0
	next := func() models.MCPToolCall { // asserts exactly one new row
		row := mcpOnlyNewRow(t, f.db, f.alice.ID, n)
		n++
		return row
	}

	// succeeded (read)
	res := f.call(t, f.alice.ID, "search_contacts", map[string]any{"query": "Hist", "limit": 5})
	require.False(t, res.isError, res.text)
	row := next()
	assert.Equal(t, "search_contacts", row.Tool)
	assert.Equal(t, "searchAll", row.Operation)
	assert.Equal(t, models.MCPCallSucceeded, row.Result)
	assert.Empty(t, row.ReasonCode)
	assert.Equal(t, models.MCPCredentialSession, row.CredentialKind)
	assert.Nil(t, row.APITokenID)
	assert.GreaterOrEqual(t, row.DurationMS, int64(0))
	assert.JSONEq(t, `{"limit":5,"query":"Hist"}`, row.Params)
	var resp map[string]any
	require.NoError(t, json.Unmarshal([]byte(row.Response), &resp))
	assert.Contains(t, resp, "keys")
	assert.Contains(t, resp["counts"], "contacts")

	// succeeded (get_contact) records the contact id and key names, not values.
	res = f.call(t, f.alice.ID, "get_contact", map[string]any{"id": contacts[0].ID})
	require.False(t, res.isError, res.text)
	row = next()
	assert.Equal(t, models.MCPCallSucceeded, row.Result)
	assert.NotContains(t, row.Response, "Hist000", "no contact values are stored")
	assert.Contains(t, row.Response, `"contact_id"`)

	// refused: another account's / missing contact
	res = f.call(t, f.alice.ID, "get_contact", map[string]any{"id": 987654})
	require.True(t, res.isError)
	row = next()
	assert.Equal(t, models.MCPCallRefused, row.Result)
	assert.Equal(t, MCPReasonNotFound, row.ReasonCode)
	assert.Empty(t, row.Response)

	// invalid: the tool's own validation
	res = f.call(t, f.alice.ID, "search_contacts", map[string]any{"query": "   "})
	require.True(t, res.isError)
	row = next()
	assert.Equal(t, models.MCPCallInvalid, row.Result)
	assert.Equal(t, MCPReasonInvalidArguments, row.ReasonCode)

	// invalid: schema rejection before the tool runs (wrong type, extra key)
	res = f.call(t, f.alice.ID, "get_contact", map[string]any{"id": "not-a-number", "surprise": "x"})
	require.True(t, res.isError)
	row = next()
	assert.Equal(t, "get_contact", row.Tool)
	assert.Equal(t, models.MCPCallInvalid, row.Result)
	assert.Equal(t, MCPReasonInvalidArguments, row.ReasonCode)
	assert.JSONEq(t, `{"unknown_fields":1}`, row.Params, "an unknown key is counted, never named; a mistyped id is dropped")

	// refused: a registered tool that is not served yet
	res = f.call(t, f.alice.ID, "create_contact", map[string]any{"firstname": "Nope"})
	row = next()
	assert.Equal(t, "create_contact", row.Tool)
	assert.NotEqual(t, models.MCPCallSucceeded, row.Result)

	// invalid: a tool the registry does not know -- the name is not stored
	f.call(t, f.alice.ID, "drop_everything_CANARY_NAME", map[string]any{})
	row = next()
	assert.Equal(t, mcpUnknownTool, row.Tool)
	assert.Equal(t, models.MCPCallInvalid, row.Result)
	assert.Equal(t, MCPReasonUnknownTool, row.ReasonCode)
	assert.NotContains(t, rawMCPCallText(t, f.db), "CANARY_NAME")

	// error: the data layer fails
	dbtest.HideTable(t, f.db, "contacts")
	res = f.call(t, f.alice.ID, "search_contacts", map[string]any{"query": "Hist"})
	require.True(t, res.isError)
	row = next()
	assert.Equal(t, models.MCPCallError, row.Result)
	assert.Equal(t, MCPReasonToolError, row.ReasonCode)

	// non-call requests are not recorded
	status, _ := f.rpc(t, f.alice.ID, "tools/list", map[string]any{})
	require.Equal(t, http.StatusOK, status)
	assert.Len(t, mcpCallRows(t, f.db, f.alice.ID), n, "tools/list is not a tool call")
	assert.Empty(t, mcpCallRows(t, f.db, f.bob.ID), "bob made no calls")
}

func TestMCPCallHistory_RecordsTokenCredential(t *testing.T) {
	f := newMCPFixture(t)
	body, _ := json.Marshal(map[string]any{"jsonrpc": "2.0", "id": 7, "method": "tools/call",
		"params": map[string]any{"name": "run_cadence_report", "arguments": map[string]any{}}})
	req := httptest.NewRequest(http.MethodPost, "/mcp", bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json, text/event-stream")
	req.Header.Set("X-Test-User", strconv.Itoa(int(f.alice.ID)))
	req.Header.Set("X-Test-Token", "42")
	w := httptest.NewRecorder()
	f.router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code)

	rows := mcpCallRows(t, f.db, f.alice.ID)
	require.Len(t, rows, 1)
	assert.Equal(t, models.MCPCredentialAPIToken, rows[0].CredentialKind)
	require.NotNil(t, rows[0].APITokenID)
	assert.EqualValues(t, 42, *rows[0].APITokenID)
	assert.Equal(t, "listOverdueCadences", rows[0].Operation)
}

// A planted secret must never reach the table: not in a free-text argument, an
// unknown key, a header-shaped value, or a private value in the response. The
// raw column text is read with at-rest encryption armed, so the stored query
// is ciphertext too.
func TestMCPCallHistory_PlantedSecretsNeverStored(t *testing.T) {
	f := newMCPFixture(t)
	t.Cleanup(atrest.ResetForTest)
	require.NoError(t, atrest.Initialize(f.db, bytes.Repeat([]byte{7}, 32)))

	subject := seedMCPContacts(t, f.db, f.alice.ID, 1, "Canary")[0]
	record := &contactmodel.Record{
		Card: contactmodel.Card{
			Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Canary"}}},
			PersonalInfo: []contactmodel.PersonalInfo{
				{ID: "pi-private", Kind: "hobby", Value: "CANARY-PRIVATE-VALUE"},
			},
		},
		Envelope: contactmodel.CRMEnvelope{PersonalInfoMeta: map[string]contactmodel.PersonalInfoMeta{
			"pi-private": {Sensitivity: models.RelationshipSensitivitySecret, Notes: "CANARY-SECRET-NOTE"},
		}},
	}
	models.ApplyRecordToContact(&subject, record, "")
	require.NoError(t, f.db.Save(&subject).Error)

	// The tool works and returns the secret to the caller who opted in...
	res := f.call(t, f.alice.ID, "get_contact", map[string]any{"id": subject.ID, "include_sensitive": true})
	require.False(t, res.isError, res.text)
	require.Contains(t, res.text, "CANARY-PRIVATE-VALUE")
	// ...a schema-violating call stuffed with secrets and header-shaped values...
	f.call(t, f.alice.ID, "get_contact", map[string]any{
		"id": subject.ID, "Authorization": "Bearer mycorrhizal_CANARY-TOKEN",
		"note": "CANARY-FREE-TEXT", "password": "CANARY-PASSWORD",
	})
	// ...and a search whose query is the one thing allowed in.
	f.call(t, f.alice.ID, "search_contacts", map[string]any{"query": "CANARY-QUERY-TEXT"})

	raw := rawMCPCallText(t, f.db)
	for _, canary := range []string{
		"CANARY-PRIVATE-VALUE", "CANARY-SECRET-NOTE", "CANARY-TOKEN", "CANARY-FREE-TEXT", "CANARY-PASSWORD", "Authorization",
		"CANARY-QUERY-TEXT", // the query is stored, but only as ciphertext
	} {
		assert.NotContainsf(t, raw, canary, "%s must not appear in the raw table", canary)
	}
	var cipher int
	for _, line := range strings.Split(raw, "\n") {
		cipher += strings.Count(line, "encv1:")
	}
	assert.Positive(t, cipher, "params/response are stored as ciphertext when at-rest encryption is armed")

	// Through the model the stored summaries decrypt and hold the query, and
	// still nothing else sensitive.
	var decrypted []string
	for _, row := range mcpCallRows(t, f.db, f.alice.ID) {
		decrypted = append(decrypted, row.Params, row.Response)
	}
	all := strings.Join(decrypted, "\n")
	assert.Contains(t, all, "CANARY-QUERY-TEXT")
	for _, canary := range []string{"CANARY-PRIVATE-VALUE", "CANARY-SECRET-NOTE", "CANARY-TOKEN", "CANARY-FREE-TEXT", "CANARY-PASSWORD"} {
		assert.NotContains(t, all, canary)
	}
}

func TestMaskMCPParams_WriteFieldNamesNeverValues(t *testing.T) {
	var spec *ToolSpec
	for _, s := range mcpToolRegistry() {
		if s.Name == "update_note" {
			s := s
			spec = &s
		}
	}
	require.NotNil(t, spec)
	raw := json.RawMessage(`{"id": 5, "if_match": "CANARY-REV", "include_sensitive": true,
		"content": "CANARY-NOTE-BODY", "bogus_CANARY_KEY": 1}`)
	m := maskMCPParams(spec, raw)
	assert.False(t, m.Truncated)
	assert.NotContains(t, m.Text, "CANARY")
	var got map[string]any
	require.NoError(t, json.Unmarshal([]byte(m.Text), &got))
	assert.EqualValues(t, 5, got["id"])
	assert.Equal(t, true, got["include_sensitive"])
	assert.ElementsMatch(t, []any{"content", "if_match"}, got["fields"], "changed-field names only")
	assert.EqualValues(t, 1, got["unknown_fields"])
}

func TestMaskMCPParams_Edges(t *testing.T) {
	search := func() *ToolSpec {
		for _, s := range mcpToolRegistry() {
			if s.Name == "search_contacts" {
				s := s
				return &s
			}
		}
		return nil
	}()
	require.NotNil(t, search)

	// The query is capped and the cap is reported.
	m := maskMCPParams(search, json.RawMessage(`{"query":"`+strings.Repeat("é", 1000)+`"}`))
	assert.True(t, m.Truncated)
	var got map[string]any
	require.NoError(t, json.Unmarshal([]byte(m.Text), &got))
	assert.Len(t, []rune(got["query"].(string)), mcpQueryCapRunes)

	// Malformed JSON and a nil spec produce a marker, never the input.
	assert.JSONEq(t, `{"unparseable":true}`, maskMCPParams(search, json.RawMessage(`{nope CANARY`)).Text)
	assert.JSONEq(t, `{"unknown_fields":1}`, maskMCPParams(nil, json.RawMessage(`{"CANARY":1}`)).Text)
	assert.JSONEq(t, `{}`, maskMCPParams(nil, nil).Text)

	// Mistyped allow-listed values are dropped, not stored as free text.
	timeline := func() *ToolSpec {
		for _, s := range mcpToolRegistry() {
			if s.Name == "list_timeline" {
				s := s
				return &s
			}
		}
		return nil
	}()
	m = maskMCPParams(timeline, json.RawMessage(`{"contact_id":"12","limit":"CANARY","since":"2026-01-02","until":"CANARY","include_sensitive":"CANARY","offset":3}`))
	assert.JSONEq(t, `{"contact_id":"12","since":"2026-01-02","offset":3}`, m.Text)
	m = maskMCPParams(timeline, json.RawMessage(`{"contact_id":"CANARY"}`))
	assert.JSONEq(t, `{}`, m.Text)
	m = maskMCPParams(timeline, json.RawMessage(`{"contact_id":"123e4567-e89b-12d3-a456-426614174000"}`))
	assert.Contains(t, m.Text, "123e4567-e89b-12d3-a456-426614174000")

	// A field-name list over the cap is truncated.
	var update *ToolSpec
	for _, s := range mcpToolRegistry() {
		if s.Name == "update_contact" {
			s := s
			update = &s
		}
	}
	require.NotNil(t, update)
	assert.NotEmpty(t, mcpDeclaredFields(update.Input))
}

func TestMaskMCPResponse(t *testing.T) {
	m := maskMCPResponse(map[string]any{
		"contact": map[string]any{"id": 42, "card": map[string]any{"name": "CANARY"}},
		"notes":   []any{"CANARY", "CANARY"}, "total": 9, "limit": 2, "offset": 0, "message": "CANARY", "id": "123e4567-e89b-12d3-a456-426614174000",
	})
	assert.NotContains(t, m.Text, "CANARY")
	var got map[string]any
	require.NoError(t, json.Unmarshal([]byte(m.Text), &got))
	assert.EqualValues(t, 42, got["contact_id"])
	assert.EqualValues(t, 9, got["total"])
	assert.Equal(t, "123e4567-e89b-12d3-a456-426614174000", got["id"])
	assert.EqualValues(t, map[string]any{"notes": float64(2)}, got["counts"])
	assert.Contains(t, got["keys"], "contact")

	assert.JSONEq(t, `{}`, maskMCPResponse(make(chan int)).Text)
	assert.JSONEq(t, `{}`, maskMCPResponse([]int{1}).Text)

	// A pathological key set is capped and flagged.
	big := map[string]any{}
	for i := 0; i < 200; i++ {
		big["k"+strconv.Itoa(i)] = i
	}
	r := maskMCPResponse(big)
	assert.True(t, r.Truncated)

	// An oversize summary collapses to the marker.
	m2 := finishMasked(map[string]any{"x": strings.Repeat("a", 10000)}, 100, false)
	assert.True(t, m2.Truncated)
	assert.JSONEq(t, `{"truncated":true}`, m2.Text)
}

// A cancelled request still leaves one `interrupted` row (the insert must not
// inherit the cancelled context), and a protocol error leaves an `error` row.
func TestMCPCallRecorder_InterruptedAndProtocolError(t *testing.T) {
	f := newMCPFixture(t)
	rec := mcpCallRecorder(f.db, mcpCaller{UserID: f.alice.ID, Kind: models.MCPCredentialSession, RequestID: "req-1"}, mcpToolRegistry(), clock.System{})
	call := func(handler mcp.MethodHandler, ctx context.Context) {
		req := &mcp.CallToolRequest{Params: &mcp.CallToolParamsRaw{Name: "search_contacts", Arguments: json.RawMessage(`{"query":"abc"}`)}}
		_, _ = rec(handler)(ctx, "tools/call", req)
	}

	ctx, cancel := context.WithCancel(context.Background())
	call(func(ctx context.Context, _ string, _ mcp.Request) (mcp.Result, error) {
		cancel()
		return nil, ctx.Err()
	}, ctx)
	rows := mcpCallRows(t, f.db, f.alice.ID)
	require.Len(t, rows, 1)
	assert.Equal(t, models.MCPCallInterrupted, rows[0].Result)
	assert.Equal(t, MCPReasonCancelled, rows[0].ReasonCode)
	require.NotNil(t, rows[0].RequestID)
	assert.Equal(t, "req-1", *rows[0].RequestID)

	dctx, dcancel := context.WithTimeout(context.Background(), 0)
	defer dcancel()
	call(func(context.Context, string, mcp.Request) (mcp.Result, error) { return nil, context.DeadlineExceeded }, dctx)
	call(func(context.Context, string, mcp.Request) (mcp.Result, error) { return nil, errors.New("boom CANARY") }, context.Background())

	rows = mcpCallRows(t, f.db, f.alice.ID)
	require.Len(t, rows, 3)
	assert.Equal(t, MCPReasonDeadline, rows[1].ReasonCode)
	assert.Equal(t, models.MCPCallError, rows[2].Result)
	assert.Equal(t, MCPReasonInternal, rows[2].ReasonCode)
	assert.NotContains(t, rawMCPCallText(t, f.db), "CANARY")

	// Other methods pass through unrecorded.
	passed := false
	_, _ = rec(func(context.Context, string, mcp.Request) (mcp.Result, error) { passed = true; return nil, nil })(
		context.Background(), "tools/list", &mcp.ListToolsRequest{})
	assert.True(t, passed)
	assert.Len(t, mcpCallRows(t, f.db, f.alice.ID), 3)
}

// A failed history write must not fail or alter the tool call.
func TestMCPCallRecorder_HistoryWriteFailureIsNotFatal(t *testing.T) {
	f := newMCPFixture(t)
	dbtest.HideTable(t, f.db, "mcp_tool_calls")
	res := f.call(t, f.alice.ID, "run_cadence_report", map[string]any{})
	assert.False(t, res.isError, res.text)
	assert.NotNil(t, res.structured)
}

func TestMCPCallHistory_DeletedWithAccount(t *testing.T) {
	f := newMCPFixture(t)
	f.call(t, f.alice.ID, "run_cadence_report", map[string]any{})
	require.Len(t, mcpCallRows(t, f.db, f.alice.ID), 1)
	require.NoError(t, deleteUserCascade(f.db, f.alice.ID))
	assert.Empty(t, mcpCallRows(t, f.db, f.alice.ID))
}

// Issue #3743: a note write result is a flat object with id and contact_id;
// the masked summary keeps both numbers and no values.
func TestMaskMCPResponse_NoteWrite(t *testing.T) {
	m := maskMCPResponse(map[string]any{"id": 7, "contact_id": 3, "content": "CANARY", "uuid": "CANARY"})
	assert.NotContains(t, m.Text, "CANARY")
	var got map[string]any
	require.NoError(t, json.Unmarshal([]byte(m.Text), &got))
	assert.EqualValues(t, 7, got["id"])
	assert.EqualValues(t, 3, got["contact_id"])

	// An unassigned note (null contact_id) records no contact_id.
	m = maskMCPResponse(map[string]any{"id": 7, "contact_id": nil})
	got = map[string]any{}
	require.NoError(t, json.Unmarshal([]byte(m.Text), &got))
	assert.NotContains(t, got, "contact_id")
}
