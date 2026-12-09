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

	assert.False(t, s.Take(""), "an empty sid never has a window")
	s.Mark("")
	assert.False(t, s.Take("unknown"))

	s.Mark("a")
	assert.True(t, s.Take("a"))
	assert.False(t, s.Take("a"), "the window is single use")

	s.Mark("b")
	fake.Advance(FreshLoginWindow)
	assert.False(t, s.Take("b"), "the window closes at FreshLoginWindow")

	// Marking prunes windows that have already closed.
	s.Mark("c")
	fake.Advance(FreshLoginWindow + time.Second)
	s.Mark("d")
	s.mu.Lock()
	_, stale := s.expires["c"]
	s.mu.Unlock()
	assert.False(t, stale, "a closed window is pruned on the next Mark")
	assert.True(t, s.Take("d"))
}
