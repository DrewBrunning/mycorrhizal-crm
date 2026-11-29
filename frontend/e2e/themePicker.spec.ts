import { expect, test } from './fixtures';

// #3041: the color-theme picker in Settings. The choice is stored as `themeId`
// and survives a reload; an id that no longer exists falls back to the default.
test.describe('Theme picker', () => {
  test('selecting a theme persists across a reload and sets data-theme', async ({ page }) => {
    await page.goto('/settings');
    const picker = page.getByRole('combobox', { name: 'Color theme' });
    await expect(picker).toBeVisible();
    await picker.click();
    await page.getByRole('option', { name: 'Mycorrhizal' }).click();

    await expect(page.locator('html')).toHaveAttribute('data-theme', 'mycorrhizal');
    expect(await page.evaluate(() => localStorage.getItem('themeId'))).toBe('mycorrhizal');

    await page.reload();
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'mycorrhizal');
    await expect(page.getByRole('combobox', { name: 'Color theme' })).toContainText('Mycorrhizal');
  });

  test('an unknown stored theme id falls back to the default theme', async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('themeId', 'no-such-theme'));
    await page.goto('/settings');
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'mycorrhizal');
  });

  test('the default theme paints the page with its generated palette', async ({ page }) => {
    await page.addInitScript(() => localStorage.setItem('themePreference', 'light'));
    await page.goto('/');
    const bg = await page.evaluate(() => getComputedStyle(document.body).backgroundColor);
    // bone #FAF5EA -- the Mycorrhizal background.default, unchanged by the theme system.
    expect(bg).toBe('rgb(250, 245, 234)');
  });
});
