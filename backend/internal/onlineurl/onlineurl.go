// Package onlineurl holds the pure URL/scheme helpers shared by the link-type
// matcher (models) and the vCard adapters. It mirrors the backend
// middleware.validateSafeURL blocklist and the web isSafeUrlString /
// encodeURIComponent semantics these servers and clients must agree on.
package onlineurl

import (
	"net/url"
	"regexp"
	"strings"
	"unicode"
)

var absoluteSchemeRE = regexp.MustCompile(`^[A-Za-z][A-Za-z0-9+.-]*:`)

// schemelessURLRE matches a dotted host, a slash and a non-empty path. The
// slash is required so a dotted handle such as alice.bsky.social stays a handle.
var schemelessURLRE = regexp.MustCompile(`^[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?)*\.[A-Za-z]{2,}/\S+$`)

var disallowedSchemes = map[string]bool{
	"javascript": true,
	"data":       true,
	"vbscript":   true,
	"file":       true,
}

// NormalizeScheme mirrors middleware.normalizeSchemeURL: trim, strip every
// rune <= U+0020, and lowercase. This is what defeats a "java\tscript:"
// obfuscated scheme.
func NormalizeScheme(raw string) string {
	return strings.Map(func(r rune) rune {
		if r <= ' ' {
			return -1
		}
		return unicode.ToLower(r)
	}, strings.TrimSpace(raw))
}

// HasDisallowedScheme reports whether the leading scheme of raw is one of the
// script/local-file schemes validateSafeURL blocks. It never modifies raw.
func HasDisallowedScheme(raw string) bool {
	normalized := NormalizeScheme(raw)
	i := strings.IndexByte(normalized, ':')
	if i <= 0 {
		return false
	}
	return disallowedSchemes[normalized[:i]]
}

// IsAbsoluteURI reports whether raw starts with a scheme: prefix (the same
// test as the web looksLikeAbsoluteUri). It does not validate the scheme.
func IsAbsoluteURI(raw string) bool {
	trimmed := strings.TrimSpace(raw)
	return trimmed != "" && absoluteSchemeRE.MatchString(trimmed)
}

// IsSchemelessURL reports whether raw (trimmed) matches the scheme-less URL
// pattern (a dotted host, slash and non-empty path). It does not check that
// the result is a safe absolute URI; callers use it to tell "not a URL" apart
// from "matches the pattern but cannot be emitted".
func IsSchemelessURL(raw string) bool {
	trimmed := strings.TrimSpace(raw)
	return trimmed != "" && schemelessURLRE.MatchString(trimmed)
}

// NormalizeSchemelessURL reports whether raw (trimmed) is a scheme-less URL
// (a dotted host, slash and non-empty path, e.g. "linkedin.com/in/alice") and
// returns it prefixed with "https://" when the result is a safe absolute URI.
// A '%' not followed by two hex digits is a literal percent sign and is escaped
// to "%25"; valid escapes are left alone. Only a URI is tested this way; a
// handle is never treated as a URL.
func NormalizeSchemelessURL(raw string) (string, bool) {
	trimmed := strings.TrimSpace(raw)
	if trimmed == "" || !schemelessURLRE.MatchString(trimmed) {
		return "", false
	}
	normalized := "https://" + escapeStrayPercents(trimmed)
	if !IsAbsoluteSafeURI(normalized) {
		return "", false
	}
	return normalized, true
}

// escapeStrayPercents turns every '%' not followed by two hex digits into
// "%25" so the value survives url.Parse as a URI.
func escapeStrayPercents(s string) string {
	if !strings.Contains(s, "%") {
		return s
	}
	var b strings.Builder
	b.Grow(len(s))
	for i := 0; i < len(s); i++ {
		if s[i] == '%' && !isValidPercentEscape(s, i) {
			b.WriteString("%25")
			continue
		}
		b.WriteByte(s[i])
	}
	return b.String()
}

func isValidPercentEscape(s string, i int) bool {
	return i+2 < len(s) && isHexDigit(s[i+1]) && isHexDigit(s[i+2])
}

func isHexDigit(c byte) bool {
	return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F')
}

// IsAbsoluteSafeURI reports whether raw is a non-empty absolute URI with a
// safe (non-blocklisted) scheme and can be emitted as a URL value unchanged.
func IsAbsoluteSafeURI(raw string) bool {
	// Leading/trailing whitespace or embedded control characters are not a
	// clean absolute URI; callers fall back to text rather than emit them.
	if raw == "" || raw != strings.TrimSpace(raw) {
		return false
	}
	if !absoluteSchemeRE.MatchString(raw) || HasDisallowedScheme(raw) {
		return false
	}
	u, err := url.Parse(raw)
	if err != nil || !u.IsAbs() || u.Scheme == "" {
		return false
	}
	return !disallowedSchemes[strings.ToLower(u.Scheme)]
}

// IsVerbatimSchemeAddress reports whether raw is a scheme-prefixed address
// that can be emitted verbatim as a property value: it starts with a scheme,
// that scheme is not blocklisted, and it carries no character (control
// characters, CR/LF, tabs or surrounding whitespace) that would corrupt a
// property line or be silently re-trimmed on import.
//
// It is deliberately looser than IsAbsoluteSafeURI: an address that merely
// fails URL parsing (an invalid port such as "https://:-", the shrunk
// counterexample the TEST-07 property search found) is still address data and
// must round-trip. The scheme blocklist, not URL parseability, is the
// security boundary — disallowed-scheme addresses are never echoed.
func IsVerbatimSchemeAddress(raw string) bool {
	if raw == "" || raw != strings.TrimSpace(raw) {
		return false
	}
	if !absoluteSchemeRE.MatchString(raw) || HasDisallowedScheme(raw) {
		return false
	}
	for _, r := range raw {
		if r <= ' ' || unicode.IsControl(r) {
			return false
		}
	}
	return true
}

// EncodeURIComponent percent-encodes s exactly like JavaScript's
// encodeURIComponent for the unreserved set it leaves literal:
// A-Z a-z 0-9 - _ . ! ~ * ' ( ).
func EncodeURIComponent(s string) string {
	const hex = "0123456789ABCDEF"
	var b strings.Builder
	b.Grow(len(s))
	for i := 0; i < len(s); i++ {
		c := s[i]
		if (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') ||
			c == '-' || c == '_' || c == '.' || c == '!' || c == '~' || c == '*' || c == '\'' || c == '(' || c == ')' {
			b.WriteByte(c)
			continue
		}
		b.WriteByte('%')
		b.WriteByte(hex[c>>4])
		b.WriteByte(hex[c&0x0f])
	}
	return b.String()
}

// IsBlank reports whether raw holds nothing but whitespace and control
// characters, so it carries no address or handle. A lone "\r" written as a
// vCard property value reads back as an empty value.
func IsBlank(raw string) bool {
	return strings.IndexFunc(raw, func(r rune) bool {
		return !unicode.IsSpace(r) && !unicode.IsControl(r)
	}) < 0
}
