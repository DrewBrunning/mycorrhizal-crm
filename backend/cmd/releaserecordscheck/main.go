// Command releaserecordscheck fails when the tree lacks the records of a
// tagged release: the CHANGELOG.md section, the removal of the shipped
// changelog.d/ fragments, the schema dump and SupportedReleases entry, and the
// ASVS and adversarial-delta rows (issues #4589, #4608). Run it on main, or on a pull
// request into main, in a checkout that has the tags. Restore procedure:
// docs/development/release-gates.md.
//
// Exit status 0: clean. 1: records are missing, one finding per line.
// 2: bad usage, or the check could not run.
package main

import (
	"context"
	"flag"
	"fmt"
	"io"
	"os"

	"mycorrhizal/internal/releaserecords"
	"mycorrhizal/internal/schemafixture"
)

func main() { // # pragma: no cover — thin os.Exit wrapper over run
	os.Exit(run(context.Background(), os.Args[1:], os.Stdout, os.Stderr))
}

func run(ctx context.Context, args []string, stdout, stderr io.Writer) int {
	fs := flag.NewFlagSet("releaserecordscheck", flag.ContinueOnError)
	fs.SetOutput(stderr)
	root := fs.String("root", "..", "repository root")
	if err := fs.Parse(args); err != nil {
		return 2
	}
	findings, err := releaserecords.Check(ctx, *root, schemafixture.SupportedReleases)
	if err != nil {
		fmt.Fprintln(stderr, "releaserecordscheck:", err)
		return 2
	}
	for _, f := range findings {
		fmt.Fprintln(stdout, f)
	}
	if len(findings) > 0 {
		fmt.Fprintln(stderr, "releaserecordscheck: restore the records from the tag; see docs/development/release-gates.md, \"Patch-release records on main\".")
		return 1
	}
	fmt.Fprintln(stdout, "releaserecordscheck: every tagged release is recorded")
	return 0
}
