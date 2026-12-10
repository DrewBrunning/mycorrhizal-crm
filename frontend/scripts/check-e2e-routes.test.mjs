// @vitest-environment node
//
// Tests for check-e2e-routes.mjs (issues #1481, #3521), the guard that fails
// when a route in src/App.tsx has no journey e2e spec and no reasoned
// exemption. A mention in one of the broad sweep specs (axe, failed loads,
// mobile layout, pseudo locale) does not count. The last describe runs it
// against the REAL repo, so `vitest run` (the required "Frontend (Vitest)"
// job) enforces it with no workflow edit.

import * as fs from 'node:fs';
import * as os from 'node:os';
import * as path from 'node:path';
import { describe, expect, test } from 'vitest';
import {
  APP_FILE,
  checkRoutes,
  isCovered,
  isMentioned,
  loadExemptions,
  loadRoutes,
  loadSpecSources,
  parseRoutes,
  routeCoverage,
  routeRegex,
  SWEEP_SPECS,
} from './check-e2e-routes.mjs';

const sweep = (file, route) => ({ file, source: `await page.goto('${route}');` });
const journey = (file, route) => ({ file, source: `await page.goto('${route}');` });

describe('parseRoutes', () => {
  test('reads every path in source order and skips the catch-all and duplicates', () => {
    const src = `
      <Route path="/a" element={<A />} />
      <Route
        path="/b/:id"
        element={<B />}
      />
      <Route path="*" element={<X />} />
      <Route path="/a" element={<A2 />} />`;
    expect(parseRoutes(src)).toEqual(['/a', '/b/:id']);
  });

  test('loadRoutes reads the same table from a file (used by the pseudo-locale pass)', () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'e2e-routes-'));
    const file = path.join(dir, 'App.tsx');
    fs.writeFileSync(file, '<Route path="/from-file" element={<A />} />');
    try {
      expect(loadRoutes(file)).toEqual(['/from-file']);
    } finally {
      fs.rmSync(dir, { recursive: true, force: true });
    }
  });
});

describe('isCovered', () => {
  test('a literal path in a goto string or template covers the route', () => {
    expect(isCovered('/notes', ["await page.goto('/notes');"])).toBe(true);
    expect(isCovered('/contacts/:id', ['await page.goto(`/contacts/${contact.ID}`);'])).toBe(true);
    expect(isCovered('/contacts/:id', ["page.goto('/contacts/12')"])).toBe(true);
  });

  test('a longer path does not cover its prefix, nor a prefix its longer route', () => {
    expect(isCovered('/contacts', ['page.goto(`/contacts/${id}/prep`)'])).toBe(false);
    expect(isCovered('/contacts/:id', ["page.goto('/contacts')"])).toBe(false);
    expect(isCovered('/contacts/:id/prep', ["page.goto('/contacts/1')"])).toBe(false);
    expect(isCovered('/settings', ["page.goto('/settings/data')"])).toBe(false);
  });

  test('prose mentions without a quote do not count', () => {
    expect(isCovered('/notes', ['// see /notes for details'])).toBe(false);
  });

  test('the root route needs a literal "/" string', () => {
    expect(isCovered('/', ["page.goto('/')"])).toBe(true);
    expect(isCovered('/', ["page.goto('/notes')"])).toBe(false);
  });

  test('regex metacharacters in a segment are escaped', () => {
    expect(routeRegex('/a.b').test("'/aXb'")).toBe(false);
  });

  test('a mention only in a broad sweep spec is not coverage (issue #3521)', () => {
    for (const file of SWEEP_SPECS) {
      expect(isCovered('/notes', [sweep(file, '/notes')]), file).toBe(false);
    }
    expect(
      isCovered('/notes', [
        sweep('accessibility.spec.ts', '/notes'),
        journey('notesPage.spec.ts', '/notes'),
      ]),
    ).toBe(true);
  });

  test('isMentioned still sees the sweep mention that isCovered rejects', () => {
    const src = { file: 'mobileLayout.spec.ts', source: "page.goto('/notes')" };
    expect(isMentioned('/notes', src.source)).toBe(true);
    expect(isCovered('/notes', [src])).toBe(false);
  });
});

describe('routeCoverage', () => {
  test('maps each route to its journey specs, never to a sweep, sorted and de-duplicated', () => {
    const specs = [
      journey('zJourney.spec.ts', '/notes'),
      sweep('accessibility.spec.ts', '/notes'),
      journey('aJourney.spec.ts', '/notes'),
      journey('aJourney.spec.ts', '/notes'),
      journey('contacts.spec.ts', '/contacts'),
    ];
    expect(routeCoverage(['/notes', '/contacts', '/none'], specs)).toEqual({
      '/notes': ['aJourney.spec.ts', 'zJourney.spec.ts'],
      '/contacts': ['contacts.spec.ts'],
      '/none': [],
    });
  });
});

describe('checkRoutes', () => {
  const specs = ["page.goto('/covered')"];
  const reason = 'a reason that is long enough';

  test('passes when every route is covered or exempted', () => {
    expect(checkRoutes(['/covered', '/x'], specs, { '/x': reason }).ok).toBe(true);
  });

  test('a route with no spec at all fails, naming the route', () => {
    const r = checkRoutes(['/covered', '/new-page'], specs, {});
    expect(r.ok).toBe(false);
    expect(r.uncovered).toEqual(['/new-page']);
  });

  test('an unexempted route mentioned only by a sweep fails, naming the route and the sweeps', () => {
    const sweepSpecs = [
      journey('notesPage.spec.ts', '/covered'),
      sweep('accessibility.spec.ts', '/new-page'),
      sweep('mobileLayout.spec.ts', '/new-page'),
    ];
    const r = checkRoutes(['/covered', '/new-page'], sweepSpecs, {});
    expect(r.ok).toBe(false);
    expect(r.uncovered).toEqual(['/new-page']);
    expect(r.sweepOnly).toEqual({
      '/new-page': ['accessibility.spec.ts', 'mobileLayout.spec.ts'],
    });
    expect(r.coverage['/new-page']).toEqual([]);
  });

  test('the same route passes once a journey spec drives it', () => {
    const r = checkRoutes(
      ['/covered', '/new-page'],
      [journey('covered.spec.ts', '/covered'), journey('newPage.spec.ts', '/new-page')],
      {},
    );
    expect(r).toMatchObject({ ok: true, uncovered: [] });
  });

  test('reports a stale exemption (route gone, or now covered by a journey spec)', () => {
    const gone = checkRoutes(['/covered'], specs, { '/removed': reason });
    expect(gone.stale).toEqual(['/removed (no longer a route in App.tsx)']);
    const covered = checkRoutes(['/covered'], specs, { '/covered': reason });
    expect(covered.stale).toEqual([
      '/covered (a journey spec now covers it -- drop the exemption)',
    ]);
    expect(covered.ok).toBe(false);
  });

  test('an exemption for a sweep-only route is not stale: the journey is still missing', () => {
    const r = checkRoutes(
      ['/notes'],
      [sweep('accessibility.spec.ts', '/notes'), sweep('failedLoadStates.spec.ts', '/notes')],
      { '/notes': reason },
    );
    expect(r).toMatchObject({ ok: true, stale: [], badReasons: [] });
  });

  test('rejects an exemption with no real reason', () => {
    const r = checkRoutes(['/x'], specs, { '/x': 'todo' });
    expect(r.badReasons).toEqual(['/x']);
    expect(r.ok).toBe(false);
  });
});

describe('the real repository', () => {
  test('every route in App.tsx has a journey e2e spec or a reasoned exemption', () => {
    const routes = parseRoutes(fs.readFileSync(APP_FILE, 'utf8'));
    expect(routes.length).toBeGreaterThan(15);
    // The 30-route inventory must not shrink while the guard is tightened.
    expect(routes.length).toBeGreaterThanOrEqual(30);
    const result = checkRoutes(routes, loadSpecSources(), loadExemptions());
    expect(result).toMatchObject({ ok: true, uncovered: [], stale: [], badReasons: [] });
  });

  test('the sweep specs are exactly the four broad route sweeps', () => {
    expect(SWEEP_SPECS).toEqual([
      'accessibility.spec.ts',
      'failedLoadStates.spec.ts',
      'mobileLayout.spec.ts',
      'pseudoLocale.spec.ts',
    ]);
  });

  test('loadSpecSources carries the filename, which is what excludes sweeps', () => {
    const specs = loadSpecSources();
    const files = specs.map((s) => s.file);
    expect(files).toContain('accessibility.spec.ts');
    expect(files).toContain('contacts.spec.ts');
    for (const name of SWEEP_SPECS) expect(files).toContain(name);
    expect(specs.find((s) => s.file === 'accessibility.spec.ts').source).toContain('page.goto');
  });
});
