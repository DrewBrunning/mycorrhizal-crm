// Package mutationscope defines the Go mutation-testing scope for the
// safety-critical backend paths that issue #915 found uncovered: migration/
// upgrade, backup/restore, delete cascade, import/export, and data-integrity
// invariants. Mutation testing (gremlins) proves the test suite would notice
// a planted bug in these paths, which line coverage cannot — a line can be
// executed by an assertion-free test and still read 100% covered.
//
// atrest, database, vcard3, vcard4 and jscontact are already isolated
// packages, so their scopes mutate the whole package. Delete cascade
// (controllers) and import (services) live inside much larger packages, so
// their scopes name specific files and every other source file in the
// package is excluded. gremlins' --exclude-files patterns are Go regexps
// (RE2), which has no negative lookahead to express "everything except
// these files" directly — so the exclude list is generated (cmd/
// genmutationscope) from TargetFiles rather than hand-maintained, and the
// generated-artifact drift test in this package fails if a file is added to
// or removed from controllers/services without regenerating it. Each
// scope's --threshold-efficacy/--threshold-mcover floor is generated into
// the same config from Efficacy/MutantCoverage below, so gremlins itself
// exits non-zero on a regression (go-mutation.yml's per-scope job, not
// report-only).
//
// Switch/case rule: every `switch { case cond: }` in a target file needs a
// direct table test that reaches each clause. Go's cover profile records a
// block for the clause body but not for the case expression itself, so a
// comparison mutant on the `case` line has no covered block to attach to;
// gremlins v0.6.0 therefore reports it NOT COVERED even when the clause ran
// (gremlins#298). v0.7.0+ attributes the case expression to the clause body
// and runs those mutants (gremlins#325), so the table test is what kills them
// once the tool is bumped - and it is the only thing that proves an arm is
// reachable in the meantime. An integration test that happens to pass through
// one arm is not a substitute: a case no table row exercises is an untested
// branch even though `go test -cover` calls the switch covered.
package mutationscope

// Scope is one gremlins mutation-testing target.
type Scope struct {
	// Name identifies the scope: the generated config's basename (under
	// backend/.gremlins/) and the go-mutation.yml matrix leg.
	Name string
	// PackageDir is the package path relative to backend/, e.g. "atrest".
	PackageDir string
	// TargetFiles, when non-empty, restricts mutation to these basenames
	// within PackageDir — every other non-test *.go file in the package is
	// excluded. Empty means the whole package is mutated.
	TargetFiles []string
	// Efficacy is the --threshold-efficacy floor: the minimum percent of
	// covered mutants that must be KILLED (Killed / (Killed+Lived)).
	Efficacy float64
	// MutantCoverage is the --threshold-mcover floor: the minimum percent
	// of mutants that are covered by some test at all.
	MutantCoverage float64
	// Reason records the baseline run this threshold ratchets from and why
	// it sits below the measured number (TestScopesHaveReasons enforces
	// non-empty; a threshold change is a deliberate edit that rewrites it).
	Reason string
}

// Scopes is the complete, hand-authored mutation-testing scope. Adding a
// scope here is the only step needed to add a matrix leg — regenerate the
// exclude-files config (`go run ./cmd/genmutationscope`) and add the same
// Name to go-mutation.yml's matrix (TestWorkflowMatrixMatchesScopes enforces
// they stay in sync).
var Scopes = []Scope{
	{
		Name:           "atrest",
		PackageDir:     "atrest",
		Efficacy:       90,
		MutantCoverage: 80,
		Reason: "baseline 2026-09-15 (workers=4, timeout-coefficient=30, " +
			"fresh test cache — see CLAUDE.md's gremlins-timeout trap): " +
			"76 killed / 2 lived / 12 not covered / 0 timed out (efficacy " +
			"97.4%, mcover 86.7%); floor set below the measured value to " +
			"absorb a weaker CI runner, not because the package is " +
			"expected to regress",
	},
	{
		Name:           "database",
		PackageDir:     "database",
		Efficacy:       85,
		MutantCoverage: 85,
		Reason: "baseline 2026-09-15 (workers=4, timeout-coefficient=30): " +
			"253 killed / 0 lived / 3 not covered / 0 timed out (efficacy " +
			"100.0%, mcover 98.8%); floor set below measured to absorb " +
			"CI-runner timeout variance on this package's real-sqlite tests " +
			"(17m45s locally, all covered mutants killed)",
	},
	{
		Name:           "controllers-delete-cascade",
		PackageDir:     "controllers",
		TargetFiles:    []string{"admin_user_controller.go", "user_delete_cascade.go"},
		Efficacy:       90,
		MutantCoverage: 90,
		Reason: "baseline 2026-09-15 (workers=4, timeout-coefficient=30, " +
			"fresh test cache — see CLAUDE.md's gremlins-timeout trap) on " +
			"DeleteContact/DeleteUser's two canonical cascade-checklist " +
			"files (CLAUDE.md backend trap 6): 229 killed / 0 lived / 5 not " +
			"covered / 0 timed out (efficacy 100.0%, mcover 97.9%); floor " +
			"set below measured to absorb CI-runner timeout variance " +
			"(6m26s locally, all covered mutants killed). Issue #972 " +
			"extracted the shared cascade body itself into " +
			"user_delete_cascade.go (called from admin_user_controller." +
			"go's DeleteUser, now also from user_controller.go's " +
			"DeleteOwnAccount) and added that file here so the checklist " +
			"this scope targets tracks where the mechanics actually " +
			"live; a pure extraction with no behavior change, so the " +
			"floor is carried forward rather than re-measured. Issue #1495 " +
			"moved the contact half of the checklist (contact_controller." +
			"go's deleteContactAssociations) into services/contact_delete." +
			"go behind a declarative registry, so contact_controller.go " +
			"left this scope; its mutation coverage is the " +
			"services-delete-cascade scope below",
	},
	{
		Name:           "services-delete-cascade",
		PackageDir:     "services",
		TargetFiles:    []string{"contact_delete.go"},
		Efficacy:       90,
		MutantCoverage: 90,
		Reason: "baseline 2026-10-06 (issue #1495, workers=4, timeout-" +
			"coefficient=30, cold test cache — see CLAUDE.md's gremlins-" +
			"timeout trap) on the contact delete-cascade registry runner " +
			"(services/contact_delete.go, ADR 0035): 6 killed / 0 lived / " +
			"0 not covered / 0 timed out (efficacy 100.0%, mcover 100.0%); " +
			"floor set at 90 to match controllers-delete-cascade. Few " +
			"mutants because the table list is data, not code — the " +
			"registry's own content is pinned by the completeness, " +
			"mode-vs-model and per-step failure tests, which mutation " +
			"testing cannot see",
	},
	{
		Name:       "services-import",
		PackageDir: "services",
		TargetFiles: []string{
			"import_service.go",
			"import_source.go",
			"import_groupings_service.go",
			"import_custom_field_mapping.go",
			"meerkat_import.go",
			"meerkat_import_session.go",
			"monica_import.go",
			"monica_import_session.go",
			"source_import_session.go",
		},
		Efficacy:       85,
		MutantCoverage: 80,
		Reason: "baseline 2026-09-15 (workers=4, timeout-coefficient=30) on " +
			"the import-source ingestion files (meerkat/monica/generic " +
			"source import + field-mapping + grouping): 727 killed / 0 " +
			"lived / 30 not covered / 0 timed out (efficacy 100.0%, mcover " +
			"96.0%); floor set below measured to absorb CI-runner timeout " +
			"variance on this large, slow-compiling file set (31m41s " +
			"locally, all covered mutants killed)",
	},
	{
		Name:       "services-backfill",
		PackageDir: "services",
		TargetFiles: []string{
			"gift_date_backfill.go",
			"hobby_preference_backfill.go",
		},
		Efficacy:       95,
		MutantCoverage: 90,
		Reason: "baseline 2026-10-24 (issue #1946, workers=4, timeout-" +
			"coefficient=30, cold test cache, gremlins v0.6.0): 62 killed / " +
			"0 lived / 0 not covered / 0 timed out (efficacy 100.0%, mcover " +
			"100.0%, 3m4s). The one-shot v1.5.0 startup rewrites that run " +
			"once and then never again: gift_date_backfill.go normalizes " +
			"pre-#1823 gift instants to UTC calendar days in the reminder " +
			"zone (soft-deleted rows included, ledger-gated), and " +
			"hobby_preference_backfill.go losslessly moves deprecated hobby " +
			"Preferences into Card.PersonalInfo + PersonalInfoMeta (or " +
			"recategorizes dislikes in place). A flipped condition here " +
			"silently rewrites or drops contact data and, because of the " +
			"ledger, never runs again to repair it. Floor set below " +
			"measured to absorb CI-runner timeout variance",
	},
	{
		Name:           "vcard3",
		PackageDir:     "vcard3",
		Efficacy:       86,
		MutantCoverage: 76,
		Reason: "baseline 2026-12-10 (issue #3498, after the #3495/#3496 " +
			"survivor fixes; INVERT_LOGICAL enabled, gremlins v0.6.0, " +
			"workers=4, timeout-coefficient=30, cold test cache; PR #3590): " +
			"237 killed / 28 lived / 69 not covered / 0 timed out (efficacy " +
			"89.43%, mcover 79.34%). Floors ratcheted from 70/60 to about 3 " +
			"points under the measured value per issue #3463 item 3. #3496's " +
			"table tests kill the INVERT_LOGICAL survivors in ORG projection " +
			"suppression, IMPP/SOCIAL companion emission, N-component " +
			"emission, ADR LABEL association, URI detection, group helpers " +
			"and CATEGORIES escape scanning; #3495 adds the direct " +
			"formatDatePartial/parseDatePartial case table. The remaining " +
			"not-covered mutants sit on `case` expressions, which gremlins " +
			"coverage cannot attribute (gremlins#298)",
	},
	{
		Name:           "vcard4",
		PackageDir:     "vcard4",
		Efficacy:       83,
		MutantCoverage: 90,
		Reason: "baseline 2026-12-10 (issue #3498, after the #3499 survivor " +
			"fixes; gremlins v0.6.0, workers=4, timeout-coefficient=30, cold " +
			"test cache): #3499 measured 201 killed / 31 lived / 18 not " +
			"covered / 0 timed out (efficacy 86.64%, mcover 92.80%, PR #3588). " +
			"#3496's INVERT_LOGICAL-enabled run measured 224 killed / 38 lived " +
			"/ 19 not covered / 3 timed out (efficacy 85.50%, mcover 93.24%, " +
			"PR #3590); the two test sets are not identical, so the floors sit " +
			"about 3 points under the lower of the two measurements. #3499 " +
			"kills the CALSCALE, address CC/LABEL, CATEGORIES/NOTE escaping, " +
			"note-author, PRONOUNS LANGUAGE, empty-FN and component " +
			"trailing-backslash survivors; #3496 kills the logical survivors. " +
			"Remaining not-covered mutants are `case` expressions gremlins " +
			"cannot attribute (gremlins#298)",
	},
	{
		Name:           "jscontact",
		PackageDir:     "jscontact",
		Efficacy:       94,
		MutantCoverage: 97,
		Reason: "baseline 2026-12-10 (issue #3498, after #3496 + #3500; " +
			"INVERT_LOGICAL enabled, gremlins v0.6.0, workers=4, " +
			"timeout-coefficient=30, cold test cache) on the union of both " +
			"survivor test sets: 193 killed / 5 lived / 0 not covered / 0 " +
			"timed out (efficacy 97.47%, mcover 100.00%). Floors ratcheted " +
			"from 70/60 to about 3 points under that measurement per issue " +
			"#3463 item 3. #3500 alone measured 188 killed / 6 lived (96.91%, " +
			"PR #3587) and #3496 alone 184 killed / 14 lived (92.93%, PR " +
			"#3590); the union run was needed because their test files " +
			"overlap. #3500 kills the Name.SortAs round-trip guards, " +
			"note-author extra passthrough and knownJSONKeys loop bounds; " +
			"#3496 kills the pointer-prefix and array-index guards",
	},
	{
		Name:           "middleware-auth",
		PackageDir:     "middleware",
		TargetFiles:    []string{"auth.go", "admin.go", "idempotency.go", "login_lockout.go"},
		Efficacy:       95,
		MutantCoverage: 93,
		Reason: "baseline 2026-10-06 (issue #1491; workers=4, " +
			"timeout-coefficient=30, cold test cache, gremlins v0.6.0) on " +
			"auth.go (JWT/API-token/purpose-claim decisions), admin.go, " +
			"idempotency.go and login_lockout.go: 69 killed / 0 lived / 1 " +
			"not covered / 0 timed out (efficacy 100.0%, mcover 98.6%, " +
			"28s). The one uncovered mutant is a const-arithmetic " +
			"expression in idempotency.go. Measured on main without the " +
			"open rejection-arm tests of PR #1511, so the number is if " +
			"anything pessimistic. gremlins v0.6.0 does not delete `if !ok` " +
			"arms or SQL filters, only comparison/arithmetic/increment " +
			"mutants; floor set 5+ points below measured to absorb " +
			"CI-runner timeout variance",
	},
	{
		Name:           "ssrf",
		PackageDir:     "httputil",
		Efficacy:       95,
		MutantCoverage: 85,
		Reason: "baseline 2026-10-06 (issue #1491; workers=4, " +
			"timeout-coefficient=30, cold test cache, gremlins v0.6.0) on " +
			"the SSRF guard (httputil: ipguard, safedial, fetch): first run " +
			"32 killed / 1 lived / 3 not covered / 1 timed out; the " +
			"survivor (buildImageClient 15s Timeout arithmetic) was killed " +
			"by httputil/bounds_test.go, leaving 32 killed / 0 lived / 3 " +
			"not covered / 2 timed out (efficacy 100.0%, mcover 91.4%, " +
			"10s). The not-covered mutants are const-expression arithmetic " +
			"(maxImageSize, DialTimeout) gremlins cannot attribute to a " +
			"covered line; the values are pinned by direct assertions " +
			"instead; floor set 5+ points below measured to absorb " +
			"CI-runner timeout variance",
	},
	{
		Name:           "services-merge",
		PackageDir:     "services",
		TargetFiles:    []string{"contact_merge_service.go", "duplicate_service.go"},
		Efficacy:       95,
		MutantCoverage: 82,
		Reason: "baseline 2026-10-06 (issue #1491; workers=4, " +
			"timeout-coefficient=30, cold test cache, gremlins v0.6.0) on " +
			"contact_merge_service.go and duplicate_service.go " +
			"(irreversible merge): 144 killed / 0 lived / 21 not covered / " +
			"0 timed out (efficacy 100.0%, mcover 87.3%, 5m19s). The " +
			"not-covered mutants are sort comparators over short slices, " +
			"tx.Save/tx.Delete error arms and tie-break arms; no covered " +
			"mutant survives; floor set 5+ points below measured to absorb " +
			"CI-runner timeout variance",
	},
	{
		Name:           "controllers-merge",
		PackageDir:     "controllers",
		TargetFiles:    []string{"contact_merge_controller.go"},
		Efficacy:       95,
		MutantCoverage: 89,
		Reason: "baseline 2026-10-06 (issue #1491; workers=4, " +
			"timeout-coefficient=30, cold test cache, gremlins v0.6.0) on " +
			"contact_merge_controller.go: 33 killed / 0 lived / 2 not " +
			"covered / 0 timed out (efficacy 100.0%, mcover 94.3%, 1m25s); " +
			"floor set 5+ points below measured to absorb CI-runner timeout " +
			"variance",
	},
	{
		Name:           "schedule-math",
		PackageDir:     "services",
		TargetFiles:    []string{"cadence_service.go", "reminder_service.go", "data_decay_service.go", "occasion_service.go"},
		Efficacy:       95,
		MutantCoverage: 90,
		Reason: "baseline 2026-10-06 (issue #1491; workers=4, " +
			"timeout-coefficient=30, cold test cache, gremlins v0.6.0) on " +
			"cadence, reminder, data-decay and occasion date/threshold " +
			"arithmetic: 243 killed / 0 lived / 11 not covered / 0 timed " +
			"out (efficacy 100.0%, mcover 95.7%, 7m48s); floor set 5+ " +
			"points below measured to absorb CI-runner timeout variance",
	},
	{
		Name:           "sync-reconcile",
		PackageDir:     "services",
		TargetFiles:    []string{"contact_sync_service.go"},
		Efficacy:       95,
		MutantCoverage: 80,
		Reason: "baseline 2026-10-06 (issue #1491; workers=4, " +
			"timeout-coefficient=30, cold test cache, gremlins v0.6.0) on " +
			"contact_sync_service.go (reconcileContactSync, full-overwrite " +
			"by design): 51 killed / 0 lived / 9 not covered / 0 timed out " +
			"(efficacy 100.0%, mcover 85.0%, 2m27s); floor set 5+ points " +
			"below measured to absorb CI-runner timeout variance",
	},
	{
		Name:           "carddav-backend",
		PackageDir:     "carddav",
		TargetFiles:    []string{"backend.go"},
		Efficacy:       95,
		MutantCoverage: 91,
		Reason: "baseline 2026-10-06 (issue #1491; workers=4, " +
			"timeout-coefficient=30, cold test cache, gremlins v0.6.0) on " +
			"carddav/backend.go: 49 killed / 0 lived / 2 not covered / 0 " +
			"timed out (efficacy 100.0%, mcover 96.1%, 19s); floor set 5+ " +
			"points below measured to absorb CI-runner timeout variance",
	},
	{
		Name:           "caldav-backend",
		PackageDir:     "caldav",
		TargetFiles:    []string{"backend.go"},
		Efficacy:       95,
		MutantCoverage: 85,
		Reason: "baseline 2026-10-06 (issue #1491; workers=4, " +
			"timeout-coefficient=30, cold test cache, gremlins v0.6.0) on " +
			"caldav/backend.go: 56 killed / 0 lived / 6 not covered / 0 " +
			"timed out (efficacy 100.0%, mcover 90.3%, 12s); floor set 5+ " +
			"points below measured to absorb CI-runner timeout variance",
	},
	{
		Name:       "services-auth",
		PackageDir: "services",
		TargetFiles: []string{
			"twofactor.go", "twofactor_replay.go", "session_service.go",
			"password_reset_service.go", "api_token_service.go",
			"webauthn.go", "oidc_native.go", "oidc_service.go",
			"feed_service.go", "feed_atom.go",
		},
		Efficacy:       95,
		MutantCoverage: 82,
		Reason: "baseline 2026-10-09 (issue #1624, workers=4, timeout-" +
			"coefficient=30, cold test cache, gremlins v0.6.0): 200 killed " +
			"/ 0 lived / 29 not covered / 0 timed out (efficacy 100.0%, " +
			"mcover 87.34%, 8m43s). The security-services leg — TOTP step " +
			"window/replay, session expiry/rotation, password-reset token " +
			"expiry/single-use, API-token scoping/expiry, WebAuthn " +
			"sign-count, OIDC nonce/state, and feed bearer tokens. Floor " +
			"set below measured to absorb CI-runner timeout variance",
	},
	{
		Name:       "sensitivity-filter",
		PackageDir: "services",
		TargetFiles: []string{
			"timeline.go", "graph_suggestion_service.go",
			"search_service.go", "contact_score_service.go",
			"contact_sync_service.go",
		},
		Efficacy:       95,
		MutantCoverage: 88,
		Reason: "baseline 2026-10-09 (issue #1624, workers=4, timeout-" +
			"coefficient=30, cold test cache, gremlins v0.6.0): 237 killed " +
			"/ 0 lived / 17 not covered / 0 timed out (efficacy 100.0%, " +
			"mcover 93.31%, 9m4s). The `sensitivity = normal` / " +
			"`!= secret` query filters that keep private/secret contacts " +
			"off shared surfaces, at the services query sites (timeline " +
			"feed, graph seeding, search, scoring, contact sync). NOTE: " +
			"export_controller.go/account_bundle.go are the full-fidelity " +
			"exceptions (they deliberately do NOT filter) so they are not " +
			"mutation targets here; the share/sync read projections are " +
			"the sensitivity-filter-records leg below. Floor set below " +
			"measured to absorb CI-runner timeout variance",
	},
	// Issue #3497: safety-critical files the issue #3463 audit found outside
	// every scope. Each group is one authorization/ownership boundary or one
	// irreversible data-integrity path, so a survivor there is a real exposure
	// rather than an unasserted branch.
	{
		Name:       "share-grant",
		PackageDir: "services",
		TargetFiles: []string{
			"share_grant.go",
			"share_grant_lifecycle.go",
			"share_grant_revoke.go",
		},
		Efficacy:       95,
		MutantCoverage: 90,
		Reason: "baseline 2026-12-09 (issue #3497, workers=4, timeout-" +
			"coefficient=30, cold test cache, gremlins v0.6.0): 178 killed / " +
			"0 lived / 9 not covered / 0 timed out (efficacy 100.0%, mcover " +
			"95.19%, 30m13s). Standing shares (ADR 0042) are the single " +
			"authorization and resolution point for every cross-user entity " +
			"read, the hourly expiry/retention job, and the delete-time " +
			"revoke helper — a flipped owner/recipient column or expiry " +
			"comparison leaks or retains access to another user's entity. " +
			"Floor set below measured to absorb CI-runner timeout variance",
	},
	{
		Name:           "controllers-mcp",
		PackageDir:     "controllers",
		TargetFiles:    []string{"mcp_registry.go", "mcp_controller.go"},
		Efficacy:       95,
		MutantCoverage: 92,
		Reason: "baseline 2026-12-09 (issue #3497, workers=4, timeout-" +
			"coefficient=30, cold test cache, gremlins v0.6.0): 61 killed / " +
			"0 lived / 2 not covered / 0 timed out (efficacy 100.0%, mcover " +
			"96.83%, 6m28s). The MCP server and its tool registry are a " +
			"second surface over the same data as REST: the registry decides " +
			"each tool's api:read/api:write scope and the controller threads " +
			"the authenticated user into the shared read/write services, so " +
			"a flipped scope or user check exposes or mutates another " +
			"user's data. Floor set below measured to absorb CI-runner " +
			"timeout variance",
	},
	{
		Name:           "account-bundle-import",
		PackageDir:     "services",
		TargetFiles:    []string{"account_bundle_import.go"},
		Efficacy:       95,
		MutantCoverage: 95,
		Reason: "baseline 2026-12-09 (issue #3497, workers=4, timeout-" +
			"coefficient=30, cold test cache, gremlins v0.6.0): 14 killed / " +
			"0 lived / 0 not covered / 0 timed out (efficacy 100.0%, mcover " +
			"100.0%, 41s). MapAccountBundle turns an exported account " +
			"bundle into the shared import plan, carrying every entity's " +
			"stable ID for the idempotent re-import ledger and namespacing " +
			"each kind's ExternalID — a mutation here can duplicate " +
			"entities on re-run or cross-wire one kind's stable ID into " +
			"another. Floor set below measured to absorb CI-runner timeout " +
			"variance",
	},
	{
		Name:       "services-trash-delete",
		PackageDir: "services",
		TargetFiles: []string{
			"contact_trash.go",
			"entity_trash.go",
			"entity_delete.go",
		},
		Efficacy:       95,
		MutantCoverage: 95,
		Reason: "baseline 2026-12-09 (issue #3497, workers=4, timeout-" +
			"coefficient=30, cold test cache, gremlins v0.6.0): 123 killed / " +
			"0 lived / 1 not covered / 0 timed out (efficacy 100.0%, mcover " +
			"99.19%, 12m46s). Trash restore/purge validates the deletion " +
			"snapshot and scopes every lookup by user, and the entity delete " +
			"cascade registry is the declarative checklist that must cover " +
			"every referencing table — a flipped ownership/snapshot check " +
			"restores or purges another user's data, and a skipped cascade " +
			"step orphans rows. Floor set below measured to absorb " +
			"CI-runner timeout variance",
	},
	{
		Name:           "carddav-auth",
		PackageDir:     "carddav",
		TargetFiles:    []string{"auth.go"},
		Efficacy:       95,
		MutantCoverage: 95,
		Reason: "baseline 2026-12-09 (issue #3497, workers=4, timeout-" +
			"coefficient=30, cold test cache, gremlins v0.6.0): 15 killed / " +
			"0 lived / 0 not covered / 0 timed out (efficacy 100.0%, mcover " +
			"100.0%, 55s). CardDAV BasicAuthMiddleware is the only " +
			"authentication gate for the sync endpoint, including the " +
			"username/email identifier normalization and account-based " +
			"brute-force rate limiting — a mutation can accept a wrong " +
			"password or let a locked account through. Floor set below " +
			"measured to absorb CI-runner timeout variance",
	},
	{
		Name:           "controllers-export-csv",
		PackageDir:     "controllers",
		TargetFiles:    []string{"export_controller.go"},
		Efficacy:       95,
		MutantCoverage: 95,
		Reason: "baseline 2026-12-09 (issue #3497, workers=4, timeout-" +
			"coefficient=30, cold test cache, gremlins v0.6.0): 70 killed / " +
			"0 lived / 0 not covered / 0 timed out (efficacy 100.0%, mcover " +
			"100.0%, 3m35s). csvSafe neutralizes spreadsheet formula " +
			"injection in every CSV export cell, including contact fields " +
			"that arrive from CardDAV and imports — a mutation in its " +
			"leader-character check writes an attacker-chosen formula into " +
			"a file the user opens. Floor set below measured to absorb " +
			"CI-runner timeout variance",
	},
	{
		Name:       "sensitivity-filter-records",
		PackageDir: "models",
		TargetFiles: []string{
			"contact_record.go", "field_selection.go",
			"contact_personal_info.go",
		},
		Efficacy:       95,
		MutantCoverage: 90,
		Reason: "baseline 2026-10-24 (issue #1946 re-measure of the " +
			"issue #1624 §2 follow-up; workers=4, timeout-coefficient=30, " +
			"cold test cache, gremlins v0.6.0): 122 killed / 0 lived / 0 " +
			"not covered / 0 timed out (efficacy 100.0%, mcover 100.0%, " +
			"1m7s). The share/sync read projections " +
			"that enforce the sensitivity rule where contact shares and the " +
			"CardDAV/CalDAV sync view actually build their payloads: " +
			"models/contact_record.go's projectRelationshipEdges / " +
			"projectPreferences / projectCustomFields (reached from " +
			"RecordForContactFiltered, the shared path under " +
			"contact_share_controller.go and RecordForContactForSync), " +
			"models/field_selection.go's address filter, and — added by " +
			"issue #1946 — models/contact_personal_info.go's per-entry " +
			"personalInfo filter (filterSensitivePersonalInfo), its inbound " +
			"counterpart (MergePersonalInfoFromRemote / " +
			"matchPersonalInfoIndex, which re-attaches entries the remote " +
			"never saw) and the stable-ID/dangling-metadata write path " +
			"(ensurePersonalInfoIDs). The controller " +
			"share/read entry points only thread an include_sensitive bool " +
			"into these, so the filters themselves — the thing a flipped " +
			"comparison would leak — live here. export/account_bundle/" +
			"contact_map are the full-fidelity exceptions and are not " +
			"targets. Floor set below measured to absorb CI-runner timeout " +
			"variance",
	},
}
