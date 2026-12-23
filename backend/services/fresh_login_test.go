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

// The window covers passwordless enrolment only. Device-flow approval hands a
// token to another device, so a fresh sign-in must never open a window for it
// (#3774); "device_auth_approval" was that purpose's name.
func TestFreshLoginStore_OpensOnlyTheEnrolmentWindow(t *testing.T) {
	fake := clock.NewFake(time.Date(2026, 12, 9, 12, 0, 0, 0, time.UTC))
	defer SetClock(fake)()
	s := NewFreshLoginStore()

	s.Mark("a")
	assert.False(t, s.Take("a", FreshLoginPurpose("device_auth_approval")), "a fresh sign-in opens no device-approval window")
	assert.False(t, s.Take("a", FreshLoginPurpose("unknown")))
	assert.True(t, s.Take("a", FreshLoginEnrolment), "a failed take of another purpose leaves the enrolment window open")
	assert.False(t, s.Take("a", FreshLoginEnrolment))
}
