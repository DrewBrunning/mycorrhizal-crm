package models

import (
	"testing"

	"github.com/stretchr/testify/assert"
)

func TestParsePartialDateString_RefusesShortForms(t *testing.T) {
	assert.Nil(t, parsePartialDateString("1-2-3"))
	assert.Nil(t, parsePartialDateString("26-1-1"))
}
