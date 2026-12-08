package controllers

import (
	"fmt"
	"net/http"
	"net/url"
	"strings"
	"unicode"
	"unicode/utf8"

	"github.com/gin-gonic/gin"
	"gorm.io/gorm"

	"mycorrhizal/logger"
	"mycorrhizal/services"
)

// ExportContactMarkdown serves GET /api/v1/contacts/:id/export.md (issue
// #3154): one contact as a self-contained Markdown document, in the reader's
// language, for hand-off to a person or an assistant.
//
// Ownership: the contact is resolved through the user-scoped resolver, so a
// contact of another account, a soft-deleted one, or an unknown id is a 404
// that produces no body and no audit row. A shared contact is not reachable
// here at all (the route resolves only the caller's own contacts).
//
// Sensitivity follows the shared outward-copy rule: private/secret rows are
// excluded in the query unless the caller sends ?include_sensitive=true
// (true or 1) -- the same flag every query surface uses. The web client sends
// it for the owner's own download; the flag is documented on the route, not
// inferred. Share links deliberately never reach this handler.
//
// A successful export is written to the operator log (contact id and scope,
// never the document or any name). The user-visible audit journal entry is a
// deliberate follow-up: it needs an audit_events operation CHECK migration
// (as 000036/000081/000092/000099 did), which this change does not take on.
func ExportContactMarkdown(c *gin.Context) {
	db := c.MustGet("db").(*gorm.DB)
	userID, ok := currentUserID(c)
	if !ok {
		return
	}
	contact, ok := resolveOwnedContactByID(c, db, userID, c.Param("id"))
	if !ok {
		return
	}
	include := includeSensitiveRequested(c)

	doc, err := services.BuildContactMarkdown(db, userID, contact, currentConfig(c).ProfilePhotoDir, services.MarkdownCeilingForRESTFlag(include))
	if err != nil {
		abortExportError(c, logger.FromContext(c), "export:markdown", exportCatDatabase, "Failed to build the contact Markdown export", err)
		return
	}

	logger.FromContext(c).Info().
		Uint("contact_id", contact.ID).
		Bool("include_sensitive", include).
		Msg("Contact Markdown export completed")

	body := []byte(doc.Markdown)
	c.Header("Content-Disposition", markdownContentDisposition(doc.DisplayName))
	c.Header("Content-Language", doc.Language)
	c.Header("Cache-Control", "no-store")
	c.Header("Content-Length", fmt.Sprintf("%d", len(body)))
	c.Data(http.StatusOK, "text/markdown; charset=utf-8", body)
}

// markdownFilenameStem turns a display name into a name every common
// filesystem accepts: path separators and characters Windows refuses become
// "-", control characters are dropped, leading dots/spaces and trailing dots/
// spaces are trimmed (no hidden files, no "..", no trailing-dot loss on
// Windows), Windows device names are prefixed, and the result is capped at
// 80 bytes on a rune boundary. An empty result becomes "contact".
func markdownFilenameStem(name string) string {
	var sb strings.Builder
	for _, r := range name {
		switch {
		case unicode.IsSpace(r):
			sb.WriteRune(' ')
		case unicode.IsControl(r), r >= 0x202A && r <= 0x202E, r >= 0x2066 && r <= 0x2069:
		case strings.ContainsRune(`/\:*?"<>|`, r):
			sb.WriteRune('-')
		default:
			sb.WriteRune(r)
		}
	}
	stem := strings.Join(strings.Fields(sb.String()), " ")
	stem = strings.Trim(stem, ". -")
	for len(stem) > 80 {
		_, size := utf8.DecodeLastRuneInString(stem)
		stem = stem[:len(stem)-size]
	}
	stem = strings.Trim(stem, ". -")
	if stem == "" {
		return "contact"
	}
	base := strings.ToUpper(strings.SplitN(stem, ".", 2)[0])
	switch base {
	case "CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
		"LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9":
		return "contact-" + stem
	}
	return stem
}

// markdownContentDisposition builds an attachment header with an ASCII
// fallback filename and the full UTF-8 name in filename* (RFC 6266/8187).
func markdownContentDisposition(displayName string) string {
	stem := markdownFilenameStem(displayName)
	full := stem + ".md"
	var ascii strings.Builder
	for _, r := range stem {
		if r < 0x80 && r >= 0x20 && r != '"' && r != '\\' && r != '%' {
			ascii.WriteRune(r)
		} else {
			ascii.WriteRune('_')
		}
	}
	fallback := strings.Trim(ascii.String(), " _")
	if fallback == "" {
		fallback = "contact"
	}
	return fmt.Sprintf(`attachment; filename="%s.md"; filename*=UTF-8''%s`, fallback, url.PathEscape(full))
}
