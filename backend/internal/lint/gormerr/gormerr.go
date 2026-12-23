// Package gormerr is a go/analysis pass for CLAUDE.md backend trap #4
// ("check .Error on every db.Updates/db.Save").
//
// GORM's finisher methods (Create, Save, Updates, Delete, First, Find, Exec,
// ...) report failure through the returned *gorm.DB's Error field rather than
// an error result, so errcheck cannot see a dropped error: a bare
//
//	db.Save(&contact)
//
// compiles, passes errcheck, and silently loses a failed write. This pass
// flags a finisher call whose *gorm.DB result is discarded:
//
//   - as an expression statement (`db.Save(&x)`),
//   - assigned only to blank identifiers (`_ = db.Save(&x)`),
//   - in a defer or go statement (`defer db.Delete(&x)`).
//
// Reading the result in any way (`.Error`, `.RowsAffected`, passing it on,
// assigning it to a variable) is not flagged. An explicit `_ = db.X().Error`
// is a visible, reviewable decision to drop the error and is also not
// flagged.
//
// Test files are skipped outside the package directories listed in
// testFileFinishers. There, the read finishers in queryFinishers are enforced
// too: a discarded Count/Find/First error reads as "no rows", so an assertion
// on the result passes for the wrong reason (issue #3478).
package gormerr

import (
	"go/ast"
	"go/types"
	"path/filepath"
	"strings"

	"golang.org/x/tools/go/analysis"
	"golang.org/x/tools/go/analysis/passes/inspect"
	"golang.org/x/tools/go/ast/inspector"
)

const gormPkgPath = "gorm.io/gorm"

// finishers are the *gorm.DB methods that execute SQL and return *gorm.DB,
// so their error lives only in the returned value's Error field. Chain
// builders (Where, Model, Select, Raw, ...) are deliberately absent: they run
// nothing, and a discarded builder is not an error-handling bug. Rollback /
// RollbackTo are absent too — they run on a path that is already failing and
// whose own error has nothing left to protect. Methods returning a plain
// error (Transaction, ScanRows, Rows, Association.*) are errcheck's job.
var finishers = map[string]bool{
	"Commit":          true,
	"Count":           true,
	"Create":          true,
	"CreateInBatches": true,
	"Delete":          true,
	"Exec":            true,
	"Find":            true,
	"FindInBatches":   true,
	"First":           true,
	"FirstOrCreate":   true,
	"FirstOrInit":     true,
	"Last":            true,
	"Pluck":           true,
	"Save":            true,
	"Scan":            true,
	"Take":            true,
	"Update":          true,
	"UpdateColumn":    true,
	"UpdateColumns":   true,
	"Updates":         true,
}

// Analyzer reports GORM finisher calls whose *gorm.DB result (and so its
// Error) is discarded.
var Analyzer = &analysis.Analyzer{
	Name:     "gormerr",
	Doc:      "report GORM finisher calls (Create, Save, Updates, Delete, First, Find, Exec, ...) whose *gorm.DB result — and so its .Error — is discarded",
	Requires: []*analysis.Analyzer{inspect.Analyzer},
	Run:      run,
}

func run(pass *analysis.Pass) (any, error) {
	insp := pass.ResultOf[inspect.Analyzer].(*inspector.Inspector)
	nodeFilter := []ast.Node{
		(*ast.ExprStmt)(nil),
		(*ast.AssignStmt)(nil),
		(*ast.DeferStmt)(nil),
		(*ast.GoStmt)(nil),
	}
	insp.Preorder(nodeFilter, func(n ast.Node) {
		allowed := finishers
		if filename := pass.Fset.Position(n.Pos()).Filename; strings.HasSuffix(filename, "_test.go") {
			var ok bool
			allowed, ok = testFileFinishers[filepath.Base(filepath.Dir(filename))]
			if !ok {
				return
			}
		}
		switch stmt := n.(type) {
		case *ast.ExprStmt:
			check(pass, stmt.X, "", allowed)
		case *ast.DeferStmt:
			check(pass, stmt.Call, "deferred ", allowed)
		case *ast.GoStmt:
			check(pass, stmt.Call, "go ", allowed)
		case *ast.AssignStmt:
			if len(stmt.Rhs) != 1 {
				return
			}
			for _, lhs := range stmt.Lhs {
				if id, ok := lhs.(*ast.Ident); !ok || id.Name != "_" {
					return
				}
			}
			check(pass, stmt.Rhs[0], "blank-assigned ", allowed)
		}
	})
	return nil, nil
}

// queryFinishers are the read finishers whose discarded error is
// indistinguishable from "no rows" in an assertion. They are enforced in the
// test files of the packages below (issue #3478).
var queryFinishers = map[string]bool{
	"Count": true,
	"Find":  true,
	"First": true,
}

// controllerFinishers is queryFinishers plus Create: a bare Create seed in a
// controller test silently leaves the row's id empty and turns the request
// under test into a route-not-found 404 that can pass for the wrong reason
// (issue #3477).
var controllerFinishers = map[string]bool{
	"Create": true,
	"Count":  true,
	"Find":   true,
	"First":  true,
}

// testFileFinishers lists, per package directory, the finisher set enforced in
// its _test.go files. A directory absent here keeps the historical test-file
// exemption.
var testFileFinishers = map[string]map[string]bool{
	"controllers": controllerFinishers,
	"services":    queryFinishers,
}

func check(pass *analysis.Pass, expr ast.Expr, kind string, allowed map[string]bool) {
	call, ok := ast.Unparen(expr).(*ast.CallExpr)
	if !ok {
		return
	}
	sel, ok := ast.Unparen(call.Fun).(*ast.SelectorExpr)
	if !ok {
		return
	}
	fn, ok := pass.TypesInfo.Uses[sel.Sel].(*types.Func)
	if !ok || !allowed[fn.Name()] || !isGormDBMethod(fn) {
		return
	}
	pass.Reportf(call.Pos(), "%sresult of (*gorm.DB).%s is discarded: its .Error is never checked (CLAUDE.md backend trap #4)", kind, fn.Name())
}

// isGormDBMethod reports whether fn is a method of *gorm.DB returning *gorm.DB.
func isGormDBMethod(fn *types.Func) bool {
	sig, ok := fn.Type().(*types.Signature)
	if !ok || sig.Recv() == nil {
		return false
	}
	if !isGormDBPtr(sig.Recv().Type()) {
		return false
	}
	return sig.Results().Len() == 1 && isGormDBPtr(sig.Results().At(0).Type())
}

func isGormDBPtr(t types.Type) bool {
	ptr, ok := types.Unalias(t).(*types.Pointer)
	if !ok {
		return false
	}
	named, ok := types.Unalias(ptr.Elem()).(*types.Named)
	if !ok {
		return false
	}
	obj := named.Obj()
	return obj.Name() == "DB" && obj.Pkg() != nil && obj.Pkg().Path() == gormPkgPath
}
