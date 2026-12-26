package services

import (
	"testing"
	"time"

	"mycorrhizal/internal/clock"
	"mycorrhizal/models"

	"github.com/golang-jwt/jwt/v4"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestOIDCNativeExchangeStore_ConsumeOnceAndPruneExpired(t *testing.T) {
	clk := clock.NewFake(time.Date(2026, 12, 20, 12, 0, 0, 0, time.UTC))
	t.Cleanup(SetClock(clk))

	store := NewOIDCNativeExchangeStore()
	store.Issue("live-jti", clk.Now().Add(time.Minute))
	store.Issue("expiring-jti", clk.Now().Add(30*time.Second))

	assert.True(t, store.Consume("live-jti"))
	assert.False(t, store.Consume("live-jti"), "a consumed jti must not be redeemable twice")
	assert.False(t, store.Consume("unknown-jti"))

	clk.Advance(time.Minute)
	assert.False(t, store.Consume("expiring-jti"), "an expired issued jti must not be redeemable")
}

// Issue #4072: minted exchange codes carry token_version and a jti that the
// in-memory issued-jti store can consume once.

func TestMintOIDCNativeExchangeCode_BindsTokenVersionAndJTI(t *testing.T) {
	cfg := nativeTestConfig()
	user := models.User{Username: "native-user"}
	user.ID = 42
	user.TokenVersion = 7

	code, err := MintOIDCNativeExchangeCode(user, "the-challenge", cfg)
	require.NoError(t, err)

	parser := jwt.NewParser(jwt.WithoutClaimsValidation())
	token, err := parser.Parse(code, func(*jwt.Token) (any, error) {
		return []byte(cfg.JWTSecretKey), nil
	})
	require.NoError(t, err)
	claims, ok := token.Claims.(jwt.MapClaims)
	require.True(t, ok)

	assert.EqualValues(t, 7, claims["token_version"])
	jti, _ := claims["jti"].(string)
	assert.NotEmpty(t, jti, "the code must carry a jti claim for single-use tracking")
	assert.Equal(t, user.Username, claims["username"])
}

func TestParseOIDCNativeExchangeCode_RejectsMissingTokenVersionOrJTI(t *testing.T) {
	cfg := nativeTestConfig()
	now := Now()
	base := func() jwt.MapClaims {
		return jwt.MapClaims{
			"purpose":        OIDCNativeExchangePurpose,
			"user_id":        float64(1),
			"username":       "native-user",
			"code_challenge": "challenge",
			"jti":            "some-jti",
			"token_version":  float64(0),
			"iat":            now.Unix(),
			"exp":            now.Add(time.Minute).Unix(),
		}
	}

	for name, drop := range map[string]string{
		"missing token_version": "token_version",
		"missing jti":           "jti",
	} {
		t.Run(name, func(t *testing.T) {
			claims := base()
			delete(claims, drop)
			raw, err := jwt.NewWithClaims(jwt.SigningMethodHS256, claims).SignedString([]byte(cfg.JWTSecretKey))
			require.NoError(t, err)
			_, _, ok := ParseOIDCNativeExchangeCode(raw, cfg)
			assert.False(t, ok)
		})
	}

	t.Run("negative token_version", func(t *testing.T) {
		claims := base()
		claims["token_version"] = float64(-1)
		raw, err := jwt.NewWithClaims(jwt.SigningMethodHS256, claims).SignedString([]byte(cfg.JWTSecretKey))
		require.NoError(t, err)
		_, _, ok := ParseOIDCNativeExchangeCode(raw, cfg)
		assert.False(t, ok)
	})

	t.Run("non-numeric token_version", func(t *testing.T) {
		claims := base()
		claims["token_version"] = "zero"
		raw, err := jwt.NewWithClaims(jwt.SigningMethodHS256, claims).SignedString([]byte(cfg.JWTSecretKey))
		require.NoError(t, err)
		_, _, ok := ParseOIDCNativeExchangeCode(raw, cfg)
		assert.False(t, ok)
	})
}
