package controllers

import (
	"bytes"
	"context"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"

	"github.com/gin-gonic/gin"
	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/internal/idempotency"
	"mycorrhizal/middleware"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// --- fake for the registry-level invocation tests ---------------------------

type fakeContactWrites struct {
	created   *models.ContactRecordInput
	updatedID uint
	ifMatch   string
	favID     uint
	favValue  bool
	idemKey   string
	appErr    *apperrors.AppError
	include   bool
}

func (f *fakeMCPServices) CreateContact(_ context.Context, uid uint, _ config.Config, in models.ContactRecordInput) (*models.Contact, *apperrors.AppError) {
	f.rec("CreateContact", uid)
	f.write.created = &in
	if f.write.appErr != nil {
		return nil, f.write.appErr
	}
	c := &models.Contact{UserID: uid, Firstname: "Fake"}
	c.ID = 9
	return c, nil
}

func (f *fakeMCPServices) UpdateContact(_ context.Context, uid uint, _ config.Config, id uint, ifMatch string, _ models.ContactRecordInput) (*models.Contact, *apperrors.AppError) {
	f.rec("UpdateContact", uid)
	f.write.updatedID, f.write.ifMatch = id, ifMatch
	if f.write.appErr != nil {
		return nil, f.write.appErr
	}
	c := &models.Contact{UserID: uid, Firstname: "Fake"}
	c.ID = id
	return c, nil
}

func (f *fakeMCPServices) SetContactFavorite(uid, id uint, fav bool) (*models.Contact, *apperrors.AppError) {
	f.rec("SetContactFavorite", uid)
	f.write.favID, f.write.favValue = id, fav
	if f.write.appErr != nil {
		return nil, f.write.appErr
	}
	c := &models.Contact{UserID: uid, Firstname: "Fake", IsFavorite: fav}
	c.ID = id
	return c, nil
}

func (f *fakeMCPServices) ContactRecord(c *models.Contact, _ config.Config, inc bool) models.ContactRecordResponse {
	f.rec("ContactRecord", c.UserID)
	f.write.include = inc
	return models.ContactRecordResponse{ID: c.ID, IsFavorite: c.IsFavorite}
}

func (f *fakeMCPServices) RunIdempotent(_ func() time.Time, uid uint, key, _ string, _ []byte, fn func() (string, error)) (string, bool, error) {
	f.rec("RunIdempotent", uid)
	f.write.idemKey = key
	out, err := fn()
	return out, false, err
}

func validCreateInput() mcpCreateContactInput {
	in := mcpCreateContactInput{}
	in.Card.Name = &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}}}
	return in
}

func TestMCPRegistry_ContactWriteToolsInvokeSharedServicesAsOwner(t *testing.T) {
	ctx := context.Background()
	t.Run("create", func(t *testing.T) {
		f := &fakeMCPServices{}
		in := validCreateInput()
		in.IncludeSensitive = true
		out, terr := mcpSpecByName(t, "create_contact").Invoke(ctx, fakeEnv(f), in)
		require.Nil(t, terr)
		assert.Equal(t, []string{"CreateContact", "ContactRecord"}, f.calls)
		assert.Equal(t, uint(42), f.userIDs[0])
		assert.True(t, f.write.include)
		assert.EqualValues(t, 9, out.(mcpJSONObject)["id"])
	})
	t.Run("create with a key goes through the idempotency service", func(t *testing.T) {
		f := &fakeMCPServices{}
		in := validCreateInput()
		in.IdempotencyKey = "k1"
		_, terr := mcpSpecByName(t, "create_contact").Invoke(ctx, fakeEnv(f), in)
		require.Nil(t, terr)
		assert.Equal(t, "RunIdempotent", f.calls[0])
		assert.Equal(t, "k1", f.write.idemKey)
	})
	t.Run("create validation precedes the service", func(t *testing.T) {
		f := &fakeMCPServices{}
		in := validCreateInput()
		in.Gender = strings.Repeat("x", 101)
		_, terr := mcpSpecByName(t, "create_contact").Invoke(ctx, fakeEnv(f), in)
		require.NotNil(t, terr)
		assert.Equal(t, models.MCPCallInvalid, terr.Result)
		assert.Empty(t, f.calls)
	})
	t.Run("update", func(t *testing.T) {
		f := &fakeMCPServices{}
		in := mcpUpdateContactInput{ID: 7}
		in.IfMatch = "4"
		_, terr := mcpSpecByName(t, "update_contact").Invoke(ctx, fakeEnv(f), in)
		require.Nil(t, terr)
		assert.Equal(t, uint(7), f.write.updatedID)
		assert.Equal(t, "4", f.write.ifMatch)
		assert.Equal(t, uint(42), f.userIDs[0])
	})
	t.Run("update rejects non-positive ids as not found without calling the service", func(t *testing.T) {
		f := &fakeMCPServices{}
		_, terr := mcpSpecByName(t, "update_contact").Invoke(ctx, fakeEnv(f), mcpUpdateContactInput{ID: 0})
		require.NotNil(t, terr)
		assert.Equal(t, MCPReasonNotFound, terr.Reason)
		assert.Empty(t, f.calls)
	})
	t.Run("update validation precedes the service", func(t *testing.T) {
		f := &fakeMCPServices{}
		in := mcpUpdateContactInput{ID: 7}
		in.Gender = strings.Repeat("x", 101)
		_, terr := mcpSpecByName(t, "update_contact").Invoke(ctx, fakeEnv(f), in)
		require.NotNil(t, terr)
		assert.Empty(t, f.calls)
	})
	for _, tc := range []struct {
		tool string
		want bool
	}{{"favourite_contact", true}, {"unfavourite_contact", false}} {
		t.Run(tc.tool, func(t *testing.T) {
			f := &fakeMCPServices{}
			_, terr := mcpSpecByName(t, tc.tool).Invoke(ctx, fakeEnv(f), mcpContactStateInput{ID: 7})
			require.Nil(t, terr)
			assert.Equal(t, uint(7), f.write.favID)
			assert.Equal(t, tc.want, f.write.favValue)
			_, terr = mcpSpecByName(t, tc.tool).Invoke(ctx, fakeEnv(&fakeMCPServices{}), mcpContactStateInput{ID: -1})
			require.NotNil(t, terr)
			assert.Equal(t, MCPReasonNotFound, terr.Reason)
		})
	}
}

func TestMCP_ToolErrorFromApp_ClassifiesAndKeepsReason(t *testing.T) {
	cases := []struct {
		name       string
		err        *apperrors.AppError
		result     string
		reasonWant string
		inMessage  string
	}{
		{"not found", apperrors.ErrNotFound("Contact").WithDetails("id", "5"), models.MCPCallRefused, MCPReasonNotFound, `"code":"NOT_FOUND"`},
		{"stale", apperrors.ErrPreconditionFailed("").WithReason(apperrors.ReasonCommonPreconditionFailed, nil).WithDetails("expected_revision", int64(3)), models.MCPCallRefused, string(apperrors.ReasonCommonPreconditionFailed), `"expected_revision":3`},
		{"validation", apperrors.ErrValidation("bad").WithReason(apperrors.ReasonValidationRequestFailed, nil).WithDetails("card.name", "required"), models.MCPCallInvalid, string(apperrors.ReasonValidationRequestFailed), `"card.name":"required"`},
		{"database", apperrors.ErrDatabase("secret sql detail"), models.MCPCallError, MCPReasonInternal, `INTERNAL_ERROR`},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			terr := mcpToolErrorFromApp(tc.err)
			assert.Equal(t, tc.result, terr.Result)
			assert.Equal(t, tc.reasonWant, terr.Reason)
			assert.Contains(t, terr.Message, tc.inMessage)
			assert.NotContains(t, terr.Message, "secret sql detail")
		})
	}
	assert.Equal(t, MCPReasonToolError, mcpToolErrorFromApp(&apperrors.AppError{Code: "X", HTTPStatus: 409}).Reason)
	assert.Equal(t, "the write failed", mcpAppErrorFrom(assert.AnError).Message)
}

func TestMCP_ScopeCheckRefusesWritesWithoutAPIWrite(t *testing.T) {
	env := MCPToolEnv{HasScope: func(s string) bool { return s == models.TokenScopeMCP }}
	assert.Equal(t, models.TokenScopeAPIWrite, env.mcpMissingScope(mcpScopesWrite))
	assert.Empty(t, env.mcpMissingScope(mcpScopesRead))
	assert.Empty(t, MCPToolEnv{}.mcpMissingScope(mcpScopesWrite), "a session credential is not scope-limited")
}

// --- real database, through the real /mcp endpoint ---------------------------

func (f *mcpFixture) callAs(t *testing.T, userID uint, scopes string, tool string, args map[string]any) mcpCallResult {
	t.Helper()
	body, err := json.Marshal(map[string]any{"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": map[string]any{"name": tool, "arguments": args}})
	require.NoError(t, err)
	req := httptest.NewRequest(http.MethodPost, "/mcp", bytes.NewReader(body))
	req.Header.Set("Content-Type", "application/json")
	req.Header.Set("Accept", "application/json, text/event-stream")
	req.Header.Set("X-Test-User", strconv.FormatUint(uint64(userID), 10))
	req.Header.Set("X-Test-Token", "77")
	if scopes != "" {
		req.Header.Set("X-Test-Scopes", scopes)
	}
	w := httptest.NewRecorder()
	f.router.ServeHTTP(w, req)
	var out map[string]any
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &out))
	res := mcpCallResult{status: w.Code}
	result, _ := out["result"].(map[string]any)
	res.isError, _ = result["isError"].(bool)
	if content, ok := result["content"].([]any); ok && len(content) > 0 {
		res.text, _ = content[0].(map[string]any)["text"].(string)
	}
	res.structured, _ = result["structuredContent"].(map[string]any)
	return res
}

func countContacts(t *testing.T, db *gorm.DB, userID uint) int64 {
	t.Helper()
	var n int64
	require.NoError(t, db.Model(&models.Contact{}).Where("user_id = ?", userID).Count(&n).Error)
	return n
}

func createArgs(first string) map[string]any {
	return map[string]any{"card": map[string]any{"name": map[string]any{"components": []any{map[string]any{"kind": "given", "value": first}}}}}
}

func TestMCP_CreateContact_Succeeds_OwnedByCaller_AndIsRecordedMasked(t *testing.T) {
	f := newMCPFixture(t)
	r := f.call(t, f.alice.ID, "create_contact", createArgs("Zephyrine"))
	require.False(t, r.isError, r.text)
	id := uint(r.structured["id"].(float64))
	var c models.Contact
	require.NoError(t, f.db.First(&c, id).Error)
	assert.Equal(t, f.alice.ID, c.UserID)
	assert.Equal(t, "Zephyrine", c.Firstname)
	assert.EqualValues(t, 1, r.structured["revision"])
	assert.Zero(t, countContacts(t, f.db, f.bob.ID))

	rows := mcpCallRows(t, f.db, f.alice.ID)
	require.Len(t, rows, 1)
	assert.Equal(t, "create_contact", rows[0].Tool)
	assert.Equal(t, models.MCPCallSucceeded, rows[0].Result)
	assert.NotContains(t, rawMCPCallText(t, f.db), "Zephyrine", "values never reach the call history")
	assert.Contains(t, rows[0].Params, "card")
}

func TestMCP_CreateContact_ValidationErrorsCarryReasonCodes(t *testing.T) {
	f := newMCPFixture(t)
	r := f.call(t, f.alice.ID, "create_contact", map[string]any{"card": map[string]any{}})
	require.True(t, r.isError)
	assert.Contains(t, r.text, `"reason_code":"validation_request_failed"`)
	assert.Contains(t, r.text, "card.name")
	assert.Zero(t, countContacts(t, f.db, f.alice.ID))
	row := mcpCallRows(t, f.db, f.alice.ID)[0]
	assert.Equal(t, models.MCPCallInvalid, row.Result)
	assert.Equal(t, "validation_request_failed", row.ReasonCode)

	// A struct-tag violation is caught before the service too.
	r = f.call(t, f.alice.ID, "create_contact", map[string]any{"gender": strings.Repeat("x", 101), "card": createArgs("A")["card"]})
	require.True(t, r.isError)
	assert.Zero(t, countContacts(t, f.db, f.alice.ID))
}

func TestMCP_CreateContact_IdempotencyKey(t *testing.T) {
	f := newMCPFixture(t)
	args := createArgs("Idem")
	args["idempotency_key"] = "retry-1"
	first := f.call(t, f.alice.ID, "create_contact", args)
	require.False(t, first.isError, first.text)
	second := f.call(t, f.alice.ID, "create_contact", args)
	require.False(t, second.isError, second.text)
	assert.Equal(t, first.structured["id"], second.structured["id"], "a retry replays the first result")
	assert.EqualValues(t, 1, countContacts(t, f.db, f.alice.ID), "a retried create must not duplicate")

	// Key order / the key itself do not change the fingerprint.
	reordered := map[string]any{"idempotency_key": "retry-1", "card": args["card"]}
	third := f.call(t, f.alice.ID, "create_contact", reordered)
	require.False(t, third.isError, third.text)
	assert.EqualValues(t, 1, countContacts(t, f.db, f.alice.ID))

	// Different input under the same key is refused (422 equivalent).
	other := createArgs("Different")
	other["idempotency_key"] = "retry-1"
	r := f.call(t, f.alice.ID, "create_contact", other)
	require.True(t, r.isError)
	assert.Contains(t, r.text, "common_idempotency_key_reused")
	assert.EqualValues(t, 1, countContacts(t, f.db, f.alice.ID))

	// Keys are per user: bob can use the same key for his own create.
	b := f.call(t, f.bob.ID, "create_contact", args)
	require.False(t, b.isError, b.text)
	assert.NotEqual(t, first.structured["id"], b.structured["id"])

	// A pending claim is refused as in progress.
	pending := createArgs("Pending")
	pending["idempotency_key"] = "pending-1"
	require.NoError(t, f.db.Create(&models.IdempotencyKey{UserID: f.alice.ID, Key: "pending-1", Method: "MCP", Path: "create_contact", RequestFingerprint: mustFingerprint(t, "create_contact", pending), State: models.IdempotencyStatePending, CreatedAt: time.Now(), UpdatedAt: time.Now()}).Error)
	r = f.call(t, f.alice.ID, "create_contact", pending)
	require.True(t, r.isError)
	assert.Contains(t, r.text, "common_request_in_progress")

	// A failed (validation) create releases its claim so a corrected retry works.
	bad := map[string]any{"idempotency_key": "fix-1", "card": map[string]any{}}
	require.True(t, f.call(t, f.alice.ID, "create_contact", bad).isError)
	good := createArgs("Fixed")
	good["idempotency_key"] = "fix-1"
	assert.False(t, f.call(t, f.alice.ID, "create_contact", good).isError)

	// An over-long key is refused.
	long := createArgs("Long")
	long["idempotency_key"] = strings.Repeat("k", 256)
	r = f.call(t, f.alice.ID, "create_contact", long)
	require.True(t, r.isError)
	assert.Contains(t, r.text, "common_idempotency_key_too_long")
}

func seedSensitiveContact(t *testing.T, f *mcpFixture, owner uint) models.Contact {
	t.Helper()
	c := models.Contact{UserID: owner, Firstname: "Sens"}
	record := &contactmodel.Record{Card: contactmodel.Card{
		Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Sens"}}},
		Addresses: []contactmodel.Address{
			{ID: "addr-normal", Full: "1 Normal St", Components: []contactmodel.AddressComponent{{Kind: "name", Value: "1 Normal St"}}},
			{ID: "addr-secret", Full: "2 Secret St", Components: []contactmodel.AddressComponent{{Kind: "name", Value: "2 Secret St"}}, Sensitivity: models.RelationshipSensitivitySecret},
			{ID: "addr-private", Full: "3 Private St", Components: []contactmodel.AddressComponent{{Kind: "name", Value: "3 Private St"}}, Sensitivity: models.RelationshipSensitivityPrivate},
		},
		PersonalInfo: []contactmodel.PersonalInfo{{ID: "pi-open", Kind: "hobby", Value: "chess"}, {ID: "pi-secret", Kind: "hobby", Value: "poker"}},
	}, Envelope: contactmodel.CRMEnvelope{PersonalInfoMeta: map[string]contactmodel.PersonalInfoMeta{
		"pi-secret": {Sensitivity: models.RelationshipSensitivitySecret},
		"pi-open":   {Favorite: true},
	}}}
	models.ApplyRecordToContact(&c, record, "")
	require.NoError(t, f.db.Create(&c).Error)
	return c
}

func storedAddressIDs(t *testing.T, db *gorm.DB, id uint) map[string]contactmodel.Address {
	t.Helper()
	var c models.Contact
	require.NoError(t, db.First(&c, id).Error)
	out := map[string]contactmodel.Address{}
	for _, a := range c.Card.Addresses {
		out[a.ID] = a
	}
	return out
}

func TestMCP_UpdateContact_BlindUpdatePreservesPrivateAndSecretData(t *testing.T) {
	f := newMCPFixture(t)
	c := seedSensitiveContact(t, f, f.alice.ID)
	friend := seedMCPContacts(t, f.db, f.alice.ID, 1, "Friend")[0]
	require.NoError(t, f.db.Create(&models.RelationshipEdge{
		UserID: f.alice.ID, SourceID: c.VCardUID, TargetID: friend.VCardUID,
		Type: "friend_of", Status: models.RelationshipStatusConfirmed, Sensitivity: models.RelationshipSensitivitySecret,
	}).Error)

	// The assistant read the contact with include_sensitive=false and sends it
	// back with a new name: no private/secret element is in its payload.
	read := f.call(t, f.alice.ID, "get_contact", map[string]any{"id": c.ID})
	require.False(t, read.isError, read.text)
	card := read.structured["contact"].(map[string]any)["card"].(map[string]any)
	card["name"] = map[string]any{"components": []any{map[string]any{"kind": "given", "value": "Renamed"}}}
	crm := read.structured["contact"].(map[string]any)["crm"]
	r := f.call(t, f.alice.ID, "update_contact", map[string]any{"id": c.ID, "card": card, "crm": crm})
	require.False(t, r.isError, r.text)

	var after models.Contact
	require.NoError(t, f.db.First(&after, c.ID).Error)
	assert.Equal(t, "Renamed", after.Firstname)
	addrs := storedAddressIDs(t, f.db, c.ID)
	assert.Contains(t, addrs, "addr-normal")
	require.Contains(t, addrs, "addr-secret", "a blind update must not erase a secret address")
	require.Contains(t, addrs, "addr-private", "a blind update must not erase a private address")
	assert.Equal(t, models.RelationshipSensitivitySecret, addrs["addr-secret"].Sensitivity)
	assert.Equal(t, "2 Secret St", addrs["addr-secret"].Full)
	var secretPI bool
	for _, e := range after.Card.PersonalInfo {
		if e.ID == "pi-secret" {
			secretPI = true
		}
	}
	assert.True(t, secretPI, "secret personalInfo entry preserved")
	assert.Equal(t, models.RelationshipSensitivitySecret, after.CRM.PersonalInfoMeta["pi-secret"].Sensitivity)
	assert.True(t, after.CRM.PersonalInfoMeta["pi-open"].Favorite, "metadata of ordinary entries is kept")

	var edges int64
	require.NoError(t, f.db.Model(&models.RelationshipEdge{}).Where("source_id = ? AND sensitivity = ?", c.VCardUID, models.RelationshipSensitivitySecret).Count(&edges).Error)
	assert.EqualValues(t, 1, edges, "relationship edges are not touched by a contact update")

	// The response withholds them by default and shows them on opt-in.
	assert.NotContains(t, r.text, "Secret St")
	r = f.call(t, f.alice.ID, "update_contact", map[string]any{"id": c.ID, "card": card, "crm": crm, "include_sensitive": true})
	require.False(t, r.isError, r.text)
	assert.Contains(t, r.text, "2 Secret St")
}

func TestMCP_UpdateContact_SuppliedSensitiveElementIsAppliedAndNothingIsDeleted(t *testing.T) {
	f := newMCPFixture(t)
	c := seedSensitiveContact(t, f, f.alice.ID)
	card := createArgs("Sens")["card"].(map[string]any)
	// The caller knows addr-secret (it read with include_sensitive) and edits it.
	card["addresses"] = []any{map[string]any{"id": "addr-secret", "full": "9 Edited Rd", "sensitivity": "secret",
		"components": []any{map[string]any{"kind": "name", "value": "9 Edited Rd"}}}}
	r := f.call(t, f.alice.ID, "update_contact", map[string]any{"id": c.ID, "card": card})
	require.False(t, r.isError, r.text)
	addrs := storedAddressIDs(t, f.db, c.ID)
	assert.Equal(t, "9 Edited Rd", addrs["addr-secret"].Full, "a supplied sensitive element is applied normally")
	assert.Contains(t, addrs, "addr-private", "the omitted private address survives")
	assert.NotContains(t, addrs, "addr-normal", "ordinary omitted elements are replaced away like PUT")
}

// TestMCP_UpdateContact_LegacyIDLessSensitiveAddressEditedCopyNotDuplicated
// pins the legacy-row half of the sensitive-element preservation rule (#3419).
// An address stored before element IDs existed has no stable ID to match on,
// so the caller's edited copy must be recognised by its address components:
// restoring the stored entry in addition would leave two addresses.
func TestMCP_UpdateContact_LegacyIDLessSensitiveAddressEditedCopyNotDuplicated(t *testing.T) {
	f := newMCPFixture(t)
	c := models.Contact{UserID: f.alice.ID, Firstname: "Legacy"}
	require.NoError(t, f.db.Create(&c).Error)

	storedCard := contactmodel.Card{
		Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: "Legacy"}}},
		Addresses: []contactmodel.Address{{
			Full:        "2 Secret St",
			Sensitivity: models.RelationshipSensitivitySecret,
			Components:  []contactmodel.AddressComponent{{Kind: "name", Value: "2 Secret St"}},
		}},
	}
	cj, err := json.Marshal(storedCard)
	require.NoError(t, err)
	// Write the Card directly: the normal save path assigns every address an
	// id, but a pre-#1433 row has none.
	require.NoError(t, f.db.Model(&models.Contact{}).Where("id = ?", c.ID).Update("card", string(cj)).Error)
	require.NoError(t, f.db.First(&c, c.ID).Error)
	require.Len(t, c.Card.Addresses, 1)
	require.Empty(t, c.Card.Addresses[0].ID, "the fixture is a legacy address without an id")

	// The assistant reads it with include_sensitive and sends back an edited
	// copy. Only the display label changes; the components still identify the
	// same address.
	read := f.call(t, f.alice.ID, "get_contact", map[string]any{"id": c.ID, "include_sensitive": true})
	require.False(t, read.isError, read.text)
	contactOut := read.structured["contact"].(map[string]any)
	card := contactOut["card"].(map[string]any)
	addrs := card["addresses"].([]any)
	require.Len(t, addrs, 1)
	addr := addrs[0].(map[string]any)
	assert.NotContains(t, addr, "id", "the read echoes the legacy address without an id")
	addr["full"] = "2 Secret Street"

	r := f.call(t, f.alice.ID, "update_contact", map[string]any{"id": c.ID, "card": card, "crm": contactOut["crm"]})
	require.False(t, r.isError, r.text)

	var after models.Contact
	require.NoError(t, f.db.First(&after, c.ID).Error)
	require.Len(t, after.Card.Addresses, 1, "the edited id-less copy must not be restored as a duplicate")
	assert.Equal(t, "2 Secret Street", after.Card.Addresses[0].Full)
	assert.Equal(t, models.RelationshipSensitivitySecret, after.Card.Addresses[0].Sensitivity)
}

func TestMCP_UpdateContact_IfMatch(t *testing.T) {
	f := newMCPFixture(t)
	c := seedMCPContacts(t, f.db, f.alice.ID, 1, "Rev")[0]
	var before models.Contact
	require.NoError(t, f.db.First(&before, c.ID).Error)

	stale := f.call(t, f.alice.ID, "update_contact", map[string]any{"id": c.ID, "if_match": "999", "card": createArgs("Changed")["card"]})
	require.True(t, stale.isError)
	assert.Contains(t, stale.text, `"code":"PRECONDITION_FAILED"`)
	assert.Contains(t, stale.text, "common_precondition_failed")
	assert.Contains(t, stale.text, `"expected_revision":`+strconv.FormatInt(before.Revision, 10))
	var after models.Contact
	require.NoError(t, f.db.First(&after, c.ID).Error)
	assert.Equal(t, before.Revision, after.Revision)
	assert.Equal(t, before.ETag, after.ETag)
	assert.Equal(t, before.Firstname, after.Firstname, "a stale update leaves the row unchanged")
	row := mcpCallRows(t, f.db, f.alice.ID)[0]
	assert.Equal(t, models.MCPCallRefused, row.Result)
	assert.Equal(t, "common_precondition_failed", row.ReasonCode)

	ok := f.call(t, f.alice.ID, "update_contact", map[string]any{"id": c.ID, "if_match": strconv.FormatInt(before.Revision, 10), "card": createArgs("Changed")["card"]})
	require.False(t, ok.isError, ok.text)
	require.NoError(t, f.db.First(&after, c.ID).Error)
	assert.Equal(t, "Changed", after.Firstname)
	assert.Greater(t, after.Revision, before.Revision)

	// Last-writer-wins without if_match, as REST without If-Match.
	assert.False(t, f.call(t, f.alice.ID, "update_contact", map[string]any{"id": c.ID, "card": createArgs("Again")["card"]}).isError)
}

func TestMCP_ContactWriteTools_CrossAccountIdsAreNotFound(t *testing.T) {
	f := newMCPFixture(t)
	bobs := seedMCPContacts(t, f.db, f.bob.ID, 1, "Bobs")[0]
	var before models.Contact
	require.NoError(t, f.db.First(&before, bobs.ID).Error)
	for _, tool := range []string{"update_contact", "favourite_contact", "unfavourite_contact"} {
		args := map[string]any{"id": bobs.ID}
		if tool == "update_contact" {
			args["card"] = createArgs("Hijack")["card"]
		}
		r := f.call(t, f.alice.ID, tool, args)
		require.Truef(t, r.isError, tool)
		assert.Containsf(t, r.text, "NOT_FOUND", tool)
		assert.NotContainsf(t, strings.ToLower(r.text), "forbidden", tool)
	}
	var after models.Contact
	require.NoError(t, f.db.First(&after, bobs.ID).Error)
	assert.Equal(t, before.Revision, after.Revision)
	assert.Equal(t, before.Firstname, after.Firstname)
	assert.False(t, after.IsFavorite)
	for _, row := range mcpCallRows(t, f.db, f.alice.ID) {
		assert.Equal(t, models.MCPCallRefused, row.Result)
		assert.Equal(t, MCPReasonNotFound, row.ReasonCode)
	}
}

func TestMCP_Favourite_TogglesAndProjects(t *testing.T) {
	f := newMCPFixture(t)
	c := seedMCPContacts(t, f.db, f.alice.ID, 1, "Fav")[0]
	r := f.call(t, f.alice.ID, "favourite_contact", map[string]any{"id": c.ID})
	require.False(t, r.isError, r.text)
	assert.Equal(t, true, r.structured["is_favorite"])
	var got models.Contact
	require.NoError(t, f.db.First(&got, c.ID).Error)
	assert.True(t, got.IsFavorite)
	r = f.call(t, f.alice.ID, "unfavourite_contact", map[string]any{"id": c.ID})
	require.False(t, r.isError, r.text)
	assert.Equal(t, false, r.structured["is_favorite"])
	require.NoError(t, f.db.First(&got, c.ID).Error)
	assert.False(t, got.IsFavorite)
}

func TestMCP_ContactWriteTools_RequireAPIWrite(t *testing.T) {
	f := newMCPFixture(t)
	c := seedMCPContacts(t, f.db, f.alice.ID, 1, "Scope")[0]
	cases := map[string]map[string]any{
		"create_contact":      createArgs("Nope"),
		"update_contact":      {"id": c.ID, "card": createArgs("Nope")["card"]},
		"favourite_contact":   {"id": c.ID},
		"unfavourite_contact": {"id": c.ID},
	}
	for tool, args := range cases {
		r := f.callAs(t, f.alice.ID, "mcp", tool, args)
		require.Truef(t, r.isError, tool)
		assert.Containsf(t, r.text, "api:write", tool)
		assert.NotContainsf(t, rawMCPCallText(t, f.db), "Nope", tool)
	}
	assert.EqualValues(t, 1, countContacts(t, f.db, f.alice.ID), "a read-only mcp token wrote nothing")
	var got models.Contact
	require.NoError(t, f.db.First(&got, c.ID).Error)
	assert.False(t, got.IsFavorite)
	assert.Equal(t, "Scope000", got.Firstname)
	rows := mcpCallRows(t, f.db, f.alice.ID)
	require.Len(t, rows, len(cases))
	for _, row := range rows {
		assert.Equal(t, models.MCPCallRefused, row.Result)
		assert.Equal(t, "auth_token_scope_required", row.ReasonCode)
	}

	// Reads still work with mcp only; mcp+api:write writes.
	assert.False(t, f.callAs(t, f.alice.ID, "mcp", "get_contact", map[string]any{"id": c.ID}).isError)
	ok := f.callAs(t, f.alice.ID, "mcp,api:write", "create_contact", createArgs("Allowed"))
	require.False(t, ok.isError, ok.text)
}

func TestMCP_DefaultResponseProjectionWithholdsSensitiveOnCreate(t *testing.T) {
	f := newMCPFixture(t)
	args := createArgs("Proj")
	args["card"].(map[string]any)["addresses"] = []any{
		map[string]any{"id": "a1", "full": "1 Open St", "components": []any{map[string]any{"kind": "name", "value": "1 Open St"}}},
		map[string]any{"id": "a2", "full": "2 Hidden St", "sensitivity": "secret", "components": []any{map[string]any{"kind": "name", "value": "2 Hidden St"}}},
	}
	r := f.call(t, f.alice.ID, "create_contact", args)
	require.False(t, r.isError, r.text)
	assert.Contains(t, r.text, "1 Open St")
	assert.NotContains(t, r.text, "2 Hidden St", "default response withholds a secret address the caller just wrote")
	id := uint(r.structured["id"].(float64))
	assert.Contains(t, storedAddressIDs(t, f.db, id), "a2", "it is stored nonetheless")

	args["include_sensitive"] = true
	args["idempotency_key"] = "proj"
	r = f.call(t, f.alice.ID, "create_contact", args)
	require.False(t, r.isError, r.text)
	assert.Contains(t, r.text, "2 Hidden St")
}

// The real AuthMiddleware: a token without mcp cannot reach /mcp even with
// api:write; an mcp-only token is refused a write; mcp+api:write writes.
func TestMCP_WriteTools_RealAuthMiddlewareScopeMatrix(t *testing.T) {
	f, doRPC := newRealAuthMCP(t)
	writeOnly := f.mint("mycorrhizal_write_only", models.TokenScopeAPIWrite)
	mcpOnly := f.mint("mycorrhizal_mcp_only_w", models.TokenScopeMCP)
	both := f.mint("mycorrhizal_mcp_write", models.TokenScopeMCP, models.TokenScopeAPIWrite)
	call := createArgs("Real")
	assert.Equal(t, http.StatusForbidden, doRPC(writeOnly, call).status)
	r := doRPC(mcpOnly, call)
	assert.True(t, r.isError, r.text)
	assert.Zero(t, countContacts(t, f.db, f.alice.ID))
	r = doRPC(both, call)
	require.False(t, r.isError, r.text)
	assert.EqualValues(t, 1, countContacts(t, f.db, f.alice.ID))
}

func mustFingerprint(t *testing.T, tool string, args map[string]any) string {
	t.Helper()
	raw, err := json.Marshal(args)
	require.NoError(t, err)
	var in mcpCreateContactInput
	require.NoError(t, json.Unmarshal(raw, &in))
	enc, err := json.Marshal(in)
	require.NoError(t, err)
	fp, err := idempotency.FingerprintToolCall(tool, enc)
	require.NoError(t, err)
	return fp
}

type realAuthMCP struct {
	db    *gorm.DB
	alice models.User
}

func (r *realAuthMCP) mint(raw string, scopes ...string) string {
	sum := sha256.Sum256([]byte(raw))
	expires := time.Now().Add(time.Hour)
	if err := r.db.Create(&models.ApiToken{UserID: r.alice.ID, Name: raw, TokenHash: hex.EncodeToString(sum[:]), Scope: "custom", Scopes: scopes, ExpiresAt: &expires}).Error; err != nil {
		panic(err)
	}
	return raw
}

func newRealAuthMCP(t *testing.T) (*realAuthMCP, func(token string, args map[string]any) mcpCallResult) {
	t.Helper()
	gin.SetMode(gin.ReleaseMode)
	db := dbtest.New(t)
	user := models.User{Username: "alice", Password: "password123", Email: "alice@example.com"}
	require.NoError(t, db.Create(&user).Error)
	cfg := config.Config{ReminderTimezone: "UTC", JWTSecretKey: "test-secret"}
	router := gin.New()
	router.Use(func(c *gin.Context) { c.Set("db", db); c.Set("cfg", cfg); c.Next() })
	router.POST("/mcp", middleware.AuthMiddleware(&cfg), middleware.RequireAPIScope(models.TokenScopeMCP), MCPHandler())
	do := func(token string, args map[string]any) mcpCallResult {
		body, _ := json.Marshal(map[string]any{"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": map[string]any{"name": "create_contact", "arguments": args}})
		req := httptest.NewRequest(http.MethodPost, "/mcp", bytes.NewReader(body))
		req.Header.Set("Content-Type", "application/json")
		req.Header.Set("Accept", "application/json, text/event-stream")
		req.Header.Set("Authorization", "Bearer "+token)
		w := httptest.NewRecorder()
		router.ServeHTTP(w, req)
		res := mcpCallResult{status: w.Code}
		var out map[string]any
		_ = json.Unmarshal(w.Body.Bytes(), &out)
		result, _ := out["result"].(map[string]any)
		res.isError, _ = result["isError"].(bool)
		if content, ok := result["content"].([]any); ok && len(content) > 0 {
			res.text, _ = content[0].(map[string]any)["text"].(string)
		}
		return res
	}
	return &realAuthMCP{db: db, alice: user}, do
}
