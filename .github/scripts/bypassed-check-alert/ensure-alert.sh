#!/usr/bin/env bash
# Issue #1661: given the verdict JSON of `go run ./cmd/bypassedcheck` for a
# merged PR's head SHA, open (or comment on) a `ci`+`p1` issue
# "Merged with non-green required checks: PR #N" when a required context ended
# up not green AND the merge turned `main` red (#4574). Silent (job summary
# only) otherwise.
#
# "Turned main red" means a `push` run on the merge commit ended failure,
# timed_out or startup_failure with a job that the last earlier push run of that
# workflow to finish green or red did not already fail. A cancelled
# run never counts, on either side of that comparison.
#
# The verdict is already settled: cmd/bypassedcheck polled checks that were
# still queued/running at merge time until they finished or its -wait-max
# ran out, so a finding here is one of
#   failed      the check finished red (or cancelled);
#   missing     the check never reported at all;
#   incomplete  the check was STILL unfinished after the whole wait.
# A check that was unfinished at merge but later finished green
# (`merged_early` minus findings) is not an alert -- it is recorded in the job
# summary, so the merged-before-finished fact stays visible. Rationale in
# docs/development/repo-governance.md (merge-bypass alert).
#
# Same upsert shape as .github/scripts/main-alert/ensure-alert.sh: one issue
# per PR, found by exact title through the REST issues endpoint (never the
# Search API -- see alert-lib/issues.sh), a re-run comments instead of
# duplicating.
#
# Required env: GH_REPO, GH_TOKEN, PR_NUMBER, MERGE_SHA, VERDICT_FILE.
# Optional env: DRY_RUN=1 logs the issue/comment instead of writing it;
# GITHUB_STEP_SUMMARY (appended to when set).
set -euo pipefail

: "${GH_REPO:?GH_REPO required}"
: "${GH_TOKEN:?GH_TOKEN required}"
: "${PR_NUMBER:?PR_NUMBER required}"
: "${MERGE_SHA:?MERGE_SHA required}"
: "${VERDICT_FILE:?VERDICT_FILE required}"
DRY_RUN="${DRY_RUN:-0}"
export GH_TOKEN GH_REPO

# shellcheck source=SCRIPTDIR/../alert-lib/issues.sh
source "$(dirname "${BASH_SOURCE[0]}")/../alert-lib/issues.sh"

summary() {
	echo "$1"
	if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
		printf '%s\n' "$1" >>"$GITHUB_STEP_SUMMARY"
	fi
}

count="$(jq '.findings | length' "$VERDICT_FILE")"
waited_min="$(jq -r '(.waited_seconds // 0) / 60 | floor' "$VERDICT_FILE")"

# Contexts that were unfinished when the PR merged and later finished green.
late_green="$(jq -r '(.findings | map(.context)) as $f | (.merged_early // []) | map(select(. as $c | $f | index($c) | not)) | map("`" + . + "`") | join(", ")' "$VERDICT_FILE")"

if [ "$count" -eq 0 ]; then
	if [ -n "$late_green" ]; then
		summary "PR #${PR_NUMBER}: merged before ${late_green} finished; it later finished green (waited ${waited_min} min) -- no alert."
	else
		summary "PR #${PR_NUMBER}: every required check was green -- no alert."
	fi
	exit 0
fi

red_filter='.conclusion == "failure" or .conclusion == "timed_out" or .conclusion == "startup_failure"'

# failed_jobs RUN_ID: the names of that run's red jobs, one per line. A run that
# died without one (startup_failure) is reported as the run itself.
failed_jobs() {
	local jobs
	jobs="$(gh api "repos/${GH_REPO}/actions/runs/$1/jobs?filter=latest&per_page=100" --paginate \
		--jq ".jobs[] | select(${red_filter}) | .name")"
	printf '%s\n' "${jobs:-(run failed with no failed job)}" | sort -u
}

runs_json="$(gh api "repos/${GH_REPO}/actions/runs?head_sha=${MERGE_SHA}&branch=main&event=push&per_page=100")"
red_runs="$(jq -c ".workflow_runs[] | select(${red_filter})" <<<"$runs_json")"

red_lines=""
while IFS= read -r run; do
	[ -n "$run" ] || continue
	run_id="$(jq -r '.id' <<<"$run")"
	workflow_id="$(jq -r '.workflow_id' <<<"$run")"
	created="$(jq -r '.created_at' <<<"$run")"

	history="$(gh api "repos/${GH_REPO}/actions/workflows/${workflow_id}/runs?branch=main&event=push&status=completed&per_page=50")"
	previous="$(jq -r --arg created "$created" "
		[.workflow_runs[] | select(.created_at < \$created) | select(.conclusion == \"success\" or ${red_filter})]
		| sort_by(.created_at) | last | select(. != null) | select(${red_filter}) | .id" <<<"$history")"

	new_jobs="$(failed_jobs "$run_id")"
	if [ -n "$previous" ]; then
		new_jobs="$(comm -23 <(printf '%s\n' "$new_jobs") <(failed_jobs "$previous"))"
	fi
	[ -n "$new_jobs" ] || continue

	# shellcheck disable=SC2016,SC2001 # literal backticks; per-line wrapping needs sed
	names="$(sed 's/.*/`&`/' <<<"$new_jobs" | paste -sd, - | sed 's/,/, /g')"
	red_lines+="- [$(jq -r '.name' <<<"$run")]($(jq -r '.html_url' <<<"$run")): ${names}"$'\n'
done <<<"$red_runs"

if [ -z "$red_lines" ]; then
	summary "PR #${PR_NUMBER}: ${count} required check(s) were not green, but the merge did not turn main red -- no alert."
	exit 0
fi

pr_json="$(gh api "repos/${GH_REPO}/pulls/${PR_NUMBER}")"
pr_title="$(jq -r '.title' <<<"$pr_json")"
pr_url="$(jq -r '.html_url' <<<"$pr_json")"
merger="$(jq -r '.merged_by.login // "unknown"' <<<"$pr_json")"
head_sha="$(jq -r '.sha' "$VERDICT_FILE")"

lines="$(jq -r --argjson w "$waited_min" '
	(.merged_early // []) as $early
	| .findings[]
	| "- `\(.context)` -- " +
	  (if .category == "incomplete" then "merged before it finished and still incomplete (\(.detail)) after waiting \($w) min"
	   elif (.context as $c | $early | index($c)) then "merged before it finished; it later finished red (\(.detail))"
	   elif .category == "failed" then "failed (\(.detail))"
	   else "never reported (\(.detail))" end)' "$VERDICT_FILE")"

title="Merged with non-green required checks: PR #${PR_NUMBER}"
body="${pr_url} (\`${pr_title}\`) was merged by @${merger} while ${count} required check(s) were not green on its head commit \`${head_sha}\`:

${lines}

Checks still running at merge time were re-evaluated for ${waited_min} min before this alert. \`failed\` = the latest result is a non-passing conclusion (a cancelled run counts: the branch reaper cancels still-running jobs at merge); \`missing\` = no check run or status was ever reported for the context.

The merge turned \`main\` red (merge commit \`${MERGE_SHA}\`):

${red_lines}
This is the 'gates are not silently weakened' case: the merge bypassed (or raced) a required check and \`main\` broke. Fix forward -- do not just lower a baseline. Close this issue once the underlying failure is resolved or the bypass is explained here. See docs/development/repo-governance.md (merge-bypass alert)."

if [ "$DRY_RUN" = "1" ]; then
	echo "[dry-run] would ensure labels ci,p1 exist and upsert issue '${title}' with body:"
	printf '%s\n' "$body"
	exit 0
fi

gh label create ci --color 0e8a16 --description "CI / workflow / gate infrastructure" 2>/dev/null || true
gh label create p1 --color fbca04 --description "Should be scheduled - belongs in an upcoming milestone" 2>/dev/null || true

existing="$(find_labeled_issue ci open "$title")"
if [ -n "$existing" ]; then
	gh api --method POST "repos/${GH_REPO}/issues/${existing}/comments" -f body="$body" >/dev/null
	echo "Commented on existing issue #${existing}."
else
	gh api --method POST "repos/${GH_REPO}/issues" \
		-f title="$title" -f body="$body" -f "labels[]=ci" -f "labels[]=p1" >/dev/null
	echo "Opened an alert issue for PR #${PR_NUMBER}."
fi
