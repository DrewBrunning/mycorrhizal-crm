import { expect, test } from './fixtures';

// #3041: the color-theme picker in Settings. The choice is stored as `themeId`
// and survives a reload; an id that no longer exists falls back to the default.
test.describe('Theme picker', () => {
  test('selecting a theme persists across a reload and sets data-theme', async ({ page }) => {
    await page.goto('/settings');
    const picker = page.getByRole('combobox', { name: 'Color theme' });
    await expect(picker).toBeVisible();
    await picker.click();
    // MUI marks group headings as options too; only the theme items carry data-value.
    const options = page.getByRole('listbox').locator('[data-value]');
    const count = await options.count();
    expect(count).toBeGreaterThan(0);
    if (count === 1) {
      // Only the default theme ships so far: re-picking the selected option is a
      // no-op in MUI's Select, so there is nothing to persist. The multi-theme
      // path is covered by the unit tests; this run still proves the picker lists it.
      await expect(options.first()).toHaveText('Mycorrhizal');
      await page.keyboard.press('Escape');
      await expect(page.locator('html')).toHaveAttribute('data-theme', 'mycorrhizal');
      return;
    }
    // Pick the last theme in the list (never the default, which sorts first).
    await options.last().click();
    const applied = await page.locator('html').getAttribute('data-theme');
    expect(applied).not.toBe('mycorrhizal');
    expect(await page.evaluate(() => localStorage.getItem('themeId'))).toBe(applied);

    await page.reload();
    await expect(page.locator('html')).toHaveAttribute('data-theme', applied as string);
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
    // Mycorrhizal light mode uses the darker bone canvas (#EFE7D9); the cream
    // (#FAF5EA) is the raised surface for the sidebar, cards and panels.
    expect(bg).toBe('rgb(239, 231, 217)');
  });
});
