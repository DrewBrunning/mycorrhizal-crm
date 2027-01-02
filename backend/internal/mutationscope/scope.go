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
// report-only). Every config also enables gremlins' INVERT_LOGICAL mutator
// (&& <-> ||), which v0.6.0 disables by default; a decision written with the
// wrong logical operator is exactly the kind of silent bug these scopes
// exist to catch.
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
		MutantCoverage: 81,
		Reason: "baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0," +
			"workers=4, timeout-coefficient=30, cold test cache): 89 killed / 4 " +
			"lived / 14 not covered / 0 timed out (efficacy 95.7%, mcover 86.9%); " +
			"floor set below measured to absorb CI-runner timeout variance. The " +
			"remaining logical survivor is the equivalent `err != nil || master " +
			"== nil` arm in BackupSigningKey (both branches return nil,nil when " +
			"no key is configured); the new tests also pin malformed key-id " +
			"rejection. Case-expression positions stay not covered because " +
			"gremlins cannot attribute them (issue #3463).",
	},
	{
		Name:           "database",
		PackageDir:     "database",
		Efficacy:       94,
		MutantCoverage: 94,
		Reason: "Floor raised 2027-01-02 (issue #4653): 259/274 covered mutants killed with gremlins v0.10.2; tests now pin the custom GORM logger seam, the 200ms slow-query threshold, a successful closeMigrator not warning, a zero-orphan report heading, SetVersion's 0 and NilVersion rows, MigrateDown skipping its data guard on a dirty database, and the three migration-event recorders' success paths. " +
			"The 15 remaining survivors are equivalent or non-observable: BackupSnapshot's need>=0 boundary (Require(dir, 0) is a no-op), backupSpaceEstimate's margin<=16MiB boundary (assigns the same 16MiB at equality), closeMigrator's && mutation (only suppresses a warning when exactly one close half fails), runPendingMigrations' schemaAdvanced || (unreachable after a non-error Up), recordMigrationFailedEvent's len>=1024 boundary (truncates to the same 1024 runes), LatestMigrationVersion's IsDir() || and uint(v)>=latest mutations (the embedded migrations FS has no directories; equality assigns the same value), sqlite_driver's Unlock/Close/Rollback error joins (only on driver failures), len(tableName)>0 (empty table names are not real), len(tableNames)>=0 (an extra no-op VACUUM on an empty database), trashedContactRefs' && mutation (error returns a nil slice; an empty clean list returns the same empty refs), batchAttachmentRefs' len(ids)-1 capacity arithmetic (capacity only), and takePreMigrationBackup's statErr check (unreachable after BackupSnapshot wrote target; it only populates the logged byte count). " +
			"Floor cannot reach 95: 15 of 274 covered mutants are equivalent or non-observable log/driver-error branches (one further SetVersion rollback-error mutant is not covered). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0, workers=4, timeout-coefficient=30, cold test cache) on the migration/upgrade and backup/restore paths: 314 killed / 0 lived / 2 not covered / 0 timed out (efficacy 100.0%, mcover 99.4%); floor ratcheted from the pre-INVERT_LOGICAL 85/85 measurement and set below measured",
	},
	{
		Name:           "controllers-delete-cascade",
		PackageDir:     "controllers",
		TargetFiles:    []string{"admin_user_controller.go", "user_delete_cascade.go"},
		Efficacy:       95,
		MutantCoverage: 93,
		Reason: "Floor raised 2027-01-02 (issue #4596): 163/163 mutants killed locally with gremlins v0.10.2. " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 154/163 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0," +
			"workers=4, timeout-coefficient=30, cold test cache) on " +
			"DeleteContact/DeleteUser's two canonical cascade-checklist files " +
			"(CLAUDE.md backend trap 6): 156 killed / 0 lived / 2 not covered / 0 " +
			"timed out (efficacy 100.0%, mcover 98.7%); floor ratcheted from the " +
			"pre-INVERT_LOGICAL 90/90 measurement and set below measured to " +
			"absorb CI-runner timeout variance",
	},
	{
		Name:           "services-delete-cascade",
		PackageDir:     "services",
		TargetFiles:    []string{"contact_delete.go"},
		Efficacy:       95,
		MutantCoverage: 95,
		Reason: "Floor raised 2027-01-02 (issue #4596): 17/17 mutants killed locally with gremlins v0.10.2. " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 16/17 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0," +
			"workers=4, timeout-coefficient=30, cold test cache) on the contact " +
			"delete-cascade registry runner (services/contact_delete.go, ADR " +
			"0035): 18 killed / 0 lived / 0 not covered / 0 timed out (efficacy " +
			"100.0%, mcover 100.0%); floor set below measured. Few mutants " +
			"because the table list is data, not code; the registry's content is " +
			"pinned by the completeness, mode-vs-model and per-step failure " +
			"tests, which mutation testing cannot see",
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
		Efficacy:       95,
		MutantCoverage: 92,
		Reason: "Floor raised 2027-01-02 (issue #4650): 950/967 covered mutants killed locally with gremlins v0.10.2 (98.2%). The 17 remaining survivors are 12 equivalent guards (trimmed leading separators, non-empty slice copies, pair-normalisation/loop-bound ties, 200-rune truncation, first-use accumulation, empty relationship/avatar calls) and 5 that need fixtures impractical for the unit suite (100 MiB upload copy limit x2, 20k-contact and 200k-record caps, >30s stalled avatar timeout). " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 790/966 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0," +
			"workers=4, timeout-coefficient=30, cold test cache) on the " +
			"import-source ingestion files (meerkat/monica/generic source import " +
			"+ field-mapping + grouping): 977 killed / 0 lived / 27 not covered / " +
			"0 timed out (efficacy 100.0%, mcover 97.3%); floor ratcheted from " +
			"the pre-INVERT_LOGICAL 85/80 measurement and set below measured to " +
			"absorb CI-runner timeout variance. The new Meerkat/Monica " +
			"CountActive tests pin both expiry bounds. The remaining logical " +
			"mutants sit on `case` expressions, which gremlins coverage cannot " +
			"attribute (issue #3463)",
	},
	{
		Name:       "services-backfill",
		PackageDir: "services",
		TargetFiles: []string{
			"gift_date_backfill.go",
			"hobby_preference_backfill.go",
		},
		Efficacy:       95,
		MutantCoverage: 95,
		Reason: "Floor raised 2027-01-02 (issue #4596): 66/67 mutants killed locally with gremlins v0.10.2. The survivor is an equivalent batch-loop boundary. " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 64/68 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0," +
			"workers=4, timeout-coefficient=30, cold test cache): 68 killed / 0 " +
			"lived / 0 not covered / 0 timed out (efficacy 100.0%, mcover " +
			"100.0%). The one-shot v1.5.0 startup rewrites that run once and then " +
			"never again: gift_date_backfill.go normalizes pre-#1823 gift " +
			"instants to UTC calendar days in the reminder zone (soft-deleted " +
			"rows included, ledger-gated), and hobby_preference_backfill.go " +
			"losslessly moves deprecated hobby Preferences into Card.PersonalInfo " +
			"+ PersonalInfoMeta (or recategorizes dislikes in place). A flipped " +
			"condition here silently rewrites or drops contact data and, because " +
			"of the ledger, never runs again to repair it. Floor set below " +
			"measured",
	},
	{
		Name:           "vcard3",
		PackageDir:     "vcard3",
		Efficacy:       88,
		MutantCoverage: 76,
		Reason: "Floor raised 2027-01-02 (issue #4596): 319/358 mutants killed locally with gremlins v0.10.2. " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 304/357 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-10 (issue #3498, after the #3495/#3496 " +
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
		Efficacy:       92,
		MutantCoverage: 95,
		Reason: "Floor raised 2027-01-02 (issue #4596): 71/77 mutants killed locally with gremlins v0.10.2. Below 95 because five survivors are equivalent: lockout boundaries that assign an equal value, and two bit-sets into a still-zero mask. " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 60/77 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0," +
			"workers=4, timeout-coefficient=30, cold test cache) on auth.go " +
			"(JWT/API-token/purpose-claim decisions), admin.go, idempotency.go " +
			"and login_lockout.go: 71 killed / 0 lived / 0 not covered / 0 timed " +
			"out (efficacy 100.0%, mcover 100.0%); floor ratcheted from the " +
			"pre-INVERT_LOGICAL 95/93 measurement and set below measured to " +
			"absorb CI-runner timeout variance",
	},
	{
		Name:           "ssrf",
		PackageDir:     "httputil",
		Efficacy:       95,
		MutantCoverage: 88,
		Reason: "baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0," +
			"workers=4, timeout-coefficient=30, cold test cache) on the SSRF " +
			"guard (httputil: ipguard, safedial, fetch): 40 killed / 0 lived / 3 " +
			"not covered / 0 timed out (efficacy 100.0%, mcover 93.0%); floor " +
			"ratcheted from the pre-INVERT_LOGICAL 95/85 measurement and set " +
			"below measured. The new embeddedIPv4 tests kill every INVERT_LOGICAL " +
			"survivor (6to4/NAT64 prefix chains); the not-covered mutants are " +
			"const-expression arithmetic gremlins cannot attribute to a covered " +
			"line",
	},
	{
		Name:           "services-merge",
		PackageDir:     "services",
		TargetFiles:    []string{"address_card_merge.go", "contact_merge_service.go", "duplicate_service.go"},
		Efficacy:       79,
		MutantCoverage: 82,
		Reason: "Floor raised 2027-01-02 (issue #4596): 161/202 mutants killed locally with gremlins v0.10.2. Below 95: the untested branches are issue #4651. " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 150/198 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0," +
			"workers=4, timeout-coefficient=30, cold test cache) on " +
			"contact_merge_service.go and duplicate_service.go (irreversible " +
			"merge): 162 killed / 0 lived / 26 not covered / 0 timed out " +
			"(efficacy 100.0%, mcover 86.2%); floor set below measured to absorb " +
			"CI-runner timeout variance. The not-covered mutants are " +
			"case-expression confidence branches, sort comparators over short " +
			"slices, and tx.Save/tx.Delete error arms; no covered mutant survives",
	},
	{
		Name:           "controllers-merge",
		PackageDir:     "controllers",
		TargetFiles:    []string{"contact_merge_controller.go"},
		Efficacy:       94,
		MutantCoverage: 89,
		Reason: "Floor raised 2027-01-02 (issue #4596): 36/38 mutants killed locally with gremlins v0.10.2. Below 95 because both survivors are equivalent: strict and non-strict sorts order unique field names alike. " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 33/36 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0," +
			"workers=4, timeout-coefficient=30, cold test cache) on " +
			"contact_merge_controller.go: 35 killed / 0 lived / 2 not covered / 0 " +
			"timed out (efficacy 100.0%, mcover 94.6%); floor set below measured " +
			"to absorb CI-runner timeout variance",
	},
	{
		Name:           "schedule-math",
		PackageDir:     "services",
		TargetFiles:    []string{"cadence_service.go", "reminder_service.go", "data_decay_service.go", "occasion_service.go"},
		Efficacy:       85,
		MutantCoverage: 91,
		Reason: "Floor raised 2027-01-02 (issue #4596): 213/247 mutants killed locally with gremlins v0.10.2. Below 95: the reminder email and recurrence branches are issue #4652. " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 185/246 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0," +
			"workers=4, timeout-coefficient=30, cold test cache) on cadence, " +
			"reminder, data-decay and occasion date/threshold arithmetic: 296 " +
			"killed / 0 lived / 11 not covered / 0 timed out (efficacy 100.0%, " +
			"mcover 96.4%); floor set below measured to absorb CI-runner timeout " +
			"variance",
	},
	{
		Name:           "sync-reconcile",
		PackageDir:     "services",
		TargetFiles:    []string{"contact_sync_service.go"},
		Efficacy:       92,
		MutantCoverage: 83,
		Reason: "Floor raised 2027-01-02 (issue #4596): 86/93 mutants killed locally with gremlins v0.10.2. Below 95: survivors include equivalent branches; the stale-link delete and the basic-auth guard are issue #4647. " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 87/96 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-12 (INVERT_LOGICAL enabled; gremlins v0.6.0," +
			"workers=4, timeout-coefficient=30, cold test cache) on " +
			"contact_sync_service.go (reconcileContactSync, full-overwrite by " +
			"design): 83 killed / 0 lived / 16 not covered / 0 timed out (efficacy " +
			"100.0%, mcover 83.8%). The 2026-12-10 figure (88.9%) predated the " +
			"sync-token refetch and redirect work (#3656, #3657) and undercounted " +
			"the structurally uncoverable mutants: 14 of the 16 are const " +
			"arithmetic and switch `case` expressions (issue #3463) plus one " +
			"unreachable importer-error arm; issue #3669 added tests for the two " +
			"coverable arms. Floor stays at 83 (deterministic, not timing-bound)",
	},
	{
		Name:           "carddav-backend",
		PackageDir:     "carddav",
		TargetFiles:    []string{"backend.go"},
		Efficacy:       94,
		MutantCoverage: 95,
		Reason: "Floor raised 2027-01-02 (issue #4653): 70/74 mutants killed with gremlins v0.10.2; tests now pin that link-type synthesis uses the contact owner's UserID rather than the request principal, and falls back to the authenticated user only for an ownerless contact. " +
			"The four remaining survivors are the two duplicated Atoi fallback guards in GetAddressObject and DeleteAddressObject: parseErr==nil && id>=0 mutated to || or id>0 changes only whether a -1/0 lookup runs, and either way the result is the same ErrRecordNotFound -> 404 because app-assigned SQLite ids are always positive. " +
			"Floor cannot reach 95: 4 of 74 covered mutants are equivalent. " +
			"The v0.6.0 efficacy figures below are void: its kills were false. baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0, workers=4, timeout-coefficient=30, cold test cache) on carddav/backend.go: 79 killed / 0 lived / 0 not covered / 0 timed out (efficacy 100.0%, mcover 100.0%); floor ratcheted from the pre-INVERT_LOGICAL 95/91 measurement and set below measured",
	},
	{
		Name:           "caldav-backend",
		PackageDir:     "caldav",
		TargetFiles:    []string{"backend.go"},
		Efficacy:       90,
		MutantCoverage: 85,
		Reason: "Floor raised 2027-01-02 (issue #4653): 49/54 covered mutants killed with gremlins v0.10.2; TestEventInWindow now pins that an annual date after the window end does not match. " +
			"The five remaining survivors are equivalent: rangeOverlapsWindow's err/zero-DTEND OR->AND is observationally identical (a zero DTEND still fails After(dtstart)), eventInWindow's 50-year scan cap and its <= boundary only change how long a no-match scan runs because any match is already found in the start year or next year, and extractUIDFromPath's two OR mutations are the same early return (an empty base returns \"\" anyway and calendarName is \"interactions\"). The year++ -> year-- mutant is unbounded and reported as run-timed-out rather than a behavioural defect. " +
			"Floor cannot reach 95: 5 of 54 covered mutants are equivalent (one more is run-timed-out). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0, workers=4, timeout-coefficient=30, cold test cache) on caldav/backend.go: 71 killed / 0 lived / 8 not covered / 0 timed out (efficacy 100.0%, mcover 89.9%); floor set below measured to absorb CI-runner timeout variance",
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
		Efficacy:       91,
		MutantCoverage: 82,
		Reason: "Floor raised 2027-01-02 (issue #4596): 309/336 mutants killed locally with gremlins v0.10.2. Below 95: many survivors are equivalent guards that the next check also refuses; the untested OIDC and session branches are issue #4646. " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 267/324 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0," +
			"workers=4, timeout-coefficient=30, cold test cache): 260 killed / 0 " +
			"lived / 42 not covered / 0 timed out (efficacy 100.0%, mcover " +
			"86.1%). The security-services leg covers TOTP step window/replay, " +
			"session expiry/rotation, password-reset token expiry/single-use, " +
			"API-token scoping/expiry, WebAuthn sign-count, OIDC nonce/state, and " +
			"feed bearer tokens. The remaining logical mutants sit on `case` " +
			"expressions (deriveUsername, webauthn labels), which gremlins " +
			"coverage cannot attribute (issue #3463). Floor set below measured",
	},
	{
		Name:       "sensitivity-filter",
		PackageDir: "services",
		TargetFiles: []string{
			"timeline.go", "graph_suggestion_service.go",
			"search_service.go", "contact_score_service.go",
			"contact_sync_service.go",
		},
		Efficacy:       94,
		MutantCoverage: 89,
		Reason: "Floor raised 2027-01-02 (issue #4653): 256/272 covered mutants killed with gremlins v0.10.2; tests now pin Basic auth when either credential is set (and none when both are empty), dropping a stale sync link continuing to later deletions, graph-suggestion sort order by source/target, phoneFTSMatch without a phone key, limit=1, the one-rune search gate, and field-only page fill against the remaining limit. " +
			"The 16 remaining survivors are equivalent: contact_sync_service.go's len(p)>remaining boundary (slicing to the same length is a no-op) and propstat non-OK guard (both status 0 and 200 classify as changed), the graph sort's < versus <= boundaries (the preceding != branch already excludes equal keys), search's offset<0 and max-limit boundaries (rewriting the value to itself), len(contactHits)<limit and count-only guard (the extra count returns the same total), fieldOffset<0 boundary (rewrites 0 to 0), timeline.go's 6*(q.Limit+1) division and q.Limit-1 capacity arithmetic (capacity only), and contact_score_service.go's daysBetween/interactionDaysSince d<0 boundaries plus len(frontier)>0 boundary (zero days return 0 and an empty frontier yields the same BFS result). " +
			"Floor cannot reach 95: 16 of 272 covered mutants are equivalent. " +
			"The v0.6.0 efficacy figures below are void: its kills were false. baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0, workers=4, timeout-coefficient=30, cold test cache): 320 killed / 0 lived / 18 not covered / 0 timed out (efficacy 100.0%, mcover 94.7%). The `sensitivity = normal` / `!= secret` query filters that keep private/secret contacts off shared surfaces, at the services query sites (timeline feed, graph seeding, search, scoring, contact sync). export_controller.go/account_bundle.go are the full-fidelity exceptions and not targets; the share/sync read projections are sensitivity-filter-records. Floor set below measured",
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
		Reason: "Floor raised 2027-01-02 (issue #4596): 183/189 mutants killed locally with gremlins v0.10.2. The survivors change only log lines or an equivalent boundary. " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 117/186 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-09 (issue #3497, workers=4, timeout-" +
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
		TargetFiles:    []string{"mcp_registry.go", "mcp_controller.go", "mcp_field_value_sensitivity.go"},
		Efficacy:       90,
		MutantCoverage: 92,
		Reason: "Floor raised 2027-01-02 (issue #4596): 57/63 mutants killed locally with gremlins v0.10.2. Below 95 because the survivors are equivalent: clamp and page boundaries that return the same value. " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 55/63 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-09 (issue #3497, workers=4, timeout-" +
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
		Efficacy:       92,
		MutantCoverage: 95,
		Reason: "Floor raised 2027-01-02 (issue #4596): 36/39 mutants killed locally with gremlins v0.10.2. Below 95 because the three survivors are equivalent length guards. " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 32/39 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-09 (issue #3497, workers=4, timeout-" +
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
		Reason: "Floor raised 2027-01-02 (issue #4596): 127/133 mutants killed locally with gremlins v0.10.2. " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 121/132 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-09 (issue #3497, workers=4, timeout-" +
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
		Reason: "Floor raised 2027-01-02 (issue #4596): 74/76 mutants killed locally with gremlins v0.10.2. Both survivors are equivalent guards (either form returns the same cell). " +
			"efficacy floor reset 2027-01-01 to the measured score " +
			"(gremlins v0.10.2, run 53128520584: 67/76 killed, issue #4596). " +
			"The v0.6.0 efficacy figures below are void: its kills were false. " +
			"baseline 2026-12-09 (issue #3497, workers=4, timeout-" +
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
		Efficacy:       93,
		MutantCoverage: 95,
		Reason: "Floor raised 2027-01-02 (issue #4653): 145/155 mutants killed with gremlins v0.10.2; tests now pin FilterSensitiveAddresses' no-drop fast path returning the caller's slice unchanged. " +
			"The 10 remaining survivors are equivalent: contact_personal_info.go's len>0 boundaries for an empty entries slice and an empty live map (both branches are no-ops), its OR->AND guard on len(entries)==0 || len(meta)==0 (the loop yields drop==0 and returns the inputs unchanged either way), and two capacity-only arithmetic mutations in filterSensitivePersonalInfo; parsePartialDateString's Atoi error joins are unreachable because birthdayFormatRE requires exactly two/four digits per field; and filterSensitiveAddresses' drop++ and len-drop capacity arithmetic only change result capacity, not contents. " +
			"Floor cannot reach 95: 10 of 155 mutants are equivalent capacity or unreachable-state mutations. " +
			"The v0.6.0 efficacy figures below are void: its kills were false. baseline 2026-12-10 (INVERT_LOGICAL enabled; gremlins v0.6.0, workers=4, timeout-coefficient=30, cold test cache): 157 killed / 0 lived / 0 not covered / 0 timed out (efficacy 100.0%, mcover 100.0%). The share/sync read projections that enforce the sensitivity rule where contact shares and the CardDAV/CalDAV sync view build their payloads: contact_record.go projections, field_selection.go's address filter, and contact_personal_info.go's per-entry personalInfo filter, inbound remote merge, and stable-ID write path. Floor ratcheted from the pre-INVERT_LOGICAL 95/90 measurement and set below measured",
	},
}
