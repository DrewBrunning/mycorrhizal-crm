package onlineurl

import "testing"

func TestSchemeChecks(t *testing.T) {
	t.Parallel()
	for _, raw := range []string{"javascript:alert(1)", "JavaScript:alert(1)", "java\tscript:alert(1)", "data:text/html,x", "vbscript:x", "file:///etc/passwd"} {
		if !HasDisallowedScheme(raw) {
			t.Errorf("HasDisallowedScheme(%q) = false, want true", raw)
		}
		if IsAbsoluteSafeURI(raw) {
			t.Errorf("IsAbsoluteSafeURI(%q) = true, want false", raw)
		}
	}
	for _, raw := range []string{"https://example.com/a", "http://example.com", "xmpp:alice@example.com", "signal:+15551234567", "tel:+15551234567", "matrix:u/alice:example.org"} {
		if HasDisallowedScheme(raw) {
			t.Errorf("HasDisallowedScheme(%q) = true, want false", raw)
		}
		if !IsAbsoluteSafeURI(raw) {
			t.Errorf("IsAbsoluteSafeURI(%q) = false, want true", raw)
		}
	}
	for _, raw := range []string{"", "alice", "@alice", "//example.com/x", " https://example.com", "https://exa\tmple.com"} {
		if IsAbsoluteSafeURI(raw) {
			t.Errorf("IsAbsoluteSafeURI(%q) = true, want false", raw)
		}
	}
}

func TestIsVerbatimSchemeAddress(t *testing.T) {
	t.Parallel()
	// Scheme-prefixed, non-blocklisted addresses are emittable verbatim even
	// when URL parsing would reject them (an invalid port is still address
	// data — TEST-07).
	for _, raw := range []string{"https://:-", "https://x:y", "urn:a:b", "mailto:a@b", "tel:+15551234567"} {
		if !IsVerbatimSchemeAddress(raw) {
			t.Errorf("IsVerbatimSchemeAddress(%q) = false, want true", raw)
		}
	}
	// Empty, unprefixed, blocklisted-scheme, whitespace-padded, or carrying
	// control characters — none can be emitted verbatim without corrupting a
	// property line or being silently re-trimmed on import.
	for _, raw := range []string{"", "   ", "barehandle", "@alice", " https://x", "https://x ",
		"javascript:alert(1)", "java\tscript:alert(1)", "data:text/html,x", "file:///etc/passwd",
		"https://exa\tmple.com", "https://exa\nmple.com"} {
		if IsVerbatimSchemeAddress(raw) {
			t.Errorf("IsVerbatimSchemeAddress(%q) = true, want false", raw)
		}
	}
}

func TestIsSchemelessURL(t *testing.T) {
	t.Parallel()
	cases := []struct {
		raw  string
		want bool
	}{
		{"instagram.com/100%real", true},
		{"  example.com/a  ", true},
		{"instagram.com/a\x01b", true},
		{"example.com", false},
		{"example.com/", false},
		{"example.com/a b", false},
		{"alice.bsky.social", false},
		{"https://example.com/a", false},
		{"", false},
	}
	for _, tc := range cases {
		if got := IsSchemelessURL(tc.raw); got != tc.want {
			t.Errorf("IsSchemelessURL(%q) = %v, want %v", tc.raw, got, tc.want)
		}
	}
}

func TestNormalizeSchemelessURL(t *testing.T) {
	t.Parallel()
	cases := []struct {
		raw  string
		want string
		ok   bool
	}{
		{"example.com/a", "https://example.com/a", true},
		{"  example.com/a  ", "https://example.com/a", true},
		{"sub.example.co.uk/path?x=1", "https://sub.example.co.uk/path?x=1", true},
		{"example.com", "", false},
		{"example.com/", "", false},
		{"@example.com/a", "", false},
		{"example.com/a b", "", false},
		{"alice.bsky.social", "", false},
		{"https://example.com/a", "", false},
		{"", "", false},
		{"instagram.com/100%real", "https://instagram.com/100%25real", true},
		{"instagram.com/a%20b", "https://instagram.com/a%20b", true},
		{"instagram.com/a%", "https://instagram.com/a%25", true},
	}
	for _, tc := range cases {
		got, ok := NormalizeSchemelessURL(tc.raw)
		if got != tc.want || ok != tc.ok {
			t.Errorf("NormalizeSchemelessURL(%q) = (%q, %v), want (%q, %v)", tc.raw, got, ok, tc.want, tc.ok)
		}
	}
}

func TestEncodeURIComponent(t *testing.T) {
	t.Parallel()
	cases := map[string]string{
		"alice":             "alice",
		"a b/c":             "a%20b%2Fc",
		"@alice":            "%40alice",
		"@alice:matrix.org": "%40alice%3Amatrix.org",
		"alice#1234":        "alice%231234",
		"a+b":               "a%2Bb",
		"!~*'()":            "!~*'()",
	}
	for in, want := range cases {
		if got := EncodeURIComponent(in); got != want {
			t.Errorf("EncodeURIComponent(%q) = %q, want %q", in, got, want)
		}
	}
}

func TestIsBlank(t *testing.T) {
	for _, raw := range []string{"", " ", "\r", "\r\n\t", "\x00", "\x7f", "\u00a0", "\u2028"} {
		if !IsBlank(raw) {
			t.Errorf("IsBlank(%q) = false, want true", raw)
		}
	}
	for _, raw := range []string{"a", " a ", "a\r", "\x01@", "\\"} {
		if IsBlank(raw) {
			t.Errorf("IsBlank(%q) = true, want false", raw)
		}
	}
}
