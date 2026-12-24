package models

import (
	"reflect"
	"strings"
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// users.self_contact_initialized (issue #3987) is CRM-only bookkeeping, like
// self_contact_ambient_set: a plain false-by-default bool kept out of the user's
// JSON. Found by column tag, so the Go field name is the implementer's choice.
func TestSelfContactInitialized_FieldIsInternalBool(t *testing.T) {
	var field *reflect.StructField
	userType := reflect.TypeFor[User]()
	for i := range userType.NumField() {
		f := userType.Field(i)
		if strings.Contains(f.Tag.Get("gorm"), "column:self_contact_initialized;") {
			field = &f
		}
	}
	require.NotNil(t, field, "models.User has no field for the self_contact_initialized column")
	assert.Equal(t, reflect.Bool, field.Type.Kind())
	assert.Equal(t, "-", field.Tag.Get("json"))
	assert.Contains(t, field.Tag.Get("gorm"), "not null")
	assert.Contains(t, field.Tag.Get("gorm"), "default:false")
}
