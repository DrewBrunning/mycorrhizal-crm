package atrest

import (
	"context"
	"reflect"
	"testing"

	"github.com/stretchr/testify/require"
	"gorm.io/gorm/schema"
)

// TestEncryptedJSONSerializer_NotNullColumnNilValueSerializesEmpty pins the
// NOT NULL arm of the encryptedjson serializer's NULL handling: a nil value
// bound for a NOT NULL column must serialize to "" (the column cannot store
// SQL NULL), while the same nil on a nullable column still becomes NULL so the
// built-in json serializer's storage shape is preserved. Mutation testing
// showed this branch was never covered.
func TestEncryptedJSONSerializer_NotNullColumnNilValueSerializesEmpty(t *testing.T) {
	s := encryptedJSONSerializer{}

	notNull := &schema.Field{TagSettings: map[string]string{"NOT NULL": "NOT NULL"}}
	got, err := s.Value(context.Background(), notNull, reflect.Value{}, nil)
	require.NoError(t, err)
	require.Equal(t, "", got, "a nil value on a NOT NULL encrypted JSON column must serialize to the empty string")

	nullable := &schema.Field{TagSettings: map[string]string{}}
	got, err = s.Value(context.Background(), nullable, reflect.Value{}, nil)
	require.NoError(t, err)
	require.Nil(t, got, "a nil value on a nullable encrypted JSON column still stores as NULL")
}
