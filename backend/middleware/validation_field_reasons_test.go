package middleware

import (
	"bytes"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"

	apperrors "mycorrhizal/errors"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func postValidated(t *testing.T, template any, body string) (*httptest.ResponseRecorder, apperrors.ErrorResponse) {
	t.Helper()
	gin.SetMode(gin.TestMode)
	router := gin.New()
	router.Use(apperrors.ErrorHandlerMiddleware())
	router.POST("/test", ValidateJSONMiddleware(template), func(c *gin.Context) {
		c.JSON(http.StatusOK, gin.H{"success": true})
	})

	req := httptest.NewRequest(http.MethodPost, "/test", bytes.NewBufferString(body))
	req.Header.Set("Content-Type", "application/json")
	resp := httptest.NewRecorder()
	router.ServeHTTP(resp, req)

	var envelope apperrors.ErrorResponse
	if resp.Code != http.StatusOK {
		require.NoError(t, json.Unmarshal(resp.Body.Bytes(), &envelope), resp.Body.String())
	}
	return resp, envelope
}

// Issue #4101: a required field reports its reason while keeping the
// historical Go-field-name `details` key.
func TestValidateJSONMiddleware_FieldReasons_Required(t *testing.T) {
	type input struct {
		Firstname string `json:"firstname" validate:"required"`
	}

	resp, envelope := postValidated(t, &input{}, `{}`)

	require.Equal(t, http.StatusBadRequest, resp.Code, resp.Body.String())
	assert.Equal(t, apperrors.ErrCodeValidation, envelope.Error.Code)
	assert.Equal(t, "validation_request_failed", envelope.Error.ReasonCode)
	assert.Equal(t, "Firstname is required", envelope.Error.Details["Firstname"])
	require.Contains(t, envelope.Error.FieldReasons, "Firstname")
	assert.Equal(t, apperrors.ReasonValidationRequired, envelope.Error.FieldReasons["Firstname"].ReasonCode)
	assert.Equal(t, map[string]any{"field": "Firstname"}, envelope.Error.FieldReasons["Firstname"].ReasonParams)
}

// Issue #4101: an invalid email reports its reason.
func TestValidateJSONMiddleware_FieldReasons_Email(t *testing.T) {
	type input struct {
		Email string `json:"email" validate:"email"`
	}

	resp, envelope := postValidated(t, &input{}, `{"email":"not-an-email"}`)

	require.Equal(t, http.StatusBadRequest, resp.Code, resp.Body.String())
	require.Contains(t, envelope.Error.FieldReasons, "Email")
	assert.Equal(t, apperrors.ReasonValidationEmail, envelope.Error.FieldReasons["Email"].ReasonCode)
}

// Issue #4101: several invalid fields keep details and field_reasons on the
// same keys.
func TestValidateJSONMiddleware_FieldReasons_SeveralFields(t *testing.T) {
	type input struct {
		Firstname string `json:"firstname" validate:"required"`
		Email     string `json:"email" validate:"email"`
	}

	resp, envelope := postValidated(t, &input{}, `{"email":"not-an-email"}`)

	require.Equal(t, http.StatusBadRequest, resp.Code, resp.Body.String())
	assert.Equal(t, "Firstname is required", envelope.Error.Details["Firstname"])
	assert.Equal(t, "Email must be a valid email address", envelope.Error.Details["Email"])
	require.Len(t, envelope.Error.FieldReasons, 2)
	assert.Equal(t, "validation_required", string(envelope.Error.FieldReasons["Firstname"].ReasonCode))
	assert.Equal(t, "validation_email", string(envelope.Error.FieldReasons["Email"].ReasonCode))
	detailKeys := make(map[string]bool)
	for key := range envelope.Error.Details {
		if key == "reason" {
			// WithReason adds details["reason"] alongside the field map.
			continue
		}
		detailKeys[key] = true
	}
	assert.Equal(t, map[string]bool{"Firstname": true, "Email": true}, detailKeys)
	for key := range detailKeys {
		assert.Contains(t, envelope.Error.FieldReasons, key)
	}
}

// Issue #4101: malformed JSON stays on the generic invalid-body error.
func TestValidateJSONMiddleware_FieldReasons_MalformedJSONUnchanged(t *testing.T) {
	type input struct {
		Firstname string `json:"firstname" validate:"required"`
	}

	resp, envelope := postValidated(t, &input{}, `{"firstname":`)

	require.Equal(t, http.StatusBadRequest, resp.Code, resp.Body.String())
	assert.Equal(t, apperrors.ErrCodeInvalidInput, envelope.Error.Code)
	assert.Equal(t, "validation_request_body_invalid", envelope.Error.ReasonCode)
	assert.Equal(t, "request body is invalid", envelope.Error.Details["reason"])
	assert.Empty(t, envelope.Error.FieldReasons)
}

// Issue #4101: every validator tag used on a request DTO produces a registered,
// non-empty per-field reason code through the middleware.
func TestValidateJSONMiddleware_FieldReasons_CoversEveryRequestValidatorTag(t *testing.T) {
	type input struct {
		Required           string   `json:"required" validate:"required"`
		Email              string   `json:"email" validate:"email"`
		Min                string   `json:"min" validate:"min=3"`
		Max                string   `json:"max" validate:"max=2"`
		Phone              string   `json:"phone" validate:"phone"`
		Birthday           string   `json:"birthday" validate:"birthday"`
		StrongPassword     string   `json:"strong_password" validate:"strong_password"`
		UniqueCircles      []string `json:"unique_circles" validate:"unique_circles"`
		NoAtSign           string   `json:"no_at_sign" validate:"no_at_sign"`
		URL                string   `json:"url" validate:"url"`
		SafeURL            string   `json:"safeurl" validate:"safeurl"`
		HTTPURL            string   `json:"httpurl" validate:"httpurl"`
		HTTPBuiltin        string   `json:"http_builtin" validate:"http_url"`
		RelationType       string   `json:"relation_type" validate:"relation_type"`
		GeoURI             string   `json:"geouri" validate:"geouri"`
		OneOf              string   `json:"oneof" validate:"oneof=a b"`
		UUID4              string   `json:"uuid4" validate:"uuid4"`
		UUID               string   `json:"uuid" validate:"uuid"`
		GT                 int      `json:"gt" validate:"gt=0"`
		GTE                int      `json:"gte" validate:"gte=1"`
		LTE                int      `json:"lte" validate:"lte=5"`
		Len                string   `json:"len" validate:"len=3"`
		Other              string   `json:"other" validate:"nefield=Field"`
		Field              string   `json:"field" validate:"nefield=Other"`
		LifeEventCategory  string   `json:"life_event_category" validate:"life_event_category"`
		FieldDefProjection string   `json:"fielddefprojection" validate:"fielddefprojection"`
		PrintASCII         string   `json:"printascii" validate:"printascii"`
	}

	payload := map[string]any{
		"required":            "",
		"email":               "not-an-email",
		"min":                 "ab",
		"max":                 "long",
		"phone":               "123",
		"birthday":            "not-a-date",
		"strong_password":     "weak",
		"unique_circles":      []string{"family", "FAMILY"},
		"no_at_sign":          "a@b",
		"url":                 "not-a-url",
		"safeurl":             "javascript:alert(1)",
		"httpurl":             "ftp://example.com/file",
		"http_builtin":        "ftp://example.com/file",
		"relation_type":       "nope",
		"geouri":              "geo:91,0",
		"oneof":               "z",
		"uuid4":               "not-a-uuid",
		"uuid":                "not-a-uuid",
		"gt":                  0,
		"gte":                 0,
		"lte":                 6,
		"len":                 "ab",
		"other":               "same",
		"field":               "same",
		"life_event_category": "nope",
		"fielddefprojection":  "nope",
		"printascii":          "café",
	}
	body, err := json.Marshal(payload)
	require.NoError(t, err)

	resp, envelope := postValidated(t, &input{}, string(body))

	require.Equal(t, http.StatusBadRequest, resp.Code, resp.Body.String())
	fields := []string{
		"Required", "Email", "Min", "Max", "Phone", "Birthday", "StrongPassword",
		"UniqueCircles", "NoAtSign", "URL", "SafeURL", "HTTPURL", "HTTPBuiltin",
		"RelationType", "GeoURI", "OneOf", "UUID4", "UUID", "GT", "GTE", "LTE",
		"Len", "Other", "Field", "LifeEventCategory", "FieldDefProjection", "PrintASCII",
	}
	require.Len(t, envelope.Error.FieldReasons, len(fields), "details=%v", envelope.Error.Details)
	for _, field := range fields {
		reason, ok := envelope.Error.FieldReasons[field]
		require.True(t, ok, "%s missing from field_reasons; details=%v", field, envelope.Error.Details)
		assert.NotEmpty(t, string(reason.ReasonCode), "%s has an empty reason code", field)
		_, _, registered := apperrors.ReasonSpecFor(reason.ReasonCode)
		assert.True(t, registered, "%s reason code %q is not registered", field, reason.ReasonCode)
	}
}
