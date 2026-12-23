package atrest

import (
	"crypto/aes"
	"crypto/cipher"
	"encoding/base64"
	"testing"

	"github.com/stretchr/testify/require"
)

// TestDecrypt_NonceSizedPayloadFailsAuthNotMalformed pins the exact boundary
// in open(): data shorter than the GCM nonce is structurally malformed, but a
// payload of exactly NonceSize() bytes is well-formed and must reach the AEAD
// (which rejects it for its missing tag) rather than being misclassified or
// panicking on the empty ciphertext slice. Mutation testing showed the
// `< NonceSize()` boundary was never exercised at equality.
func TestDecrypt_NonceSizedPayloadFailsAuthNotMalformed(t *testing.T) {
	arm(t)

	block, err := aes.NewCipher(testKEK(t))
	require.NoError(t, err)
	gcm, err := cipher.NewGCM(block)
	require.NoError(t, err)

	nonceOnly := make([]byte, gcm.NonceSize())
	stored := ciphertextPrefix + keyID + ":" + base64.RawURLEncoding.EncodeToString(nonceOnly)

	_, err = Decrypt(stored)
	require.ErrorIs(t, err, ErrAuthFailed, "a nonce-only payload is authenticated-and-rejected, not malformed")
	require.NotErrorIs(t, err, ErrMalformed, "exactly NonceSize() bytes must not be treated as too short")

	// One byte shorter is the structural error the boundary guards.
	short := make([]byte, gcm.NonceSize()-1)
	shortStored := ciphertextPrefix + keyID + ":" + base64.RawURLEncoding.EncodeToString(short)
	_, err = Decrypt(shortStored)
	require.ErrorIs(t, err, ErrMalformed)
}
