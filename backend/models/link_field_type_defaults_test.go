package models

import (
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestLinkFieldTypeDefaults_IncludeGamingPlatforms pins issue #3881's appended
// gaming-platform defaults (positions 19-22) in the order and shape new users
// are seeded with.
func TestLinkFieldTypeDefaults_IncludeGamingPlatforms(t *testing.T) {
	require.Len(t, LinkFieldTypeDefaults, 23)

	want := []struct {
		name     string
		protocol string
		icon     string
		position int
	}{
		{"Steam", "https://steamcommunity.com/id/{value}", "mdiSteam", 19},
		{"Xbox", "https://account.xbox.com/en-us/profile?gamertag={value}", "mdiMicrosoftXbox", 20},
		{"PlayStation", "", "mdiSonyPlaystation", 21},
		{"Nintendo Switch", "", "mdiNintendoSwitch", 22},
	}
	for i, w := range want {
		got := LinkFieldTypeDefaults[19+i]
		assert.Equal(t, w.name, got.Name)
		assert.Equal(t, w.protocol, got.Protocol, w.name)
		assert.Equal(t, LinkFieldTypeCategorySocial, got.Category, w.name)
		assert.Equal(t, w.icon, got.Icon, w.name)
		assert.Equal(t, w.position, got.Position, w.name)
	}
}
