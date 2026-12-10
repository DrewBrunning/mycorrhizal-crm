#!/usr/bin/env node
// E2E route-coverage guard (issues #1481, #3521).
//
// Whole user-facing pages (Occasions, System Events, passkeys, ...) shipped with
// no Playwright spec at all, so the seam between the real bundle and the real
// server -- routing, the auth cookie, the generated TS types vs. real JSON --
// was only ever tested against mocks. This guard makes the next page unable to
// ship that way: it parses the React Router table in src/App.tsx and fails if a
// route path is not driven by a *journey* spec, unless it is listed in the
// committed, reasoned exemption file (e2e/route-exemptions.json).
//
// A mention in one of the four broad sweep specs (accessibility,
// failedLoadStates, mobileLayout, pseudoLocale) is not coverage: those walk
// every route for a cross-cutting property (axe, load errors, layout, pseudo
// locale) and never exercise the page's own happy path or failure path against
// the real backend (issue #3521).  The remaining matching spec files are the
// route's journey coverage; the failure names the route and the sweeps that
// mention it.
//
//   node scripts/check-e2e-routes.mjs
//
// It also fails on a *stale* exemption (the route is gone from App.tsx, or a
// journey spec now covers it) so the exemption list can only shrink toward the
// truth.
import * as fs from 'node:fs';
import * as path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(here, '..');

export const APP_FILE = path.join(root, 'src/App.tsx');
export const E2E_DIR = path.join(root, 'e2e');
export const EXEMPTIONS_FILE = path.join(root, 'e2e/route-exemptions.json');

/**
 * Specs that visit every route for a cross-cutting property. A route mention
 * here proves the page renders under that sweep, not that a user can complete
 * the page's own journey (issue #3521).
 */
export const SWEEP_SPECS = Object.freeze([
  'accessibility.spec.ts',
  'failedLoadStates.spec.ts',
  'mobileLayout.spec.ts',
  'pseudoLocale.spec.ts',
]);

const SWEEP_SPEC_SET = new Set(SWEEP_SPECS);

/** Normalise a spec source entry: `{ file, source }` or a bare source string. */
function specEntry(entry) {
  return typeof entry === 'string' ? { file: null, source: entry } : entry;
}

function isSweep(entry) {
  const { file } = specEntry(entry);
  return Boolean(file) && SWEEP_SPEC_SET.has(path.basename(file));
}

/**
 * Route paths declared in the router table, in source order, de-duplicated.
 * The bare `*` catch-all is not a page and is never reported.
 */
export function parseRoutes(appSource) {
  const out = [];
  for (const m of appSource.matchAll(/<Route\b[^>]*?\bpath="([^"]+)"/gs)) {
    const p = m[1];
    if (p === '*' || out.includes(p)) continue;
    out.push(p);
  }
  return out;
}

/**
 * The same table from the committed App.tsx, for callers that need the live
 * route inventory rather than a source string (e2e/pseudoLocale.spec.ts scans
 * every route, issue #2920).
 */
export function loadRoutes(file = APP_FILE) {
  return parseRoutes(fs.readFileSync(file, 'utf8'));
}

/**
 * Regex that matches `routePath` as a *whole path literal* inside spec source:
 * preceded by a quote/backtick, a `:param` segment standing for any one
 * segment (a literal id or a `${expr}`), and not followed by more path
 * (so `/contacts` is not satisfied by `/contacts/1/prep`).
 */
export function routeRegex(routePath) {
  if (routePath === '/') return /['"`]\/['"`]/;
  const body = routePath
    .split('/')
    .map((seg) =>
      seg.startsWith(':')
        ? '(?:\\$\\{[^}]*\\}|[^/\'"`\\s?#$]+)'
        : seg.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'),
    )
    .join('/');
  return new RegExp(`['"\`]${body}(?![\\w/-])`);
}

/** Whether one spec source mentions `routePath` as a whole path literal. */
export function isMentioned(routePath, specSource) {
  return routeRegex(routePath).test(specSource);
}

/**
 * Journey coverage only: a bare source string counts as a journey spec, while
 * an entry whose `file` is one of `SWEEP_SPECS` never does.
 */
export function isCovered(routePath, specSources) {
  return specSources.some(
    (entry) => !isSweep(entry) && isMentioned(routePath, specEntry(entry).source),
  );
}

/**
 * The route -> journey-spec mapping this guard enforces, derived from the
 * router table and the spec files (never hand-maintained). Sweep specs are
 * omitted, so a route mapped to `[]` needs a journey spec or an exemption.
 * Specs are reported by basename, in stable order.
 */
export function routeCoverage(routes, specSources) {
  const out = {};
  for (const route of routes) {
    out[route] = [
      ...new Set(
        specSources
          .filter((entry) => !isSweep(entry) && isMentioned(route, specEntry(entry).source))
          .map((entry) =>
            specEntry(entry).file ? path.basename(specEntry(entry).file) : '<source>',
          ),
      ),
    ].sort();
  }
  return out;
}

/**
 * Pure comparison. `exemptions` maps route path -> non-empty reason.
 * Returns { ok, uncovered, stale, badReasons, coverage, sweepOnly }.
 * `sweepOnly` names the sweep specs that do mention an uncovered route, so the
 * failure explains why that mention did not count.
 */
export function checkRoutes(routes, specSources, exemptions) {
  const uncovered = [];
  const stale = [];
  const badReasons = [];
  const sweepOnly = {};
  const coverage = routeCoverage(routes, specSources);

  for (const route of routes) {
    const covered = coverage[route].length > 0;
    const exempt = Object.hasOwn(exemptions, route);
    if (!covered && !exempt) {
      uncovered.push(route);
      const sweeps = specSources
        .filter((entry) => isSweep(entry) && isMentioned(route, specEntry(entry).source))
        .map((entry) => path.basename(specEntry(entry).file))
        .sort();
      if (sweeps.length) sweepOnly[route] = [...new Set(sweeps)];
    }
    if (covered && exempt)
      stale.push(`${route} (a journey spec now covers it -- drop the exemption)`);
  }
  for (const [route, reason] of Object.entries(exemptions)) {
    if (!routes.includes(route)) stale.push(`${route} (no longer a route in App.tsx)`);
    if (typeof reason !== 'string' || reason.trim().length < 15) badReasons.push(route);
  }
  return {
    ok: !uncovered.length && !stale.length && !badReasons.length,
    uncovered,
    stale,
    badReasons,
    coverage,
    sweepOnly,
  };
}

/**
 * Spec files with their sources. The filename is load-bearing: it is how the
 * four sweep specs are kept out of journey coverage.
 */
export function loadSpecSources(dir = E2E_DIR) {
  return fs
    .readdirSync(dir)
    .filter((f) => f.endsWith('.spec.ts'))
    .sort()
    .map((file) => ({ file, source: fs.readFileSync(path.join(dir, file), 'utf8') }));
}

export function loadExemptions(file = EXEMPTIONS_FILE) {
  return JSON.parse(fs.readFileSync(file, 'utf8'));
}

export function run() {
  const routes = loadRoutes();
  const specs = loadSpecSources();
  const result = checkRoutes(routes, specs, loadExemptions());
  if (result.ok) {
    console.log(
      `e2e route coverage OK: ${routes.length} routes, each driven by a journey spec or exempted ` +
        `(${SWEEP_SPECS.length} sweep specs do not count).`,
    );
    return 0;
  }
  console.error('e2e route coverage FAILED (issues #1481, #3521):');
  for (const r of result.uncovered) {
    console.error(
      `  - ${r}: no journey spec drives this route. Add a spec that exercises the page ` +
        '(the a11y/layout/pseudo-locale sweeps do not count), or list it in ' +
        'e2e/route-exemptions.json with a reason.',
    );
    const sweeps = result.sweepOnly[r];
    if (sweeps) console.error(`    only mentioned by sweep specs: ${sweeps.join(', ')}`);
  }
  for (const r of result.stale) console.error(`  - stale exemption: ${r}`);
  for (const r of result.badReasons) {
    console.error(`  - exemption for ${r} needs a real reason (>= 15 chars).`);
  }
  return 1;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exit(run());
}
