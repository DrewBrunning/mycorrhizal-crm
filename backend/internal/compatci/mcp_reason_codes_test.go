package compatci

import (
	"encoding/json"
	"regexp"
	"sort"
	"strings"
	"testing"

	"mycorrhizal/controllers"
)

// TestMCPRecordedReasonCodesAreMappedByClients pins both assistant-activity
// reason maps (web reasonText, Android mcpReasonLabelRes) and all five locales
// on each platform to the backend's recorded set (issue #3742), so a new MCP
// reason code cannot silently fall back to "Reason code: <code>".
func TestMCPRecordedReasonCodesAreMappedByClients(t *testing.T) {
	backend := map[string]bool{}
	for _, code := range controllers.MCPRecordedReasonCodes() {
		if code == "" {
			t.Fatal("MCPRecordedReasonCodes contains an empty code")
		}
		if backend[code] {
			t.Errorf("MCPRecordedReasonCodes repeats %q", code)
		}
		backend[code] = true
	}
	if len(backend) == 0 {
		t.Fatal("MCPRecordedReasonCodes is empty")
	}

	// Web: reasonText must switch on every backend code and no others.
	webSrc := readRepoFile(t, "../../../frontend/src/components/AssistantActivitySettings.tsx")
	webFn := regexp.MustCompile(`(?s)export function reasonText\(.*?\n\}`).FindString(webSrc)
	if webFn == "" {
		t.Fatal("reasonText not found in AssistantActivitySettings.tsx")
	}
	webCases := map[string]bool{}
	for _, m := range regexp.MustCompile(`case\s+'([a-z0-9_]+)'\s*:\s*\n\s*return t\('assistantActivity\.reason\.([a-z0-9_]+)'\)`).FindAllStringSubmatch(webFn, -1) {
		if m[1] != m[2] {
			t.Errorf("web reasonText maps %q to assistantActivity.reason.%s; key must match the code", m[1], m[2])
		}
		webCases[m[1]] = true
	}
	assertSameReasonSet(t, "web reasonText cases", webCases, backend)

	// Android: mcpReasonLabelRes must cover every backend code and no others.
	androidSrc := readRepoFile(t, androidTreeRel+"/feature/settings/src/main/kotlin/com/mycorrhizal/crm/feature/settings/AssistantActivityFormat.kt")
	androidFn := regexp.MustCompile(`(?s)internal fun mcpReasonLabelRes\(.*?\n\}`).FindString(androidSrc)
	if androidFn == "" {
		t.Fatal("mcpReasonLabelRes not found in AssistantActivityFormat.kt")
	}
	androidCases := map[string]bool{}
	for _, m := range regexp.MustCompile(`"([a-z0-9_]+)"\s*->\s*R\.string\.assistant_activity_reason_([a-z0-9_]+)`).FindAllStringSubmatch(androidFn, -1) {
		if m[1] != m[2] {
			t.Errorf("Android mcpReasonLabelRes maps %q to assistant_activity_reason_%s; resource must match the code", m[1], m[2])
		}
		androidCases[m[1]] = true
	}
	assertSameReasonSet(t, "Android mcpReasonLabelRes cases", androidCases, backend)

	// Web locales: every code has its own translated key under
	// assistantActivity.reason, and no extra code keys linger.
	for _, lang := range webLocaleFiles {
		raw := readRepoFile(t, "../../../frontend/src/i18n/locales/"+lang+".json")
		var doc struct {
			AssistantActivity struct {
				Reason map[string]string `json:"reason"`
			} `json:"assistantActivity"`
		}
		if err := json.Unmarshal([]byte(raw), &doc); err != nil {
			t.Fatalf("%s.json: %v", lang, err)
		}
		for code := range backend {
			if strings.TrimSpace(doc.AssistantActivity.Reason[code]) == "" {
				t.Errorf("%s.json: missing assistantActivity.reason.%s", lang, code)
			}
		}
		for key := range doc.AssistantActivity.Reason {
			if key == "label" || key == "unknown" {
				continue
			}
			if !backend[key] {
				t.Errorf("%s.json: assistantActivity.reason.%s is not in MCPRecordedReasonCodes()", lang, key)
			}
		}
	}

	// Android locales: every code has a string resource, and no extra
	// assistant_activity_reason_* code resources linger.
	for _, file := range androidStringsFiles {
		xml := readRepoFile(t, androidTreeRel+"/core/ui/src/main/res/"+file)
		for code := range backend {
			name := "assistant_activity_reason_" + code
			text, ok := androidStringValue(xml, name)
			if !ok || strings.TrimSpace(text) == "" {
				t.Errorf("%s: missing or empty <string name=%q>", file, name)
			}
		}
		for _, m := range regexp.MustCompile(`<string name="assistant_activity_reason_([a-z0-9_]+)"`).FindAllStringSubmatch(xml, -1) {
			if m[1] == "unknown" {
				continue
			}
			if !backend[m[1]] {
				t.Errorf("%s: assistant_activity_reason_%s is not in MCPRecordedReasonCodes()", file, m[1])
			}
		}
	}
}

func assertSameReasonSet(t *testing.T, what string, got, want map[string]bool) {
	t.Helper()
	var missing, extra []string
	for code := range want {
		if !got[code] {
			missing = append(missing, code)
		}
	}
	for code := range got {
		if !want[code] {
			extra = append(extra, code)
		}
	}
	sort.Strings(missing)
	sort.Strings(extra)
	if len(missing) > 0 {
		t.Errorf("%s missing backend reason codes: %v", what, missing)
	}
	if len(extra) > 0 {
		t.Errorf("%s has codes not in MCPRecordedReasonCodes(): %v", what, extra)
	}
}
