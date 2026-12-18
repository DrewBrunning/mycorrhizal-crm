package compatci

import (
	"encoding/json"
	"regexp"
	"sort"
	"strings"
	"testing"

	apperrors "mycorrhizal/errors"
)

// webLocaleFiles are the five locale files every web key must exist in
// (frontend/src/i18n/locales, CLAUDE.md "all five locale files").
var webLocaleFiles = []string{"en", "de", "es", "fr", "it", "nl"}

var webPlaceholder = regexp.MustCompile(`\{\{\s*([A-Za-z_][A-Za-z0-9_]*)\s*\}\}`)

// webPluralSuffix matches i18next's plural forms. A count-bearing reason is a
// family (errors.reason.<code>_one/_other/_many) rather than one base key.
var webPluralSuffix = regexp.MustCompile(`_(zero|one|two|few|many|other)$`)

func webBaseReason(name string) string { return webPluralSuffix.ReplaceAllString(name, "") }

// TestWebErrorReasonsMatchBackendRegistry pins the web client's error reason
// strings (ADR 0038, issue #2096) to apperrors.ReasonCodes(): every registered
// code has an errors.reason.<code> string or plural family in every locale, its
// {{name}} placeholders are exactly the registry's params, and no
// errors.reason.* key exists that the registry does not declare.
func TestWebErrorReasonsMatchBackendRegistry(t *testing.T) {
	for _, lang := range webLocaleFiles {
		raw := readRepoFile(t, "../../../frontend/src/i18n/locales/"+lang+".json")
		var doc struct {
			Errors struct {
				Reason map[string]string `json:"reason"`
			} `json:"errors"`
		}
		if err := json.Unmarshal([]byte(raw), &doc); err != nil {
			t.Fatalf("%s.json: %v", lang, err)
		}
		reasons := doc.Errors.Reason

		declared := map[string]bool{}
		for _, code := range apperrors.ReasonCodes() {
			declared[string(code)] = true
		}
		for _, code := range apperrors.ReasonCodes() {
			name := string(code)
			tpl, params, ok := apperrors.ReasonSpecFor(code)
			if !ok {
				t.Fatalf("ReasonSpecFor(%s): not registered", name)
			}
			texts, plural, present := webReasonTexts(reasons, declared, name)
			if !present {
				t.Errorf("%s.json: missing errors.reason.%s", lang, name)
				continue
			}
			if plural {
				for _, suffix := range []string{"_one", "_other"} {
					if _, ok := reasons[name+suffix]; !ok {
						t.Errorf("%s.json: errors.reason.%s is a plural family missing %s", lang, name, suffix)
					}
				}
			}
			want := append([]string(nil), params...)
			sort.Strings(want)
			for _, text := range texts {
				got := placeholderNames(text)
				sort.Strings(got)
				if strings.Join(want, ",") != strings.Join(got, ",") {
					t.Errorf("%s.json: errors.reason.%s placeholders %v, registry params %v", lang, name, got, want)
				}
			}
			if lang == "en" && !plural {
				// The English string is the template the server renders: with
				// {{name}} written back as {name}, it must equal the registry text.
				// Plural families cannot match a single registry template, so
				// they are checked by their placeholder sets above.
				if normalized := webPlaceholder.ReplaceAllString(texts[0], "{${1}}"); normalized != tpl {
					t.Errorf("en.json: errors.reason.%s is %q, registry template is %q", name, normalized, tpl)
				}
			}
		}
		for name := range reasons {
			if declared[name] {
				continue
			}
			// A plural form is valid when its base is a registered reason; a
			// reason code that itself ends in _one/_other (e.g.
			// auth_passkey_removal_verify_other) is caught by declared[name].
			if base := webBaseReason(name); base != name && declared[base] {
				continue
			}
			t.Errorf("%s.json: errors.reason.%s is not in the backend registry", lang, name)
		}
	}
}

// webReasonTexts returns the translated forms for a reason: the direct key, or
// every plural sibling when the reason is stored as an i18next plural family.
func webReasonTexts(reasons map[string]string, declared map[string]bool, name string) ([]string, bool, bool) {
	if text, ok := reasons[name]; ok {
		return []string{text}, false, true
	}
	var texts []string
	for key, text := range reasons {
		if declared[key] || webBaseReason(key) != name {
			continue
		}
		texts = append(texts, text)
	}
	sort.Strings(texts)
	return texts, len(texts) > 0, len(texts) > 0
}

func placeholderNames(s string) []string {
	seen := map[string]bool{}
	var out []string
	for _, m := range webPlaceholder.FindAllStringSubmatch(s, -1) {
		if !seen[m[1]] {
			seen[m[1]] = true
			out = append(out, m[1])
		}
	}
	sort.Strings(out)
	return out
}
