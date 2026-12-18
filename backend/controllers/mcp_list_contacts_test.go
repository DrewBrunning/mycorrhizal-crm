package controllers

import (
	"context"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"strconv"
	"testing"
	"time"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// list_contacts (issue #3838): a read-only MCP wrapper over GET /contacts that
// returns only the ContactSummary shape, cursor paginated.

func mcpListContactsCall(t *testing.T, f *mcpFixture, userID uint, args map[string]any) (items []map[string]any, next string, res mcpCallResult) {
	t.Helper()
	res = f.call(t, userID, "list_contacts", args)
	require.False(t, res.isError, res.text)
	raw, err := json.Marshal(res.structured["contacts"])
	require.NoError(t, err)
	require.NoError(t, json.Unmarshal(raw, &items))
	next, _ = res.structured["next_cursor"].(string)
	return items, next, res
}

func TestMCP_ListContacts_ReturnsSlimSummaryNotFullCard(t *testing.T) {
	f := newMCPFixture(t)
	seedMCPContacts(t, f.db, f.alice.ID, 3, "Slim")

	items, next, res := mcpListContactsCall(t, f, f.alice.ID, nil)
	require.Len(t, items, 3)
	assert.Empty(t, next, "everything fits in one page")

	// The key set is exactly ContactSummary's, so no card/crm/notes leak in.
	wantKeys := map[string]bool{}
	raw, err := json.Marshal(models.ContactSummary{})
	require.NoError(t, err)
	var shape map[string]any
	require.NoError(t, json.Unmarshal(raw, &shape))
	for k := range shape {
		wantKeys[k] = true
	}
	for _, it := range items {
		for k := range it {
			assert.Truef(t, wantKeys[k], "unexpected key %q in a list_contacts item", k)
		}
		for _, k := range []string{"id", "uid", "firstname", "lastname", "archived", "is_favorite"} {
			assert.Containsf(t, it, k, "missing %q", k)
		}
		for _, banned := range []string{"card", "crm", "notes", "activities", "reminders", "passthrough"} {
			assert.NotContains(t, it, banned)
		}
	}
	assert.NotContains(t, res.text, `"card"`)
}

func TestMCP_ListContacts_CursorPagesWithoutDuplicates(t *testing.T) {
	f := newMCPFixture(t)
	seedMCPContacts(t, f.db, f.alice.ID, 7, "Page")

	seen := map[float64]bool{}
	cursor := ""
	pages := 0
	for {
		args := map[string]any{"limit": 3}
		if cursor != "" {
			args["cursor"] = cursor
		}
		items, next, _ := mcpListContactsCall(t, f, f.alice.ID, args)
		pages++
		for _, it := range items {
			id := it["id"].(float64)
			assert.Falsef(t, seen[id], "contact %v returned twice", id)
			seen[id] = true
		}
		if next == "" {
			break
		}
		require.Len(t, items, 3, "a page with a next cursor is full")
		cursor = next
		require.Less(t, pages, 10, "cursor must terminate")
	}
	assert.Len(t, seen, 7)
	assert.Equal(t, 3, pages)
}

func TestMCP_ListContacts_ArchivedExcludedUnlessRequested(t *testing.T) {
	f := newMCPFixture(t)
	cs := seedMCPContacts(t, f.db, f.alice.ID, 3, "Arch")
	require.NoError(t, f.db.Model(&models.Contact{}).Where("id = ?", cs[0].ID).Update("archived", true).Error)

	items, _, _ := mcpListContactsCall(t, f, f.alice.ID, nil)
	assert.Len(t, items, 2)
	items, _, _ = mcpListContactsCall(t, f, f.alice.ID, map[string]any{"include_archived": true})
	require.Len(t, items, 3)
	archived := 0
	for _, it := range items {
		if it["archived"] == true {
			archived++
		}
	}
	assert.Equal(t, 1, archived)
}

func TestMCP_ListContacts_IsScopedToTheCaller(t *testing.T) {
	f := newMCPFixture(t)
	seedMCPContacts(t, f.db, f.alice.ID, 2, "Mine")
	theirs := seedMCPContacts(t, f.db, f.bob.ID, 3, "Theirs")

	items, _, res := mcpListContactsCall(t, f, f.alice.ID, nil)
	assert.Len(t, items, 2)
	for _, c := range theirs {
		assert.NotContains(t, res.text, c.VCardUID)
		assert.NotContains(t, res.text, c.Firstname)
	}
	bobItems, _, _ := mcpListContactsCall(t, f, f.bob.ID, nil)
	assert.Len(t, bobItems, 3)

	// Another user's cursor position cannot be used to reach their rows: bob's
	// cursor applied as alice still only ever returns alice's contacts.
	_, bobNext, _ := mcpListContactsCall(t, f, f.bob.ID, map[string]any{"limit": 1})
	require.NotEmpty(t, bobNext)
	aliceItems, _, _ := mcpListContactsCall(t, f, f.alice.ID, map[string]any{"cursor": bobNext, "limit": 100})
	for _, it := range aliceItems {
		assert.NotContains(t, it["firstname"], "Theirs")
	}
}

// Contact rows carry no sensitivity tier (sensitivity belongs to addresses and
// personal info), so include_sensitive cannot change which contacts are
// listed, and the summary shape has no field that could carry a private or
// secret value. Both are pinned here, with a real private address and a
// secret personal-info entry on the contact.
func TestMCP_ListContacts_SensitiveCardDataNeverAppears(t *testing.T) {
	f := newMCPFixture(t)
	c := seedMCPContacts(t, f.db, f.alice.ID, 1, "Ada")[0]
	models.ApplyRecordToContact(&c, &contactmodel.Record{Card: contactmodel.Card{
		Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}}},
		Addresses: []contactmodel.Address{
			{ID: "a1", Components: []contactmodel.AddressComponent{{Kind: "name", Value: "42 Secret Lane"}}, Full: "42 Secret Lane, Hiddenville", Sensitivity: models.RelationshipSensitivitySecret},
		},
	}}, "")
	require.NoError(t, f.db.Save(&c).Error)
	plain := models.Contact{UserID: f.alice.ID, Firstname: "Grace", Lastname: "Hopper"}
	require.NoError(t, f.db.Create(&plain).Error)

	for _, include := range []bool{false, true} {
		items, _, res := mcpListContactsCall(t, f, f.alice.ID, map[string]any{"include_sensitive": include})
		assert.Lenf(t, items, 2, "include_sensitive=%v changes no listing", include)
		assert.NotContains(t, res.text, "Secret Lane")
		assert.NotContains(t, res.text, "Hiddenville")
	}
}

func TestMCP_ListContacts_MatchesRESTList(t *testing.T) {
	f := newMCPFixture(t)
	seedMCPContacts(t, f.db, f.alice.ID, 5, "Rest")
	f.router.GET("/contacts", GetContacts)

	req := httptest.NewRequest(http.MethodGet, "/contacts?limit=2", nil)
	req.Header.Set("X-Test-User", strconv.FormatUint(uint64(f.alice.ID), 10))
	w := httptest.NewRecorder()
	f.router.ServeHTTP(w, req)
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var rest struct {
		Contacts   []map[string]any `json:"contacts"`
		NextCursor string           `json:"next_cursor"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &rest))

	items, next, _ := mcpListContactsCall(t, f, f.alice.ID, map[string]any{"limit": 2})
	assert.Equal(t, rest.Contacts, items, "same rows, same order, same shape as GET /contacts")
	assert.Equal(t, rest.NextCursor, next)
}

func TestMCP_ListContacts_Validation(t *testing.T) {
	f := newMCPFixture(t)
	seedMCPContacts(t, f.db, f.alice.ID, 2, "Val")

	r := f.call(t, f.alice.ID, "list_contacts", map[string]any{"cursor": "not-a-cursor"})
	assert.True(t, r.isError)

	items, _, res := mcpListContactsCall(t, f, f.alice.ID, map[string]any{"limit": 100000})
	assert.Len(t, items, 2)
	assert.EqualValues(t, mcpListContactsMaxLimit, res.structured["limit"], "limit is clamped, not rejected")
	_, _, res = mcpListContactsCall(t, f, f.alice.ID, nil)
	assert.EqualValues(t, mcpListContactsDefaultLimit, res.structured["limit"])
}

func TestMCP_ListContacts_RequiresOnlyTheMCPScope(t *testing.T) {
	spec := mcpSpecByName(t, "list_contacts")
	assert.Equal(t, MCPToolRead, spec.Kind)
	assert.Equal(t, []string{models.TokenScopeMCP}, spec.RequiredScopes)
	assert.True(t, spec.Served)
}

func TestMCPRegistry_ListContactsInvokesSharedServiceAsOwner(t *testing.T) {
	f := &fakeMCPServices{}
	out, terr := mcpSpecByName(t, "list_contacts").Invoke(context.Background(), fakeEnv(f),
		mcpListContactsInput{Limit: 100000, IncludeArchived: true})
	require.Nil(t, terr)
	require.NotNil(t, out)
	assert.Equal(t, []string{"ListContacts"}, f.calls)
	assert.Equal(t, []uint{42}, f.userIDs)
	assert.Equal(t, mcpListContactsMaxLimit, f.listContacts.limit)
	assert.True(t, f.listContacts.includeArchived)

	_, terr = mcpSpecByName(t, "list_contacts").Invoke(context.Background(), fakeEnv(&fakeMCPServices{}),
		mcpListContactsInput{Cursor: "garbage"})
	require.NotNil(t, terr)
	_, terr = mcpSpecByName(t, "list_contacts").Invoke(context.Background(), fakeEnv(&fakeMCPServices{failWith: fmt.Errorf("boom")}),
		mcpListContactsInput{})
	require.NotNil(t, terr)
	assert.NotContains(t, terr.Message, "boom")
}

func TestMCP_ListContacts_WellFormedCursorWithBadIDIsInvalid(t *testing.T) {
	f := newMCPFixture(t)
	bad := EncodeCursor(time.Date(2026, 1, 1, 0, 0, 0, 0, time.UTC), "not-a-number")
	r := f.call(t, f.alice.ID, "list_contacts", map[string]any{"cursor": bad})
	assert.True(t, r.isError)
}

func TestMCP_ListContacts_DatabaseFailureIsAToolErrorWithoutLeak(t *testing.T) {
	f := newMCPFixture(t)
	dbtest.HideTable(t, f.db, "contacts")
	r := f.call(t, f.alice.ID, "list_contacts", nil)
	assert.True(t, r.isError)
	assert.NotContains(t, r.text, "no such table")
}
