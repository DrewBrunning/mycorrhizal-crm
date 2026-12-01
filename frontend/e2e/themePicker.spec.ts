import type { Page } from '@playwright/test';
import { THEME_TOKENS } from '../src/themes/generated/tokens';
import { expect, test } from './fixtures';

/** `#RRGGBB` as the `rgb(r, g, b)` string `getComputedStyle` reports. */
function hexToRgb(hex: string): string {
  const m = /^#([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})$/i.exec(hex);
  if (!m) throw new Error(`not a #RRGGBB colour: ${hex}`);
  return `rgb(${m
    .slice(1)
    .map((h) => parseInt(h, 16))
    .join(', ')})`;
}

async function bodyBackground(page: Page): Promise<string> {
  return page.evaluate(() => getComputedStyle(document.body).backgroundColor);
}

/** Opens Settings' color-theme picker and clicks the theme with `data-value` = `id`. */
async function pickTheme(page: Page, id: string): Promise<void> {
  await page.goto('/settings');
  const picker = page.getByRole('combobox', { name: 'Color theme' });
  await expect(picker).toBeVisible();
  await picker.click();
  // MUI marks group headings as options too; only the theme items carry data-value.
  await page.getByRole('listbox').locator(`[data-value="${id}"]`).click();
}

// #3041: the color-theme picker in Settings. The choice is stored as `themeId`,
// repaints the page with that theme's palette, and survives a reload; an id
// that no longer exists falls back to the default. #3105: the assertions check
// the painted colours, not only the stored id.
test.describe('Theme picker', () => {
  test('selecting a theme repaints the page and persists across a reload', async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('themePreference', 'light'));
    const expected = hexToRgb(THEME_TOKENS.graphite.light.background.default);
    await pickTheme(page, 'graphite');

    await expect(page.locator('html')).toHaveAttribute('data-theme', 'graphite');
    expect(await page.evaluate(() => localStorage.getItem('themeId'))).toBe('graphite');
    await expect.poll(() => bodyBackground(page)).toBe(expected);

    await page.reload();
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'graphite');
    await expect.poll(() => bodyBackground(page)).toBe(expected);
  });

  test('picking high-contrast in dark mode paints its dark palette', async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('themePreference', 'dark'));
    await pickTheme(page, 'high-contrast');

    await expect(page.locator('html')).toHaveAttribute('data-theme', 'high-contrast');
    await expect
      .poll(() => bodyBackground(page))
      .toBe(hexToRgb(THEME_TOKENS['high-contrast'].dark.background.default));
  });

  test('an unknown stored theme id falls back to the default theme', async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('themeId', 'no-such-theme'));
    await page.goto('/settings');
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'mycorrhizal');
  });

  test('the default theme paints the page with its generated palette', async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('themePreference', 'light'));
    await page.goto('/');
    // Mycorrhizal light mode uses the darker bone canvas (#EFE7D9); the cream
    // (#FAF5EA) is the raised surface for the sidebar, cards and panels.
    expect(await bodyBackground(page)).toBe('rgb(239, 231, 217)');
  });
});
