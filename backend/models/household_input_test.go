package models

import (
	"encoding/json"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestHouseholdInputRecordsAddressKeyPresence(t *testing.T) {
	var absent, null, set HouseholdInput
	require.NoError(t, json.Unmarshal([]byte(`{"name":"a","type":"other"}`), &absent))
	require.NoError(t, json.Unmarshal([]byte(`{"name":"a","type":"other","address":null}`), &null))
	require.NoError(t, json.Unmarshal([]byte(`{"name":"a","type":"other","address":{"full":"x"}}`), &set))

	assert.False(t, absent.AddressSet)
	assert.True(t, null.AddressSet)
	assert.Nil(t, null.Address)
	assert.True(t, set.AddressSet)
	require.NotNil(t, set.Address)
	assert.Equal(t, "x", set.Address.Full)
}

func TestHouseholdInputRejectsMalformedJSON(t *testing.T) {
	var in HouseholdInput
	assert.Error(t, json.Unmarshal([]byte(`{"name":`), &in))
	assert.Error(t, json.Unmarshal([]byte(`[1]`), &in))
	assert.Error(t, json.Unmarshal([]byte(`{"name":1}`), &in))
}
