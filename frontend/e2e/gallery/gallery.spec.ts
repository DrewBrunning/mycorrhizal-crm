import { expect, test } from '@playwright/test';

// The internal theme gallery (#3055): ?theme=&mode= pins the theme for this page
// load only -- nothing is read from or written to localStorage.
const SECTIONS = [
  'typography',
  'buttons',
  'forms',
  'feedback',
  'surfaces',
  'data',
  'navigation',
  'overlays',
  'indicators',
  'states',
  'samples',
  'roles',
];

test('every section is on the page', async ({ page }) => {
  await page.goto('/gallery.html');
  for (const id of SECTIONS) {
    await expect(page.getByTestId(`gallery-${id}`)).toBeVisible();
  }
});

test('?theme and ?mode apply without touching localStorage', async ({ page }) => {
  await page.goto('/gallery.html?theme=mycorrhizal&mode=dark');
  await expect(page.getByTestId('gallery-current')).toContainText('mycorrhizal');
  await expect(page.getByTestId('gallery-current')).toContainText('dark');
  await expect(page.locator('html')).toHaveAttribute('data-color-mode', 'dark');
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'mycorrhizal');
  // The i18n language detector caches its own key; the theme keys must stay unset.
  const keys = await page.evaluate(() => Object.keys(localStorage));
  expect(keys.filter((k) => /theme/i.test(k))).toEqual([]);
});

test('an unknown theme id falls back to the default theme', async ({ page }) => {
  await page.goto('/gallery.html?theme=no-such-theme&mode=light');
  await expect(page.getByTestId('gallery-current')).toContainText('mycorrhizal');
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'mycorrhizal');
});

test('a stored preference does not leak into the gallery', async ({ page }) => {
  await page.addInitScript(() => {
    localStorage.setItem('themePreference', 'dark');
    localStorage.setItem('themeId', 'professional');
  });
  await page.goto('/gallery.html?theme=mycorrhizal&mode=light');
  await expect(page.locator('html')).toHaveAttribute('data-color-mode', 'light');
  await expect(page.locator('html')).toHaveAttribute('data-theme', 'mycorrhizal');
  // The pre-existing values are left exactly as they were.
  expect(await page.evaluate(() => localStorage.getItem('themePreference'))).toBe('dark');
});

test('the roles panel reports a passing verdict for the shipped themes', async ({ page }) => {
  await page.goto('/gallery.html?theme=mycorrhizal&mode=light');
  await expect(page.getByTestId('gallery-roles-verdict')).toContainText('all pairs pass');
});
