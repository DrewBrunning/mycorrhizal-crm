// Command gormerrcheck runs the internal/lint/gormerr analyzer: it reports
// GORM finisher calls (Create, Save, Updates, Delete, First, Find, Exec, ...)
// whose *gorm.DB result — and so its .Error — is discarded (CLAUDE.md
// backend trap #4). errcheck cannot see these because GORM returns *gorm.DB,
// not error.
//
//	cd backend && go run ./cmd/gormerrcheck ./...
//
// Test files are skipped except in controllers and services: a bare Create seed in
// controllers (issue #3477) leaves the request under test a route-not-found 404,
// and a discarded Count/Find/First result in either makes a failed read look
// like "no rows" (issue #3478). CI runs it in unit-tests.yml's backend-checks
// job; the pre-commit hook runs it for staged backend/ files.
package main

import (
	"mycorrhizal/internal/lint/gormerr"

	"golang.org/x/tools/go/analysis/singlechecker"
)

func main() { singlechecker.Main(gormerr.Analyzer) } // # pragma: no cover — singlechecker.Main parses os.Args and calls os.Exit itself; the analyzer logic it drives is tested directly in internal/lint/gormerr
