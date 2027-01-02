package vcard3

// Date shapes and structured-value escaping, written to raise the vcard3
// mutation floor (issue #4596).

import (
	"testing"

	"github.com/stretchr/testify/assert"
)

// A value that only matches the length of a reduced date is not one.
func TestParseDatePartial_RejectsLookalikes(t *testing.T) {
	for _, v := range []string{
		"-x03-04", "x-03-04", "--03004", // seven characters
		"-x03-040", "x-03-040", "--030040", // eight characters
		"-x-05", "x--05", "--x05", // five characters
		"abcd",
	} {
		assert.Nil(t, parseDatePartial(v).Partial, v)
	}
}

func TestSplitComponents_EscapesAtTheEnd(t *testing.T) {
	assert.Equal(t, []string{`a;b`, "c"}, splitComponents(`a\;b;c`))
	assert.Equal(t, []string{`a\`}, splitComponents(`a\`), "a lone trailing backslash is kept")
	assert.Equal(t, []string{"x"}, splitComponents(`\x`))
}
