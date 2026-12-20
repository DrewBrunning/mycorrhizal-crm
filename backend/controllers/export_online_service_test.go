package controllers

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"

	"mycorrhizal/contactmodel"
	"mycorrhizal/models"

	"github.com/rs/zerolog"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
	"gorm.io/gorm"
)

// seedOnlineServiceContact persists a contact with one resolvable handle-only
// Instagram row and one unresolvable Discord row, plus valid flat name fields.
func seedOnlineServiceContact(t *testing.T, db *gorm.DB) *models.Contact {
	t.Helper()
	var user models.User
	require.NoError(t, db.First(&user).Error)
	const uid = "online-services-ada"
	contact := models.Contact{UserID: user.ID, VCardUID: uid}
	rec := &contactmodel.Record{
		UID: uid,
		Card: contactmodel.Card{
			UID: uid,
			Name: &contactmodel.Name{
				Full:       "Ada Online",
				Components: []contactmodel.NameComponent{{Kind: "given", Value: "Ada"}, {Kind: "surname", Value: "Online"}},
			},
			SocialProfiles: []contactmodel.OnlineService{
				{ID: "ig-1", Service: "Instagram", User: "alice"},
				{ID: "disc-1", Service: "Discord", User: "bob#1234"},
			},
		},
	}
	models.ApplyRecordToContact(&contact, rec, "")
	require.NoError(t, db.Create(&contact).Error)
	return &contact
}

func TestVCardExportResolvesOnlineServicesAndReportsUnresolved(t *testing.T) {
	for _, version := range []struct {
		name   string
		query  string
		format string
	}{
		{name: "v4", query: "version=4", format: "vcard4"},
		{name: "v3", query: "version=3", format: "vcard3"},
	} {
		t.Run(version.name, func(t *testing.T) {
			db, router := setupRouter(t)
			registerVCFRoute(router, t.TempDir())
			registerPreflightRoute(router)
			contact := seedOnlineServiceContact(t, db)

			req := httptest.NewRequest(http.MethodGet, "/export/vcf?"+version.query, nil)
			w := httptest.NewRecorder()
			router.ServeHTTP(w, req)
			require.Equal(t, http.StatusOK, w.Code, w.Body.String())

			body := w.Body.String()
			assert.Contains(t, body, "https://instagram.com/alice", "resolvable row must carry a synthesized link")
			assert.Contains(t, body, "Discord")
			assert.Contains(t, body, "bob#1234", "unresolvable row must remain as the plain-text fallback")

			hdr := parseLossHeader(t, w)
			require.False(t, hdr.Truncated)
			assert.Equal(t, 1, hdr.Count)
			require.Len(t, hdr.Diagnostics, 1)
			report := hdr.Diagnostics[0]
			assert.Equal(t, "Ada Online", report.ContactName)
			assert.Equal(t, "onlineservice.link-unresolved", report.Concept)
			assert.Equal(t, version.format, report.Format)
			assert.Equal(t, "warn", report.Severity)
			assert.Equal(t, `Discord "bob#1234" has no usable link template; exported as plain text, other apps may ignore it`, report.Message)
			assert.Equal(t, "lossy", report.Bucket)

			pre := preflightReports(t, router, "?format="+version.format+"&vcard_uid="+contact.VCardUID)
			require.Equal(t, 1, pre.ContactCount)
			require.Len(t, pre.Diagnostics, 1)
			assert.Equal(t, report, pre.Diagnostics[0])

			var stored models.Contact
			require.NoError(t, db.First(&stored, contact.ID).Error)
			require.Len(t, stored.Card.SocialProfiles, 2, "export must not add rows")
			for _, os := range stored.Card.SocialProfiles {
				if os.Service == "Instagram" {
					assert.Equal(t, "alice", os.User)
					assert.Empty(t, os.URI, "export must not mutate the stored row")
				}
			}
		})
	}
}

func TestVCardExportWhenUserDeletedEveryLinkTypeFallsBackToText(t *testing.T) {
	db, router := setupRouter(t)
	registerVCFRoute(router, t.TempDir())
	registerPreflightRoute(router)
	contact := seedOnlineServiceContact(t, db)

	var user models.User
	require.NoError(t, db.First(&user).Error)
	row := models.LinkFieldType{
		UserID: user.ID, Name: "Instagram", Protocol: "https://instagram.com/{value}",
		Category: models.LinkFieldTypeCategorySocial, Position: 0,
	}
	require.NoError(t, db.Create(&row).Error)
	require.NoError(t, db.Where("user_id = ?", user.ID).Delete(&models.LinkFieldType{}).Error)

	w := httptest.NewRecorder()
	router.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/export/vcf?version=4", nil))
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.NotContains(t, w.Body.String(), "https://instagram.com/alice", "deleting every type must stop URL synthesis")
	assert.Contains(t, w.Body.String(), "alice")
	assert.Contains(t, w.Body.String(), "bob#1234")

	hdr := parseLossHeader(t, w)
	assert.Equal(t, 2, hdr.Count, "both handle-only rows now need the unresolved-link report")
	pre := preflightReports(t, router, "?format=vcard4&vcard_uid="+contact.VCardUID)
	require.Len(t, pre.Diagnostics, 2)
	for _, d := range pre.Diagnostics {
		assert.Equal(t, "onlineservice.link-unresolved", d.Concept)
	}
}

func TestRenderContactExportVCardLoadsLinkTypesDirectly(t *testing.T) {
	db, _ := setupRouter(t)
	contact := seedOnlineServiceContact(t, db)
	log := zerolog.Nop()
	data, diags, err := renderContactExport(contact, t.TempDir(), exportFormatVCard4, db, nil, &log)
	require.NoError(t, err)
	assert.Contains(t, string(data), "https://instagram.com/alice")
	var unresolved int
	for _, d := range diags {
		if d.Concept == "onlineservice.link-unresolved" {
			unresolved++
		}
	}
	assert.Equal(t, 1, unresolved)
}

func TestNonVCardExportsKeepHandleOnlyOnlineServicesVerbatim(t *testing.T) {
	db, router := setupRouter(t)
	registerJSContactRoute(router, t.TempDir())
	router.GET("/export", ExportData)
	router.GET("/export/account", ExportAccountBundle)
	contact := seedOnlineServiceContact(t, db)

	// JSContact keeps the handle-only rows as user-only (no synthesized uri).
	w := httptest.NewRecorder()
	router.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/export/jscontact", nil))
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var jsCards []struct {
		OnlineServices map[string]map[string]any `json:"onlineServices"`
	}
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &jsCards))
	require.Len(t, jsCards, 1)
	ig := jsCards[0].OnlineServices["ig-1"]
	require.NotNil(t, ig)
	assert.Equal(t, "Instagram", ig["service"])
	assert.Equal(t, "alice", ig["user"])
	_, hasURI := ig["uri"]
	assert.False(t, hasURI, "JSContact must not synthesize a uri: %+v", ig)
	assert.NotContains(t, w.Body.String(), "https://instagram.com/alice")

	// CSV has no online-service columns and must not gain one.
	w = httptest.NewRecorder()
	router.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/export", nil))
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	assert.NotContains(t, w.Body.String(), "https://instagram.com/alice")

	// Account bundle is full-fidelity verbatim: user stays, uri stays empty.
	w = httptest.NewRecorder()
	router.ServeHTTP(w, httptest.NewRequest(http.MethodGet, "/export/account", nil))
	require.Equal(t, http.StatusOK, w.Code, w.Body.String())
	var bundle models.AccountBundle
	require.NoError(t, json.Unmarshal(w.Body.Bytes(), &bundle))
	var found *models.AccountBundleContact
	for i := range bundle.Plan.Contacts {
		if bundle.Plan.Contacts[i].UID == contact.VCardUID {
			found = &bundle.Plan.Contacts[i]
		}
	}
	require.NotNil(t, found)
	require.Len(t, found.Card.SocialProfiles, 2)
	for _, os := range found.Card.SocialProfiles {
		if os.Service == "Instagram" {
			assert.Equal(t, "alice", os.User)
			assert.Empty(t, os.URI)
		}
	}
	assert.NotContains(t, w.Body.String(), "https://instagram.com/alice")
}
