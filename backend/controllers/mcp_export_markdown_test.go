package controllers

import (
	"context"
	"encoding/json"
	"errors"
	"net/http"
	"net/http/httptest"
	"testing"

	"github.com/gin-gonic/gin"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"
	"mycorrhizal/services"
)

// seedMarkdownTiers gives the contact one value per sensitivity tier (a
// canary string each) so a test can assert exactly which tiers a surface
// returned.
func seedMarkdownTiers(t *testing.T, f *mcpFixture, c *models.Contact) {
	t.Helper()
	card := contactmodel.Card{Addresses: []contactmodel.Address{
		{ID: "a1", Full: "CanaryNormalStreet", Sensitivity: "normal"},
		{ID: "a2", Full: "CanaryPrivateStreet", Sensitivity: "private"},
		{ID: "a3", Full: "CanarySecretStreet", Sensitivity: "secret"},
	}}
	cj, err := json.Marshal(card)
	require.NoError(t, err)
	require.NoError(t, f.db.Model(&models.Contact{}).Where("id = ?", c.ID).Update("card", string(cj)).Error)
	for _, tier := range []string{"private", "secret"} {
		require.NoError(t, f.db.Create(&models.Preference{UserID: c.UserID, EntityID: c.VCardUID, Category: "food", Key: "k" + tier, Value: "CanaryPref-" + tier, Sensitivity: tier}).Error)
	}
}

func TestMCP_ExportContactMarkdown(t *testing.T) {
	f := newMCPFixture(t)
	contacts := seedMCPContacts(t, f.db, f.alice.ID, 1, "Md")
	c := contacts[0]
	require.NoError(t, f.db.First(&c, c.ID).Error)
	seedMarkdownTiers(t, f, &c)
	require.NoError(t, f.db.First(&c, c.ID).Error)

	normalDoc, err := services.BuildContactMarkdown(f.db, f.alice.ID, &c, "", services.MarkdownCeilingNormal)
	require.NoError(t, err)
	privateDoc, err := services.BuildContactMarkdown(f.db, f.alice.ID, &c, "", services.MarkdownCeilingPrivate)
	require.NoError(t, err)
	require.NotEqual(t, normalDoc.Markdown, privateDoc.Markdown)

	t.Run("default matches the REST body byte for byte", func(t *testing.T) {
		res := f.call(t, f.alice.ID, "export_contact_markdown", map[string]any{"id": c.ID})
		require.False(t, res.isError, res.text)
		assert.Equal(t, normalDoc.Markdown, res.text)

		// The REST handler for the same contact and the default ceiling.
		gin.SetMode(gin.ReleaseMode)
		r := gin.New()
		r.Use(func(g *gin.Context) {
			g.Set("db", f.db)
			g.Set("userID", f.alice.ID)
			g.Next()
		})
		r.GET("/contacts/:id/export.md", ExportContactMarkdown)
		w := httptest.NewRecorder()
		req, _ := http.NewRequest(http.MethodGet, "/contacts/"+itoa2(c.ID)+"/export.md", nil)
		r.ServeHTTP(w, req)
		require.Equal(t, http.StatusOK, w.Code)
		assert.Equal(t, w.Body.String(), res.text)
	})

	t.Run("private excluded by default and included on opt-in", func(t *testing.T) {
		def := f.call(t, f.alice.ID, "export_contact_markdown", map[string]any{"id": c.ID})
		assert.Contains(t, def.text, "CanaryNormalStreet")
		assert.NotContains(t, def.text, "CanaryPrivateStreet")
		assert.NotContains(t, def.text, "CanaryPref-private")

		opt := f.call(t, f.alice.ID, "export_contact_markdown", map[string]any{"id": c.ID, "include_sensitive": true})
		require.False(t, opt.isError, opt.text)
		assert.Equal(t, privateDoc.Markdown, opt.text)
		assert.Contains(t, opt.text, "CanaryPrivateStreet")
		assert.Contains(t, opt.text, "CanaryPref-private")
	})

	t.Run("secret never appears under any input", func(t *testing.T) {
		for _, args := range []map[string]any{
			{"id": c.ID},
			{"id": c.ID, "include_sensitive": true},
			{"id": c.ID, "include_sensitive": true, "ceiling": "secret", "sensitivity": "secret", "include_secret": true},
		} {
			res := f.call(t, f.alice.ID, "export_contact_markdown", args)
			assert.NotContains(t, res.text, "CanarySecretStreet")
			assert.NotContains(t, res.text, "CanaryPref-secret")
		}
	})

	t.Run("cross-account and missing contacts are not found", func(t *testing.T) {
		other := f.call(t, f.bob.ID, "export_contact_markdown", map[string]any{"id": c.ID})
		assert.True(t, other.isError)
		assert.Equal(t, "contact "+itoa2(c.ID)+" not found", other.text)
		assert.NotContains(t, other.text, "Md000")
		missing := f.call(t, f.alice.ID, "export_contact_markdown", map[string]any{"id": 999999})
		assert.True(t, missing.isError)
		assert.Contains(t, missing.text, "not found")
	})

	t.Run("listed with a limits-stating description and no secret input", func(t *testing.T) {
		_, out := f.rpc(t, f.alice.ID, "tools/list", map[string]any{})
		var found map[string]any
		for _, raw := range out["result"].(map[string]any)["tools"].([]any) {
			if tool := raw.(map[string]any); tool["name"] == "export_contact_markdown" {
				found = tool
			}
		}
		require.NotNil(t, found)
		assert.Contains(t, found["description"], "never")
		props := found["inputSchema"].(map[string]any)["properties"].(map[string]any)
		assert.Contains(t, props, "id")
		assert.Contains(t, props, "include_sensitive")
		assert.Len(t, props, 2)
	})
}

func TestMCPRegistry_ExportContactMarkdownInvoke(t *testing.T) {
	ctx := context.Background()
	spec := mcpSpecByName(t, "export_contact_markdown")
	require.True(t, spec.Served)

	t.Run("passes owner and the private flag to the shared service", func(t *testing.T) {
		f := &fakeMCPServices{}
		out, terr := spec.Invoke(ctx, fakeEnv(f), mcpExportContactMarkdownInput{ID: 7, IncludeSensitive: true})
		require.Nil(t, terr)
		assert.Equal(t, mcpMarkdownText("# Fake\n"), out)
		assert.Equal(t, []string{"OwnedContact", "ExportContactMarkdown"}, f.calls)
		assert.True(t, f.mdPrivate)
		assert.Equal(t, []uint{42, 42}, f.userIDs)
	})
	t.Run("unknown contact", func(t *testing.T) {
		f := &fakeMCPServices{}
		_, terr := spec.Invoke(ctx, fakeEnv(f), mcpExportContactMarkdownInput{ID: 8})
		require.NotNil(t, terr)
		assert.Equal(t, "contact 8 not found", terr.Message)
		assert.Equal(t, []string{"OwnedContact"}, f.calls)
	})
	t.Run("service failure is a generic tool error", func(t *testing.T) {
		f := &fakeMCPServices{failWith: errors.New("db exploded: secret detail")}
		_, terr := spec.Invoke(ctx, fakeEnv(f), mcpExportContactMarkdownInput{ID: 7})
		require.NotNil(t, terr)
		assert.Equal(t, "failed to build the Markdown export", terr.Message)
	})
}
