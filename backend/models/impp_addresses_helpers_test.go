package models

import (
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestEffectiveImppAddresses_NilContactReturnsNil(t *testing.T) {
	assert.Nil(t, EffectiveImppAddresses(nil))
}

func TestSetImppAddresses_NilContactIsNoop(t *testing.T) {
	SetImppAddresses(nil, []contactmodel.OnlineService{{Service: "Discord", User: "alice"}})
}

// TestEffectiveImppAddresses_FlatOnlyRows covers CSV rows, which only have the
// legacy flat ContactIMPP array and no persisted Card rows yet.
func TestEffectiveImppAddresses_FlatOnlyRows(t *testing.T) {
	c := &Contact{
		IMPPs: []ContactIMPP{
			{Type: "telegram", Value: "tg:@alice"},
			{Type: "discord", Value: ""},
		},
	}

	rows := EffectiveImppAddresses(c)

	assert.Equal(t, []contactmodel.OnlineService{
		{Service: "telegram", URI: "tg:@alice"},
		{Service: "discord", URI: ""},
	}, rows)
}

// TestSetImppAddresses_RoundTripsFullRowsAndDoesNotSetCardDirectly is TC13 for
// issue #3942: the helpers preserve every Card-only member of an IMPP row
// (username, contexts, label, preference, ID) through a save, while keeping
// the flat IMPPs projection in lockstep and leaving the BeforeSave merge path
// active (cardSetDirectly stays false).
func TestSetImppAddresses_RoundTripsFullRowsAndDoesNotSetCardDirectly(t *testing.T) {
	db := dbtest.New(t)
	user := User{Username: "impp-helpers", Password: "password123!A", Email: "impp-helpers@example.com"}
	require.NoError(t, db.Create(&user).Error)

	pref := 1
	wantRows := []contactmodel.OnlineService{
		{
			ID:       "impp-1",
			Service:  "Discord",
			URI:      "https://discord.com/users/alice",
			User:     "alice",
			Contexts: []string{"work"},
			Pref:     &pref,
			Label:    "chat",
		},
		{
			ID:      "impp-2",
			Service: "Signal",
			User:    "bob",
		},
	}

	contact := &Contact{UserID: user.ID}
	ApplyRecordToContact(contact, &contactmodel.Record{
		Card: contactmodel.Card{ImppAddresses: wantRows},
	}, "")
	require.NoError(t, db.Create(contact).Error)

	var loaded Contact
	require.NoError(t, db.First(&loaded, contact.ID).Error)
	require.False(t, loaded.cardSetDirectly, "a reloaded contact must use the normal merge-on-save path")

	rows := EffectiveImppAddresses(&loaded)
	require.Equal(t, wantRows, rows)

	SetImppAddresses(&loaded, rows)

	assert.False(t, loaded.cardSetDirectly, "SetImppAddresses must not bypass the flat-field merge")
	assert.Equal(t, wantRows, loaded.Card.ImppAddresses)
	assert.Equal(t, []ContactIMPP{
		{Type: "Discord", Value: "https://discord.com/users/alice"},
		{Type: "Signal", Value: ""},
	}, loaded.IMPPs)

	require.NoError(t, db.Save(&loaded).Error)

	var persisted Contact
	require.NoError(t, db.First(&persisted, loaded.ID).Error)
	assert.Equal(t, wantRows, persisted.Card.ImppAddresses)
	assert.Equal(t, []ContactIMPP{
		{Type: "Discord", Value: "https://discord.com/users/alice"},
		{Type: "Signal", Value: ""},
	}, persisted.IMPPs)
}
