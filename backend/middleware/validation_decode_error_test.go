package middleware

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"

	apperrors "mycorrhizal/errors"
	"mycorrhizal/internal/logtest"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

// TestValidateJSONMiddleware_DecodeErrorDoesNotLeakInternals pins the
// decode-error path to the same generic-error posture as the rest of the
// envelope (ASVS 7.4.1, issue #3279). An array where the struct expects a
// string makes encoding/json return an UnmarshalTypeError whose text names the
// Go struct and field; that text must stay in the server log, never in the
// response body.
func TestValidateJSONMiddleware_DecodeErrorDoesNotLeakInternals(t *testing.T) {
	rec := logtest.Capture(t)

	gin.SetMode(gin.TestMode)
	router := gin.New()
	router.Use(apperrors.ErrorHandlerMiddleware())

	router.POST("/test", ValidateJSONMiddleware(&TestValidationStruct{}), func(c *gin.Context) {
		t.Fatal("Handler should not be called")
	})

	req, _ := http.NewRequest(http.MethodPost, "/test", strings.NewReader(`{"email":["a@b.test"]}`))
	req.Header.Set("Content-Type", "application/json")
	resp := httptest.NewRecorder()

	router.ServeHTTP(resp, req)

	require.Equal(t, http.StatusBadRequest, resp.Code)

	var response apperrors.ErrorResponse
	require.NoError(t, json.Unmarshal(resp.Body.Bytes(), &response))
	assert.Equal(t, "INVALID_INPUT", response.Error.Code)
	assert.Equal(t, "validation_request_body_invalid", response.Error.ReasonCode)
	assert.Equal(t, "request body is invalid", response.Error.Message)
	assert.Equal(t, "request body is invalid", response.Error.Details["reason"])
	assert.Equal(t, "request body", response.Error.Details["field"])

	body := resp.Body.String()
	for _, leak := range []string{
		"TestValidationStruct",
		"Go struct field",
		"json: cannot unmarshal",
		"email",
	} {
		assert.NotContains(t, body, leak, "response body must not leak the decoder detail")
	}

	// The detail is still recorded server-side, so an operator can diagnose the
	// client's malformed request.
	assert.Contains(t, rec.String(), "Invalid JSON in request body")
	assert.Contains(t, rec.String(), "json: cannot unmarshal")
}
