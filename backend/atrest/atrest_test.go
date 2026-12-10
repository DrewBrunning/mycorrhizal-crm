package atrest

import (
	"bytes"
	"encoding/base64"
	"os"
	"path/filepath"
	"strings"
	"testing"

	"mycorrhizal/internal/dbtest"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// testKEK returns a deterministic 32-byte master key for tests.
func testKEK(t *testing.T) []byte {
	t.Helper()
	kek := make([]byte, keySize)
	for i := range kek {
		kek[i] = byte(i)
	}
	return kek
}

// arm arms the engine with the test KEK as both master key and DEK (the pure
// crypto tests don't touch the data_encryption_keys table, so the DEK is just
// the KEK bytes). disarm undoes it.
func arm(t *testing.T) {
	t.Helper()
	armForTest(testKEK(t), testKEK(t))
	t.Cleanup(ResetForTest)
}

// armWith arms with an explicit master key (for wrong-key tests).
func armWith(t *testing.T, kek []byte) {
	t.Helper()
	armForTest(kek, kek)
}

func TestEncryptDecrypt_RoundTrip(t *testing.T) {
	arm(t)

	plain := "sensitive note body with PII"
	ct, err := Encrypt(plain)
	require.NoError(t, err)
	require.NotEqual(t, plain, ct)
	require.True(t, len(ct) > len(plain))

	got, err := Decrypt(ct)
	require.NoError(t, err)
	require.Equal(t, plain, got)
}

func TestEncryptDecrypt_EmptyString(t *testing.T) {
	arm(t)

	ct, err := Encrypt("")
	require.NoError(t, err)
	require.Equal(t, "", ct)

	got, err := Decrypt("")
	require.NoError(t, err)
	require.Equal(t, "", got)
}

func TestEncrypt_NullPayloadIsNotEncrypted(t *testing.T) {
	arm(t)

	// GORM's JSON serializer stores NULL/zero structs as NULL or the string
	// "null" — neither must be encrypted, or the "null" round-trip breaks.
	ct, err := Encrypt("null")
	require.NoError(t, err)
	require.NotEqual(t, "null", ct)

	got, err := Decrypt(ct)
	require.NoError(t, err)
	require.Equal(t, "null", got)
}

func TestDecrypt_LegacyPlaintextPassesThrough(t *testing.T) {
	arm(t)

	// A value without the prefix is a pre-backfill row — pass it through.
	got, err := Decrypt("plaintext from before encryption")
	require.NoError(t, err)
	require.Equal(t, "plaintext from before encryption", got)
}

func TestEncryptDecrypt_UninitializedIsTransparent(t *testing.T) {
	ResetForTest()

	got, err := Encrypt("anything")
	require.NoError(t, err)
	require.Equal(t, "anything", got)

	got, err = Decrypt("anything")
	require.NoError(t, err)
	require.Equal(t, "anything", got)
}

func TestDecrypt_WrongKeyFailsClosed(t *testing.T) {
	arm(t)
	ct, err := Encrypt("top secret")
	require.NoError(t, err)

	// A different key must fail, never return garbage.
	other := make([]byte, keySize)
	other[0] = 0xFF
	armWith(t, other)

	_, err = Decrypt(ct)
	require.ErrorIs(t, err, ErrAuthFailed, "decryption with a wrong key must fail closed")
	require.NotErrorIs(t, err, ErrMalformed, "a wrong key is an authentication failure, not a malformed value")
}

func TestDecrypt_CorruptedCiphertextFailsClosed(t *testing.T) {
	arm(t)
	ct, err := Encrypt("top secret")
	require.NoError(t, err)

	// Flip a byte in the middle of the base64 payload. (Flipping the LAST
	// character is nondeterministic: base64's final-character low bits are
	// ignored, so some flips decode to the same bytes.)
	buf := []byte(ct)
	mid := len(buf) / 2
	if buf[mid] == 'A' {
		buf[mid] = 'B'
	} else {
		buf[mid] = 'A'
	}
	_, err = Decrypt(string(buf))
	require.ErrorIs(t, err, ErrAuthFailed, "tampered ciphertext must fail authentication")
}

func TestDecrypt_MalformedValueFailsClosed(t *testing.T) {
	arm(t)

	for _, bad := range []string{"encv1:main:%%%notbase64", "encv1:other:AAAA", "encv1:main:", "encv1:"} {
		_, err := Decrypt(bad)
		require.ErrorIs(t, err, ErrMalformed, "malformed value %q must fail closed", bad)
		require.NotErrorIs(t, err, ErrAuthFailed)
	}
}

// TestDecrypt_WrongKeyIDFailsClosed proves the key-id half of the prefix
// check: a structurally valid ciphertext (one that would decrypt) labelled
// with an unknown key id must be rejected as malformed, not silently opened.
func TestDecrypt_WrongKeyIDFailsClosed(t *testing.T) {
	arm(t)
	ct, err := Encrypt("top secret")
	require.NoError(t, err)

	prefix := ciphertextPrefix + keyID + ":"
	require.True(t, strings.HasPrefix(ct, prefix), "sanity: Encrypt uses the current key id")
	wrongKeyID := ciphertextPrefix + "other:" + strings.TrimPrefix(ct, prefix)

	_, err = Decrypt(wrongKeyID)
	require.ErrorIs(t, err, ErrMalformed, "an unknown key id must fail closed even when the ciphertext is otherwise valid")
	require.NotErrorIs(t, err, ErrAuthFailed)
}

func TestDecrypt_EncryptedValueWhenUninitializedFailsClosed(t *testing.T) {
	arm(t)
	ct, err := Encrypt("secret")
	require.NoError(t, err)

	// Shut down the layer: a read of an encrypted value must fail closed
	// rather than return ciphertext as if it were plaintext.
	ResetForTest()
	_, err = Decrypt(ct)
	require.ErrorIs(t, err, ErrNotInitialized)
}

func TestVerifyBackupDecryptable_NoKeyConfiguredPasses(t *testing.T) {
	db := dbtest.New(t)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			sqlDB.Close()
		}
	})

	require.NoError(t, VerifyBackupDecryptable(db, nil), "no master key configured → nothing to verify")
}

func TestVerifyBackupDecryptable_MissingDEKRowPasses(t *testing.T) {
	db := dbtest.New(t)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			sqlDB.Close()
		}
	})

	// A legacy/pre-encryption database has the table (migration 000033) but no
	// wrapped DEK row — a real boot with a key would create one on first
	// Initialize, so there is nothing here that could fail to unwrap.
	require.NoError(t, VerifyBackupDecryptable(db, testKEK(t)))
}

func TestVerifyBackupDecryptable_CorrectKeyPasses(t *testing.T) {
	db := dbtest.New(t)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			sqlDB.Close()
		}
	})

	kek := testKEK(t)
	require.NoError(t, Initialize(db, kek))

	require.NoError(t, VerifyBackupDecryptable(db, kek))
}

func TestVerifyBackupDecryptable_WrongKeyFailsClosed(t *testing.T) {
	db := dbtest.New(t)
	t.Cleanup(func() {
		if sqlDB, err := db.DB(); err == nil {
			sqlDB.Close()
		}
	})

	kek := testKEK(t)
	require.NoError(t, Initialize(db, kek))

	wrong := make([]byte, keySize)
	wrong[0] = 0xFF
	err := VerifyBackupDecryptable(db, wrong)
	require.ErrorIs(t, err, ErrAuthFailed, "a backup keyed under a different master key must fail restore verification")
	assert.Contains(t, err.Error(), "does not unwrap under the current master key")
}

func TestVerifyBackupDecryptable_NilDBWithKeyErrors(t *testing.T) {
	require.ErrorIs(t, VerifyBackupDecryptable(nil, testKEK(t)), ErrDBRequired)
}

func TestEncrypt_NonceUniqueness(t *testing.T) {
	arm(t)

	a, err := Encrypt("same plaintext")
	require.NoError(t, err)
	b, err := Encrypt("same plaintext")
	require.NoError(t, err)
	require.NotEqual(t, a, b, "two encryptions of the same plaintext must differ (fresh nonce)")
}

func TestEncryptionKey_FromEnvVar(t *testing.T) {
	key := base64.StdEncoding.EncodeToString(testKEK(t))
	t.Setenv("DATA_ENCRYPTION_KEY", key)
	t.Setenv("DATA_ENCRYPTION_KEY_FILE", "")
	t.Setenv("JWT_SECRET_KEY", "")

	kek, err := EncryptionKey()
	require.NoError(t, err)
	require.Equal(t, testKEK(t), kek)
}

func TestEncryptionKey_FromFile(t *testing.T) {
	t.Setenv("DATA_ENCRYPTION_KEY", "")
	t.Setenv("JWT_SECRET_KEY", "")

	dir := t.TempDir()
	path := filepath.Join(dir, "key")
	key := base64.StdEncoding.EncodeToString(testKEK(t))
	require.NoError(t, os.WriteFile(path, []byte(key), 0o600))
	t.Setenv("DATA_ENCRYPTION_KEY_FILE", path)

	kek, err := EncryptionKey()
	require.NoError(t, err)
	require.Equal(t, testKEK(t), kek)
}

func TestEncryptionKey_FromJWTFallback(t *testing.T) {
	t.Setenv("DATA_ENCRYPTION_KEY", "")
	t.Setenv("DATA_ENCRYPTION_KEY_FILE", "")
	t.Setenv("JWT_SECRET_KEY", "a-jwt-secret-that-is-long-enough-12345")

	kek, err := EncryptionKey()
	require.NoError(t, err)
	require.NotNil(t, kek)
	require.Len(t, kek, keySize)
}

func TestEncryptionKey_NoneConfigured(t *testing.T) {
	t.Setenv("DATA_ENCRYPTION_KEY", "")
	t.Setenv("DATA_ENCRYPTION_KEY_FILE", "")
	t.Setenv("JWT_SECRET_KEY", "")

	kek, err := EncryptionKey()
	require.NoError(t, err)
	require.Nil(t, kek)
}

func TestEncryptionKey_InvalidBase64Rejected(t *testing.T) {
	t.Setenv("DATA_ENCRYPTION_KEY", "not-valid-base64!!!")
	_, err := EncryptionKey()
	require.ErrorIs(t, err, ErrInvalidKey)
}

func TestEncryptionKey_FileDoesNotExist(t *testing.T) {
	t.Setenv("DATA_ENCRYPTION_KEY", "")
	t.Setenv("JWT_SECRET_KEY", "")
	t.Setenv("DATA_ENCRYPTION_KEY_FILE", filepath.Join(t.TempDir(), "does-not-exist"))

	_, err := EncryptionKey()
	require.ErrorIs(t, err, os.ErrNotExist)
	require.Contains(t, err.Error(), "DATA_ENCRYPTION_KEY_FILE")
}

func TestEncryptionKey_FileInvalidContent(t *testing.T) {
	t.Setenv("DATA_ENCRYPTION_KEY", "")
	t.Setenv("JWT_SECRET_KEY", "")

	dir := t.TempDir()
	path := filepath.Join(dir, "key")
	require.NoError(t, os.WriteFile(path, []byte("not-a-valid-key"), 0o600))
	t.Setenv("DATA_ENCRYPTION_KEY_FILE", path)

	_, err := EncryptionKey()
	require.ErrorIs(t, err, ErrInvalidKey)
	require.Contains(t, err.Error(), "DATA_ENCRYPTION_KEY_FILE")
}

// TestResolveMasterKey_Precedence pins the env → file → JWT resolution order
// directly on ResolveMasterKey's explicit inputs (no environment involved),
// so the precedence is proven independently of EncryptionKey's env-reading
// wrapper (issue #938: EncryptionKey and in-process callers like main.go and
// restore_drill_service.go must share exactly this resolution logic).
func TestResolveMasterKey_Precedence(t *testing.T) {
	dataKey := base64.StdEncoding.EncodeToString(testKEK(t))

	dir := t.TempDir()
	filePath := filepath.Join(dir, "key")
	fileKey := bytes.Repeat([]byte{0x7a}, keySize)
	require.NoError(t, os.WriteFile(filePath, []byte(base64.StdEncoding.EncodeToString(fileKey)), 0o600))

	t.Run("DataKey wins over file and JWT", func(t *testing.T) {
		kek, err := ResolveMasterKey(dataKey, filePath, "a-jwt-secret-that-is-long-enough-12345")
		require.NoError(t, err)
		require.Equal(t, testKEK(t), kek)
	})

	t.Run("file wins over JWT when DataKey is empty", func(t *testing.T) {
		kek, err := ResolveMasterKey("", filePath, "a-jwt-secret-that-is-long-enough-12345")
		require.NoError(t, err)
		require.Equal(t, fileKey, kek)
	})

	t.Run("JWT fallback when DataKey and file are empty", func(t *testing.T) {
		kek, err := ResolveMasterKey("", "", "a-jwt-secret-that-is-long-enough-12345")
		require.NoError(t, err)
		require.NotNil(t, kek)
		require.Len(t, kek, keySize)
	})

	t.Run("nil, nil when nothing is configured", func(t *testing.T) {
		kek, err := ResolveMasterKey("", "", "")
		require.NoError(t, err)
		require.Nil(t, kek)
	})

	t.Run("invalid DataKey errors even with a valid file and JWT fallback available", func(t *testing.T) {
		_, err := ResolveMasterKey("not-valid-base64!!!", filePath, "a-jwt-secret-that-is-long-enough-12345")
		require.ErrorIs(t, err, ErrInvalidKey)
	})

	t.Run("nonexistent file errors even with a JWT fallback available", func(t *testing.T) {
		_, err := ResolveMasterKey("", filepath.Join(dir, "does-not-exist"), "a-jwt-secret-that-is-long-enough-12345")
		require.ErrorIs(t, err, os.ErrNotExist)
	})
}

// TestEncryptionKey_MatchesResolveMasterKey pins that the env-reading
// EncryptionKey wrapper is nothing more than ResolveMasterKey applied to the
// three environment variables — the single owner of the resolution order
// (issue #938).
func TestEncryptionKey_MatchesResolveMasterKey(t *testing.T) {
	key := base64.StdEncoding.EncodeToString(testKEK(t))
	t.Setenv("DATA_ENCRYPTION_KEY", key)
	t.Setenv("DATA_ENCRYPTION_KEY_FILE", "")
	t.Setenv("JWT_SECRET_KEY", "")

	fromEnv, err := EncryptionKey()
	require.NoError(t, err)
	fromParams, err := ResolveMasterKey(key, "", "")
	require.NoError(t, err)
	require.Equal(t, fromParams, fromEnv)
}

func TestInitialize_NilDBWithKeyErrors(t *testing.T) {
	t.Cleanup(ResetForTest)
	err := Initialize(nil, testKEK(t))
	require.ErrorIs(t, err, ErrDBRequired, "a configured key requires a db handle to load/seed the wrapped DEK")
}

func TestDecodeMasterKey(t *testing.T) {
	kek, err := DecodeMasterKey(base64.StdEncoding.EncodeToString(testKEK(t)))
	require.NoError(t, err)
	require.Equal(t, testKEK(t), kek)

	_, err = DecodeMasterKey("tooshort")
	require.ErrorIs(t, err, ErrInvalidKey, "must reject a non-base64 / non-32-byte key")
}
