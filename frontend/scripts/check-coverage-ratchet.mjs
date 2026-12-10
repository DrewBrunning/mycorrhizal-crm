#!/usr/bin/env node

// Per-file coverage ratchet (backend counterpart: cmd/coverageratchet).
//
// The only coverage gate CI has today is Codecov's diff-based patch status
// (codecov.yml, docs/development/coverage.md): it judges *changed* lines
// only. A file that already sits at 0% coverage stays at 0% forever -- no
// status ever looks at it unless a PR happens to touch its lines -- and a PR
// that deletes tests (or comments out assertions) for a file it doesn't
// otherwise edit trips nothing, because the patch gate never re-measures an
// untouched file.
//
// This script closes that gap with a *ratchet*, not a floor: it compares
// every file's line% (and branch%, since frontend tests have no
// property-test-style random iteration and so are stable run to run --
// unlike the backend's RAPID_CHECKS legs, see cmd/coverageratchet's doc
// comment) in coverage/coverage-summary.json (vitest's `json-summary`
// reporter, wired in vitest.config.ts) against the committed
// frontend/coverage-baseline.json. A file whose coverage *drops* by more
// than a small tolerance fails; a removed/renamed file is fine as-is.
//
// Issue #3468: a file in coverage-summary.json with no baseline entry also
// fails. Before this, 31 production files (AssistantActivitySettings.tsx,
// api/mcpCalls.ts, DeviceGrantsSettings.tsx, utils/phoneFormat.ts, ...) were
// invisible to the ratchet because "new" was never gated -- so they could sit
// at 0% forever. Run `yarn coverage:ratchet:update` when adding a file.
//
// Baseline: frontend/coverage-baseline.json. Regenerate after an intentional
// coverage change with `yarn coverage:ratchet:update` and commit the diff --
// the diff is the review, same convention as bundle-budget.json. The update
// refuses to lower any entry unless `--allow-drop <file>` / `--allow-all-drops`
// names it (issue #2569).
//
// The comparison is a pure function (compareCoverage) so it is unit-tested
// in check-coverage-ratchet.test.mjs without a real coverage run.

import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const FRONTEND_ROOT = resolve(HERE, '..');
const SUMMARY_PATH = join(FRONTEND_ROOT, 'coverage', 'coverage-summary.json');
const BASELINE_PATH = join(FRONTEND_ROOT, 'coverage-baseline.json');

// Metrics gated. `lines` is the primary signal (matches Codecov's own
// "uncovered = a line the report records as executed by no test" model);
// `branches` is included per the same summary since MUI/JSX conditional
// rendering means a lot of real logic lives in branches a lines-only ratchet
// would miss (an `if` whose body is covered but whose else-arm never runs).
// `statements` and `functions` are not gated -- on these files they move in
// lockstep with `lines` closely enough that a second and third copy of the
// same signal would only add noise, not catch anything lines/branches don't.
const GATED_METRICS = ['lines', 'branches'];

/**
 * Read vitest's json-summary output and key every entry by a path relative
 * to the frontend root, POSIX-style, so the baseline is portable across
 * machines/CI (the raw file is keyed by absolute path).
 * @param {string} path
 * @returns {Record<string, Record<string, number>>}
 */
export function loadSummary(path = SUMMARY_PATH) {
  const raw = JSON.parse(readFileSync(path, 'utf8'));
  /** @type {Record<string, Record<string, number>>} */
  const out = {};
  for (const [key, value] of Object.entries(raw)) {
    if (key === 'total') continue;
    const relPath = relative(FRONTEND_ROOT, key).split('\\').join('/');
    /** @type {Record<string, number>} */
    const metrics = {};
    for (const metric of GATED_METRICS) {
      if (value[metric]) {
        metrics[metric] = value[metric].pct;
        // The denominator, so a drop can be judged in units (lines/branches)
        // as well as percentage points -- see unitTolerancePct.
        metrics[`${metric}Total`] = value[metric].total;
      }
    }
    out[relPath] = metrics;
  }
  return out;
}

/**
 * The effective tolerance for one metric of one file: the configured
 * percentage-point tolerance, or one unit (a single line/branch) of that
 * file, whichever is larger. Without the one-unit floor, a small file fails
 * on a single incidentally-covered line -- one line of a 45-line component is
 * 2.2pt -- which is noise (another test file happening to reach it), not a
 * lost test. Two or more units still fail.
 * @param {number} tolerancePct
 * @param {number | undefined} total
 */
export function unitTolerancePct(tolerancePct, total) {
  if (!total || total <= 0) return tolerancePct;
  return Math.max(tolerancePct, 100 / total + 1e-9);
}

/**
 * Pure comparison of the current per-file coverage against the committed
 * baseline. A file drops when any gated metric falls by more than
 * unitTolerancePct(tolerancePct, total) below its baseline value. A file in
 * `current` with no baseline entry (new) is a violation: the baseline must be
 * regenerated so the ratchet can see it (issue #3468). A baseline file missing
 * from `current` (deleted/renamed) is dropped silently, not flagged.
 *
 * @param {{ tolerancePct: number, files: Record<string, Record<string, number>> }} baseline
 * @param {Record<string, Record<string, number>>} current
 * @returns {{ ok: boolean, rows: Array<object>, violations: string[] }}
 */
export function compareCoverage(baseline, current) {
  const { tolerancePct, files } = baseline;
  const rows = [];
  const violations = [];

  const names = new Set([...Object.keys(files), ...Object.keys(current)]);
  for (const name of [...names].sort()) {
    const base = files[name];
    const now = current[name];

    if (base === undefined) {
      violations.push(
        `${name}: missing from coverage-baseline.json -- run \`yarn coverage:ratchet:update\` and commit the baseline`,
      );
      rows.push({ name, status: 'new' });
      continue;
    }
    if (now === undefined) {
      // Deleted/renamed. Not a regression -- the baseline is just stale for
      // this entry, which `--update` will drop on the next regeneration.
      rows.push({ name, status: 'gone' });
      continue;
    }

    let worst = null;
    for (const metric of GATED_METRICS) {
      const baseVal = base[metric];
      const nowVal = now[metric];
      if (baseVal === undefined || nowVal === undefined) continue;
      const drop = baseVal - nowVal;
      const allowed = unitTolerancePct(
        tolerancePct,
        now[`${metric}Total`] ?? base[`${metric}Total`],
      );
      if (drop > allowed) {
        violations.push(
          `${name}: ${metric} coverage dropped from ${baseVal.toFixed(2)}% to ${nowVal.toFixed(2)}% ` +
            `(-${drop.toFixed(2)}pt, over the ${allowed.toFixed(2)}pt tolerance) -- ` +
            `if intentional, run \`yarn coverage:ratchet:update\` and commit the baseline`,
        );
        if (worst === null || drop > worst) worst = drop;
      }
    }
    rows.push({ name, status: worst === null ? 'ok' : 'DROP', base, now });
  }

  return { ok: violations.length === 0, rows, violations };
}

/**
 * Files whose baseline entry a regeneration would LOWER on any gated metric
 * (issue #2569). Improvements, new files and files absent from `next` are not
 * drops. A baseline write is a "raise": it must not silently absorb these.
 * @param {Record<string, Record<string, number>>} existing
 * @param {Record<string, Record<string, number>>} next
 * @returns {Array<{ name: string, detail: string }>}
 */
export function findBaselineDrops(existing, next) {
  const drops = [];
  for (const name of Object.keys(existing).sort()) {
    const now = next[name];
    if (now === undefined) continue;
    const parts = [];
    for (const metric of GATED_METRICS) {
      const was = existing[name][metric];
      const nowVal = now[metric];
      if (was !== undefined && nowVal !== undefined && nowVal < was) {
        parts.push(`${metric} ${was.toFixed(2)} -> ${nowVal.toFixed(2)}`);
      }
    }
    if (parts.length > 0) drops.push({ name, detail: parts.join(', ') });
  }
  return drops;
}

/**
 * Parse `--allow-drop <file>[,<file>]` (repeatable, also `--allow-drop=<file>`)
 * and `--allow-all-drops` from argv.
 * @param {string[]} argv
 */
export function parseUpdateFlags(argv) {
  const allowed = new Set();
  let allowAll = false;
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    let value;
    if (arg === '--allow-drop') value = argv[++i];
    else if (arg.startsWith('--allow-drop=')) value = arg.slice('--allow-drop='.length);
    else if (arg === '--allow-all-drops') allowAll = true;
    if (value) for (const f of value.split(',')) if (f.trim()) allowed.add(f.trim());
  }
  return { allowed, allowAll };
}

/** Render the violating/changed rows as a GitHub-flavoured Markdown table. */
export function renderTable(rows) {
  const interesting = rows.filter((r) => r.status !== 'ok');
  if (interesting.length === 0) return '_every baselined file held or improved its coverage._';
  const head = '| file | status | lines | branches |\n|---|---|--:|--:|';
  const body = interesting
    .map((r) => {
      if (r.status === 'new' || r.status === 'gone')
        return `| \`${r.name}\` | ${r.status} | — | — |`;
      const fmt = (metric) =>
        r.base[metric] === undefined
          ? '—'
          : `${r.base[metric].toFixed(1)}% -> ${r.now[metric]?.toFixed(1) ?? '?'}%`;
      return `| \`${r.name}\` | ${r.status} | ${fmt('lines')} | ${fmt('branches')} |`;
    })
    .join('\n');
  return `${head}\n${body}`;
}

// --- CLI -------------------------------------------------------------------

function main() {
  const update = process.argv.includes('--update');

  if (!existsSync(SUMMARY_PATH)) {
    console.error(
      `coverage ratchet: could not read ${SUMMARY_PATH} -- run \`yarn test:coverage\` first.`,
    );
    process.exit(2);
  }

  const current = loadSummary();

  if (update) {
    const existing = readBaselineOrDefault();
    const flags = parseUpdateFlags(process.argv);
    const refused = [];
    for (const d of findBaselineDrops(existing.files ?? {}, current)) {
      if (flags.allowAll || flags.allowed.has(d.name)) {
        console.log(`accepted drop: ${d.name} ${d.detail}`);
      } else {
        refused.push(d);
        console.log(`refusing to lower: ${d.name} ${d.detail}`);
      }
    }
    if (refused.length > 0) {
      console.error(
        `\ncoverage ratchet: refusing --update: ${refused.length} file(s) would drop. Restore the coverage, ` +
          'or accept the drop with --allow-drop <file> (or --allow-all-drops) and justify it in the PR. ' +
          'Baseline left unchanged.',
      );
      process.exit(1);
    }
    const next = {
      _comment:
        'Generated by `yarn coverage:ratchet:update` (scripts/check-coverage-ratchet.mjs) from ' +
        'coverage/coverage-summary.json (vitest json-summary reporter). Per-file line/branch % ' +
        '(+ totals). A drop past max(tolerancePct, one line/branch of that file) fails CI. ' +
        'Commit the diff -- it is the review.',
      tolerancePct: existing.tolerancePct,
      files: Object.fromEntries(Object.entries(current).sort()),
    };
    writeFileSync(BASELINE_PATH, `${JSON.stringify(next, null, 2)}\n`);
    console.log(
      `coverage ratchet: wrote new baseline to ${BASELINE_PATH} (${Object.keys(next.files).length} files)`,
    );
    return;
  }

  const baseline = readBaseline();
  const result = compareCoverage(baseline, current);
  const table = renderTable(result.rows);
  console.log(table);

  if (process.env.GITHUB_STEP_SUMMARY) {
    writeFileSync(
      process.env.GITHUB_STEP_SUMMARY,
      `### Frontend per-file coverage ratchet\n\n${table}\n`,
      {
        flag: 'a',
      },
    );
  }

  if (!result.ok) {
    console.error(
      `\ncoverage ratchet: FAIL\n${result.violations.map((v) => `  - ${v}`).join('\n')}`,
    );
    process.exit(1);
  }
  console.log('\ncoverage ratchet: ok');
}

function readBaseline() {
  try {
    return JSON.parse(readFileSync(BASELINE_PATH, 'utf8'));
  } catch (err) {
    console.error(
      `coverage ratchet: cannot read ${BASELINE_PATH} -- generate it with \`yarn coverage:ratchet:update\`.\n${err.message}`,
    );
    process.exit(2);
  }
}

function readBaselineOrDefault() {
  try {
    return JSON.parse(readFileSync(BASELINE_PATH, 'utf8'));
  } catch {
    // First-ever generation: 1.5 percentage points absorbs vitest's own
    // run-to-run rounding noise (see the doc comment above) without hiding a
    // real dropped test.
    return { tolerancePct: 1.5 };
  }
}

// Compare through pathToFileURL: a checkout path containing spaces or other
// URL-special characters makes the raw `file://${argv[1]}` string differ from
// import.meta.url, which silently skipped main() (issue #3468).
if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  main();
}
