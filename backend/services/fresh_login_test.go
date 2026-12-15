package services

import (
	"testing"
	"time"

	"mycorrhizal/internal/clock"

	"github.com/stretchr/testify/assert"
)

func TestFreshLoginStore_SingleUseAndExpiry(t *testing.T) {
	fake := clock.NewFake(time.Date(2026, 12, 9, 12, 0, 0, 0, time.UTC))
	defer SetClock(fake)()
	s := NewFreshLoginStore()

	assert.False(t, s.Take("", FreshLoginEnrolment), "an empty sid never has a window")
	s.Mark("")
	assert.False(t, s.Take("unknown", FreshLoginEnrolment))

	s.Mark("a")
	assert.True(t, s.Take("a", FreshLoginEnrolment))
	assert.False(t, s.Take("a", FreshLoginEnrolment), "the window is single use")

	s.Mark("b")
	fake.Advance(FreshLoginWindow)
	assert.False(t, s.Take("b", FreshLoginEnrolment), "the window closes at FreshLoginWindow")

	// Marking prunes windows that have already closed.
	s.Mark("c")
	fake.Advance(FreshLoginWindow + time.Second)
	s.Mark("d")
	s.mu.Lock()
	_, stale := s.expires[freshLoginKey{"c", FreshLoginEnrolment}]
	s.mu.Unlock()
	assert.False(t, stale, "a closed window is pruned on the next Mark")
	assert.True(t, s.Take("d", FreshLoginEnrolment))
}

func TestFreshLoginStore_PurposesAreIndependent(t *testing.T) {
	fake := clock.NewFake(time.Date(2026, 12, 9, 12, 0, 0, 0, time.UTC))
	defer SetClock(fake)()
	s := NewFreshLoginStore()

	s.Mark("a")
	assert.True(t, s.Take("a", FreshLoginDeviceAuthApproval))
	assert.False(t, s.Take("a", FreshLoginDeviceAuthApproval), "each purpose's window is single use")
	assert.True(t, s.Take("a", FreshLoginEnrolment), "spending one purpose leaves the other open")
	assert.False(t, s.Take("a", FreshLoginEnrolment))

	s.Mark("b")
	fake.Advance(FreshLoginWindow)
	assert.False(t, s.Take("b", FreshLoginEnrolment), "every purpose closes at FreshLoginWindow")
	assert.False(t, s.Take("b", FreshLoginDeviceAuthApproval))
	assert.False(t, s.Take("b", FreshLoginPurpose("unknown")))
}
