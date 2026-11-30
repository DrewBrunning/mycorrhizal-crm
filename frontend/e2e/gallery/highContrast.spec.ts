import { expect, test } from '@playwright/test';

// #3045: the high-contrast tier widens control borders to 2px. This is the
// rendered result, not just the theme metadata, so a missing MUI override
// (e.g. the outlined input's notched outline) fails here.
for (const [theme, expected] of [
  ['high-contrast', '2px'],
  ['mycorrhizal', '1px'],
] as const) {
  test(`${theme} outlined text fields have a ${expected} border`, async ({ page }) => {
    await page.goto(`/gallery.html?theme=${theme}&mode=light`);
    await expect(page.getByTestId('gallery-title')).toBeVisible();

    const borderWidth = await page
      .locator('.MuiOutlinedInput-notchedOutline')
      .first()
      .evaluate((el) => getComputedStyle(el).borderTopWidth);
    expect(borderWidth).toBe(expected);
  });
}

test('high-contrast status chips keep their text label', async ({ page }) => {
  await page.goto('/gallery.html?theme=high-contrast&mode=light');
  await expect(page.getByTestId('gallery-title')).toBeVisible();
  const feedback = page.locator('section').filter({ has: page.getByTestId('gallery-feedback') });
  await expect(feedback.getByText('success outlined', { exact: true })).toBeVisible();
  await expect(feedback.getByText('error outlined', { exact: true })).toBeVisible();
});
