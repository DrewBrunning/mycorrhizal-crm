package services

// Second pass over the services-auth survivors (issue #4596): token parsing,
// OIDC provisioning and the Atom feed renderer.

import (
	"fmt"
	"strings"
	"testing"
	"time"

	"mycorrhizal/config"
	"mycorrhizal/internal/logtest"
	"mycorrhizal/models"

	"github.com/golang-jwt/jwt/v4"
	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"
)

func TestParse2FAChallengeToken_Refusals(t *testing.T) {
	cfg := &config.Config{JWTSecretKey: "test-secret-key-32-chars-minimum!"}
	require.NotPanics(t, func() {
		_, _, ok := Parse2FAChallengeToken("x", nil)
		assert.False(t, ok)
	})
	for name, userID := range map[string]any{"zero": 0, "missing": nil} {
		claims := jwt.MapClaims{"purpose": twoFactorChallengePurpose, "exp": Now().Add(time.Minute).Unix()}
		if userID != nil {
			claims["user_id"] = userID
		}
		raw, err := jwt.NewWithClaims(jwt.SigningMethodHS256, claims).SignedString([]byte(cfg.JWTSecretKey))
		require.NoError(t, err)
		_, _, ok := Parse2FAChallengeToken(raw, cfg)
		assert.False(t, ok, name)
	}
}

func TestGenerateRecoveryCodes_CountAndGroups(t *testing.T) {
	_, err := GenerateRecoveryCodes(0)
	require.Error(t, err)

	codes, err := GenerateRecoveryCodes(5)
	require.NoError(t, err)
	for _, code := range codes {
		groups := strings.Split(code, "-")
		require.Len(t, groups, recoveryCodeGroups)
		assert.NotEqual(t, groups[0][1:], groups[1][:recoveryCodeGroupLength-1], "groups do not overlap")
	}
}

func TestNewWebAuthn_RefusesAnUnsetOrigin(t *testing.T) {
	for _, origin := range []string{"", "*"} {
		_, err := NewWebAuthn(&config.Config{FrontendURL: origin})
		assert.ErrorIs(t, err, ErrWebAuthnNotConfigured, "%q", origin)
	}
}

func TestMajorVersionAfter_KeepsNines(t *testing.T) {
	assert.Equal(t, "199", majorVersionAfter("X Firefox/199.0", "Firefox/"))
}

func TestFindOrProvisionUser_UsernameCollisionsAndLinking(t *testing.T) {
	w := newSessionWorld(t)
	cfg := &config.Config{OIDC: config.OIDCConfig{AllowAutoProvision: true}}
	taken := func(name string) {
		require.NoError(t, w.db.Create(&models.User{Username: name, Email: name + "@taken.example", Password: "x"}).Error)
	}
	provision := func(email string) (*models.User, error) {
		return FindOrProvisionUser(w.db, &OIDCClaims{Subject: "sub-" + email, Email: email, Provider: "p"}, cfg)
	}

	taken("kim")
	logtest.Guard(t)
	u, err := provision("kim@example.com")
	require.NoError(t, err)
	assert.Equal(t, "kim1", u.Username)

	// lee, lee1 … lee98 taken: the hundredth try is lee99.
	taken("lee")
	for i := 1; i < 99; i++ {
		taken(fmt.Sprintf("lee%d", i))
	}
	u, err = provision("lee@example.com")
	require.NoError(t, err)
	assert.Equal(t, "lee99", u.Username)

	other := &OIDCClaims{Subject: "new", Email: "moved@example.com", EmailVerified: true, Provider: "new-provider"}
	old, oldProvider := "old", "old-provider"
	require.NoError(t, w.db.Create(&models.User{Username: "moved", Email: "moved@example.com", Password: "x",
		OIDCSubject: &old, OIDCProvider: &oldProvider}).Error)
	linked, err := FindOrProvisionUser(w.db, other, cfg)
	require.NoError(t, err, "a link held at another provider does not block this one")
	assert.Equal(t, "moved", linked.Username)
}

func TestAtomRender_Edges(t *testing.T) {
	cfg := &config.Config{FrontendURL: "https://crm.example.com"}
	require.NotPanics(t, func() {
		_, err := RenderAtomFeed(nil, cfg, AtomRenderInput{User: &models.User{}})
		require.Error(t, err)
		_, err = RenderAtomFeed(nil, cfg, AtomRenderInput{Feed: &models.Feed{}})
		require.Error(t, err)
	})

	contact := &models.Contact{Firstname: "Ada"}
	aggregate := &models.Feed{Kind: models.FeedKindAggregate}
	assert.Equal(t, feedTitle("en", aggregate, nil), feedTitle("en", aggregate, contact))
	assert.NotEqual(t, feedTitle("en", aggregate, nil), feedTitle("en", &models.Feed{Kind: models.FeedKindContact}, contact))

	empty := &feedContactResolver{byID: map[uint]*models.Contact{}, byUID: map[string]*models.Contact{}}
	entry := func(item models.TimelineItem) string {
		got, _, err := buildAtomEntry(cfg, "en", aggregate, empty, item)
		require.NoError(t, err)
		return got.Title.Body
	}
	plain := entry(models.TimelineItem{Type: "external_activity", Data: models.ExternalActivity{}})
	assert.NotContains(t, plain, ":", "no names, no separator")
	assert.Equal(t, plain+" (immich)", entry(models.TimelineItem{Type: "external_activity", Data: models.ExternalActivity{SourceSystem: "immich"}}))
	require.NotPanics(t, func() {
		assert.Empty(t, empty.linkHref(cfg, models.TimelineItem{Type: "activity", Data: models.Activity{}}))
	})
}

// Every timeline item kind names its contact in the feed.
func TestAtomResolver_LoadsContactsByIDAndUID(t *testing.T) {
	w := newSessionWorld(t)
	byID := models.Contact{UserID: w.user.ID, Firstname: "ById"}
	byUID := models.Contact{UserID: w.user.ID, Firstname: "ByUid"}
	require.NoError(t, w.db.Create(&byID).Error)
	require.NoError(t, w.db.Create(&byUID).Error)
	note := models.TimelineItem{Type: "note", Data: models.Note{ContactID: &byID.ID}}
	gift := models.TimelineItem{Type: "gift", Data: models.Gift{EntityID: byUID.VCardUID}}

	r, err := newFeedContactResolver(w.db, AtomRenderInput{User: &w.user}, []models.TimelineItem{note, gift})
	require.NoError(t, err)
	assert.Equal(t, []string{"ById"}, r.displayNames(note))
	assert.Equal(t, []string{"ByUid"}, r.displayNames(gift))
}
