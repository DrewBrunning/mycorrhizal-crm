package controllers

import (
	"go/ast"
	"go/parser"
	"go/token"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
)

// TestMCPRecordedReasonCodesCoverToolPaths keeps mcpRecordedReasonCodes in
// step with the codes the backend actually records (issue #3742):
//   - every MCP-local reason constant and every mcpRefusedf reason in the
//     controllers package is in the set;
//   - every apperrors reason code attached (WithReason or a default-reason
//     constructor) in the services and idempotency paths the MCP tools call is
//     in the set.
//
// Adding a new code therefore fails here, and the client contract test in
// internal/compatci fails until both clients and all five locales map it.
func TestMCPRecordedReasonCodesCoverToolPaths(t *testing.T) {
	inSet := map[string]bool{}
	for _, code := range mcpRecordedReasonCodes {
		inSet[code] = true
	}

	consts := map[string]string{}
	scanConstStrings(t, "mcp_call_recorder.go", "MCPReason", consts)
	for name, value := range consts {
		if !inSet[value] {
			t.Errorf("MCP-local constant %s (%q) is missing from mcpRecordedReasonCodes", name, value)
		}
	}
	if !inSet[MCPReasonScope] {
		t.Errorf("MCPReasonScope (%q) is missing from mcpRecordedReasonCodes", MCPReasonScope)
	}

	// Every mcpRefusedf call in production controllers code must pass a known
	// reason (literal, MCPReason constant, or MCPReasonScope). mcpInvalidf and
	// mcpErrorf classify to invalid_arguments/tool_error, already in the set.
	entries, err := os.ReadDir(".")
	if err != nil {
		t.Fatalf("reading controllers dir: %v", err)
	}
	for _, entry := range entries {
		name := entry.Name()
		if entry.IsDir() || !strings.HasSuffix(name, ".go") || strings.HasSuffix(name, "_test.go") {
			continue
		}
		file := parseGoFile(t, name)
		ast.Inspect(file, func(n ast.Node) bool {
			call, ok := n.(*ast.CallExpr)
			if !ok {
				return true
			}
			ident, ok := call.Fun.(*ast.Ident)
			if !ok || ident.Name != "mcpRefusedf" || len(call.Args) == 0 {
				return true
			}
			reason := resolveReasonArg(t, call.Args[0], consts)
			if reason != "" && !inSet[reason] {
				t.Errorf("%s: mcpRefusedf reason %q is missing from mcpRecordedReasonCodes", name, reason)
			}
			return true
		})
	}

	// apperrors codes that can flow through mcpToolErrorFromApp. Scan the
	// shared service and idempotency files the served MCP tools call.
	reasonValues := map[string]string{}
	scanConstStrings(t, "../errors/reasons.go", "Reason", reasonValues)
	defaultConstructors := map[string]string{
		"ErrIdempotencyKeyReused":         reasonValue(reasonValues, "ReasonCommonIdempotencyKeyReused"),
		"ErrIdempotencyInProgress":        reasonValue(reasonValues, "ReasonCommonRequestInProgress"),
		"ErrIdempotencyResultUnavailable": reasonValue(reasonValues, "ReasonCommonRequestResultUnavailable"),
	}
	// Reason codes in the scanned files that MCP tools cannot reach, each with
	// the reason they stay out of the recorded set.
	notReachable := map[string]string{
		"ReasonAccountAttachmentQuotaReached": "MCP write tools do not upload attachments or images",
	}
	reachable := []string{
		"../services/contact_record_write.go",
		"../services/contact_write.go",
		"../services/note_write.go",
		"../services/activity_write.go",
		"../services/conditional_write.go",
		"../services/user_quota.go",
		"../internal/idempotency/idempotency.go",
	}
	for _, path := range reachable {
		file := parseGoFile(t, path)
		ast.Inspect(file, func(n ast.Node) bool {
			call, ok := n.(*ast.CallExpr)
			if !ok {
				return true
			}
			switch fun := call.Fun.(type) {
			case *ast.SelectorExpr:
				if fun.Sel.Name == "WithReason" && len(call.Args) > 0 {
					if sel, ok := call.Args[0].(*ast.SelectorExpr); ok {
						if _, skip := notReachable[sel.Sel.Name]; skip {
							return true
						}
						if code, ok := reasonValues[sel.Sel.Name]; ok && !inSet[code] {
							t.Errorf("%s: WithReason(%s) (%q) is missing from mcpRecordedReasonCodes", path, sel.Sel.Name, code)
						}
					}
				}
			case *ast.Ident:
				if code, ok := defaultConstructors[fun.Name]; ok && !inSet[code] {
					t.Errorf("%s: %s default reason (%q) is missing from mcpRecordedReasonCodes", path, fun.Name, code)
				}
			}
			return true
		})
	}
}

func resolveReasonArg(t *testing.T, expr ast.Expr, consts map[string]string) string {
	t.Helper()
	switch e := expr.(type) {
	case *ast.BasicLit:
		if e.Kind != token.STRING {
			return ""
		}
		value, err := strconv.Unquote(e.Value)
		if err != nil {
			t.Fatalf("unquoting reason literal %s: %v", e.Value, err)
		}
		return value
	case *ast.Ident:
		if e.Name == "MCPReasonScope" {
			return MCPReasonScope
		}
		if value, ok := consts[e.Name]; ok {
			return value
		}
		t.Errorf("cannot resolve mcpRefusedf reason argument %s; add it to the contract scan or use a constant", e.Name)
	}
	return ""
}

func parseGoFile(t *testing.T, path string) *ast.File {
	t.Helper()
	file, err := parser.ParseFile(token.NewFileSet(), filepath.Clean(path), nil, 0)
	if err != nil {
		t.Fatalf("parsing %s: %v", path, err)
	}
	return file
}

func scanConstStrings(t *testing.T, path, prefix string, out map[string]string) {
	t.Helper()
	file := parseGoFile(t, path)
	ast.Inspect(file, func(n ast.Node) bool {
		spec, ok := n.(*ast.ValueSpec)
		if !ok {
			return true
		}
		for i, ident := range spec.Names {
			if !strings.HasPrefix(ident.Name, prefix) || i >= len(spec.Values) {
				continue
			}
			lit, ok := spec.Values[i].(*ast.BasicLit)
			if !ok || lit.Kind != token.STRING {
				continue
			}
			value, err := strconv.Unquote(lit.Value)
			if err != nil {
				t.Fatalf("unquoting %s in %s: %v", ident.Name, path, err)
			}
			out[ident.Name] = value
		}
		return true
	})
}

func reasonValue(values map[string]string, name string) string {
	value, ok := values[name]
	if !ok {
		panic("reason constant not found: " + name)
	}
	return value
}
