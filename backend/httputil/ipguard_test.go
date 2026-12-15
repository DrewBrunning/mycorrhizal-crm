package httputil

import (
	"net"
	"testing"

	"github.com/stretchr/testify/assert"
)

func TestIsPublicIP(t *testing.T) {
	t.Parallel()
	tests := []struct {
		name   string
		ip     string
		public bool
	}{
		// Routable addresses the guard must not block.
		{"public IPv4", "8.8.8.8", true},
		{"public IPv4 other", "1.1.1.1", true},
		{"public IPv6", "2606:4700:4700::1111", true},

		// Classified by net.IP's own predicates.
		{"loopback IPv4", "127.0.0.1", false},
		{"loopback IPv6", "::1", false},
		{"private 10/8", "10.0.0.1", false},
		{"private 172.16/12", "172.16.5.4", false},
		{"private 192.168/16", "192.168.1.1", false},
		{"unique local IPv6", "fd00::1", false},
		{"unspecified", "0.0.0.0", false},
		{"multicast", "224.0.0.1", false},
		{"broadcast", "255.255.255.255", false},

		// Cloud metadata endpoint — the highest-value SSRF target.
		{"link-local metadata", "169.254.169.254", false},
		{"link-local IPv6", "fe80::1", false},

		// Ranges the previous checks missed.
		{"CGNAT low", "100.64.0.1", false},
		{"CGNAT high", "100.127.255.254", false},
		{"IETF protocol assignments", "192.0.0.1", false},
		{"TEST-NET-1", "192.0.2.1", false},
		{"benchmarking", "198.18.0.1", false},
		{"TEST-NET-2", "198.51.100.1", false},
		{"TEST-NET-3", "203.0.113.1", false},
		{"reserved 240/4", "240.0.0.1", false},

		// CGNAT boundaries: 100.63.x and 100.128.x are outside 100.64.0.0/10.
		{"just below CGNAT", "100.63.255.255", true},
		{"just above CGNAT", "100.128.0.0", true},

		// IPv6 forms that wrap an internal IPv4 address.
		{"IPv4-mapped loopback", "::ffff:127.0.0.1", false},
		{"IPv4-mapped private", "::ffff:10.0.0.1", false},
		{"IPv4-mapped metadata", "::ffff:169.254.169.254", false},
		{"6to4 wrapping loopback", "2002:7f00:1::", false},
		{"6to4 wrapping metadata", "2002:a9fe:a9fe::", false},
		{"6to4 wrapping public", "2002:808:808::", true},
		{"NAT64 wrapping loopback", "64:ff9b::7f00:1", false},
		{"NAT64 wrapping private", "64:ff9b::a00:1", false},
		{"NAT64 wrapping public", "64:ff9b::808:808", true},
		// GHSA-vc54-fx27-hrjw: non-public ranges net.IP's predicates accept.
		{"this-network 0/8", "0.1.2.3", false},
		{"this-network 0/8 high", "0.255.255.255", false},
		{"IPv4-compatible loopback", "::127.0.0.1", false},
		{"IPv4-compatible metadata", "::a9fe:a9fe", false},
		{"IPv4-compatible public", "::808:808", false},
		{"site-local IPv6 (deprecated)", "fec0::1", false},
		{"local-use NAT64 wrapping loopback", "64:ff9b:1::7f00:1", false},
		{"local-use NAT64 wrapping public", "64:ff9b:1::808:808", false},
		{"Teredo", "2001:0:4136:e378:8000:63bf:3fff:fdd2", false},
		{"IPv6 documentation", "2001:db8::1", false},
		{"IPv6 discard-only", "100::1", false},
		{"just above 0/8", "1.0.0.1", true},
		{"just above Teredo", "2001:1::1", true},
		// IPv6 addresses that share a byte with the 6to4/NAT64 prefixes but
		// are not those forms must stay public; a loose prefix match would
		// unwrap them into a private embedded IPv4 and block the connection.
		{"6to4-like 2001 address", "2001:a00:1::", true},
		{"zero-leading non-NAT64", "00ff:ff9b::1", true},
		{"NAT64-like low bytes", "100:9b::1", true},
	}

	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			ip := net.ParseIP(tt.ip)
			assert.NotNil(t, ip, "test fixture %q must parse as an IP", tt.ip)
			assert.Equal(t, tt.public, IsPublicIP(ip))
		})
	}
}

func TestIsPublicIPNil(t *testing.T) {
	t.Parallel()
	assert.False(t, IsPublicIP(nil), "a nil IP must fail closed")
}

// TestEmbeddedIPv4 covers the unwrapping helper directly: nil and empty IPs
// must yield nil rather than falling through to the prefix checks (where
// indexing ip16 would panic), and only a true 6to4/NAT64 prefix may unwrap.
func TestEmbeddedIPv4(t *testing.T) {
	t.Parallel()
	assert.Nil(t, embeddedIPv4(nil), "a nil IP has no embedded IPv4")
	assert.Nil(t, embeddedIPv4(net.IP{}), "an empty IP has no embedded IPv4")

	cases := []struct {
		name string
		ip   string
		want string
	}{
		{"plain IPv4", "8.8.8.8", ""},
		{"IPv4-mapped", "::ffff:8.8.8.8", ""},
		{"6to4", "2002:808:808::", "8.8.8.8"},
		{"non-6to4 2001 address", "2001:a00:1::", ""},
		{"NAT64", "64:ff9b::808:808", "8.8.8.8"},
		{"NAT64 with non-zero middle", "64:ff9b::1:808:808", ""},
		{"zero-leading non-NAT64", "00ff:ff9b::1", ""},
		{"NAT64-like low bytes", "100:9b::1", ""},
		{"plain IPv6", "2606:4700:4700::1111", ""},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			got := embeddedIPv4(net.ParseIP(tc.ip))
			if tc.want == "" {
				assert.Nil(t, got, "embeddedIPv4(%s)", tc.ip)
				return
			}
			assert.NotNil(t, got, "embeddedIPv4(%s)", tc.ip)
			assert.True(t, got.Equal(net.ParseIP(tc.want)), "embeddedIPv4(%s) = %v, want %s", tc.ip, got, tc.want)
		})
	}
}

func TestFirstPublicIP(t *testing.T) {
	t.Parallel()
	tests := []struct {
		name string
		ips  []string
		want string
	}{
		{"empty", nil, ""},
		{"all private", []string{"127.0.0.1", "10.0.0.1"}, ""},
		{"public first", []string{"8.8.8.8", "10.0.0.1"}, "8.8.8.8"},
		{"public after private", []string{"127.0.0.1", "8.8.8.8"}, "8.8.8.8"},
		{"skips CGNAT", []string{"100.64.0.1", "1.1.1.1"}, "1.1.1.1"},
	}

	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			var ips []net.IP
			for _, raw := range tt.ips {
				ips = append(ips, net.ParseIP(raw))
			}

			got := FirstPublicIP(ips)
			if tt.want == "" {
				assert.Nil(t, got)
				return
			}
			assert.NotNil(t, got)
			assert.True(t, got.Equal(net.ParseIP(tt.want)), "got %v, want %s", got, tt.want)
		})
	}
}
