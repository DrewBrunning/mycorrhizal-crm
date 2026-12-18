package routes

// End-to-end MCP test (issue #3404, part of #3152, ADR 0047): the shipped
// combination, driven by the official MCP Go SDK *client*.
//
//	SDK client --streamable HTTP--> httptest server (127.0.0.1)
//	  --> real routes.RegisterRoutes router
//	  --> real APIRateLimitMiddleware + AuthMiddleware + RequireAPIScope(mcp)
//	  --> real MCPHandler / tool registry / shared write services
//	  --> real migrated SQLite (dbtest.New)
//
// Every other MCP test uses a stand-in for auth or calls the tool functions
// directly, so a regression in scope enforcement, sensitivity filtering,
// ownership scoping, idempotency, preconditions or call-history recording
// could pass all of them. The scenarios below are numbered as in the issue.
// All time is a clock.Fake; nothing leaves 127.0.0.1.

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"os"
	"regexp"
	"sort"
	"strconv"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	"mycorrhizal/controllers"
	"mycorrhizal/internal/clock"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/middleware"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/modelcontextprotocol/go-sdk/mcp"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

const (
	e2ePrivateCanary = "CanaryPrivateStreet"
	e2eSecretCanary  = "CanarySecretStreet"
	e2eSecretPref    = "CanarySecretPrefValue"
	e2ePrivatePref   = "CanaryPrivatePrefValue"
	e2eNoteCanary    = "NoteBodyCanary"
)

// e2eBearerTransport adds one bearer credential to every request the SDK
// client's HTTP transport makes.
type e2eBearerTransport struct{ token string }

func (b e2eBearerTransport) RoundTrip(r *http.Request) (*http.Response, error) {
	r = r.Clone(r.Context())
	if b.token != "" {
		r.Header.Set("Authorization", "Bearer "+b.token)
	}
	return http.DefaultTransport.RoundTrip(r)
}

// e2eExpected is one tools/call the scenario made, with the history row it
// must have left (scenario 9).
type e2eExpected struct {
	tool, result, reason string
}

type e2eEnv struct {
	t      *testing.T
	db     *gorm.DB
	srv    *httptest.Server
	clk    *clock.Fake
	userA  models.User
	userB  models.User
	tokens map[string]string // label -> plaintext token
	// expectedA/B are the ordered tools/call ledgers per account.
	expectedA, expectedB []e2eExpected
}

var e2eTokenSeq int

func (e *e2eEnv) mint(userID uint, label string, scopes ...string) string {
	e.t.Helper()
	e2eTokenSeq++
	raw := fmt.Sprintf("mycorrhizal_e2e_%s_u%d_n%d", label, userID, e2eTokenSeq)
	sum := sha256.Sum256([]byte(raw))
	expires := e.clk.Now().Add(90 * 24 * time.Hour)
	require.NoError(e.t, e.db.Create(&models.ApiToken{
		UserID: userID, Name: label, TokenHash: hex.EncodeToString(sum[:]),
		Scope: models.LegacyTokenScopeCustom, Scopes: scopes, ExpiresAt: &expires,
	}).Error)
	e.tokens[label] = raw
	return raw
}

func newE2EEnv(t *testing.T) *e2eEnv {
	t.Helper()
	gin.SetMode(gin.TestMode)
	db := dbtest.New(t)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			_ = sqlDB.Close()
		}
	})
	cfg := &config.Config{
		JWTSecretKey:     "mcp-e2e-test-secret-key-that-is-long-enough",
		JWTExpiryHours:   96,
		ProfilePhotoDir:  t.TempDir(),
		FrontendURL:      "http://localhost:5173",
		Port:             "7300",
		ReminderTime:     "12:00",
		ReminderTimezone: "UTC",
		DBPath:           t.TempDir() + "/x.db",
	}
	// One test makes a few hundred requests from one source IP.
	middleware.ConfigureAPIRateLimiter(time.Microsecond, 1_000_000)

	clk := clock.NewFake(time.Date(2026, 12, 8, 12, 0, 0, 0, time.UTC))
	e := &e2eEnv{t: t, db: db, clk: clk, tokens: map[string]string{}}
	e.userA = models.User{Username: "e2e-alice", Email: "e2e-alice@example.com", Password: "password123"}
	e.userB = models.User{Username: "e2e-bob", Email: "e2e-bob@example.com", Password: "password123"}
	require.NoError(t, db.Create(&e.userA).Error)
	require.NoError(t, db.Create(&e.userB).Error)

	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("cfg", *cfg)
		clock.Install(c, clk) // before RegisterRoutes' InstallIfAbsent
		c.Next()
	})
	RegisterRoutes(router, cfg, db, nil)
	e.srv = httptest.NewServer(router)
	t.Cleanup(e.srv.Close)

	e.mint(e.userA.ID, "a-mcp", models.TokenScopeMCP)
	e.mint(e.userA.ID, "a-mcp-write", models.TokenScopeMCP, models.TokenScopeAPIWrite)
	e.mint(e.userA.ID, "a-nomcp", models.TokenScopeAPIRead, models.TokenScopeAPIWrite)
	e.mint(e.userA.ID, "a-carddav", models.TokenScopeCardDAV)
	e.mint(e.userA.ID, "a-history", models.TokenScopeAPIRead)
	e.mint(e.userB.ID, "b-mcp-write", models.TokenScopeMCP, models.TokenScopeAPIWrite)
	e.mint(e.userB.ID, "b-history", models.TokenScopeAPIRead)
	return e
}

// connect opens an SDK client session as the given token label.
func (e *e2eEnv) connect(label string) *mcp.ClientSession {
	e.t.Helper()
	cs, err := e.tryConnect(label)
	require.NoError(e.t, err)
	e.t.Cleanup(func() { _ = cs.Close() })
	return cs
}

func (e *e2eEnv) tryConnect(label string) (*mcp.ClientSession, error) {
	client := mcp.NewClient(&mcp.Implementation{Name: "e2e-client", Version: "1.0.0"}, nil)
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	return client.Connect(ctx, &mcp.StreamableClientTransport{
		Endpoint:   e.srv.URL + "/mcp",
		HTTPClient: &http.Client{Transport: e2eBearerTransport{token: e.tokens[label]}},
		MaxRetries: -1,
	}, nil)
}

// e2eResult is a tools/call outcome as the SDK client sees it.
type e2eResult struct {
	isError    bool
	protoErr   error
	text       string
	structured map[string]any
}

// call performs one tools/call through the SDK client and appends the
// expected history row to the owner's ledger. wantResult/wantReason are what
// the call must be recorded as.
func (e *e2eEnv) call(cs *mcp.ClientSession, owner *models.User, tool string, args map[string]any, wantResult, wantReason string) e2eResult {
	e.t.Helper()
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	res, err := cs.CallTool(ctx, &mcp.CallToolParams{Name: tool, Arguments: args})
	out := e2eResult{protoErr: err}
	if err == nil {
		out.isError = res.IsError
		for _, c := range res.Content {
			if tc, ok := c.(*mcp.TextContent); ok {
				out.text += tc.Text
			}
		}
		if m, ok := res.StructuredContent.(map[string]any); ok {
			out.structured = m
		}
	}
	switch wantResult {
	case models.MCPCallSucceeded:
		require.NoError(e.t, err, "%s", tool)
		require.False(e.t, out.isError, "%s: %s", tool, out.text)
	default:
		// A refusal/invalid call is either a tool error or a protocol error,
		// never a success.
		require.True(e.t, err != nil || out.isError, "%s must fail (%s): %s", tool, wantResult, out.text)
	}
	entry := e2eExpected{tool: tool, result: wantResult, reason: wantReason}
	if owner.ID == e.userA.ID {
		e.expectedA = append(e.expectedA, entry)
	} else {
		e.expectedB = append(e.expectedB, entry)
	}
	return out
}

func (e *e2eEnv) ok(cs *mcp.ClientSession, owner *models.User, tool string, args map[string]any) e2eResult {
	e.t.Helper()
	return e.call(cs, owner, tool, args, models.MCPCallSucceeded, "")
}

func (e *e2eEnv) notFound(cs *mcp.ClientSession, owner *models.User, tool string, args map[string]any) {
	e.t.Helper()
	r := e.call(cs, owner, tool, args, models.MCPCallRefused, controllers.MCPReasonNotFound)
	assert.Contains(e.t, strings.ToLower(r.text), "not found", "%s %v", tool, args)
}

// rawRPC posts one JSON-RPC request with an arbitrary Authorization header
// (used for the credential matrix, which the SDK client cannot express).
func (e *e2eEnv) rawRPC(authHeader string) (int, string) {
	e.t.Helper()
	body := `{"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}`
	req, err := http.NewRequest(http.MethodPost, e.srv.URL+"/mcp", strings.NewReader(body))
	require.NoError(e.t, err)
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json, text/event-stream")
	if authHeader != "" {
		req.Header.Set("Authorization", authHeader)
	}
	resp, err := http.DefaultClient.Do(req)
	require.NoError(e.t, err)
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	return resp.StatusCode, string(b)
}

// restGet GETs a REST path with a bearer token and decodes the JSON body.
func (e *e2eEnv) restGet(label, path string, out any) int {
	e.t.Helper()
	req, err := http.NewRequest(http.MethodGet, e.srv.URL+path, nil)
	require.NoError(e.t, err)
	req.Header.Set("Authorization", "Bearer "+e.tokens[label])
	resp, err := http.DefaultClient.Do(req)
	require.NoError(e.t, err)
	defer resp.Body.Close()
	b, _ := io.ReadAll(resp.Body)
	if out != nil && resp.StatusCode == http.StatusOK {
		require.NoError(e.t, json.Unmarshal(b, out), string(b))
	}
	return resp.StatusCode
}

// seedSensitiveContact plants one canary per sensitivity tier directly in the
// database (the way the web app would have stored them) for user A.
func (e *e2eEnv) seedSensitiveContact() models.Contact {
	e.t.Helper()
	c := models.Contact{UserID: e.userA.ID, Firstname: "Sensitive", Lastname: "Subject"}
	require.NoError(e.t, e.db.Create(&c).Error)
	card := contactmodel.Card{
		Name: &contactmodel.Name{Components: []contactmodel.NameComponent{
			{Kind: "given", Value: "Sensitive"}, {Kind: "surname", Value: "Subject"}}},
		Addresses: []contactmodel.Address{
			{ID: "a-normal", Full: "1 Normal Street", Components: []contactmodel.AddressComponent{{Kind: "name", Value: "1 Normal Street"}}},
			{ID: "a-private", Full: e2ePrivateCanary, Components: []contactmodel.AddressComponent{{Kind: "name", Value: e2ePrivateCanary}}, Sensitivity: "private"},
			{ID: "a-secret", Full: e2eSecretCanary, Components: []contactmodel.AddressComponent{{Kind: "name", Value: e2eSecretCanary}}, Sensitivity: "secret"},
		},
	}
	cj, err := json.Marshal(card)
	require.NoError(e.t, err)
	require.NoError(e.t, e.db.Model(&models.Contact{}).Where("id = ?", c.ID).Update("card", string(cj)).Error)
	require.NoError(e.t, e.db.First(&c, c.ID).Error)
	for tier, val := range map[string]string{"private": e2ePrivatePref, "secret": e2eSecretPref} {
		require.NoError(e.t, e.db.Create(&models.Preference{
			UserID: e.userA.ID, EntityID: c.VCardUID, Category: "food", Key: "k" + tier, Value: val, Sensitivity: tier,
		}).Error)
	}
	return c
}

func (e *e2eEnv) storedContact(id uint) models.Contact {
	e.t.Helper()
	var c models.Contact
	require.NoError(e.t, e.db.First(&c, id).Error)
	return c
}

// e2eNum reads an integer-valued JSON number. MCP SDK v1.9 decodes exact
// integers as int64/json.Number instead of float64, so accept every shape the
// client has produced across versions.
func e2eNum(m map[string]any, key string) (int64, bool) {
	switch v := m[key].(type) {
	case float64:
		return int64(v), true
	case int64:
		return v, true
	case int:
		return int64(v), true
	case json.Number:
		n, err := v.Int64()
		return n, err == nil
	}
	return 0, false
}

// e2eID reads a numeric id. The contact and activity records use "id"; the
// note record is a lower-case DTO since #3743 (the helper still tolerates "ID").
func e2eID(t *testing.T, m map[string]any, key string) uint {
	t.Helper()
	n, ok := e2eNum(m, key)
	if !ok {
		n, ok = e2eNum(m, strings.ToUpper(key))
	}
	require.True(t, ok, "%s missing in %v", key, m)
	return uint(n)
}

func e2eInt(t *testing.T, m map[string]any, key string) int64 {
	t.Helper()
	n, ok := e2eNum(m, key)
	require.True(t, ok, "%s missing in %v", key, m)
	return n
}

func e2eGiven(first string) map[string]any {
	return map[string]any{"name": map[string]any{"components": []any{map[string]any{"kind": "given", "value": first}}}}
}

// docsServedTools parses the tool table of docs/mcp.md: name -> kind, for the
// rows whose status is "served".
func docsServedTools(t *testing.T) map[string]string {
	t.Helper()
	raw, err := os.ReadFile("../../docs/mcp.md")
	require.NoError(t, err)
	row := regexp.MustCompile("^\\| `([a-z_]+)` \\| (read|write) \\| (served|planned) \\|")
	out := map[string]string{}
	for _, line := range strings.Split(string(raw), "\n") {
		if m := row.FindStringSubmatch(line); m != nil && m[3] == "served" {
			out[m[1]] = m[2]
		}
	}
	return out
}

var e2eReadTools = []string{"search_contacts", "get_contact", "list_timeline", "run_cadence_report", "export_contact_markdown", "list_contacts"}

func TestMCPE2E_SDKClient(t *testing.T) {
	e := newE2EEnv(t)
	sens := e.seedSensitiveContact()
	foreignKey := e.seedForeignRows()

	t.Run("1 tools/list matches the served registry and docs/mcp.md", func(t *testing.T) {
		cs := e.connect("a-mcp")
		res, err := cs.ListTools(context.Background(), nil)
		require.NoError(t, err)
		listed := map[string]*mcp.Tool{}
		for _, tool := range res.Tools {
			listed[tool.Name] = tool
		}
		documented := docsServedTools(t)
		require.Len(t, documented, 14, "docs/mcp.md must document the 14 served tools")
		require.Len(t, listed, 14)
		for name, kind := range documented {
			tool, ok := listed[name]
			require.Truef(t, ok, "documented tool %s is not listed", name)
			schema, ok := tool.InputSchema.(map[string]any)
			require.Truef(t, ok, "%s inputSchema", name)
			assert.Equal(t, "object", schema["type"], name)
			props, _ := schema["properties"].(map[string]any)
			assert.NotEmpty(t, props, name)
			assert.Containsf(t, []string{"read", "write"}, kind, name)
		}
		for name := range listed {
			assert.Containsf(t, documented, name, "listed tool %s is undocumented", name)
		}
		required := func(name string) []string {
			var out []string
			schema, _ := listed[name].InputSchema.(map[string]any)
			if r, ok := schema["required"].([]any); ok {
				for _, v := range r {
					out = append(out, v.(string))
				}
			}
			return out
		}
		assert.Contains(t, required("search_contacts"), "query")
		assert.Contains(t, required("get_contact"), "id")
		assert.Contains(t, required("list_timeline"), "contact_id")
		assert.Contains(t, required("update_contact"), "id")
		assert.Contains(t, required("update_note"), "id")
		assert.Contains(t, required("create_note"), "content")
		assert.Contains(t, required("create_activity"), "title")
		for _, name := range []string{"create_contact", "create_note", "create_activity"} {
			props := listed[name].InputSchema.(map[string]any)["properties"].(map[string]any)
			assert.Containsf(t, props, "idempotency_key", name)
		}
		for _, name := range []string{"update_contact", "update_note", "update_activity"} {
			props := listed[name].InputSchema.(map[string]any)["properties"].(map[string]any)
			assert.Containsf(t, props, "if_match", name)
		}
	})

	t.Run("2 credential and scope matrix", func(t *testing.T) {
		// Endpoint-level rejections (no tool is reached, nothing is recorded).
		status, _ := e.rawRPC("")
		assert.Equal(t, http.StatusUnauthorized, status, "no credential")
		status, _ = e.rawRPC("Basic " + base64.StdEncoding.EncodeToString([]byte(e.userA.Username+":"+"password123")))
		assert.Equal(t, http.StatusUnauthorized, status, "HTTP Basic")
		status, _ = e.rawRPC("Bearer mycorrhizal_e2e_revoked_or_unknown")
		assert.Equal(t, http.StatusUnauthorized, status, "unknown token")
		status, _ = e.rawRPC("Bearer " + e.tokens["a-carddav"])
		assert.Equal(t, http.StatusForbidden, status, "CardDAV-scoped token")
		status, body := e.rawRPC("Bearer " + e.tokens["a-nomcp"])
		assert.Equal(t, http.StatusForbidden, status, "token without the mcp scope")
		assert.Contains(t, body, "auth_token_scope_required")
		status, _ = e.rawRPC("Bearer " + e.tokens["a-mcp"])
		assert.Equal(t, http.StatusOK, status, "mcp scope reaches the endpoint")
		// The SDK client cannot even open a session without the mcp scope.
		_, err := e.tryConnect("a-nomcp")
		assert.Error(t, err)
		_, err = e.tryConnect("a-carddav")
		assert.Error(t, err)

		// mcp-only: the 5 read tools work.
		ro := e.connect("a-mcp")
		e.ok(ro, &e.userA, "search_contacts", map[string]any{"query": "Sensitive"})
		e.ok(ro, &e.userA, "get_contact", map[string]any{"id": sens.ID})
		e.ok(ro, &e.userA, "list_timeline", map[string]any{"contact_id": sens.ID})
		e.ok(ro, &e.userA, "run_cadence_report", map[string]any{})
		e.ok(ro, &e.userA, "export_contact_markdown", map[string]any{"id": sens.ID})
		e.ok(ro, &e.userA, "list_contacts", map[string]any{})

		// mcp-only: every write tool is refused with the documented reason and
		// nothing is written.
		before := e.countRows()
		writes := map[string]map[string]any{
			"create_contact":      {"card": e2eGiven("Nope")},
			"update_contact":      {"id": sens.ID, "card": e2eGiven("Nope")},
			"favourite_contact":   {"id": sens.ID},
			"unfavourite_contact": {"id": sens.ID},
			"create_note":         {"content": "nope", "date": "2026-12-08T12:00:00Z"},
			"update_note":         {"id": 1, "content": "nope", "date": "2026-12-08T12:00:00Z"},
			"create_activity":     {"title": "nope", "date": "2026-12-08T12:00:00Z"},
			"update_activity":     {"id": 1, "title": "nope", "date": "2026-12-08T12:00:00Z"},
		}
		names := make([]string, 0, len(writes))
		for n := range writes {
			names = append(names, n)
		}
		sort.Strings(names)
		for _, name := range names {
			r := e.call(ro, &e.userA, name, writes[name], models.MCPCallRefused, controllers.MCPReasonScope)
			assert.Contains(t, r.text, "api:write", name)
		}
		assert.Equal(t, before, e.countRows(), "a refused write changes nothing")
	})

	// A full-scope session for the remaining scenarios.
	a := e.connect("a-mcp-write")
	b := e.connect("b-mcp-write")

	var contactID uint
	var contactRev string
	t.Run("3 contact round trip with the REST entity shape", func(t *testing.T) {
		created := e.ok(a, &e.userA, "create_contact", map[string]any{"card": e2eGiven("Zephyrine"), "crm": map[string]any{}})
		contactID = e2eID(t, created.structured, "id")
		assert.Equal(t, int64(1), e2eInt(t, created.structured, "revision"))
		assert.Contains(t, created.structured, "card")
		assert.Contains(t, created.structured, "crm")
		assert.Equal(t, e.userA.ID, e.storedContact(contactID).UserID)

		got := e.ok(a, &e.userA, "get_contact", map[string]any{"id": contactID})
		rec, _ := got.structured["contact"].(map[string]any)
		require.NotNil(t, rec, "%v", got.structured)
		assert.Equal(t, int64(contactID), e2eInt(t, rec, "id"))
		assert.Equal(t, e.storedContact(contactID).Revision, e2eInt(t, rec, "revision"))

		card := rec["card"].(map[string]any)
		card["name"] = e2eGiven("Zephyra")["name"]
		upd := e.ok(a, &e.userA, "update_contact", map[string]any{"id": contactID, "card": card, "crm": rec["crm"], "if_match": strconv.FormatInt(e2eInt(t, rec, "revision"), 10)})
		assert.Greater(t, e2eInt(t, upd.structured, "revision"), e2eInt(t, rec, "revision"))
		contactRev = strconv.FormatInt(e2eInt(t, upd.structured, "revision"), 10)
		assert.Equal(t, "Zephyra", e.storedContact(contactID).Firstname)

		fav := e.ok(a, &e.userA, "favourite_contact", map[string]any{"id": contactID})
		assert.Equal(t, true, fav.structured["is_favorite"])
		assert.True(t, e.storedContact(contactID).IsFavorite)
		unfav := e.ok(a, &e.userA, "unfavourite_contact", map[string]any{"id": contactID})
		assert.Equal(t, false, unfav.structured["is_favorite"])
		assert.False(t, e.storedContact(contactID).IsFavorite)
		// Idempotent.
		e.ok(a, &e.userA, "unfavourite_contact", map[string]any{"id": contactID})
	})

	var attachedNoteID, looseNoteID uint
	var activityID uint
	t.Run("3b notes and activities round trip", func(t *testing.T) {
		n := e.ok(a, &e.userA, "create_note", map[string]any{"content": "attached " + e2eNoteCanary, "date": "2026-12-01T10:00:00Z", "contact_id": contactID})
		attachedNoteID = e2eID(t, n.structured, "id")
		assert.Equal(t, int64(contactID), e2eInt(t, n.structured, "contact_id"))
		loose := e.ok(a, &e.userA, "create_note", map[string]any{"content": "unassociated " + e2eNoteCanary, "date": "2026-12-02T10:00:00Z"})
		looseNoteID = e2eID(t, loose.structured, "id")
		assert.Nil(t, loose.structured["contact_id"], "an unassociated note has no contact")

		up := e.ok(a, &e.userA, "update_note", map[string]any{"id": attachedNoteID, "content": "edited", "date": "2026-12-01T10:00:00Z", "contact_id": contactID})
		assert.Equal(t, "edited", up.structured["content"])
		// Omitting contact_id on update unlinks the note, as PUT does.
		up = e.ok(a, &e.userA, "update_note", map[string]any{"id": looseNoteID, "content": "still loose", "date": "2026-12-02T10:00:00Z"})
		assert.Nil(t, up.structured["contact_id"])

		act := e.ok(a, &e.userA, "create_activity", map[string]any{"title": "Coffee", "date": "2026-12-03T09:00:00Z", "contact_ids": []any{contactID}, "type": "meeting"})
		activityID = e2eID(t, act.structured, "id")
		require.NotZero(t, activityID, "%v", act.structured)
		assert.Equal(t, "Coffee", act.structured["title"])
		upa := e.ok(a, &e.userA, "update_activity", map[string]any{"id": activityID, "title": "Coffee and cake", "date": "2026-12-03T09:00:00Z"})
		assert.Equal(t, "Coffee and cake", upa.structured["title"])
		assert.Equal(t, "meeting", upa.structured["type"], "an omitted type keeps the stored value")
		assert.NotEmpty(t, upa.structured["contacts"], "omitted contact_ids keeps the links")

		// The timeline shows the attached note and the activity.
		tl := e.ok(a, &e.userA, "list_timeline", map[string]any{"contact_id": contactID, "since": "2026-11-01", "until": "2026-12-08"})
		assert.Contains(t, tl.text, "edited")
		assert.Contains(t, tl.text, "Coffee and cake")
	})

	t.Run("4 create idempotency", func(t *testing.T) {
		in := map[string]any{"card": e2eGiven("Idem"), "idempotency_key": "e2e-idem-1"}
		first := e.ok(a, &e.userA, "create_contact", in)
		replay := e.ok(a, &e.userA, "create_contact", in)
		assert.Equal(t, first.structured["id"], replay.structured["id"], "same key + same input replays")
		var n int64
		require.NoError(t, e.db.Model(&models.Contact{}).Where("user_id = ? AND firstname = ?", e.userA.ID, "Idem").Count(&n).Error)
		assert.EqualValues(t, 1, n, "no duplicate row")

		diff := map[string]any{"card": e2eGiven("IdemOther"), "idempotency_key": "e2e-idem-1"}
		r := e.call(a, &e.userA, "create_contact", diff, models.MCPCallRefused, "common_idempotency_key_reused")
		assert.Contains(t, r.text, "common_idempotency_key_reused")
		require.NoError(t, e.db.Model(&models.Contact{}).Where("user_id = ? AND firstname = ?", e.userA.ID, "IdemOther").Count(&n).Error)
		assert.Zero(t, n, "the conflicting create made nothing")

		// Notes and activities share the contract.
		noteIn := map[string]any{"content": "idem note", "date": "2026-12-04T10:00:00Z", "idempotency_key": "e2e-idem-note"}
		n1 := e.ok(a, &e.userA, "create_note", noteIn)
		n2 := e.ok(a, &e.userA, "create_note", noteIn)
		assert.Equal(t, n1.structured["id"], n2.structured["id"])
		actIn := map[string]any{"title": "idem act", "date": "2026-12-04T10:00:00Z", "idempotency_key": "e2e-idem-act"}
		a1 := e.ok(a, &e.userA, "create_activity", actIn)
		a2 := e.ok(a, &e.userA, "create_activity", actIn)
		assert.Equal(t, a1.structured["id"], a2.structured["id"])
		var notes, acts int64
		require.NoError(t, e.db.Model(&models.Note{}).Where("user_id = ? AND content = ?", e.userA.ID, "idem note").Count(&notes).Error)
		require.NoError(t, e.db.Model(&models.Activity{}).Where("user_id = ? AND title = ?", e.userA.ID, "idem act").Count(&acts).Error)
		assert.EqualValues(t, 1, notes)
		assert.EqualValues(t, 1, acts)
	})

	t.Run("5 stale if_match is refused with expected_revision", func(t *testing.T) {
		before := e.storedContact(contactID)
		r := e.call(a, &e.userA, "update_contact", map[string]any{"id": contactID, "if_match": "999", "card": e2eGiven("Stale")}, models.MCPCallRefused, "common_precondition_failed")
		assert.Contains(t, r.text, "common_precondition_failed")
		assert.Contains(t, r.text, `"expected_revision":`+strconv.FormatInt(before.Revision, 10))
		assert.Equal(t, before, e.storedContact(contactID), "the row is byte-identical after a stale write")

		var note models.Note
		require.NoError(t, e.db.First(&note, attachedNoteID).Error)
		r = e.call(a, &e.userA, "update_note", map[string]any{"id": attachedNoteID, "if_match": "999", "content": "stale", "date": "2026-12-01T10:00:00Z"}, models.MCPCallRefused, "common_precondition_failed")
		assert.Contains(t, r.text, "expected_revision")
		var noteAfter models.Note
		require.NoError(t, e.db.First(&noteAfter, attachedNoteID).Error)
		assert.Equal(t, note, noteAfter)

		var act models.Activity
		require.NoError(t, e.db.First(&act, "id = ?", activityID).Error)
		r = e.call(a, &e.userA, "update_activity", map[string]any{"id": activityID, "if_match": "999", "title": "stale", "date": "2026-12-03T09:00:00Z"}, models.MCPCallRefused, "common_precondition_failed")
		assert.Contains(t, r.text, "expected_revision")
		var actAfter models.Activity
		require.NoError(t, e.db.First(&actAfter, "id = ?", activityID).Error)
		assert.Equal(t, act, actAfter)

		// The current revision is accepted.
		e.ok(a, &e.userA, "update_contact", map[string]any{"id": contactID, "if_match": strconv.FormatInt(before.Revision, 10), "card": e2eGiven("Zephyra")})
		_ = contactRev
	})

	t.Run("6 a blind update_contact keeps private and secret elements", func(t *testing.T) {
		// The assistant read the contact without include_sensitive and sends it
		// straight back with a new name.
		read := e.ok(a, &e.userA, "get_contact", map[string]any{"id": sens.ID})
		rec := read.structured["contact"].(map[string]any)
		card := rec["card"].(map[string]any)
		card["name"] = e2eGiven("Renamed")["name"]
		e.ok(a, &e.userA, "update_contact", map[string]any{"id": sens.ID, "card": card, "crm": rec["crm"]})

		after := e.storedContact(sens.ID)
		assert.Equal(t, "Renamed", after.Firstname)
		ids := map[string]string{}
		for _, ad := range after.Card.Addresses {
			ids[ad.ID] = ad.Full
		}
		assert.Equal(t, e2ePrivateCanary, ids["a-private"], "private address survives a blind update")
		assert.Equal(t, e2eSecretCanary, ids["a-secret"], "secret address survives a blind update")
		// Relationship-free preferences are a separate record and untouched.
		var prefs int64
		require.NoError(t, e.db.Model(&models.Preference{}).Where("entity_id = ?", sens.VCardUID).Count(&prefs).Error)
		assert.EqualValues(t, 2, prefs)
	})

	t.Run("7 sensitivity: default never leaks, include_sensitive opt-in, export never secret", func(t *testing.T) {
		canaries := []string{e2ePrivateCanary, e2eSecretCanary, e2eSecretPref, e2ePrivatePref}
		for _, name := range []string{"search_contacts", "get_contact", "list_timeline", "run_cadence_report", "export_contact_markdown", "list_contacts"} {
			args := map[string]any{}
			switch name {
			case "search_contacts":
				args["query"] = "Renamed"
			case "list_timeline":
				args["contact_id"] = sens.ID
			case "get_contact", "export_contact_markdown":
				args["id"] = sens.ID
			}
			r := e.ok(a, &e.userA, name, args)
			for _, c := range canaries {
				assert.NotContainsf(t, r.text, c, "%s default must not return %s", name, c)
			}
		}
		// A search for the private/secret address text finds nothing by default.
		r := e.ok(a, &e.userA, "search_contacts", map[string]any{"query": "CanaryPrivateStreet"})
		assert.NotContains(t, r.text, "Renamed")
		// With the opt-in the same search finds the contact by its private address.
		r = e.ok(a, &e.userA, "search_contacts", map[string]any{"query": "CanaryPrivateStreet", "include_sensitive": true})
		assert.Contains(t, r.text, "Renamed", "include_sensitive makes private address text searchable")

		// Opt-in: private is returned; the response projection of get_contact
		// is the REST one.
		opt := e.ok(a, &e.userA, "get_contact", map[string]any{"id": sens.ID, "include_sensitive": true})
		assert.Contains(t, opt.text, e2ePrivateCanary, "include_sensitive returns private data")

		// export_contact_markdown NEVER returns the secret tier, whatever the
		// input: the default call, a private-ceiling attempt, and an unknown
		// argument (which is invalid input, never a bypass).
		for _, args := range []map[string]any{
			{"id": sens.ID},
			{"id": sens.ID, "include_sensitive": true},
			{"id": sens.ID, "include_sensitive": true, "include_secret": true, "ceiling": "secret"},
		} {
			ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
			res, err := a.CallTool(ctx, &mcp.CallToolParams{Name: "export_contact_markdown", Arguments: args})
			cancel()
			var text string
			if err != nil {
				text = err.Error()
			} else {
				for _, c := range res.Content {
					if tc, ok := c.(*mcp.TextContent); ok {
						text += tc.Text
					}
				}
			}
			assert.NotContains(t, text, e2eSecretCanary, "export input %v", args)
			assert.NotContains(t, text, e2eSecretPref, "export input %v", args)
			// Ledger: the first two are valid or invalid depending on the
			// published schema; record what the server recorded below.
			e.expectedA = append(e.expectedA, e.exportExpectation(res, err))
		}
	})

	t.Run("8 cross-account ids are not found on every tool", func(t *testing.T) {
		// B's own history must show only these calls. A's ids belong to A.
		aContact, aNote, aActivity := contactID, attachedNoteID, activityID
		before := e.countRows()
		beforeContact := e.storedContact(aContact)
		for _, tool := range []string{"get_contact", "export_contact_markdown", "favourite_contact", "unfavourite_contact"} {
			e.notFound(b, &e.userB, tool, map[string]any{"id": aContact})
		}
		e.notFound(b, &e.userB, "list_timeline", map[string]any{"contact_id": aContact})
		e.notFound(b, &e.userB, "update_contact", map[string]any{"id": aContact, "card": e2eGiven("Hijack")})
		e.notFound(b, &e.userB, "update_note", map[string]any{"id": aNote, "content": "hijack", "date": "2026-12-01T10:00:00Z"})
		e.notFound(b, &e.userB, "update_activity", map[string]any{"id": aActivity, "title": "hijack", "date": "2026-12-03T09:00:00Z"})
		e.notFound(b, &e.userB, "create_note", map[string]any{"content": "hijack", "date": "2026-12-01T10:00:00Z", "contact_id": aContact})
		e.notFound(b, &e.userB, "create_activity", map[string]any{"title": "hijack", "date": "2026-12-03T09:00:00Z", "contact_ids": []any{aContact}})
		// Searches and the cadence report simply find nothing of A's.
		for _, q := range []string{"Zephyra", "edited", "Coffee"} {
			s := e.ok(b, &e.userB, "search_contacts", map[string]any{"query": q})
			for _, section := range []string{"contacts", "notes", "activities"} {
				assert.Emptyf(t, s.structured[section], "B's search %q must not see A's %s", q, section)
			}
		}
		list := e.ok(b, &e.userB, "list_contacts", map[string]any{"include_archived": true})
		for _, it := range list.structured["contacts"].([]any) {
			assert.NotEqual(t, float64(aContact), it.(map[string]any)["id"], "B's list must not contain A's contact")
		}
		cad := e.ok(b, &e.userB, "run_cadence_report", map[string]any{})
		assert.Equal(t, int64(0), e2eInt(t, cad.structured, "total"))

		assert.Equal(t, before, e.countRows(), "B's attempts created and changed nothing")
		assert.Equal(t, beforeContact, e.storedContact(aContact), "A's contact is untouched")
		_ = foreignKey
	})

	t.Run("10 invalid input is recorded invalid and the session survives", func(t *testing.T) {
		// An argument the tool does not declare, and a missing required one.
		e.call(a, &e.userA, "get_contact", map[string]any{"id": contactID, "definitely_not_an_argument": "SHOULD-NOT-BE-STORED"}, models.MCPCallInvalid, controllers.MCPReasonInvalidArguments)
		e.call(a, &e.userA, "get_contact", map[string]any{}, models.MCPCallInvalid, controllers.MCPReasonInvalidArguments)
		// The same session still serves a valid call.
		e.ok(a, &e.userA, "get_contact", map[string]any{"id": contactID})
	})

	t.Run("9 call history has one masked row per tool call, per account", func(t *testing.T) {
		for _, side := range []struct {
			label    string
			expected []e2eExpected
			other    string
		}{
			{"a-history", e.expectedA, "b-history"},
			{"b-history", e.expectedB, "a-history"},
		} {
			rows := e.historyRows(side.label)
			var got []e2eExpected
			for _, r := range rows {
				got = append(got, e2eExpected{tool: r.Tool, result: r.Result, reason: r.ReasonCode})
			}
			require.Equal(t, side.expected, got, "%s: exactly one history row per tools/call, in order", side.label)
			for _, r := range rows {
				assert.Equal(t, models.MCPCredentialAPIToken, r.CredentialKind)
				var detail struct {
					Params, Response json.RawMessage
				}
				require.Equal(t, http.StatusOK, e.restGet(side.label, "/api/v1/mcp-calls/"+strconv.Itoa(int(r.ID)), &detail))
				stored := string(detail.Params) + string(detail.Response)
				if r.Tool == "search_contacts" {
					// The search query is documented as stored (allow-listed): the
					// scenario searches for the canary text on purpose.
					stored = strings.ReplaceAll(stored, "CanaryPrivateStreet", "")
				}
				for _, canary := range []string{e2ePrivateCanary, e2eSecretCanary, e2eSecretPref, e2ePrivatePref, e2eNoteCanary, "SHOULD-NOT-BE-STORED", "Zephyrine", "hijack"} {
					assert.NotContainsf(t, stored, canary, "%s call %d (%s) stored a value", side.label, r.ID, r.Tool)
				}
			}
		}
		// Field names and counts are what is stored for a write.
		var create *e2eHistoryRow
		for _, r := range e.historyRows("a-history") {
			if r.Tool == "create_contact" && r.Result == models.MCPCallSucceeded {
				rr := r
				create = &rr
				break
			}
		}
		require.NotNil(t, create)
		var detail struct{ Params json.RawMessage }
		require.Equal(t, http.StatusOK, e.restGet("a-history", "/api/v1/mcp-calls/"+strconv.Itoa(int(create.ID)), &detail))
		assert.Contains(t, string(detail.Params), "card", "the supplied field name is recorded")

		// The other account's history holds none of A's calls: B's rows are only
		// B's tools (checked against the ledger above) and A's ids 404.
		aRows := e.historyRows("a-history")
		require.NotEmpty(t, aRows)
		assert.Equal(t, http.StatusNotFound, e.restGet("b-history", "/api/v1/mcp-calls/"+strconv.Itoa(int(aRows[0].ID)), nil))
	})
}

type e2eHistoryRow struct {
	ID             uint   `json:"id"`
	Tool           string `json:"tool"`
	Result         string `json:"result"`
	ReasonCode     string `json:"reason_code"`
	CredentialKind string `json:"credential_kind"`
}

// historyRows returns the account's whole call history, oldest first, via the
// real REST endpoint.
func (e *e2eEnv) historyRows(label string) []e2eHistoryRow {
	e.t.Helper()
	var all []e2eHistoryRow
	cursor := ""
	for {
		var page struct {
			Items      []e2eHistoryRow `json:"items"`
			NextCursor string          `json:"next_cursor"`
		}
		path := "/api/v1/mcp-calls?limit=100"
		if cursor != "" {
			path += "&cursor=" + cursor
		}
		require.Equal(e.t, http.StatusOK, e.restGet(label, path, &page))
		all = append(all, page.Items...)
		if page.NextCursor == "" {
			break
		}
		cursor = page.NextCursor
	}
	sort.Slice(all, func(i, j int) bool { return all[i].ID < all[j].ID })
	return all
}

// exportExpectation classifies an export_contact_markdown call made with a
// deliberately odd input: a successful render is "succeeded"; invalid input is
// recorded "invalid".
func (e *e2eEnv) exportExpectation(res *mcp.CallToolResult, err error) e2eExpected {
	if err == nil && !res.IsError {
		return e2eExpected{tool: "export_contact_markdown", result: models.MCPCallSucceeded}
	}
	return e2eExpected{tool: "export_contact_markdown", result: models.MCPCallInvalid, reason: controllers.MCPReasonInvalidArguments}
}

// countRows counts every user-authored row the write tools can create or
// change, so "nothing was written" is a number comparison.
func (e *e2eEnv) countRows() [4]int64 {
	var out [4]int64
	for i, m := range []any{&models.Contact{}, &models.Note{}, &models.Activity{}, &models.IdempotencyKey{}} {
		require.NoError(e.t, e.db.Unscoped().Model(m).Count(&out[i]).Error)
	}
	return out
}

// seedForeignRows is a placeholder for symmetric ownership: user B owns one
// contact too, so a cross-account lookup is not "empty database" luck.
func (e *e2eEnv) seedForeignRows() uint {
	c := models.Contact{UserID: e.userB.ID, Firstname: "Bobs", Lastname: "Own"}
	require.NoError(e.t, e.db.Create(&c).Error)
	return c.ID
}
