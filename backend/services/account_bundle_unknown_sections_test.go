package services

import (
	"testing"

	"github.com/stretchr/testify/assert"
)

// Issue #4336: keys the decoder matches despite their casing are not foreign,
// and any non-empty value of an unknown key is data.
func TestUnknownBundleSections(t *testing.T) {
	got := unknownBundleSections([]byte(`{"FORMAT":"x","Plan":{"Contacts":[1],"more":[ 1 ]},` +
		`"flag":true,"count":2,"object":{"a":1},"zero":0.0,"blank":[ ]}`))

	assert.Equal(t, []string{"count", "flag", "object", "plan.more"}, got)
}
