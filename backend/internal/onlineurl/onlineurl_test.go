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
