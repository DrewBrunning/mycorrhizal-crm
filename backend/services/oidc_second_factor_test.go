package services

import (
	"encoding/json"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/models"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// GHSA-vc54-fx27-hrjw: an OIDC sign-in counts as two factors only when the
// provider says so in `amr` (RFC 8176) — "mfa"/"mca", or methods from two
// distinct factor classes (knowledge, possession, inherence). Anything else
// is one factor, and an account with a local second factor must step up.
func TestOIDCAMRIsMultiFactor(t *testing.T) {
	tests := []struct {
		amr  []string
		want bool
	}{
		{nil, false},
		{[]string{}, false},
		{[]string{"pwd"}, false},
		{[]string{"otp"}, false},
		{[]string{"hwk"}, false},
		{[]string{"pwd", "pwd"}, false},
		{[]string{"pwd", "kba"}, false},  // two knowledge factors are one class
		{[]string{"hwk", "swk"}, false},  // two possession factors are one class
		{[]string{"user", "pwd"}, false}, // user presence is not a factor
		{[]string{"rba", "pwd"}, false},  // risk-based is not a factor
		{[]string{"mfa"}, true},          // the provider asserts MFA itself
		{[]string{"pwd", "mfa"}, true},   // Entra ID
		{[]string{"MFA"}, true},          // case-insensitive
		{[]string{"mca"}, true},          // multiple-channel authentication
		{[]string{"pwd", "otp"}, true},   // password + authenticator app
		{[]string{"pwd", "sms"}, true},   // password + phone
		{[]string{"hwk", "fpt"}, true},   // device + fingerprint (passkey with UV)
		{[]string{"swk", "face"}, true},  // device + face
		{[]string{"hwk", "pin"}, true},   // security key + PIN
		{[]string{"face", "pwd", "user"}, true},
	}
	for _, tt := range tests {
		assert.Equal(t, tt.want, OIDCAMRIsMultiFactor(tt.amr), "amr=%v", tt.amr)
	}
}

// amr decodes from the ID token (a string array per OIDC Core 2; a lone
// string is tolerated), and its absence is simply "no assertion".
func TestIDTokenClaimsDecodeAMR(t *testing.T) {
	for raw, want := range map[string][]string{
		`{"amr": ["pwd","otp"]}`: {"pwd", "otp"},
		`{"amr": "mfa"}`:         {"mfa"},
		`{}`:                     nil,
		`{"amr": null}`:          nil,
	} {
		var c idTokenClaims
		require.NoError(t, json.Unmarshal([]byte(raw), &c), raw)
		assert.Equal(t, want, []string(c.AMR), raw)
	}
}

// Email-linking is a mailbox-control path: verified email alone must never
// attach a new provider identity to an account that has a local second
// factor, whatever amr the provider sends (the operator's IdP may let anyone
// self-register and enrol their own MFA).
func TestFindOrProvisionUser_EmailLinkOntoSecondFactorAccountIsRefused(t *testing.T) {
	for _, tc := range []struct {
		name          string
		totp, passkey bool
	}{{"totp", true, false}, {"passkey", false, true}, {"both", true, true}} {
		t.Run(tc.name, func(t *testing.T) {
			db := realUserDB(t)
			u := models.User{Username: "victim2fa", Password: "irrelevant-hash", Email: "victim2fa@example.com", TOTPEnabled: tc.totp}
			require.NoError(t, db.Create(&u).Error)
			if tc.passkey {
				require.NoError(t, db.Create(&models.WebAuthnCredential{
					ID: "cred-1", UserID: u.ID, CredentialID: []byte{1}, PublicKey: []byte{2}, Name: "key",
				}).Error)
			}
			cfg := &config.Config{OIDC: config.OIDCConfig{AllowAutoProvision: true}}
			user, err := FindOrProvisionUser(db, &OIDCClaims{
				Subject: "attacker-subject", Provider: "https://idp.example.com",
				Email: "victim2fa@example.com", EmailVerified: true, AMR: []string{"mfa"},
			}, cfg)
			require.ErrorIs(t, err, ErrOIDCLinkRequiresSignIn)
			assert.Nil(t, user)
			var reloaded models.User
			require.NoError(t, db.First(&reloaded, u.ID).Error)
			assert.Nil(t, reloaded.OIDCSubject, "the account must stay unlinked")
		})
	}
}

// An account already linked to one subject at this provider is never silently
// moved to a different subject that happens to carry the same email.
func TestFindOrProvisionUser_DoesNotRelinkToADifferentSubject(t *testing.T) {
	db := realUserDB(t)
	sub, prov := "original-subject", "https://idp.example.com"
	u := models.User{Username: "linked", Password: "x", Email: "linked@example.com", OIDCSubject: &sub, OIDCProvider: &prov}
	require.NoError(t, db.Create(&u).Error)

	user, err := FindOrProvisionUser(db, &OIDCClaims{
		Subject: "other-subject", Provider: prov, Email: "linked@example.com", EmailVerified: true,
	}, &config.Config{})
	require.ErrorIs(t, err, ErrOIDCLinkRequiresSignIn)
	assert.Nil(t, user)
	var reloaded models.User
	require.NoError(t, db.First(&reloaded, u.ID).Error)
	require.NotNil(t, reloaded.OIDCSubject)
	assert.Equal(t, "original-subject", *reloaded.OIDCSubject)
}

// Unchanged: a plain account (no local second factor, not yet linked) still
// links by verified email.
func TestFindOrProvisionUser_EmailLinkOntoPlainAccountStillWorks(t *testing.T) {
	db := realUserDB(t)
	u := models.User{Username: "plain", Password: "x", Email: "plain@example.com"}
	require.NoError(t, db.Create(&u).Error)
	user, err := FindOrProvisionUser(db, &OIDCClaims{
		Subject: "s", Provider: "https://idp.example.com", Email: "plain@example.com", EmailVerified: true,
	}, &config.Config{})
	require.NoError(t, err)
	assert.Equal(t, u.ID, user.ID)
}

func TestIDTokenClaimsRejectMalformedAMR(t *testing.T) {
	for _, raw := range []string{`{"amr": 42}`, `{"amr": [1, 2]}`} {
		var c idTokenClaims
		assert.Error(t, json.Unmarshal([]byte(raw), &c), raw)
	}
}

// The email-link refusal fails closed: if the account's second factors cannot
// be read, no provider identity is attached.
func TestFindOrProvisionUser_EmailLinkFailsClosedWhenSecondFactorsAreUnreadable(t *testing.T) {
	db := realUserDB(t)
	u := models.User{Username: "plain2", Password: "x", Email: "plain2@example.com"}
	require.NoError(t, db.Create(&u).Error)
	require.NoError(t, db.Exec("DROP TABLE webauthn_credentials").Error)
	_, err := FindOrProvisionUser(db, &OIDCClaims{
		Subject: "s", Provider: "https://idp.example.com", Email: "plain2@example.com", EmailVerified: true,
	}, &config.Config{})
	require.Error(t, err)
	var stored models.User
	require.NoError(t, db.First(&stored, u.ID).Error)
	assert.Nil(t, stored.OIDCSubject, "no identity is linked")
}
