package controllers

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

type mcpCallAPIFixture struct {
	db     *gorm.DB
	router *gin.Engine
	alice  models.User
	bob    models.User
}

func newMCPCallAPIFixture(t *testing.T) *mcpCallAPIFixture {
	t.Helper()
	gin.SetMode(gin.ReleaseMode)
	db := dbtest.New(t)
	alice := models.User{Username: "alice", Password: "password123", Email: "alice@example.com"}
	bob := models.User{Username: "bob", Password: "password123", Email: "bob@example.com"}
	require.NoError(t, db.Create(&alice).Error)
	require.NoError(t, db.Create(&bob).Error)
	router := gin.New()
	router.Use(func(c *gin.Context) {
		c.Set("db", db)
		c.Set("cfg", config.Config{ReminderTimezone: "UTC"})
		if raw := c.GetHeader("X-Test-User"); raw != "" {
			id, _ := strconv.ParseUint(raw, 10, 64)
			c.Set("userID", uint(id))
		}
		c.Next()
	})
	router.GET("/api/v1/mcp-calls", ListMCPCalls)
	router.GET("/api/v1/mcp-calls/:id", GetMCPCall)
	return &mcpCallAPIFixture{db: db, router: router, alice: alice, bob: bob}
}

func (f *mcpCallAPIFixture) get(t *testing.T, userID uint, path string) (int, []byte) {
	t.Helper()
	req := httptest.NewRequest(http.MethodGet, path, nil)
	if userID != 0 {
		req.Header.Set("X-Test-User", strconv.FormatUint(uint64(userID), 10))
	}
	w := httptest.NewRecorder()
	f.router.ServeHTTP(w, req)
	return w.Code, w.Body.Bytes()
}

func (f *mcpCallAPIFixture) seed(t *testing.T, userID uint, tool, result string, at time.Time) models.MCPToolCall {
	t.Helper()
	row := models.MCPToolCall{
		UserID: userID, CredentialKind: models.MCPCredentialSession, Tool: tool, Operation: "op",
		Result: result, Params: `{"query":"q"}`, Response: `{"keys":["a"]}`, CreatedAt: at.UTC(),
	}
	require.NoError(t, f.db.Create(&row).Error)
	return row
}

func decodeMCPCallList(t *testing.T, body []byte) MCPToolCallList {
	t.Helper()
	var out MCPToolCallList
	require.NoError(t, json.Unmarshal(body, &out))
	return out
}

func TestMCPCallsAPI_ListIsOwnerScopedAndPaginated(t *testing.T) {
	f := newMCPCallAPIFixture(t)
	base := time.Date(2026, 12, 1, 12, 0, 0, 0, time.UTC)
	var aliceIDs []uint
	for i := 0; i < 5; i++ {
		aliceIDs = append(aliceIDs, f.seed(t, f.alice.ID, "search_contacts", models.MCPCallSucceeded, base.Add(time.Duration(i)*time.Hour)).ID)
	}
	bobRow := f.seed(t, f.bob.ID, "get_contact", models.MCPCallSucceeded, base)

	status, body := f.get(t, f.alice.ID, "/api/v1/mcp-calls?limit=2")
	require.Equal(t, http.StatusOK, status)
	page1 := decodeMCPCallList(t, body)
	require.Len(t, page1.Items, 2)
	assert.Equal(t, 2, page1.Limit)
	assert.Equal(t, aliceIDs[4], page1.Items[0].ID, "newest first")
	assert.Equal(t, aliceIDs[3], page1.Items[1].ID)
	require.NotEmpty(t, page1.NextCursor)

	_, body = f.get(t, f.alice.ID, "/api/v1/mcp-calls?limit=2&cursor="+page1.NextCursor)
	page2 := decodeMCPCallList(t, body)
	require.Len(t, page2.Items, 2)
	assert.Equal(t, aliceIDs[2], page2.Items[0].ID)

	_, body = f.get(t, f.alice.ID, "/api/v1/mcp-calls?limit=2&cursor="+page2.NextCursor)
	page3 := decodeMCPCallList(t, body)
	require.Len(t, page3.Items, 1)
	assert.Empty(t, page3.NextCursor, "last page has no cursor")

	// Never another account's rows, and the list omits the summaries.
	for _, p := range []MCPToolCallList{page1, page2, page3} {
		for _, it := range p.Items {
			assert.NotEqual(t, bobRow.ID, it.ID)
		}
	}
	var raw map[string]any
	require.NoError(t, json.Unmarshal(body, &raw))
	assert.NotContains(t, raw["items"].([]any)[0], "params")

	// Bob sees only his own.
	_, body = f.get(t, f.bob.ID, "/api/v1/mcp-calls")
	bobList := decodeMCPCallList(t, body)
	require.Len(t, bobList.Items, 1)
	assert.Equal(t, bobRow.ID, bobList.Items[0].ID)
	assert.Equal(t, mcpCallsDefaultLimit, bobList.Limit)

	// An empty history is an empty array, not null.
	f2 := newMCPCallAPIFixture(t)
	_, body = f2.get(t, f2.alice.ID, "/api/v1/mcp-calls")
	assert.Contains(t, string(body), `"items":[]`)

	// A foreign user's cursor value cannot leak rows: cursors are only ids.
	status, _ = f.get(t, f.alice.ID, "/api/v1/mcp-calls?cursor=not-a-cursor")
	assert.Equal(t, http.StatusBadRequest, status)
	status, _ = f.get(t, 0, "/api/v1/mcp-calls")
	assert.Equal(t, http.StatusUnauthorized, status)
}

func TestMCPCallsAPI_Filters(t *testing.T) {
	f := newMCPCallAPIFixture(t)
	day := func(d int) time.Time { return time.Date(2026, 11, d, 10, 0, 0, 0, time.UTC) }
	a := f.seed(t, f.alice.ID, "search_contacts", models.MCPCallSucceeded, day(1))
	b := f.seed(t, f.alice.ID, "get_contact", models.MCPCallRefused, day(10))
	c := f.seed(t, f.alice.ID, "get_contact", models.MCPCallSucceeded, day(20))
	f.seed(t, f.bob.ID, "get_contact", models.MCPCallRefused, day(10))

	ids := func(q string) []uint {
		t.Helper()
		status, body := f.get(t, f.alice.ID, "/api/v1/mcp-calls?"+q)
		require.Equal(t, http.StatusOK, status, string(body))
		var got []uint
		for _, it := range decodeMCPCallList(t, body).Items {
			got = append(got, it.ID)
		}
		return got
	}
	assert.Equal(t, []uint{c.ID, b.ID}, ids("tool=get_contact"))
	assert.Equal(t, []uint{b.ID}, ids("result=refused"), "bob's refused row is not alice's")
	assert.Equal(t, []uint{c.ID, b.ID}, ids("since=2026-11-05"))
	assert.Equal(t, []uint{b.ID, a.ID}, ids("until=2026-11-10"), "a bare until date is inclusive")
	assert.Equal(t, []uint{b.ID}, ids("since=2026-11-05T00:00:00Z&until=2026-11-15"))
	assert.Equal(t, []uint{c.ID}, ids("tool=get_contact&result=succeeded"))
	assert.Len(t, ids("limit=0"), 3, "a bad limit falls back to the default")
	assert.Len(t, ids("limit=100000"), 3, "an oversize limit is clamped")

	for _, q := range []string{"result=bogus", "since=yesterday", "until=2026-13-45", "tool=" + strings.Repeat("a", 65)} {
		status, _ := f.get(t, f.alice.ID, "/api/v1/mcp-calls?"+q)
		assert.Equalf(t, http.StatusBadRequest, status, q)
	}
}

func TestMCPCallsAPI_DetailIsOwnerScoped(t *testing.T) {
	f := newMCPCallAPIFixture(t)
	token := models.ApiToken{UserID: f.alice.ID, Name: "Claude Desktop", TokenHash: "h"}
	require.NoError(t, f.db.Create(&token).Error)
	row := f.seed(t, f.alice.ID, "search_contacts", models.MCPCallSucceeded, time.Now())
	require.NoError(t, f.db.Model(&row).Updates(map[string]any{"api_token_id": token.ID, "credential_kind": models.MCPCredentialAPIToken}).Error)
	require.NoError(t, f.db.Delete(&token).Error, "a revoked/deleted token keeps naming its history")

	status, body := f.get(t, f.alice.ID, "/api/v1/mcp-calls/"+strconv.Itoa(int(row.ID)))
	require.Equal(t, http.StatusOK, status)
	var detail map[string]any
	require.NoError(t, json.Unmarshal(body, &detail))
	assert.Equal(t, "search_contacts", detail["tool"])
	assert.Equal(t, "Claude Desktop", detail["token_name"])
	assert.Equal(t, map[string]any{"query": "q"}, detail["params"])
	assert.Equal(t, map[string]any{"keys": []any{"a"}}, detail["response"])

	// Cross-account is a 404 -- the same as a missing row -- from both routes.
	status, _ = f.get(t, f.bob.ID, "/api/v1/mcp-calls/"+strconv.Itoa(int(row.ID)))
	assert.Equal(t, http.StatusNotFound, status)
	status, _ = f.get(t, f.alice.ID, "/api/v1/mcp-calls/999999")
	assert.Equal(t, http.StatusNotFound, status)
	status, _ = f.get(t, f.alice.ID, "/api/v1/mcp-calls/abc")
	assert.Equal(t, http.StatusBadRequest, status)

	// A row whose summary is empty or corrupt still serves valid JSON.
	require.NoError(t, f.db.Exec("UPDATE mcp_tool_calls SET params = '', response = 'not json' WHERE id = ?", row.ID).Error)
	_, body = f.get(t, f.alice.ID, "/api/v1/mcp-calls/"+strconv.Itoa(int(row.ID)))
	require.NoError(t, json.Unmarshal(body, &detail))
	assert.Equal(t, map[string]any{}, detail["params"])
	assert.Equal(t, map[string]any{}, detail["response"])
}

func TestMCPCallsAPI_DatabaseErrors(t *testing.T) {
	f := newMCPCallAPIFixture(t)
	row := f.seed(t, f.alice.ID, "search_contacts", models.MCPCallSucceeded, time.Now())
	require.NoError(t, f.db.Model(&row).Update("api_token_id", 1).Error)
	dbtest.HideTable(t, f.db, "api_tokens")
	status, _ := f.get(t, f.alice.ID, "/api/v1/mcp-calls")
	assert.Equal(t, http.StatusInternalServerError, status)
	status, _ = f.get(t, f.alice.ID, "/api/v1/mcp-calls/"+strconv.Itoa(int(row.ID)))
	assert.Equal(t, http.StatusInternalServerError, status)

	f2 := newMCPCallAPIFixture(t)
	dbtest.HideTable(t, f2.db, "mcp_tool_calls")
	status, _ = f2.get(t, f2.alice.ID, "/api/v1/mcp-calls")
	assert.Equal(t, http.StatusInternalServerError, status)
	status, _ = f2.get(t, f2.alice.ID, "/api/v1/mcp-calls/1")
	assert.Equal(t, http.StatusInternalServerError, status)
}

// The history must be read-only: no write route exists for it.
func TestMCPCallsAPI_NoWriteMethods(t *testing.T) {
	f := newMCPCallAPIFixture(t)
	for _, method := range []string{http.MethodPost, http.MethodPut, http.MethodPatch, http.MethodDelete} {
		req := httptest.NewRequest(method, "/api/v1/mcp-calls/1", nil)
		req.Header.Set("X-Test-User", strconv.Itoa(int(f.alice.ID)))
		w := httptest.NewRecorder()
		f.router.ServeHTTP(w, req)
		assert.Equalf(t, http.StatusNotFound, w.Code, "%s must not be routable", method)
	}
}
