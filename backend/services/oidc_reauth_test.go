package services

import (
	"testing"
	"time"

	"golang.org/x/oauth2"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestCheckOIDCAuthTime(t *testing.T) {
	started := svcT0
	now := svcT0.Add(2 * time.Minute)
	for _, tc := range []struct {
		name     string
		authTime time.Time
		ok       bool
	}{
		{"missing", time.Time{}, false},
		{"after the request", started.Add(time.Minute), true},
		{"within the clock skew before the request", started.Add(-oidcReauthClockSkew), true},
		{"older than the request", started.Add(-oidcReauthClockSkew - time.Second), false},
		{"within the clock skew ahead", now.Add(oidcReauthClockSkew), true},
		{"in the future", now.Add(oidcReauthClockSkew + time.Second), false},
	} {
		t.Run(tc.name, func(t *testing.T) {
			assert.Equal(t, tc.ok, CheckOIDCAuthTime(tc.authTime, started, now))
		})
	}
}

func TestOIDCReauthStore_PendingIsSingleUseAndExpires(t *testing.T) {
	clk := useFakeClock(t, svcT0)
	s := NewOIDCReauthStore()

	state, err := s.Begin(OIDCReauthPending{UserID: 1, SessionID: "s1"})
	require.NoError(t, err)
	peek, ok := s.Pending(state)
	require.True(t, ok)
	assert.Equal(t, svcT0, peek.StartedAt)
	_, ok = s.TakePending(state)
	assert.True(t, ok)
	_, ok = s.TakePending(state)
	assert.False(t, ok, "a pending request is spent by its callback")

	state, err = s.Begin(OIDCReauthPending{UserID: 1, SessionID: "s1"})
	require.NoError(t, err)
	clk.Set(svcT0.Add(OIDCReauthPendingTTL))
	_, ok = s.Pending(state)
	assert.False(t, ok)
	_, ok = s.TakePending(state)
	assert.False(t, ok)
}

func TestOIDCReauthStore_OneOutstandingRequestPerSession(t *testing.T) {
	useFakeClock(t, svcT0)
	s := NewOIDCReauthStore()
	first, err := s.Begin(OIDCReauthPending{UserID: 1, SessionID: "s1"})
	require.NoError(t, err)
	other, err := s.Begin(OIDCReauthPending{UserID: 1, SessionID: "s2"})
	require.NoError(t, err)
	second, err := s.Begin(OIDCReauthPending{UserID: 1, SessionID: "s1"})
	require.NoError(t, err)

	_, ok := s.Pending(first)
	assert.False(t, ok, "starting again replaces the session's earlier request")
	_, ok = s.Pending(second)
	assert.True(t, ok)
	_, ok = s.Pending(other)
	assert.True(t, ok)
}

func TestOIDCReauthStore_Proof(t *testing.T) {
	clk := useFakeClock(t, svcT0)
	s := NewOIDCReauthStore()
	pending := OIDCReauthPending{UserID: 1, SessionID: "s1", Subject: "sub", Provider: "https://idp"}

	proof, err := s.Grant(pending)
	require.NoError(t, err)

	_, ok := s.CheckProof(proof, 2, "s1", "")
	assert.False(t, ok, "other user")
	_, ok = s.CheckProof(proof, 1, "s2", "")
	assert.False(t, ok, "other session")
	_, ok = s.CheckProof("nope", 1, "s1", "")
	assert.False(t, ok)
	_, ok = s.CheckProof("", 1, "s1", "")
	assert.False(t, ok)
	got, ok := s.CheckProof(proof, 1, "s1", "")
	require.True(t, ok)
	assert.Equal(t, "sub", got.Subject)

	assert.False(t, s.ConsumeProof(proof, 2, "s1", ""), "a foreign caller cannot spend it")
	assert.True(t, s.ConsumeProof(proof, 1, "s1", ""))
	assert.False(t, s.ConsumeProof(proof, 1, "s1", ""), "single use")
	_, ok = s.CheckProof(proof, 1, "s1", "")
	assert.False(t, ok)

	proof, err = s.Grant(pending)
	require.NoError(t, err)
	clk.Set(svcT0.Add(OIDCReauthProofTTL))
	_, ok = s.CheckProof(proof, 1, "s1", "")
	assert.False(t, ok, "expired exactly at the TTL")
}

func TestOIDCReauthStore_NativeProofNeedsTheCodeVerifier(t *testing.T) {
	useFakeClock(t, svcT0)
	s := NewOIDCReauthStore()
	verifier := oauth2.GenerateVerifier()
	proof, err := s.Grant(OIDCReauthPending{UserID: 1, SessionID: "s1", AppChallenge: oauth2.S256ChallengeFromVerifier(verifier)})
	require.NoError(t, err)

	_, ok := s.CheckProof(proof, 1, "s1", "")
	assert.False(t, ok)
	_, ok = s.CheckProof(proof, 1, "s1", oauth2.GenerateVerifier())
	assert.False(t, ok)
	assert.True(t, s.ConsumeProof(proof, 1, "s1", verifier))
}

func TestOIDCReauthStore_PrunesExpiredEntries(t *testing.T) {
	clk := useFakeClock(t, svcT0)
	s := NewOIDCReauthStore()
	_, err := s.Begin(OIDCReauthPending{UserID: 1, SessionID: "s1"})
	require.NoError(t, err)
	_, err = s.Grant(OIDCReauthPending{UserID: 1, SessionID: "s1"})
	require.NoError(t, err)

	clk.Set(svcT0.Add(time.Hour))
	_, err = s.Begin(OIDCReauthPending{UserID: 2, SessionID: "s2"})
	require.NoError(t, err)
	assert.Len(t, s.pending, 1)
	assert.Empty(t, s.proofs)
}
