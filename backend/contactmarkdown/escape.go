package contactmarkdown

import (
	"strings"
	"unicode"
)

// Markdown-injection safety (issue #3154): every user-authored value passes
// through inline or block before it reaches the document, so a value that
// contains Markdown (a heading, emphasis, a link, a table pipe, raw HTML, a
// code fence) renders as literal text instead of restructuring the
// document. Values are never rendered as Markdown links or images; URLs and
// addresses are written as escaped plain text.

var inlineEscaper = strings.NewReplacer(
	`\`, `\\`,
	"`", "\\`",
	"*", `\*`,
	"_", `\_`,
	"[", `\[`,
	"]", `\]`,
	"<", `\<`,
	">", `\>`,
	"|", `\|`,
	"~", `\~`,
	"&", `\&`,
)

// cleanText drops control characters (other than newline and tab) and the
// Unicode bidirectional override/isolate marks, which can visually reorder
// surrounding text, and normalizes CRLF/CR to LF.
func cleanText(s string) string {
	s = strings.ReplaceAll(s, "\r\n", "\n")
	s = strings.ReplaceAll(s, "\r", "\n")
	return strings.Map(func(r rune) rune {
		switch {
		case r == '\n' || r == '\t':
			return r
		case r >= 0x202A && r <= 0x202E, r >= 0x2066 && r <= 0x2069:
			return -1
		case unicode.IsControl(r):
			return -1
		}
		return r
	}, s)
}

// inline renders a value on a single line: every whitespace run (including
// newlines) collapses to one space and Markdown punctuation is escaped.
func inline(s string) string {
	return inlineEscaper.Replace(strings.Join(strings.Fields(cleanText(s)), " "))
}

// leadInline is inline for a value that begins a line (a heading, or the
// text right after a "- " bullet marker): a leading block marker -- heading,
// list, setext underline, ordered-list number -- is escaped so the value
// cannot turn its own line into a different block.
func leadInline(s string) string { return escapeLineStart(inline(s)) }

// block renders a possibly multi-line value that follows a label on its
// first line (for example "- **Label:** value"). Lines are joined with a
// hard break and a two-space continuation indent so the value stays inside
// its bullet; every continuation line has a leading block marker escaped.
func block(s string) string { return blockValue(s, false) }

// blockLead is block for a value whose first line also begins a line.
func blockLead(s string) string { return blockValue(s, true) }

func blockValue(s string, escapeFirst bool) string {
	var sb strings.Builder
	paragraphBreak := false
	for _, line := range strings.Split(strings.TrimSpace(cleanText(s)), "\n") {
		line = strings.TrimSpace(line)
		if line == "" {
			paragraphBreak = true
			continue
		}
		if sb.Len() > 0 {
			if paragraphBreak {
				sb.WriteString("\n\n  ")
			} else {
				sb.WriteString("  \n  ")
			}
		}
		paragraphBreak = false
		line = inlineEscaper.Replace(line)
		if sb.Len() > 0 || escapeFirst {
			line = escapeLineStart(line)
		}
		sb.WriteString(line)
	}
	return sb.String()
}

func escapeLineStart(line string) string {
	if line == "" {
		return line
	}
	switch line[0] {
	case '#', '-', '+', '=':
		return `\` + line
	}
	i := 0
	for i < len(line) && line[i] >= '0' && line[i] <= '9' {
		i++
	}
	if i > 0 && i < len(line) && (line[i] == '.' || line[i] == ')') {
		return line[:i] + `\` + line[i:]
	}
	return line
}
