package atrest

import (
	"context"
	"encoding/json"
	"reflect"
	"strings"
	"sync"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm/schema"
)

// Issue #3728: encryptedjsonpassthrough is the mixed-column serializer used by
// field_values.value: it decrypts prefixed ciphertext and tolerates unprefixed
// plaintext JSON; on write it stores exactly what the FieldValue.BeforeSave hook
// decided (the hook seals secret values and leaves normal/private plaintext).

func TestEncryptedJSONPassthroughSerializer(t *testing.T) {
	serializer, ok := schema.GetSerializer("encryptedjsonpassthrough")
	require.True(t, ok, "the encryptedjsonpassthrough serializer must be registered")

	type sample struct {
		Value json.RawMessage `gorm:"type:text;serializer:encryptedjsonpassthrough"`
	}
	parsed, err := schema.Parse(&sample{}, &sync.Map{}, schema.NamingStrategy{})
	require.NoError(t, err)
	field := parsed.LookUpField("Value")
	require.NotNil(t, field)

	ctx := context.Background()
	newDst := func() reflect.Value { return reflect.New(reflect.TypeOf(sample{})).Elem() }

	// Plaintext JSON passes through unchanged on write.
	out, err := serializer.Value(ctx, field, newDst(), json.RawMessage(`"plain"`))
	require.NoError(t, err)
	assert.Equal(t, `"plain"`, out, "plaintext JSON must be stored as-is, not encrypted by the serializer")

	// Prefixed ciphertext the hook sealed passes through on write without
	// JSON-quoting/re-marshalling invalid-JSON ciphertext.
	arm(t)
	ct, err := Encrypt(`"secret"`)
	require.NoError(t, err)
	require.True(t, strings.HasPrefix(ct, "encv1:"))
	out, err = serializer.Value(ctx, field, newDst(), json.RawMessage(ct))
	require.NoError(t, err)
	assert.Equal(t, ct, out, "already-sealed ciphertext must be written verbatim")

	// Scan decodes plaintext JSON.
	plainDst := newDst()
	require.NoError(t, serializer.Scan(ctx, field, plainDst, `"plain"`))
	assert.JSONEq(t, `"plain"`, string(plainDst.FieldByName("Value").Bytes()))

	// Scan decrypts ciphertext then decodes JSON.
	secretDst := newDst()
	require.NoError(t, serializer.Scan(ctx, field, secretDst, ct))
	assert.JSONEq(t, `"secret"`, string(secretDst.FieldByName("Value").Bytes()))

	// Scan of corrupted ciphertext fails closed.
	badDst := newDst()
	err = serializer.Scan(ctx, field, badDst, "encv1:main:not-base64!!")
	require.Error(t, err)
	assert.ErrorIs(t, err, ErrMalformed)

	// Value propagates an un-marshalable field value.
	_, err = serializer.Value(ctx, field, newDst(), make(chan int))
	require.Error(t, err, "json.Marshal failure must propagate, not store a partial value")

	// NULL handling mirrors the built-in json serializer: NOT NULL stores "",
	// nullable stores NULL.
	notNull := &schema.Field{TagSettings: map[string]string{"NOT NULL": "NOT NULL"}}
	out, err = serializer.Value(ctx, notNull, reflect.Value{}, nil)
	require.NoError(t, err)
	assert.Equal(t, "", out)
	nullable := &schema.Field{TagSettings: map[string]string{}}
	out, err = serializer.Value(ctx, nullable, reflect.Value{}, nil)
	require.NoError(t, err)
	assert.Nil(t, out)

	// prefixedValue recognizes all supported input shapes and rejects plaintext.
	if raw, ok := prefixedValue(json.RawMessage(ct)); !ok || raw != ct {
		t.Fatalf("prefixedValue(JSON RawMessage) = %q, %v", raw, ok)
	}
	if raw, ok := prefixedValue([]byte(ct)); !ok || raw != ct {
		t.Fatalf("prefixedValue([]byte) = %q, %v", raw, ok)
	}
	if raw, ok := prefixedValue(ct); !ok || raw != ct {
		t.Fatalf("prefixedValue(string) = %q, %v", raw, ok)
	}
	if _, ok := prefixedValue(json.RawMessage(`"plain"`)); ok {
		t.Fatal("prefixedValue must reject plaintext JSON")
	}
}
