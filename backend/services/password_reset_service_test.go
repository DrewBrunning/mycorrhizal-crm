package services

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"mime"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/i18n"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// smtpCapturedSubject extracts and decodes the Subject header from a captured
// SMTP DATA section, so a test can assert the localized value rather than its
// Q-encoded wire form.
func smtpCapturedSubject(t *testing.T, data string) string {
	t.Helper()
	for _, line := range strings.Split(data, "\r\n") {
		if strings.HasPrefix(line, "Subject: ") {
			decoded, err := new(mime.WordDecoder).DecodeHeader(strings.TrimPrefix(line, "Subject: "))
			require.NoError(t, err, "captured Subject header must decode")
			return decoded
		}
	}
	t.Fatalf("captured SMTP message has no Subject header: %q", data)
	return ""
}

// TestGeneratePasswordResetToken verifies the shape and entropy of generated
// tokens rather than exact byte values, since the token is random by design.
func TestGeneratePasswordResetToken(t *testing.T) {
	t.Run("returns non-empty token and hash with no error", func(t *testing.T) {
		token, hash, err := GeneratePasswordResetToken()
		require.NoError(t, err)
		assert.NotEmpty(t, token)
		assert.NotEmpty(t, hash)
	})

	t.Run("hash matches HashPasswordResetToken(token)", func(t *testing.T) {
		token, hash, err := GeneratePasswordResetToken()
		require.NoError(t, err)
		assert.Equal(t, HashPasswordResetToken(token), hash)
	})

	t.Run("token decodes as base64 raw URL encoding of 32 bytes", func(t *testing.T) {
		token, _, err := GeneratePasswordResetToken()
		require.NoError(t, err)

		// base64.RawURLEncoding of 32 bytes is 43 chars (no padding).
		assert.Len(t, token, 43)

		// Token should be URL-safe: no '+', '/', or '=' padding characters.
		assert.NotContains(t, token, "+")
		assert.NotContains(t, token, "/")
		assert.NotContains(t, token, "=")
	})

	t.Run("hash is a 64-character lowercase hex string (sha256)", func(t *testing.T) {
		_, hash, err := GeneratePasswordResetToken()
		require.NoError(t, err)
		assert.Len(t, hash, 64)
		assert.Regexp(t, "^[0-9a-f]{64}$", hash)
	})

	t.Run("successive calls produce distinct tokens and hashes (entropy check)", func(t *testing.T) {
		const n = 100
		tokens := make(map[string]struct{}, n)
		hashes := make(map[string]struct{}, n)

		for i := 0; i < n; i++ {
			token, hash, err := GeneratePasswordResetToken()
			require.NoError(t, err)

			_, dupToken := tokens[token]
			assert.False(t, dupToken, "token collision detected across %d generations", n)
			tokens[token] = struct{}{}

			_, dupHash := hashes[hash]
			assert.False(t, dupHash, "hash collision detected across %d generations", n)
			hashes[hash] = struct{}{}
		}

		assert.Len(t, tokens, n)
		assert.Len(t, hashes, n)
	})
}

// TestHashPasswordResetToken verifies the hashing scheme mirrors the sha256
// hex-digest pattern used elsewhere in the codebase (e.g.
// controllers/api_token_controller.go's token hashing), and that it behaves
// correctly as a deterministic, DB-lookup-friendly one-way hash.
func TestHashPasswordResetToken(t *testing.T) {
	t.Run("is deterministic for the same input", func(t *testing.T) {
		token := "sample-token-value"
		h1 := HashPasswordResetToken(token)
		h2 := HashPasswordResetToken(token)
		assert.Equal(t, h1, h2)
	})

	t.Run("different tokens produce different hashes", func(t *testing.T) {
		h1 := HashPasswordResetToken("token-a")
		h2 := HashPasswordResetToken("token-b")
		assert.NotEqual(t, h1, h2)
	})

	t.Run("matches raw sha256 hex digest of the input", func(t *testing.T) {
		token := "another-sample-token"
		sum := sha256.Sum256([]byte(token))
		expected := hex.EncodeToString(sum[:])
		assert.Equal(t, expected, HashPasswordResetToken(token))
	})

	t.Run("handles empty string input without panicking", func(t *testing.T) {
		hash := HashPasswordResetToken("")
		assert.Len(t, hash, 64)
		sum := sha256.Sum256([]byte(""))
		assert.Equal(t, hex.EncodeToString(sum[:]), hash)
	})
}

// TestPasswordResetExpiry verifies the token expiry window matches the
// configured passwordResetTTL constant (1 hour).
func TestPasswordResetExpiry(t *testing.T) {
	before := time.Now()
	expiry := PasswordResetExpiry()
	after := time.Now()

	// expiry should be ~1 hour after "now", bounded by the calls to time.Now()
	// immediately before/after the call under test.
	assert.True(t, !expiry.Before(before.Add(passwordResetTTL)), "expiry should be at least passwordResetTTL after 'before'")
	assert.True(t, !expiry.After(after.Add(passwordResetTTL)), "expiry should be at most passwordResetTTL after 'after'")

	// Sanity: the configured TTL is exactly one hour.
	assert.Equal(t, time.Hour, passwordResetTTL)

	// Expiry should be in the future relative to now.
	assert.True(t, expiry.After(time.Now().Add(-time.Second)))
}

// TestSendPasswordResetEmail exercises the branches of SendPasswordResetEmail
// that don't require a live mailer transport: nil config, no email channel
// configured (no-op success), and a configured-but-unreachable channel
// (propagated error). The package has no mailer test seam/mock (SendEmail is
// called directly, unlike reminder_service.go's sendReminderEmailFn
// indirection), so the "happy path" of an actual delivery isn't exercised
// here without reaching out over the network.
func TestSendPasswordResetEmail(t *testing.T) {
	// Load the embedded locale files so the subject assertions distinguish a
	// localized value from the key-fallback T returns before Init.
	require.NoError(t, i18n.Init())
	t.Run("returns error when config is nil", func(t *testing.T) {
		err := SendPasswordResetEmail(context.Background(), "user@example.com", "sometoken", "en", nil)
		require.Error(t, err)
		assert.Contains(t, err.Error(), "config is required")
	})

	t.Run("no-ops successfully when no email channel is configured", func(t *testing.T) {
		cfg := &config.Config{}
		err := SendPasswordResetEmail(context.Background(), "user@example.com", "sometoken", "en", cfg)
		assert.NoError(t, err)
	})

	t.Run("defaults to English when lang is empty and no channel configured", func(t *testing.T) {
		cfg := &config.Config{}
		err := SendPasswordResetEmail(context.Background(), "user@example.com", "sometoken", "", cfg)
		assert.NoError(t, err)
	})

	t.Run("propagates error when configured channel fails to send", func(t *testing.T) {
		// Point SMTP at a local port nothing is listening on so the send
		// fails fast (connection refused) without reaching the network.
		cfg := &config.Config{
			UseSMTP:       true,
			SMTPHost:      "127.0.0.1",
			SMTPPort:      1,
			SMTPFromEmail: "noreply@example.com",
		}

		err := SendPasswordResetEmail(context.Background(), "user@example.com", "sometoken", "en", cfg)
		require.Error(t, err)
	})

	t.Run("unknown language falls back to the default-language subject", func(t *testing.T) {
		host, port, got := startRecordingSMTPServer(t)
		cfg := &config.Config{UseSMTP: true, SMTPHost: host, SMTPPort: port, SMTPFromEmail: "noreply@example.com"}
		require.NoError(t, SendPasswordResetEmail(context.Background(), "user@example.com", "sometoken", "xx-not-a-real-lang", cfg))
		assert.Equal(t, i18n.T("en", "email.passwordReset.subject"), smtpCapturedSubject(t, (<-got).Data))
	})

	t.Run("localizes the subject to the requested language", func(t *testing.T) {
		for _, lang := range []string{"en", "fr"} {
			t.Run(lang, func(t *testing.T) {
				host, port, got := startRecordingSMTPServer(t)
				cfg := &config.Config{UseSMTP: true, SMTPHost: host, SMTPPort: port, SMTPFromEmail: "noreply@example.com"}
				require.NoError(t, SendPasswordResetEmail(context.Background(), "user@example.com", "sometoken", lang, cfg))

				gotSubject := smtpCapturedSubject(t, (<-got).Data)
				assert.Equal(t, i18n.T(lang, "email.passwordReset.subject"), gotSubject)
				if lang != "en" {
					assert.NotEqual(t, i18n.T("en", "email.passwordReset.subject"), gotSubject,
						"a non-English locale must not silently fall back to English")
				}
			})
		}
	})
}

// TestSendPasswordChangedEmail mirrors TestSendPasswordResetEmail's coverage
// for the password-changed notification added by issue #411 / ASVS 2.2.3.
func TestSendPasswordChangedEmail(t *testing.T) {
	require.NoError(t, i18n.Init())
	t.Run("returns error when config is nil", func(t *testing.T) {
		err := SendPasswordChangedEmail(context.Background(), "user@example.com", "en", nil)
		require.Error(t, err)
		assert.Contains(t, err.Error(), "config is required")
	})

	t.Run("no-ops successfully when no email channel is configured", func(t *testing.T) {
		cfg := &config.Config{}
		err := SendPasswordChangedEmail(context.Background(), "user@example.com", "en", cfg)
		assert.NoError(t, err)
	})

	t.Run("defaults to English when lang is empty and no channel configured", func(t *testing.T) {
		cfg := &config.Config{}
		err := SendPasswordChangedEmail(context.Background(), "user@example.com", "", cfg)
		assert.NoError(t, err)
	})

	t.Run("propagates error when configured channel fails to send", func(t *testing.T) {
		cfg := &config.Config{
			UseSMTP:       true,
			SMTPHost:      "127.0.0.1",
			SMTPPort:      1,
			SMTPFromEmail: "noreply@example.com",
		}

		err := SendPasswordChangedEmail(context.Background(), "user@example.com", "en", cfg)
		require.Error(t, err)
	})

	t.Run("unknown language falls back to the default-language subject", func(t *testing.T) {
		host, port, got := startRecordingSMTPServer(t)
		cfg := &config.Config{UseSMTP: true, SMTPHost: host, SMTPPort: port, SMTPFromEmail: "noreply@example.com"}
		require.NoError(t, SendPasswordChangedEmail(context.Background(), "user@example.com", "xx-not-a-real-lang", cfg))
		assert.Equal(t, i18n.T("en", "email.passwordChanged.subject"), smtpCapturedSubject(t, (<-got).Data))
	})

	t.Run("localizes the subject to the requested language", func(t *testing.T) {
		for _, lang := range []string{"en", "fr"} {
			t.Run(lang, func(t *testing.T) {
				host, port, got := startRecordingSMTPServer(t)
				cfg := &config.Config{UseSMTP: true, SMTPHost: host, SMTPPort: port, SMTPFromEmail: "noreply@example.com"}
				require.NoError(t, SendPasswordChangedEmail(context.Background(), "user@example.com", lang, cfg))

				gotSubject := smtpCapturedSubject(t, (<-got).Data)
				assert.Equal(t, i18n.T(lang, "email.passwordChanged.subject"), gotSubject)
				if lang != "en" {
					assert.NotEqual(t, i18n.T("en", "email.passwordChanged.subject"), gotSubject,
						"a non-English locale must not silently fall back to English")
				}
			})
		}
	})
}

// Issue #1569: the cooldown boundary. A request made exactly at the cutoff no
// longer blocks; one made after it does.
func TestPasswordResetThrottled_Boundary(t *testing.T) {
	now := time.Date(2030, 1, 1, 12, 0, 0, 0, time.UTC)
	cutoff := PasswordResetCooldownCutoff(now)
	if !cutoff.Equal(now.Add(-2 * time.Minute)) {
		t.Fatalf("cutoff = %v, want now-2m", cutoff)
	}
	if PasswordResetThrottled(nil, now) {
		t.Fatal("no earlier request must not throttle")
	}
	at := cutoff
	if PasswordResetThrottled(&at, now) {
		t.Fatal("a request exactly at the cutoff must not throttle")
	}
	after := cutoff.Add(time.Nanosecond)
	if !PasswordResetThrottled(&after, now) {
		t.Fatal("a request after the cutoff must throttle")
	}
}
