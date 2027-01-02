package models

import (
	"strings"

	"mycorrhizal/contactmodel"
	"mycorrhizal/internal/onlineurl"
	"mycorrhizal/logger"

	"gorm.io/gorm"
)

// linkTypeAliases mirrors the web/Android matcher alias table (#3869/#3870):
// normalized alias -> normalized service-name token.
var linkTypeAliases = map[string]string{
	"bsky":        "bluesky",
	"ig":          "instagram",
	"x.com":       "x",
	"twitter.com": "twitter",
}

func normalizeLinkTypeName(s string) string {
	s = strings.ToLower(strings.TrimSpace(s))
	s = strings.TrimPrefix(s, "@")
	return s
}

func canonicalLinkTypeToken(s string) string {
	n := normalizeLinkTypeName(s)
	if alias, ok := linkTypeAliases[n]; ok {
		return alias
	}
	return n
}

// MatchLinkFieldType finds the user's LinkFieldType matching service using the
// shared web/Android matching rules (#3869/#3870): normalize both sides (trim,
// lowercase, strip one leading '@'), apply the fixed alias table, compare the
// full name first and then slash-separated segments; an exact full-name match
// beats a segment match, and ties within a tier go to the lowest Position.
func MatchLinkFieldType(service string, types []LinkFieldType) *LinkFieldType {
	target := canonicalLinkTypeToken(service)
	if target == "" {
		return nil
	}

	var bestExact, bestSegment *LinkFieldType
	for i := range types {
		t := &types[i]
		rawFull := normalizeLinkTypeName(t.Name)
		if rawFull == "" {
			continue
		}
		if canonicalLinkTypeToken(t.Name) == target {
			if bestExact == nil || t.Position < bestExact.Position {
				bestExact = t
			}
			continue
		}
		for _, seg := range strings.Split(rawFull, "/") {
			if canonicalLinkTypeToken(seg) == target {
				if bestSegment == nil || t.Position < bestSegment.Position {
					bestSegment = t
				}
				break
			}
		}
	}
	if bestExact != nil {
		return bestExact
	}
	return bestSegment
}

// ResolveOnlineServiceURL resolves one online-service row to a safe absolute
// URL: an already-safe absolute URI wins unchanged; a scheme-less URL becomes
// https://<trimmed uri>; otherwise the handle (User first, then a bare URI only
// when User is empty) is substituted into the matched type's {value} template,
// URL-encoded like encodeURIComponent, and re-checked against the safe-URL
// blocklist. A non-blank URI that is not a URL and not a scheme-less URL does
// not fall back to User, so web/backend/Android agree it is not tappable.
func ResolveOnlineServiceURL(os contactmodel.OnlineService, types []LinkFieldType) (string, bool) {
	// Whitespace/control-only input is no address or handle: never template it.
	if onlineurl.IsBlank(os.URI) {
		os.URI = ""
	}
	if onlineurl.IsBlank(os.User) {
		os.User = ""
	}
	if onlineurl.IsAbsoluteSafeURI(os.URI) {
		return os.URI, true
	}
	if onlineurl.HasDisallowedScheme(os.URI) {
		return "", false
	}
	if normalized, ok := onlineurl.NormalizeSchemelessURL(os.URI); ok {
		return normalized, true
	}
	if onlineurl.IsSchemelessURL(os.URI) {
		// Matches the scheme-less pattern but failed the safe-URL check (e.g.
		// a control character): never fall back to the link-type template.
		return "", false
	}
	if strings.TrimSpace(os.URI) != "" && strings.TrimSpace(os.User) != "" {
		return "", false
	}
	handle := strings.TrimSpace(os.User)
	if handle == "" {
		handle = strings.TrimSpace(os.URI)
	}
	if handle == "" {
		return "", false
	}
	matched := MatchLinkFieldType(os.Service, types)
	if matched == nil {
		return "", false
	}
	tmpl := matched.Protocol
	if tmpl == "" || !strings.Contains(tmpl, "{value}") {
		return "", false
	}

	// Social handles typed with a leading '@' represent the same account as
	// the bare handle (and templates like Threads' "@{value}" re-add it).
	// Element's Matrix ID "@alice:matrix.org" is itself the handle syntax, so
	// a leading '@' followed by a "local:server" ID is kept and encoded.
	if strings.HasPrefix(handle, "@") {
		if strings.Contains(tmpl, "@{value}") || !strings.Contains(handle, ":") {
			handle = handle[1:]
		}
	}

	resolved := strings.ReplaceAll(tmpl, "{value}", onlineurl.EncodeURIComponent(handle))
	if !onlineurl.IsAbsoluteSafeURI(resolved) {
		return "", false
	}
	return resolved, true
}

// ApplyLinkTypesToVCardRecord fills URI/User on a CLONE of the record's
// ImppAddresses and SocialProfiles slices for vCard 3.0/4.0 export. The record
// shares its slice backing arrays with Contact.Card; mutating in place would
// corrupt the stored/cached contact. The input record's Card is replaced with
// cloned slices carrying the resolved values, while the original Contact.Card
// stays byte-identical.
func ApplyLinkTypesToVCardRecord(rec *contactmodel.Record, types []LinkFieldType) {
	if rec == nil {
		return
	}
	rec.Card.ImppAddresses = applyLinkTypesToOnlineServices(rec.Card.ImppAddresses, types)
	rec.Card.SocialProfiles = applyLinkTypesToOnlineServices(rec.Card.SocialProfiles, types)
}

func applyLinkTypesToOnlineServices(rows []contactmodel.OnlineService, types []LinkFieldType) []contactmodel.OnlineService {
	if rows == nil {
		return nil
	}
	out := append([]contactmodel.OnlineService(nil), rows...)
	for i := range out {
		os := &out[i]
		if os.URI == "" && os.User == "" {
			continue
		}
		if !onlineurl.IsBlank(os.URI) {
			if onlineurl.IsAbsoluteSafeURI(os.URI) {
				continue
			}
			if onlineurl.HasDisallowedScheme(os.URI) {
				// Never emit the unsafe URI; if a usable user handle + template
				// exists, resolve that instead so the row is not lost.
				if strings.TrimSpace(os.User) != "" {
					probe := *os
					probe.URI = ""
					if resolved, ok := ResolveOnlineServiceURL(probe, types); ok {
						os.URI = resolved
					}
				}
				continue
			}
			// Non-absolute uri: a scheme-less URL becomes https://<uri>
			// and keeps User unchanged, even when a user is set.
			if normalized, ok := onlineurl.NormalizeSchemelessURL(os.URI); ok {
				os.URI = normalized
				continue
			}
			if onlineurl.IsSchemelessURL(os.URI) {
				// Matches the scheme-less pattern but failed the safe-URL
				// check: leave the row unchanged for the text fallback.
				continue
			}
			// Only a bare handle with no user treats the uri as the handle.
			if strings.TrimSpace(os.User) == "" {
				handle := strings.TrimSpace(os.URI)
				if resolved, ok := ResolveOnlineServiceURL(*os, types); ok {
					os.URI = resolved
					os.User = handle
				}
			}
			continue
		}
		// uri empty, user set: resolve from the canonical user handle.
		if strings.TrimSpace(os.User) != "" {
			if resolved, ok := ResolveOnlineServiceURL(*os, types); ok {
				os.URI = resolved
			}
		}
	}
	return out
}

// LoadLinkFieldTypesForExport loads the user's live LinkFieldTypes ordered by
// position, one query per export request / address-book listing. Defaults are
// seeded lazily on first list, so a user with no rows at all (live or
// soft-deleted) gets LinkFieldTypeDefaults; a user who soft-deleted every row
// gets none, preserving that choice.
func LoadLinkFieldTypesForExport(db *gorm.DB, userID uint) []LinkFieldType {
	if db == nil {
		return append([]LinkFieldType(nil), LinkFieldTypeDefaults...)
	}
	types, err := loadLinkFieldTypes(db, userID)
	if err != nil {
		logger.Warn().Err(err).Uint("user_id", userID).Msg("LoadLinkFieldTypesForExport: failed to load link field types")
		return nil
	}
	return types
}

// loadLinkFieldTypes is LoadLinkFieldTypesForExport for a caller that must not
// carry on after a failed read.
func loadLinkFieldTypes(db *gorm.DB, userID uint) ([]LinkFieldType, error) {
	var all []LinkFieldType
	if err := db.Unscoped().Where("user_id = ?", userID).Order("position ASC, name ASC").Find(&all).Error; err != nil {
		return nil, err
	}
	if len(all) == 0 {
		return append([]LinkFieldType(nil), LinkFieldTypeDefaults...), nil
	}
	live := make([]LinkFieldType, 0, len(all))
	for _, t := range all {
		if !t.DeletedAt.Valid {
			live = append(live, t)
		}
	}
	return live, nil
}
