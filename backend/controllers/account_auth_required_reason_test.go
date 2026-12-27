package controllers

import (
	"net/http"
	"strconv"
	"testing"

	"mycorrhizal/config"
	"mycorrhizal/models"

	"github.com/gin-gonic/gin"
)

// Issue #2102/#4070: every "Authentication required" arm of the preference and
// password handlers (missing userID or a non-userID context value) carries
// auth_required; identity no longer comes from the JWT username claim.
func TestAccountReasonCodes_AuthRequiredArms(t *testing.T) {
	_, router := setupRouter(t)
	handlers := map[string]gin.HandlerFunc{
		"language": UpdateLanguage,
		"date":     UpdateDateFormat,
		"password": func(c *gin.Context) {
			c.Set("validated", &models.ChangePasswordInput{CurrentPassword: strongPassword, NewPassword: strongPasswordAnother})
			ChangePassword(c, &config.Config{})
		},
	}
	bodies := map[string]string{
		"language": `{"language":"en"}`,
		"date":     `{"date_format":"iso"}`,
		"password": `{}`,
	}
	n := 0
	states := []struct {
		name  string
		value any
	}{
		{name: "absent", value: nil},
		{name: "non-uint", value: "ghost-user"},
	}
	for name, h := range handlers {
		for _, state := range states {
			n++
			path := "/" + name + "/" + strconv.Itoa(n)
			router.POST(path, func(c *gin.Context) {
				if state.value == nil {
					delete(c.Keys, "userID")
				} else {
					c.Set("userID", state.value)
				}
				h(c)
			})
			requireReason(t, serveRaw(router, "POST", path, bodies[name]), http.StatusUnauthorized, "auth_required")
		}
	}
}
