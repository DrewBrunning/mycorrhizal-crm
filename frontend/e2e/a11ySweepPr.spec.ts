import type { Page } from '@playwright/test';
import {
  assertNoBlockingA11yViolations,
  assertNoRepeatedAccessibleNames,
  SKIP_A11Y_SCAN,
  waitForLoading,
} from './fixtures';
import { awaitPinFonts, pinRenderingEnvironment } from './pinnedEnvironment';
import { expectSeededRouteContent, repeatedNameContextsFor, routeFor } from './populatedRoutes';
import { test } from './populatedSeed';

// The populated 375px sweep used to be nightly/release only. This is the
// per-PR subset: the handful of states that exposed #2906 (phone hamburger vs
// pending-share badge) and #2907 (19.9px timeline participant links), plus the
// dashboard, contacts list, settings hub and settings groups. The full route matrix stays in
// a11ySweepPopulated.spec.ts on the nightly/release path.
const PR_ROUTES: readonly string[] = [
  '/',
  '/contacts',
  '/contacts/:id',
  '/shared-with-me',
  '/settings',
  // #3893: the member settings groups. /settings/administration is admin-only,
  // so the nightly sweep's ADMIN_ROUTES covers it instead.
  '/settings/account',
  '/settings/appearance',
  '/settings/privacy',
  '/settings/contacts-fields',
  '/settings/tracking',
  '/settings/integrations',
  '/settings/about',
];

const THEMES = ['light', 'dark'] as const;

// target-size is measured in CSS pixels, so keep the same Chromium/font pin as
// the nightly populated sweep (issue #1479).
test.skip(
  ({ browserName }) => browserName !== 'chromium',
  'populated phone sweep is Chromium-pinned',
);

async function openRoute(page: Page, path: string, theme: 'light' | 'dark'): Promise<void> {
  await page.addInitScript((t) => localStorage.setItem('themePreference', t), theme);
  await pinRenderingEnvironment(page);
  await page.goto(path);
  await awaitPinFonts(page);
  await waitForLoading(page);
}

test.describe('Populated phone-width a11y (PR subset)', {
  annotation: { type: SKIP_A11Y_SCAN, description: 'scans each route/theme explicitly' },
}, () => {
  test.use({ viewport: { width: 375, height: 800 } });

  for (const theme of THEMES) {
    for (const route of PR_ROUTES) {
      test(`route ${route} (${theme}) has no critical or serious a11y violations`, async ({
        page,
        populatedSeed,
      }) => {
        await openRoute(page, routeFor(route, populatedSeed), theme);
        await expectSeededRouteContent(page, route, populatedSeed);
        await assertNoBlockingA11yViolations(page);
        for (const context of repeatedNameContextsFor(route)) {
          await assertNoRepeatedAccessibleNames(page, context);
        }
      });
    }
  }
});
