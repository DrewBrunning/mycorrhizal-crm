// e2e/focusObscuredSweep.spec.ts
//
// WCAG 2.2 SC 2.4.11 Focus Not Obscured (Minimum) over EVERY web route, not
// just the few `accessibility.spec.ts` walks per PR (#3210, #3211).
//
// For each App.tsx route (the same `loadRoutes()` inventory and populated worker
// seed as `a11ySweepPopulated.spec.ts`) this presses Tab, then Shift+Tab from the
// bottom of the page, and fails any focused control that no `elementFromPoint`
// sample hits (the `obscured` rule in `focusOrder.ts`), at 1280x720, 375x800 and
// 320x256 (a 400% zoom of 1280x1024), with reduced motion on so scrolling has
// settled before the probe. The main dialogs and menus reachable from the busiest
// pages are walked too.
//
// Off the per-PR path like the populated axe sweep: ~60 walks, so it self-skips
// unless RUN_A11Y_SWEEP=1 (the nightly `e2e-a11y-sweep` job sets it).

import type { Page } from '@playwright/test';
import { loadRoutes } from '../scripts/check-e2e-routes.mjs';
import { expect, SKIP_A11Y_SCAN, waitForLoading } from './fixtures';
import { describeActiveStop, walkTabOrder } from './focusWalk';
import { ADMIN_ROUTES, ROUTE_EXEMPTIONS, routeFor } from './populatedRoutes';
import { test } from './populatedSeed';

test.skip(
  process.env.RUN_A11Y_SWEEP !== '1',
  'nightly focus-not-obscured sweep (#3210); set RUN_A11Y_SWEEP=1 to run it',
);

test.beforeEach(({ browserName }) => {
  test.skip(browserName !== 'chromium', 'focus-not-obscured sweep is Chromium-only');
});

const VIEWPORTS = [
  { width: 1280, height: 720 },
  { width: 375, height: 800 },
  { width: 320, height: 256 },
] as const;
const DIRECTIONS = ['forward', 'backward'] as const;
const MAX_TAB_STEPS = 400;

const ROUTES = loadRoutes();
expect(ROUTES.length, 'App.tsx parsed to no routes').toBeGreaterThan(20);
const SEEDED_ROUTES = ROUTES.filter(
  (route: string) => !Object.hasOwn(ROUTE_EXEMPTIONS, route) && !ADMIN_ROUTES.includes(route),
);

async function openRoute(page: Page, path: string): Promise<void> {
  await page.emulateMedia({ reducedMotion: 'reduce' });
  await page.addInitScript(() => localStorage.setItem('themePreference', 'light'));
  await page.goto(path);
  await waitForLoading(page);
}

async function expectNothingObscured(page: Page, label: string): Promise<void> {
  for (const direction of DIRECTIONS) {
    const walk = await walkTabOrder(page, MAX_TAB_STEPS, { direction });
    expect(walk.stops.length, `${label}: no tab stops (${direction})`).toBeGreaterThan(0);
    const obscured = walk.stops.filter((stop) => stop.obscured).map((stop) => stop.label);
    expect(obscured, `${label}: ${direction}`).toEqual([]);
  }
}

const isPhone = (page: Page) => (page.viewportSize()?.width ?? 1280) < 600;

// Dialogs (Tab is trapped, so the ordinary walk applies) and menus (MUI closes a
// menu on Tab, so its items are visited with the arrow keys instead). Each
// opener leaves the surface open; `null` skips a surface a viewport does not have.
type Surface = {
  name: string;
  route: string;
  kind: 'dialog' | 'menu';
  open: (page: Page) => Promise<void> | null;
};

const SURFACES: readonly Surface[] = [
  {
    name: 'add contact dialog',
    route: '/contacts',
    kind: 'dialog',
    open: (p) => p.getByRole('button', { name: 'Add Contact' }).first().click(),
  },
  {
    name: 'import dialog',
    route: '/contacts',
    kind: 'dialog',
    open: async (p) => {
      if (isPhone(p)) {
        await p.getByRole('button', { name: 'More actions' }).click();
        await p.getByRole('menuitem', { name: /import/i }).click();
      } else {
        await p.getByRole('button', { name: 'Import' }).click();
      }
    },
  },
  {
    name: 'review duplicates dialog',
    route: '/contacts',
    kind: 'dialog',
    open: async (p) => {
      if (isPhone(p)) {
        await p.getByRole('button', { name: 'More actions' }).click();
        await p.getByRole('menuitem', { name: /duplicates/i }).click();
      } else {
        await p.getByRole('button', { name: 'Review duplicates' }).click();
      }
    },
  },
  {
    name: 'contacts filters',
    route: '/contacts',
    kind: 'dialog',
    open: (p) => (isPhone(p) ? p.getByRole('button', { name: 'Filters' }).click() : null),
  },
  {
    name: 'contacts more-actions menu',
    route: '/contacts',
    kind: 'menu',
    open: (p) => (isPhone(p) ? p.getByRole('button', { name: 'More actions' }).click() : null),
  },
  {
    name: 'account menu',
    route: '/',
    kind: 'menu',
    open: (p) => (isPhone(p) ? p.getByRole('button', { name: 'Account' }).click() : null),
  },
];

async function expectMenuItemsVisible(page: Page, label: string): Promise<void> {
  const items = await page.getByRole('menuitem').count();
  expect(items, `${label}: menu has no items`).toBeGreaterThan(0);
  for (const key of ['ArrowDown', 'ArrowUp']) {
    for (let i = 0; i <= items; i++) {
      await page.keyboard.press(key);
      const stop = await describeActiveStop(page);
      expect(stop.obscured, `${label}: ${stop.label} (${key})`).toBe(false);
    }
  }
}

for (const viewport of VIEWPORTS) {
  test.describe(`Focus not obscured, every route (${viewport.width}x${viewport.height})`, {
    annotation: { type: SKIP_A11Y_SCAN, description: 'presses Tab; the page state is unchanged' },
  }, () => {
    test.use({ viewport });

    for (const route of SEEDED_ROUTES) {
      test(`route ${route}`, async ({ page, populatedSeed }) => {
        const path = routeFor(route, populatedSeed);
        await openRoute(page, path);
        await expectNothingObscured(page, path);
      });
    }

    for (const surface of SURFACES) {
      test(surface.name, async ({ page }) => {
        await openRoute(page, surface.route);
        const opening = surface.open(page);
        test.skip(opening === null, `${surface.name} does not exist at this width`);
        await opening;
        if (surface.kind === 'menu') {
          await expectMenuItemsVisible(page, surface.name);
        } else {
          await expectNothingObscured(page, surface.name);
        }
      });
    }
  });

  test.describe(`Focus not obscured, admin routes (${viewport.width}x${viewport.height})`, {
    annotation: { type: SKIP_A11Y_SCAN, description: 'presses Tab; the page state is unchanged' },
  }, () => {
    test.use({ viewport, sharedUser: true });

    for (const route of ADMIN_ROUTES) {
      test(`route ${route}`, async ({ page }) => {
        await openRoute(page, route);
        await expectNothingObscured(page, route);
      });
    }
  });
}
