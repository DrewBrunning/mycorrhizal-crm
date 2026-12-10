package atrest

import (
	"errors"
	"testing"

	"github.com/stretchr/testify/require"
)

// TestClassedError_UnwrapsClassAndCause pins both halves of the sentinel
// contract (issue #1594): errors.Is must match the failure class and, when the
// error was built with an underlying cause, that cause too. Mutation testing
// showed nothing exercised the non-nil-cause arm, so a flipped `cause == nil`
// check (returning only the class) went unnoticed.
func TestClassedError_UnwrapsClassAndCause(t *testing.T) {
	cause := errors.New("underlying crypto cause")
	err := classify(ErrMalformed, "atrest: test failure", cause)

	require.EqualError(t, err, "atrest: test failure", "the operator-facing message is the classed error's own")
	require.ErrorIs(t, err, ErrMalformed, "the sentinel class must remain matchable")
	require.ErrorIs(t, err, cause, "the wrapped cause must be reachable through Unwrap")
}

// TestClassedError_UnwrapsClassWhenNoCause covers the other arm: an error
// classified without an underlying cause still reports its sentinel class.
func TestClassedError_UnwrapsClassWhenNoCause(t *testing.T) {
	err := classify(ErrInvalidKey, "atrest: no cause", nil)

	require.ErrorIs(t, err, ErrInvalidKey)
	require.NotErrorIs(t, err, ErrMalformed)
	var classed interface{ Unwrap() []error }
	require.ErrorAs(t, err, &classed)
	require.Len(t, classed.Unwrap(), 1, "a cause-less classed error unwraps to just the class")
}
