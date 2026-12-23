package services

import (
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"fmt"
	"strings"
)

// userCodeAlphabet is the RFC 8628 §6.1 example charset: 20 consonants, no
// vowels (so codes never spell words) and nothing easily confused (0/O, 1/I).
// Eight characters give 20^8 ≈ 2.6e10 codes, against a 10-minute lifetime and
// a 5-guess lockout per account and per source IP.
const userCodeAlphabet = "BCDFGHJKLMNPQRSTVWXZ"

const userCodeLength = 8

// GenerateDeviceAuthCodes mints a fresh device code (32 random bytes,
// base64url — the client's polling secret) and a user code ("XXXX-XXXX", typed
// by a human). Both are returned in plaintext exactly once and must never be
// logged or persisted; store HashDeviceAuthCode of each.
func GenerateDeviceAuthCodes() (deviceCode, userCode string, err error) {
	raw := make([]byte, 32)
	if _, err := rand.Read(raw); err != nil {
		return "", "", err // # pragma: no cover — crypto/rand failure only fires on catastrophic OS entropy exhaustion
	}
	deviceCode = base64.RawURLEncoding.EncodeToString(raw)

	var b strings.Builder
	buf := make([]byte, 1)
	for b.Len() < userCodeLength {
		if _, err := rand.Read(buf); err != nil {
			return "", "", err // # pragma: no cover — as above
		}
		// Rejection sampling keeps the distribution uniform: 240 is the
		// largest multiple of 20 that fits in a byte.
		if buf[0] >= 240 {
			continue
		}
		b.WriteByte(userCodeAlphabet[int(buf[0])%len(userCodeAlphabet)])
	}
	code := b.String()
	return deviceCode, code[:4] + "-" + code[4:], nil
}

// NormalizeUserCode canonicalises what a person typed: upper-case, with every
// character outside the user-code alphabet (spaces, dashes) dropped, so
// "bcdf-ghjk", "BCDF GHJK" and "BCDFGHJK" all name the same code.
func NormalizeUserCode(input string) string {
	var b strings.Builder
	for _, r := range strings.ToUpper(input) {
		if strings.ContainsRune(userCodeAlphabet, r) {
			b.WriteRune(r)
		}
	}
	return b.String()
}

// HashDeviceAuthCode is the stored form of a device or (normalised) user code.
func HashDeviceAuthCode(code string) string {
	return fmt.Sprintf("%x", sha256.Sum256([]byte(code)))
}

// DeviceAuthHashesEqual compares two stored hashes in constant time. The row
// is found by an indexed lookup on the hash; this re-check keeps the final
// accept decision free of a data-dependent early exit.
func DeviceAuthHashesEqual(a, b string) bool {
	return subtle.ConstantTimeCompare([]byte(a), []byte(b)) == 1
}
