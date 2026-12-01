// Guard for issue #3104: every rendered route is scanned per theme by
// accessibility.spec.ts. The per-theme route scans (`AUTH_ROUTES` x every
// theme variant under A11Y_ALL_THEMES=1) silently missed four pages the
// default-theme populated sweep covers, so pages painting theme roles directly
// were never scanned under a non-default theme.
//
// The rendered-route list comes from the router itself (the same
// `loadRoutes()` parse the populated sweep and check-e2e-routes.mjs use), so a
// new page fails this guard until it joins `AUTH_ROUTES` or a listed
// exemption. The spec file cannot be imported outside the Playwright runner,
// so its route tables are read from source.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { describe, expect, it } from 'vitest';
import { loadRoutes } from '../scripts/check-e2e-routes.mjs';

const SPEC_SOURCE = readFileSync(resolve(__dirname, 'accessibility.spec.ts'), 'utf8');
const POPULATED_ROUTES_SOURCE = readFileSync(resolve(__dirname, 'populatedRoutes.ts'), 'utf8');

/** The `[name, path]` route paths of a `const NAME = [ ... ];` table in the spec. */
function routeTable(source: string, name: string): string[] {
  const start = source.indexOf(`const ${name}`);
  expect(start, `${name} is declared in accessibility.spec.ts`).toBeGreaterThanOrEqual(0);
  const end = source.indexOf('];', start);
  const body = source.slice(start, end);
  return [...body.matchAll(/\[\s*'[^']+',\s*'([^']+)'\s*\]/g)].map((m) => m[1]);
}

/** `ROUTE_EXEMPTIONS`' keys in populatedRoutes.ts (that module imports Playwright fixtures). */
function routeExemptions(): string[] {
  const start = POPULATED_ROUTES_SOURCE.indexOf('export const ROUTE_EXEMPTIONS');
  expect(start, 'ROUTE_EXEMPTIONS is exported from populatedRoutes.ts').toBeGreaterThanOrEqual(0);
  const end = POPULATED_ROUTES_SOURCE.indexOf('};', start);
  return [...POPULATED_ROUTES_SOURCE.slice(start, end).matchAll(/^\s*'(\/[^']*)':/gm)].map(
    (m) => m[1],
  );
}

/** A spec route (`/contacts/:contactId`, `/search?q=Alice`) in the router's `:id` form. */
function normalize(route: string): string {
  return route.split('?')[0].replace(/:[A-Za-z]+/g, ':id');
}

// Covered per theme by the "status text and landmarks (#1792)" block, which
// stubs their admin APIs instead of using the plain route loop.
const STATUS_BLOCK_ROUTES = ['/system-status', '/system-events'] as const;

describe('accessibility.spec.ts per-theme route coverage (#3104)', () => {
  it('the status-block exemptions are really scanned there', () => {
    const block = SPEC_SOURCE.slice(SPEC_SOURCE.indexOf("'status text and landmarks (#1792)'"));
    for (const route of STATUS_BLOCK_ROUTES) {
      expect(block, `${route} is navigated in the status block`).toContain(`'${route}'`);
    }
  });

  it('scans every rendered route except redirect-only and status-block routes', () => {
    const scanned = new Set(
      [
        ...routeTable(SPEC_SOURCE, 'AUTH_ROUTES'),
        ...routeTable(SPEC_SOURCE, 'LOGGED_OUT_ROUTES'),
      ].map(normalize),
    );
    const exempt = new Set<string>([...routeExemptions(), ...STATUS_BLOCK_ROUTES]);
    const missing = loadRoutes().filter((r: string) => !exempt.has(r) && !scanned.has(r));
    expect(missing, 'rendered routes missing from AUTH_ROUTES').toEqual([]);
  });

  it('lists no route twice', () => {
    const auth = routeTable(SPEC_SOURCE, 'AUTH_ROUTES').map(normalize);
    expect(auth.length, 'no duplicate AUTH_ROUTES entries').toBe(new Set(auth).size);
  });
});
