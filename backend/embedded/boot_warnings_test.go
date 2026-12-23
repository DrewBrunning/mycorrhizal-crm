package embedded

import (
	"testing"

	"github.com/stretchr/testify/assert"
	"github.com/stretchr/testify/require"

	"mycorrhizal/config"
)

func TestBootWarnings_IncludesOIDCTrustProviderMFA(t *testing.T) {
	cfg := newTestConfig(t, config.DeploymentServer)
	assert.NotContains(t, bootWarnings(cfg), cfg.OIDCTrustProviderMFAWarning())

	cfg.OIDC.Enabled = true
	cfg.OIDC.TrustProviderMFA = true
	want := cfg.OIDCTrustProviderMFAWarning()
	require.NotEmpty(t, want)
	assert.Contains(t, bootWarnings(cfg), want)
}
