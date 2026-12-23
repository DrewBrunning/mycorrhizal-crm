import type { Page } from '@playwright/test';
import { expect, LOGGED_OUT, test, waitForLoading } from './fixtures';

// WCAG 1.4.10 Reflow, 1.4.12 Text Spacing and forced-colors resilience.
// These are deliberately small, stable smoke checks on representative routes:
// the existing mobileLayout spec covers fixed phone widths and locale
// expansion, but nothing simulated a 320px/400%-zoom viewport, injected the
// 1.4.12 text-spacing overrides, or ran with the OS forced-colors palette.
const ROUTES: ReadonlyArray<[string, string]> = [
  ['dashboard', '/'],
  ['contacts', '/contacts'],
  ['settings', '/settings'],
  // #3893: the two densest settings groups (the hub itself is only a link list).
  ['settings-account', '/settings/account'],
  ['settings-integrations', '/settings/integrations'],
];

async function open(page: Page, route: string): Promise<void> {
  await page.goto(route);
  await waitForLoading(page);
  await page.evaluate(() => document.fonts.ready);
}

async function horizontalOverflowPx(page: Page): Promise<number> {
  return page.evaluate(
    () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
  );
}

test.describe('320px reflow (400% zoom equivalent)', () => {
  test.use({ viewport: { width: 320, height: 800 } });

  for (const [name, route] of ROUTES) {
    test(`${name} reflows without horizontal scrolling`, async ({ page }) => {
      await open(page, route);
      expect(await horizontalOverflowPx(page), `${route} overflows at 320px`).toBeLessThanOrEqual(
        1,
      );
    });
  }
});

test.describe('WCAG 1.4.12 text spacing', () => {
  test.use({ viewport: { width: 1280, height: 900 } });

  for (const [name, route] of ROUTES) {
    test(`${name} keeps its content visible under user text spacing`, async ({ page }) => {
      await open(page, route);
      await page.addStyleTag({
        content: `
          * { line-height: 1.5 !important; letter-spacing: 0.12em !important; word-spacing: 0.16em !important; }
          p { margin-bottom: 2em !important; }
        `,
      });
      await page.evaluate(
        () =>
          new Promise<void>((resolve) =>
            requestAnimationFrame(() => requestAnimationFrame(() => resolve())),
          ),
      );
      expect(
        await horizontalOverflowPx(page),
        `${route} overflows with text spacing`,
      ).toBeLessThanOrEqual(1);
      // The page still has a visible heading rather than collapsing its layout.
      await expect(page.getByRole('heading').first()).toBeVisible();
    });
  }
});

test.describe('forced-colors mode', () => {
  test.use({ viewport: { width: 1280, height: 900 } });
  test.skip(
    ({ browserName }) => browserName !== 'chromium',
    'forced-colors emulation is Chromium-pinned',
  );

  for (const [name, route] of ROUTES) {
    test(`${name} keeps content and the skip link usable`, async ({ page }) => {
      await page.emulateMedia({ forcedColors: 'active' });
      await open(page, route);

      expect(
        await horizontalOverflowPx(page),
        `${route} overflows under forced colors`,
      ).toBeLessThanOrEqual(1);
      await expect(page.getByRole('heading').first()).toBeVisible();

      // A forced palette must not hide the first keyboard stop.
      await page.keyboard.press('Tab');
      const skipLink = page.locator('a[href="#main-content"]');
      await expect(skipLink).toBeFocused();
      const box = await skipLink.boundingBox();
      expect(box, 'forced-colors skip link has no box').not.toBeNull();
      expect(box?.x ?? -1).toBeGreaterThanOrEqual(0);
      await expect(skipLink).toHaveText(/\S/);
    });
  }
});

// #3098: BrandLogo paints the mark as `background-color` through a CSS mask.
// Forced colours force `background-color` to the system Canvas, so the mark was
// drawn in the page's own background colour and vanished (a regression from
// #3094, when it stopped being an <img>). The mask must be filled with the
// system text colour instead: different from the body's background, equal to
// the body's text colour.
async function expectLogosUseCanvasText(page: Page): Promise<void> {
  const logos = page.locator('[role="img"][aria-label="Mycorrhizal CRM"]');
  await expect(logos.first()).toBeVisible();
  const result = await logos.evaluateAll((els) => {
    const body = getComputedStyle(document.body);
    return {
      bodyBackground: body.backgroundColor,
      bodyColor: body.color,
      logos: els
        .filter((el) => el.getBoundingClientRect().width > 0)
        .map((el) => getComputedStyle(el).backgroundColor),
    };
  });
  expect(result.logos.length, 'no visible brand mark').toBeGreaterThan(0);
  for (const fill of result.logos) {
    expect(fill, 'brand mark is painted in the forced Canvas colour').not.toBe(
      result.bodyBackground,
    );
    expect(fill, 'brand mark is not painted in the forced CanvasText colour').toBe(
      result.bodyColor,
    );
  }
}

test.describe('forced-colors mode: brand mark (#3098)', () => {
  test.use({ viewport: { width: 1280, height: 900 } });
  test.skip(
    ({ browserName }) => browserName !== 'chromium',
    'forced-colors emulation is Chromium-pinned',
  );

  test('the sidebar brand mark stays visible', async ({ page }) => {
    await page.emulateMedia({ forcedColors: 'active' });
    await open(page, '/');
    await expectLogosUseCanvasText(page);
  });

  test.describe('logged out', () => {
    test.use({ storageState: LOGGED_OUT });

    test('the login brand mark stays visible', async ({ page }) => {
      await page.emulateMedia({ forcedColors: 'active' });
      await open(page, '/login');
      await expectLogosUseCanvasText(page);
    });
  });
});
