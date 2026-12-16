package controllers

import (
	"context"
	"encoding/json"
	"reflect"
	"strconv"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	apperrors "mycorrhizal/errors"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// Issue #3353: MCP note and activity write tools (ADR 0047 sections 1-4).

// --- fakes for the registry-level invocation tests ---------------------------

type fakeNoteActivityWrites struct {
	noteIn     models.NoteInput
	noteID     uint
	ifMatch    string
	activityIn models.ActivityInput
	activityID uint
	appErr     *apperrors.AppError
}

func (f *fakeMCPServices) CreateNote(_ context.Context, uid uint, _ config.Config, in models.NoteInput) (*models.Note, *apperrors.AppError) {
	f.rec("CreateNote", uid)
	f.noteWrite.noteIn = in
	if f.noteWrite.appErr != nil {
		return nil, f.noteWrite.appErr
	}
	n := &models.Note{UserID: uid, Content: "fake", ContactID: in.ContactID}
	n.ID = 5
	return n, nil
}

func (f *fakeMCPServices) UpdateNote(_ context.Context, uid uint, _ config.Config, id uint, ifMatch string, in models.NoteInput) (*models.Note, *apperrors.AppError) {
	f.rec("UpdateNote", uid)
	f.noteWrite.noteID, f.noteWrite.ifMatch, f.noteWrite.noteIn = id, ifMatch, in
	if f.noteWrite.appErr != nil {
		return nil, f.noteWrite.appErr
	}
	n := &models.Note{UserID: uid, Content: "fake"}
	n.ID = id
	return n, nil
}

func (f *fakeMCPServices) CreateActivity(_ context.Context, uid uint, _ config.Config, in models.ActivityInput) (*models.Activity, *apperrors.AppError) {
	f.rec("CreateActivity", uid)
	f.noteWrite.activityIn = in
	if f.noteWrite.appErr != nil {
		return nil, f.noteWrite.appErr
	}
	return &models.Activity{UserID: uid, Title: in.Title}, nil
}

func (f *fakeMCPServices) UpdateActivity(_ context.Context, uid uint, _ config.Config, id uint, ifMatch string, in models.ActivityInput) (*models.Activity, *apperrors.AppError) {
	f.rec("UpdateActivity", uid)
	f.noteWrite.activityID, f.noteWrite.ifMatch, f.noteWrite.activityIn = id, ifMatch, in
	if f.noteWrite.appErr != nil {
		return nil, f.noteWrite.appErr
	}
	return &models.Activity{UserID: uid, Title: in.Title}, nil
}

var testNoteDate = time.Date(2026, 3, 4, 12, 0, 0, 0, time.UTC)

func TestMCPRegistry_NoteActivityToolsInvokeSharedServicesAsOwner(t *testing.T) {
	ctx := context.Background()
	cid := 9
	t.Run("create_note", func(t *testing.T) {
		f := &fakeMCPServices{}
		in := mcpCreateNoteInput{}
		in.Content, in.Date, in.ContactID, in.IdempotencyKey = "hello", testNoteDate, &cid, "k"
		out, terr := mcpSpecByName(t, "create_note").Invoke(ctx, fakeEnv(f), in)
		require.Nil(t, terr)
		assert.Equal(t, []string{"RunIdempotent", "CreateNote"}, f.calls)
		assert.Equal(t, uint(42), f.userIDs[1])
		require.NotNil(t, f.noteWrite.noteIn.ContactID)
		assert.Equal(t, uint(9), *f.noteWrite.noteIn.ContactID)
		assert.EqualValues(t, 5, out.(mcpJSONObject)["id"])
	})
	t.Run("create_note without contact is the unassigned path", func(t *testing.T) {
		f := &fakeMCPServices{}
		in := mcpCreateNoteInput{}
		in.Content, in.Date = "x", testNoteDate
		_, terr := mcpSpecByName(t, "create_note").Invoke(ctx, fakeEnv(f), in)
		require.Nil(t, terr)
		assert.Equal(t, []string{"CreateNote"}, f.calls)
		assert.Nil(t, f.noteWrite.noteIn.ContactID)
	})
	t.Run("create_note rejects a non-positive contact id and bad input before the service", func(t *testing.T) {
		f := &fakeMCPServices{}
		zero := 0
		in := mcpCreateNoteInput{}
		in.Content, in.Date, in.ContactID = "x", testNoteDate, &zero
		_, terr := mcpSpecByName(t, "create_note").Invoke(ctx, fakeEnv(f), in)
		require.NotNil(t, terr)
		assert.Equal(t, MCPReasonNotFound, terr.Reason)
		in = mcpCreateNoteInput{}
		in.Content = strings.Repeat("x", 5001)
		in.Date = testNoteDate
		_, terr = mcpSpecByName(t, "create_note").Invoke(ctx, fakeEnv(f), in)
		require.NotNil(t, terr)
		assert.Equal(t, models.MCPCallInvalid, terr.Result)
		assert.Empty(t, f.calls)
	})
	t.Run("update_note", func(t *testing.T) {
		f := &fakeMCPServices{}
		in := mcpUpdateNoteInput{ID: 7}
		in.Content, in.Date, in.IfMatch = "x", testNoteDate, "3"
		_, terr := mcpSpecByName(t, "update_note").Invoke(ctx, fakeEnv(f), in)
		require.Nil(t, terr)
		assert.Equal(t, uint(7), f.noteWrite.noteID)
		assert.Equal(t, "3", f.noteWrite.ifMatch)
		_, terr = mcpSpecByName(t, "update_note").Invoke(ctx, fakeEnv(&fakeMCPServices{}), mcpUpdateNoteInput{ID: 0})
		require.NotNil(t, terr)
		assert.Equal(t, MCPReasonNotFound, terr.Reason)
	})
	t.Run("create_activity", func(t *testing.T) {
		f := &fakeMCPServices{}
		in := mcpCreateActivityInput{}
		in.Title, in.Date, in.ContactIDs = "Lunch", testNoteDate, []uint{1, 2}
		_, terr := mcpSpecByName(t, "create_activity").Invoke(ctx, fakeEnv(f), in)
		require.Nil(t, terr)
		assert.Equal(t, []uint{1, 2}, f.noteWrite.activityIn.ContactIDs)
		assert.Empty(t, f.noteWrite.activityIn.Description, "on create an omitted description is the empty string")
		assert.Empty(t, f.noteWrite.activityIn.Location, "on create an omitted location is the empty string")
		in = mcpCreateActivityInput{}
		in.Date = testNoteDate // no title
		_, terr = mcpSpecByName(t, "create_activity").Invoke(ctx, fakeEnv(&fakeMCPServices{}), in)
		require.NotNil(t, terr)
		assert.Equal(t, models.MCPCallInvalid, terr.Result)
	})
	t.Run("update_activity text fields keep semantics", func(t *testing.T) {
		// Issue #3408: a "rename this activity" call must not erase the
		// description or location the assistant did not send.
		f := &fakeMCPServices{}
		in := mcpUpdateActivityInput{ID: 4}
		in.Title, in.Date = "T", testNoteDate
		_, terr := mcpSpecByName(t, "update_activity").Invoke(ctx, fakeEnv(f), in)
		require.Nil(t, terr)
		assert.True(t, f.noteWrite.activityIn.KeepDescription, "an omitted description keeps the stored value")
		assert.True(t, f.noteWrite.activityIn.KeepLocation, "an omitted location keeps the stored value")
		assert.Empty(t, f.noteWrite.activityIn.Description)
		assert.Empty(t, f.noteWrite.activityIn.Location)

		empty := ""
		in.Description, in.Location = &empty, &empty
		_, terr = mcpSpecByName(t, "update_activity").Invoke(ctx, fakeEnv(f), in)
		require.Nil(t, terr)
		assert.False(t, f.noteWrite.activityIn.KeepDescription, `an explicit "" clears the description`)
		assert.False(t, f.noteWrite.activityIn.KeepLocation, `an explicit "" clears the location`)

		desc, loc := "new description", "new location"
		in.Description, in.Location = &desc, &loc
		_, terr = mcpSpecByName(t, "update_activity").Invoke(ctx, fakeEnv(f), in)
		require.Nil(t, terr)
		assert.False(t, f.noteWrite.activityIn.KeepDescription)
		assert.False(t, f.noteWrite.activityIn.KeepLocation)
		assert.Equal(t, desc, f.noteWrite.activityIn.Description)
		assert.Equal(t, loc, f.noteWrite.activityIn.Location)
	})
	t.Run("update_activity end_date semantics", func(t *testing.T) {
		f := &fakeMCPServices{}
		in := mcpUpdateActivityInput{ID: 3}
		in.Title, in.Date, in.IfMatch = "T", testNoteDate, "2"
		_, terr := mcpSpecByName(t, "update_activity").Invoke(ctx, fakeEnv(f), in)
		require.Nil(t, terr)
		assert.False(t, f.noteWrite.activityIn.EndDate.Set, "absent end_date keeps the stored value")
		assert.Equal(t, uint(3), f.noteWrite.activityID)
		assert.Equal(t, "2", f.noteWrite.ifMatch)

		empty := ""
		in.EndDate = &empty
		_, terr = mcpSpecByName(t, "update_activity").Invoke(ctx, fakeEnv(f), in)
		require.Nil(t, terr)
		assert.True(t, f.noteWrite.activityIn.EndDate.Set)
		assert.Nil(t, f.noteWrite.activityIn.EndDate.Value, `"" clears`)

		end := "2026-03-05T12:00:00Z"
		in.EndDate = &end
		_, terr = mcpSpecByName(t, "update_activity").Invoke(ctx, fakeEnv(f), in)
		require.Nil(t, terr)
		require.NotNil(t, f.noteWrite.activityIn.EndDate.Value)

		bad := "tomorrow"
		in.EndDate = &bad
		_, terr = mcpSpecByName(t, "update_activity").Invoke(ctx, fakeEnv(&fakeMCPServices{}), in)
		require.NotNil(t, terr)
		assert.Equal(t, models.MCPCallInvalid, terr.Result)

		_, terr = mcpSpecByName(t, "update_activity").Invoke(ctx, fakeEnv(&fakeMCPServices{}), mcpUpdateActivityInput{ID: -2})
		require.NotNil(t, terr)
		assert.Equal(t, MCPReasonNotFound, terr.Reason)
	})
	t.Run("domain errors become tool errors", func(t *testing.T) {
		f := &fakeMCPServices{}
		f.noteWrite.appErr = apperrors.ErrNotFound("Contact")
		in := mcpCreateNoteInput{}
		in.Content, in.Date = "x", testNoteDate
		_, terr := mcpSpecByName(t, "create_note").Invoke(ctx, fakeEnv(f), in)
		require.NotNil(t, terr)
		assert.Equal(t, MCPReasonNotFound, terr.Reason)
		a := mcpCreateActivityInput{}
		a.Title, a.Date = "x", testNoteDate
		_, terr = mcpSpecByName(t, "create_activity").Invoke(ctx, fakeEnv(f), a)
		require.NotNil(t, terr)
		_, terr = mcpSpecByName(t, "update_note").Invoke(ctx, fakeEnv(f), mcpUpdateNoteInput{ID: 1, mcpNoteBody: mcpNoteBody{Content: "x", Date: testNoteDate}})
		require.NotNil(t, terr)
		_, terr = mcpSpecByName(t, "update_activity").Invoke(ctx, fakeEnv(f), mcpUpdateActivityInput{ID: 1, mcpActivityBody: mcpActivityBody{Title: "x", Date: testNoteDate}})
		require.NotNil(t, terr)
	})
	t.Run("create_activity with a key uses the idempotency service", func(t *testing.T) {
		f := &fakeMCPServices{}
		a := mcpCreateActivityInput{}
		a.Title, a.Date, a.IdempotencyKey = "x", testNoteDate, "ak"
		_, terr := mcpSpecByName(t, "create_activity").Invoke(ctx, fakeEnv(f), a)
		require.Nil(t, terr)
		assert.Equal(t, []string{"RunIdempotent", "CreateActivity"}, f.calls)
	})
}

// --- real database through /mcp ----------------------------------------------

func noteArgs(content string) map[string]any {
	return map[string]any{"content": content, "date": "2026-03-04T12:00:00Z"}
}

func activityArgs(title string, contactIDs ...uint) map[string]any {
	return map[string]any{"title": title, "date": "2026-03-04T12:00:00Z", "contact_ids": contactIDs}
}

func countOwnedRows(t *testing.T, db *gorm.DB, model any, userID uint) int64 {
	t.Helper()
	var n int64
	require.NoError(t, db.Model(model).Where("user_id = ?", userID).Count(&n).Error)
	return n
}

func TestMCP_CreateNote_AssociatedAndUnassociated(t *testing.T) {
	f := newMCPFixture(t)
	c := seedMCPContacts(t, f.db, f.alice.ID, 1, "Nc")[0]

	args := noteArgs("CANARY-note-text")
	args["contact_id"] = c.ID
	r := f.call(t, f.alice.ID, "create_note", args)
	require.False(t, r.isError, r.text)
	var n models.Note
	require.NoError(t, f.db.First(&n, uint(r.structured["id"].(float64))).Error)
	assert.Equal(t, f.alice.ID, n.UserID)
	require.NotNil(t, n.ContactID)
	assert.Equal(t, c.ID, *n.ContactID)
	assert.Equal(t, "CANARY-note-text", n.Content)

	r = f.call(t, f.alice.ID, "create_note", noteArgs("floating"))
	require.False(t, r.isError, r.text)
	var floating models.Note
	require.NoError(t, f.db.First(&floating, uint(r.structured["id"].(float64))).Error)
	assert.Nil(t, floating.ContactID)
	assert.Zero(t, countOwnedRows(t, f.db, &models.Note{}, f.bob.ID))

	rows := mcpCallRows(t, f.db, f.alice.ID)
	require.Len(t, rows, 2)
	assert.Equal(t, "create_note", rows[0].Tool)
	assert.Equal(t, models.MCPCallSucceeded, rows[0].Result)
	assert.Contains(t, rows[0].Operation, "createContactNote")
	assert.NotContains(t, rawMCPCallText(t, f.db), "CANARY-note-text", "free text never reaches the call history")
	assert.NotContains(t, rawMCPCallText(t, f.db), "floating")
	assert.Contains(t, rows[0].Params, "content")
}

func TestMCP_CreateNote_ValidationAndOwnership(t *testing.T) {
	f := newMCPFixture(t)
	bobs := seedMCPContacts(t, f.db, f.bob.ID, 1, "Bobs")[0]

	args := noteArgs("hi")
	args["contact_id"] = bobs.ID
	r := f.call(t, f.alice.ID, "create_note", args)
	require.True(t, r.isError)
	assert.Contains(t, r.text, "NOT_FOUND")
	assert.Zero(t, countOwnedRows(t, f.db, &models.Note{}, f.alice.ID))
	assert.Zero(t, countOwnedRows(t, f.db, &models.Note{}, f.bob.ID))
	assert.Equal(t, MCPReasonNotFound, mcpCallRows(t, f.db, f.alice.ID)[0].ReasonCode)

	r = f.call(t, f.alice.ID, "create_note", noteArgs("   "))
	require.True(t, r.isError)
	assert.Contains(t, r.text, "note_requires_content_or_image")

	r = f.call(t, f.alice.ID, "create_note", noteArgs(strings.Repeat("x", 5001)))
	require.True(t, r.isError)
	assert.Contains(t, r.text, "validation_request_failed")
	assert.Zero(t, countOwnedRows(t, f.db, &models.Note{}, f.alice.ID))
}

func TestMCP_CreateNote_IdempotencyKey(t *testing.T) {
	f := newMCPFixture(t)
	args := noteArgs("once")
	args["idempotency_key"] = "n-1"
	first := f.call(t, f.alice.ID, "create_note", args)
	require.False(t, first.isError, first.text)
	second := f.call(t, f.alice.ID, "create_note", args)
	require.False(t, second.isError, second.text)
	assert.Equal(t, first.structured["id"], second.structured["id"])
	assert.EqualValues(t, 1, countOwnedRows(t, f.db, &models.Note{}, f.alice.ID))

	other := noteArgs("different")
	other["idempotency_key"] = "n-1"
	r := f.call(t, f.alice.ID, "create_note", other)
	require.True(t, r.isError)
	assert.Contains(t, r.text, "common_idempotency_key_reused")
	assert.EqualValues(t, 1, countOwnedRows(t, f.db, &models.Note{}, f.alice.ID))

	// A key already used by another tool is not silently replayed.
	act := activityArgs("Lunch")
	act["idempotency_key"] = "n-1"
	r = f.call(t, f.alice.ID, "create_activity", act)
	require.True(t, r.isError)
	assert.Zero(t, countOwnedRows(t, f.db, &models.Activity{}, f.alice.ID))
}

func TestMCP_UpdateNote_IfMatchOwnershipAndLinkRules(t *testing.T) {
	f := newMCPFixture(t)
	mine := seedMCPContacts(t, f.db, f.alice.ID, 1, "M")[0]
	bobs := seedMCPContacts(t, f.db, f.bob.ID, 1, "B")[0]
	note := models.Note{UserID: f.alice.ID, Content: "orig", Date: testNoteDate, ContactID: &mine.ID}
	require.NoError(t, f.db.Create(&note).Error)
	bobNote := models.Note{UserID: f.bob.ID, Content: "bobs", Date: testNoteDate}
	require.NoError(t, f.db.Create(&bobNote).Error)

	// Cross-account note id → not found, row untouched.
	args := noteArgs("hijack")
	args["id"] = bobNote.ID
	r := f.call(t, f.alice.ID, "update_note", args)
	require.True(t, r.isError)
	assert.Contains(t, r.text, "NOT_FOUND")
	var bn models.Note
	require.NoError(t, f.db.First(&bn, bobNote.ID).Error)
	assert.Equal(t, "bobs", bn.Content)
	assert.Equal(t, bobNote.Revision, bn.Revision)

	// Cross-account contact link → not found.
	args = noteArgs("relink")
	args["id"], args["contact_id"] = note.ID, bobs.ID
	r = f.call(t, f.alice.ID, "update_note", args)
	require.True(t, r.isError)
	assert.Contains(t, r.text, "NOT_FOUND")

	// Stale if_match → precondition failed, byte-identical row.
	var before models.Note
	require.NoError(t, f.db.First(&before, note.ID).Error)
	args = noteArgs("stale")
	args["id"], args["if_match"] = note.ID, "999"
	r = f.call(t, f.alice.ID, "update_note", args)
	require.True(t, r.isError)
	assert.Contains(t, r.text, "common_precondition_failed")
	assert.Contains(t, r.text, `"expected_revision":`+strconv.FormatInt(before.Revision, 10))
	var after models.Note
	require.NoError(t, f.db.First(&after, note.ID).Error)
	assert.Equal(t, before, after, "a stale update leaves the row byte-identical")
	rows := mcpCallRows(t, f.db, f.alice.ID)
	assert.Equal(t, models.MCPCallRefused, rows[len(rows)-1].Result)
	assert.Equal(t, "common_precondition_failed", rows[len(rows)-1].ReasonCode)

	// Current if_match writes.
	args = noteArgs("fresh")
	args["id"], args["if_match"] = note.ID, strconv.FormatInt(before.Revision, 10)
	r = f.call(t, f.alice.ID, "update_note", args)
	require.False(t, r.isError, r.text)
	require.NoError(t, f.db.First(&after, note.ID).Error)
	assert.Equal(t, "fresh", after.Content)
	assert.Greater(t, after.Revision, before.Revision)
	assert.Nil(t, after.ContactID, "PUT semantics: an omitted contact_id unlinks, as on REST")
}

func TestMCP_CreateActivity_LinksContacts(t *testing.T) {
	f := newMCPFixture(t)
	cs := seedMCPContacts(t, f.db, f.alice.ID, 2, "A")
	bobs := seedMCPContacts(t, f.db, f.bob.ID, 1, "B")[0]

	r := f.call(t, f.alice.ID, "create_activity", activityArgs("CANARY-title", cs[0].ID, cs[1].ID))
	require.False(t, r.isError, r.text)
	var a models.Activity
	require.NoError(t, f.db.Preload("Contacts").First(&a, "id = ?", r.structured["ID"]).Error)
	assert.Equal(t, f.alice.ID, a.UserID)
	assert.Len(t, a.Contacts, 2)
	assert.NotContains(t, rawMCPCallText(t, f.db), "CANARY-title")
	row := mcpCallRows(t, f.db, f.alice.ID)[0]
	assert.Equal(t, "create_activity", row.Tool)
	assert.Contains(t, row.Params, "contact_ids")

	// A foreign contact id → not found; nothing created.
	before := countOwnedRows(t, f.db, &models.Activity{}, f.alice.ID)
	r = f.call(t, f.alice.ID, "create_activity", activityArgs("nope", cs[0].ID, bobs.ID))
	require.True(t, r.isError)
	assert.Contains(t, r.text, "NOT_FOUND")
	assert.Equal(t, before, countOwnedRows(t, f.db, &models.Activity{}, f.alice.ID))
	assert.Zero(t, countOwnedRows(t, f.db, &models.Activity{}, f.bob.ID))

	// Validation: end before start, missing title.
	bad := activityArgs("e", cs[0].ID)
	bad["end_date"] = "2026-03-01T00:00:00Z"
	r = f.call(t, f.alice.ID, "create_activity", bad)
	require.True(t, r.isError)
	assert.Contains(t, r.text, "activity_end_before_start")
	r = f.call(t, f.alice.ID, "create_activity", map[string]any{"date": "2026-03-04T12:00:00Z"})
	require.True(t, r.isError)
}

func TestMCP_CreateActivity_IdempotencyKey(t *testing.T) {
	f := newMCPFixture(t)
	args := activityArgs("Once")
	args["idempotency_key"] = "a-1"
	first := f.call(t, f.alice.ID, "create_activity", args)
	require.False(t, first.isError, first.text)
	second := f.call(t, f.alice.ID, "create_activity", args)
	require.False(t, second.isError, second.text)
	assert.Equal(t, first.structured["ID"], second.structured["ID"])
	assert.EqualValues(t, 1, countOwnedRows(t, f.db, &models.Activity{}, f.alice.ID))
	other := activityArgs("Twice")
	other["idempotency_key"] = "a-1"
	r := f.call(t, f.alice.ID, "create_activity", other)
	require.True(t, r.isError)
	assert.Contains(t, r.text, "common_idempotency_key_reused")
}

func TestMCP_UpdateActivity_IfMatchOwnershipAndKeepSemantics(t *testing.T) {
	f := newMCPFixture(t)
	cs := seedMCPContacts(t, f.db, f.alice.ID, 2, "U")
	bobs := seedMCPContacts(t, f.db, f.bob.ID, 1, "B")[0]
	end := testNoteDate.Add(24 * time.Hour)
	act := models.Activity{UserID: f.alice.ID, Title: "orig", Date: testNoteDate, EndDate: &end, Type: "meeting", ExternalRef: "ref-1"}
	require.NoError(t, f.db.Create(&act).Error)
	require.NoError(t, f.db.Model(&act).Association("Contacts").Append(&cs[0]))
	bobAct := models.Activity{UserID: f.bob.ID, Title: "bobs", Date: testNoteDate}
	require.NoError(t, f.db.Create(&bobAct).Error)

	args := activityArgs("hijack")
	delete(args, "contact_ids")
	args["id"] = bobAct.ID
	r := f.call(t, f.alice.ID, "update_activity", args)
	require.True(t, r.isError)
	assert.Contains(t, r.text, "NOT_FOUND")
	var ba models.Activity
	require.NoError(t, f.db.First(&ba, "id = ?", bobAct.ID).Error)
	assert.Equal(t, "bobs", ba.Title)

	args = activityArgs("relink", bobs.ID)
	args["id"] = act.ID
	r = f.call(t, f.alice.ID, "update_activity", args)
	require.True(t, r.isError)
	assert.Contains(t, r.text, "NOT_FOUND")

	var before models.Activity
	require.NoError(t, f.db.Preload("Contacts").First(&before, "id = ?", act.ID).Error)
	args = activityArgs("stale")
	delete(args, "contact_ids")
	args["id"], args["if_match"] = act.ID, "999"
	r = f.call(t, f.alice.ID, "update_activity", args)
	require.True(t, r.isError)
	assert.Contains(t, r.text, "common_precondition_failed")
	assert.Contains(t, r.text, `"expected_revision":`+strconv.FormatInt(before.Revision, 10))
	var after models.Activity
	require.NoError(t, f.db.Preload("Contacts").First(&after, "id = ?", act.ID).Error)
	assert.Equal(t, before.Title, after.Title)
	assert.Equal(t, before.Revision, after.Revision)
	assert.Equal(t, before.ETag, after.ETag)
	assert.Len(t, after.Contacts, 1)

	// Omitted end_date / type / contact_ids keep their stored values.
	args = activityArgs("renamed")
	delete(args, "contact_ids")
	args["id"], args["if_match"] = act.ID, strconv.FormatInt(before.Revision, 10)
	r = f.call(t, f.alice.ID, "update_activity", args)
	require.False(t, r.isError, r.text)
	require.NoError(t, f.db.Preload("Contacts").First(&after, "id = ?", act.ID).Error)
	assert.Equal(t, "renamed", after.Title)
	require.NotNil(t, after.EndDate)
	assert.Equal(t, "meeting", after.Type)
	assert.Equal(t, "ref-1", after.ExternalRef)
	assert.Len(t, after.Contacts, 1)

	// Explicit replacement of the contact links and "" clears end_date.
	args = activityArgs("again", cs[1].ID)
	args["id"], args["end_date"] = act.ID, ""
	r = f.call(t, f.alice.ID, "update_activity", args)
	require.False(t, r.isError, r.text)
	after = models.Activity{} // a reused struct keeps the old pointer on a NULL scan
	require.NoError(t, f.db.Preload("Contacts").First(&after, "id = ?", act.ID).Error)
	assert.Nil(t, after.EndDate)
	require.Len(t, after.Contacts, 1)
	assert.Equal(t, cs[1].ID, after.Contacts[0].ID)
}

func TestMCP_UpdateActivity_OmittedTextFieldsAreKept(t *testing.T) {
	f := newMCPFixture(t)
	act := models.Activity{
		UserID:      f.alice.ID,
		Title:       "orig",
		Description: "remember this",
		Location:    "Cafe",
		Date:        testNoteDate,
	}
	require.NoError(t, f.db.Create(&act).Error)

	// Issue #3408: only title and date are required, so a rename must not
	// clear the text fields the assistant left out.
	args := activityArgs("renamed")
	delete(args, "contact_ids")
	args["id"] = act.ID
	r := f.call(t, f.alice.ID, "update_activity", args)
	require.False(t, r.isError, r.text)
	var after models.Activity
	require.NoError(t, f.db.First(&after, "id = ?", act.ID).Error)
	assert.Equal(t, "renamed", after.Title)
	assert.Equal(t, "remember this", after.Description, "an omitted description keeps the stored value")
	assert.Equal(t, "Cafe", after.Location, "an omitted location keeps the stored value")

	// An explicit "" clears them, as it does on REST.
	args = activityArgs("again")
	delete(args, "contact_ids")
	args["id"], args["description"], args["location"] = act.ID, "", ""
	r = f.call(t, f.alice.ID, "update_activity", args)
	require.False(t, r.isError, r.text)
	after = models.Activity{}
	require.NoError(t, f.db.First(&after, "id = ?", act.ID).Error)
	assert.Empty(t, after.Description)
	assert.Empty(t, after.Location)
}

func TestMCP_NoteActivityTools_RequireAPIWrite(t *testing.T) {
	f := newMCPFixture(t)
	c := seedMCPContacts(t, f.db, f.alice.ID, 1, "S")[0]
	note := models.Note{UserID: f.alice.ID, Content: "keep", Date: testNoteDate}
	require.NoError(t, f.db.Create(&note).Error)
	act := models.Activity{UserID: f.alice.ID, Title: "keep", Date: testNoteDate}
	require.NoError(t, f.db.Create(&act).Error)

	un := noteArgs("CANARY-scope")
	un["id"] = note.ID
	ua := activityArgs("CANARY-scope")
	ua["id"] = act.ID
	cases := map[string]map[string]any{
		"create_note": noteArgs("CANARY-scope"), "update_note": un,
		"create_activity": activityArgs("CANARY-scope", c.ID), "update_activity": ua,
	}
	for tool, args := range cases {
		r := f.callAs(t, f.alice.ID, "mcp", tool, args)
		require.Truef(t, r.isError, tool)
		assert.Containsf(t, r.text, "api:write", tool)
	}
	assert.EqualValues(t, 1, countOwnedRows(t, f.db, &models.Note{}, f.alice.ID))
	assert.EqualValues(t, 1, countOwnedRows(t, f.db, &models.Activity{}, f.alice.ID))
	var got models.Note
	require.NoError(t, f.db.First(&got, note.ID).Error)
	assert.Equal(t, "keep", got.Content)
	assert.NotContains(t, rawMCPCallText(t, f.db), "CANARY-scope")
	rows := mcpCallRows(t, f.db, f.alice.ID)
	require.Len(t, rows, len(cases))
	for _, row := range rows {
		assert.Equal(t, models.MCPCallRefused, row.Result)
		assert.Equal(t, "auth_token_scope_required", row.ReasonCode)
	}
	r := f.callAs(t, f.alice.ID, "mcp,api:write", "create_note", noteArgs("ok"))
	require.False(t, r.isError, r.text)
}

// Notes and activities carry no sensitivity tier (ADR 0047 section 4): there is
// no field to set or read, so MCP cannot write or expose a private/secret
// value. A secret contact can still be linked (REST allows it) but the response
// carries only the note.
func TestMCP_NoteActivityTools_HaveNoSensitiveSurface(t *testing.T) {
	for _, name := range []string{"create_note", "update_note", "create_activity", "update_activity"} {
		spec := mcpSpecByName(t, name)
		assert.Truef(t, spec.Served, name)
		for field := range mcpDeclaredFields(spec.Input) {
			if field == "include_sensitive" {
				continue // response projection flag only; there is nothing sensitive to project
			}
			assert.NotContainsf(t, field, "sensitivity", "%s must not accept a sensitivity field", name)
		}
	}
	for _, typ := range []reflect.Type{reflect.TypeOf(models.Note{}), reflect.TypeOf(models.Activity{})} {
		for field := range mcpDeclaredFields(typ) {
			assert.NotContains(t, strings.ToLower(field), "sensitivity", "%s gained a sensitivity tier: MCP updates must preserve it (ADR 0047 section 4) and this test must be replaced", typ.Name())
		}
	}
}

// Issue #3743: the note write tools return a stable DTO (lower-case keys, no
// embedded zero-valued contact), and the call history records the real note
// id and contact_id.
func TestMCP_NoteWriteResultIsStableDTO(t *testing.T) {
	f := newMCPFixture(t)
	c := seedMCPContacts(t, f.db, f.alice.ID, 1, "Dto")[0]
	args := noteArgs("dto")
	args["contact_id"] = c.ID
	r := f.call(t, f.alice.ID, "create_note", args)
	require.False(t, r.isError, r.text)
	for _, k := range []string{"ID", "CreatedAt", "UpdatedAt", "DeletedAt", "contact"} {
		assert.NotContains(t, r.structured, k)
	}
	assert.EqualValues(t, c.ID, r.structured["contact_id"])
	for _, k := range []string{"id", "content", "date", "uuid", "revision", "created_at", "updated_at"} {
		assert.Contains(t, r.structured, k)
	}
	noteID := r.structured["id"]

	upd := noteArgs("dto2")
	upd["id"] = noteID
	upd["contact_id"] = c.ID
	r = f.call(t, f.alice.ID, "update_note", upd)
	require.False(t, r.isError, r.text)
	assert.NotContains(t, r.structured, "ID")
	assert.NotContains(t, r.structured, "contact")
	assert.Equal(t, noteID, r.structured["id"])

	rows := mcpCallRows(t, f.db, f.alice.ID)
	require.Len(t, rows, 2)
	var got map[string]any
	for _, row := range rows {
		require.NoError(t, json.Unmarshal([]byte(row.Response), &got), row.Response)
		assert.Equal(t, noteID, got["id"], row.Response)
		assert.EqualValues(t, c.ID, got["contact_id"], row.Response)
	}
}
