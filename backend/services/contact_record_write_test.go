package services

import (
	"context"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/dbtest"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func recordWithName(first string) models.ContactRecordInput {
	return models.ContactRecordInput{Card: contactmodel.Card{
		Name: &contactmodel.Name{Components: []contactmodel.NameComponent{{Kind: "given", Value: first}}},
	}}
}

func TestPreserveHiddenSensitiveElements(t *testing.T) {
	secret := models.RelationshipSensitivitySecret
	existing := &models.Contact{}
	existing.Card = contactmodel.Card{
		Addresses: []contactmodel.Address{
			{ID: "n", Full: "normal"}, {ID: "s", Full: "secret", Sensitivity: secret}, {ID: "p", Full: "private", Sensitivity: models.RelationshipSensitivityPrivate},
		},
		PersonalInfo: []contactmodel.PersonalInfo{{ID: "a", Value: "open"}, {ID: "b", Value: "hidden"}},
	}
	existing.CRM = contactmodel.CRMEnvelope{PersonalInfoMeta: map[string]contactmodel.PersonalInfoMeta{
		"a": {Favorite: true}, "b": {Sensitivity: secret},
	}}

	t.Run("nil safe", func(t *testing.T) {
		PreserveHiddenSensitiveElements(nil, &contactmodel.Record{})
		PreserveHiddenSensitiveElements(existing, nil)
	})
	t.Run("omitted sensitive elements are restored, supplied ones win", func(t *testing.T) {
		in := &contactmodel.Record{Card: contactmodel.Card{
			Addresses:    []contactmodel.Address{{ID: "s", Full: "edited", Sensitivity: secret}},
			PersonalInfo: []contactmodel.PersonalInfo{{ID: "a", Value: "open"}},
		}}
		PreserveHiddenSensitiveElements(existing, in)
		byID := map[string]string{}
		for _, a := range in.Card.Addresses {
			byID[a.ID] = a.Full
		}
		assert.Equal(t, map[string]string{"s": "edited", "p": "private"}, byID)
		require.Len(t, in.Card.PersonalInfo, 2)
		assert.Equal(t, "b", in.Card.PersonalInfo[1].ID)
		assert.Equal(t, secret, in.Envelope.PersonalInfoMeta["b"].Sensitivity)
		assert.True(t, in.Envelope.PersonalInfoMeta["a"].Favorite, "absent meta map starts from the stored one")
	})
	t.Run("a supplied meta map is extended, not replaced", func(t *testing.T) {
		in := &contactmodel.Record{
			Card:     contactmodel.Card{PersonalInfo: []contactmodel.PersonalInfo{{ID: "a"}}, Addresses: []contactmodel.Address{{ID: "s", Sensitivity: secret}, {ID: "p", Sensitivity: "private"}}},
			Envelope: contactmodel.CRMEnvelope{PersonalInfoMeta: map[string]contactmodel.PersonalInfoMeta{"a": {Notes: "n"}}},
		}
		PreserveHiddenSensitiveElements(existing, in)
		assert.Equal(t, "n", in.Envelope.PersonalInfoMeta["a"].Notes)
		assert.Contains(t, in.Envelope.PersonalInfoMeta, "b")
		assert.Len(t, in.Card.Addresses, 2, "nothing to restore for addresses")
	})
	t.Run("nothing hidden means the record is untouched", func(t *testing.T) {
		plain := &models.Contact{}
		plain.Card = contactmodel.Card{Addresses: []contactmodel.Address{{ID: "n"}}}
		in := &contactmodel.Record{}
		PreserveHiddenSensitiveElements(plain, in)
		assert.Empty(t, in.Card.Addresses)
		assert.Nil(t, in.Envelope.PersonalInfoMeta)
	})
	t.Run("an id-less sensitive address matches a supplied copy by its components", func(t *testing.T) {
		legacy := &models.Contact{}
		legacy.Card = contactmodel.Card{Addresses: []contactmodel.Address{{
			Full: "2 Secret St", Sensitivity: secret,
			Components: []contactmodel.AddressComponent{{Kind: "name", Value: "2 Secret St"}},
		}}}
		edited := &contactmodel.Record{Card: contactmodel.Card{Addresses: []contactmodel.Address{{
			Full: "2 Secret Street", Sensitivity: secret,
			Components: []contactmodel.AddressComponent{{Kind: "name", Value: "2 Secret St"}},
		}}}}
		PreserveHiddenSensitiveElements(legacy, edited)
		require.Len(t, edited.Card.Addresses, 1, "the caller's edited copy is the same element")
		assert.Equal(t, "2 Secret Street", edited.Card.Addresses[0].Full)

		// A genuinely different address does not match, so the stored legacy
		// element is still restored and the caller's new address is kept.
		different := &contactmodel.Record{Card: contactmodel.Card{Addresses: []contactmodel.Address{{
			Full: "9 Other Rd", Components: []contactmodel.AddressComponent{{Kind: "name", Value: "9 Other Rd"}},
		}}}}
		PreserveHiddenSensitiveElements(legacy, different)
		require.Len(t, different.Card.Addresses, 2)
		assert.Equal(t, "9 Other Rd", different.Card.Addresses[0].Full)
		assert.Equal(t, "2 Secret St", different.Card.Addresses[1].Full)
	})
}

func TestContactRecordWrite_ErrorPaths(t *testing.T) {
	db := dbtest.New(t)
	ctx := context.Background()
	cfg := config.Config{}
	u := models.User{Username: "u", Password: "password123", Email: "u@example.com"}
	require.NoError(t, db.Create(&u).Error)

	_, appErr := CreateContactFromRecord(ctx, db, cfg, u.ID, models.ContactRecordInput{})
	require.NotNil(t, appErr)
	assert.Equal(t, 400, appErr.HTTPStatus)

	created, appErr := CreateContactFromRecord(ctx, db, cfg, u.ID, recordWithName("Ann"))
	require.Nil(t, appErr)

	_, appErr = UpdateContactFromRecord(ctx, db, cfg, u.ID, created.ID+99, "", recordWithName("X"), ContactUpdateOptions{})
	require.NotNil(t, appErr)
	assert.Equal(t, 404, appErr.HTTPStatus)
	_, appErr = UpdateContactFromRecord(ctx, db, cfg, u.ID, created.ID, "", models.ContactRecordInput{}, ContactUpdateOptions{})
	require.NotNil(t, appErr, "an update with no name is refused")
	in := recordWithName("Ann")
	in.Card.UID = "someone-else"
	_, appErr = UpdateContactFromRecord(ctx, db, cfg, u.ID, created.ID, "", in, ContactUpdateOptions{})
	require.NotNil(t, appErr)
	assert.Equal(t, 409, appErr.HTTPStatus, "card.uid is immutable")
	_, appErr = UpdateContactFromRecord(ctx, db, cfg, u.ID, created.ID, "999", recordWithName("Ann"), ContactUpdateOptions{})
	require.NotNil(t, appErr)
	assert.Equal(t, 412, appErr.HTTPStatus)

	// Periods that reference a missing entry, and bad address map fields.
	bad := recordWithName("Ann")
	bad.CRM.Periods = []contactmodel.EntryPeriod{{Kind: "organization", EntryID: "missing"}}
	assert.NotNil(t, ValidateContactRecordCard(bad.Card, bad.CRM))
	assert.Nil(t, ValidateContactRecordCard(recordWithName("Ann").Card, contactmodel.CRMEnvelope{}))
	assert.NotNil(t, ValidateContactRecordInput(&models.ContactRecordInput{Gender: string(make([]byte, 101))}))

	// Favourite: owner-scoped, and a missing row is a 404.
	_, appErr = SetContactFavorite(db, u.ID, created.ID+99, true)
	require.NotNil(t, appErr)
	assert.Equal(t, 404, appErr.HTTPStatus)
	fav, appErr := SetContactFavorite(db, u.ID, created.ID, true)
	require.Nil(t, appErr)
	assert.True(t, fav.IsFavorite)
	other := models.User{Username: "v", Password: "password123", Email: "v@example.com"}
	require.NoError(t, db.Create(&other).Error)
	_, appErr = SetContactFavorite(db, other.ID, created.ID, false)
	require.NotNil(t, appErr, "another account's contact is not found")
}
