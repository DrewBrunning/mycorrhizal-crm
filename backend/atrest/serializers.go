package atrest

import (
	"context"
	"encoding/json"
	"reflect"
	"strings"

	"gorm.io/gorm/schema"
)

// GORM serializer integration. Three serializers are registered:
//
//   - "encrypted": for plain string columns (HowWeMet, life_events.description,
//     reminders.message, gifts.notes, audit before_snapshot, sync-conflict
//     values, ...). Value encrypts, Scan decrypts.
//   - "encryptedjson": for struct/JSON columns (contacts.card/crm/passthrough,
//     the neutral model). Value json-marshals then encrypts; Scan decrypts
//     then json-unmarshals, matching the built-in "json" serializer's NULL and
//     "null" handling exactly so the schema change is transparent to every
//     existing caller.
//   - "encryptedjsonpassthrough": for a mixed column that holds BOTH plaintext
//     JSON and prefixed ciphertext rows (field_values.value: only secret
//     definitions are sealed by FieldValue.BeforeSave). Scan decrypts prefixed
//     ciphertext and otherwise decodes plaintext JSON exactly as "json" does;
//     Value writes whatever the hook decided (prefixed ciphertext verbatim,
//     plaintext JSON marshalled), never encrypting on its own.
//
// All run on every GORM read and write path, including db.Raw().Scan() into
// model-shaped structs (the search service does this) — GORM resolves the
// serializer by name at schema-parse time and applies it in field.Set. When
// the layer is not armed (tests, pre-key deployments), Encrypt/Decrypt pass
// values through unchanged, so existing behavior is byte-identical.

func init() {
	schema.RegisterSerializer("encrypted", encryptedSerializer{})
	schema.RegisterSerializer("encryptedjson", encryptedJSONSerializer{})
	schema.RegisterSerializer("encryptedjsonpassthrough", encryptedJSONPassthroughSerializer{})
}

// encryptedSerializer encrypts a plain string column at rest.
type encryptedSerializer struct{}

func (encryptedSerializer) Scan(ctx context.Context, field *schema.Field, dst reflect.Value, dbValue interface{}) error {
	plain, err := Decrypt(dbString(dbValue))
	if err != nil {
		return err
	}
	return field.Set(ctx, dst, plain)
}

func (encryptedSerializer) Value(ctx context.Context, field *schema.Field, dst reflect.Value, fieldValue interface{}) (interface{}, error) {
	s, _ := fieldValue.(string)
	return Encrypt(s)
}

// encryptedJSONSerializer is the encrypted analogue of GORM's built-in json
// serializer: it JSON-encodes the struct on write, encrypts the bytes, and on
// read decrypts then decodes back into the struct. It reproduces the built-in
// serializer's NULL/"null" behavior so a struct field keeps its previous
// storage shape (NULL for a zero value) once encrypted.
type encryptedJSONSerializer struct{}

func (encryptedJSONSerializer) Scan(ctx context.Context, field *schema.Field, dst reflect.Value, dbValue interface{}) (err error) {
	fieldValue := reflect.New(field.FieldType)

	if dbValue != nil {
		var bytes []byte
		switch v := dbValue.(type) {
		case []byte:
			bytes = v
		case string:
			bytes = []byte(v)
		default:
			bytes, err = json.Marshal(v)
			if err != nil {
				return err
			}
		}

		if len(bytes) > 0 {
			plain, derr := Decrypt(string(bytes))
			if derr != nil {
				return derr
			}
			if plain == "" {
				// Encrypted empty string stores as "" — treat as zero value.
				field.ReflectValueOf(ctx, dst).Set(fieldValue.Elem())
				return nil
			}
			if err = json.Unmarshal([]byte(plain), fieldValue.Interface()); err != nil {
				return err
			}
		}
	}

	field.ReflectValueOf(ctx, dst).Set(fieldValue.Elem())
	return
}

func (encryptedJSONSerializer) Value(ctx context.Context, field *schema.Field, dst reflect.Value, fieldValue interface{}) (interface{}, error) {
	result, err := json.Marshal(fieldValue)
	if err != nil {
		return nil, err
	}
	if string(result) == "null" {
		if field.TagSettings["NOT NULL"] != "" {
			return "", nil
		}
		return nil, nil
	}
	return Encrypt(string(result))
}

// encryptedJSONPassthroughSerializer is the mixed plaintext/ciphertext serial
// form of the json serializer, used by field_values.value (issue #3728). The
// FieldValue.BeforeSave hook decides whether a value is secret and stores
// either plaintext JSON or ciphertext in the field; this serializer never
// chooses, and its Scan transparently decrypts a prefixed value (Decrypt passes
// unprefixed JSON through unchanged).
type encryptedJSONPassthroughSerializer struct{}

func (encryptedJSONPassthroughSerializer) Scan(ctx context.Context, field *schema.Field, dst reflect.Value, dbValue interface{}) error {
	// Decrypt already passes unprefixed plaintext JSON through unchanged, so
	// the existing encrypted-json Scan has exactly the required read semantics.
	return encryptedJSONSerializer{}.Scan(ctx, field, dst, dbValue)
}

func (encryptedJSONPassthroughSerializer) Value(ctx context.Context, field *schema.Field, dst reflect.Value, fieldValue interface{}) (interface{}, error) {
	// The hook has already sealed secret values into prefixed ciphertext stored
	// in the RawMessage; ciphertext is not valid JSON, so return it verbatim
	// instead of handing it to json.Marshal.
	if raw, ok := prefixedValue(fieldValue); ok {
		return raw, nil
	}
	result, err := json.Marshal(fieldValue)
	if err != nil {
		return nil, err
	}
	if string(result) == "null" {
		if field.TagSettings["NOT NULL"] != "" {
			return "", nil
		}
		return nil, nil
	}
	return string(result), nil
}

// prefixedValue returns a string form of fieldValue when it already carries
// the at-rest ciphertext prefix.
func prefixedValue(fieldValue interface{}) (string, bool) {
	switch v := fieldValue.(type) {
	case json.RawMessage:
		if strings.HasPrefix(string(v), ciphertextPrefix) {
			return string(v), true
		}
	case []byte:
		if strings.HasPrefix(string(v), ciphertextPrefix) {
			return string(v), true
		}
	case string:
		if strings.HasPrefix(v, ciphertextPrefix) {
			return v, true
		}
	}
	return "", false
}

// dbString normalizes the value the driver hands back to a string. GORM
// passes the raw DB value; the sqlite driver returns string for TEXT columns,
// but []byte and nil are defensively handled too.
func dbString(v interface{}) string {
	switch t := v.(type) {
	case nil:
		return ""
	case string:
		return t
	case []byte:
		return string(t)
	default:
		return ""
	}
}
