import { expect, test, waitForLoading } from './fixtures';

// ADR 0050 §6: Settings is a hub of the eight Android configuration groups.
// These journeys cover the hub, the Contacts & fields composition and About;
// the full settings migration sweep (including admin-only views) is tracked by
// #3893.
test.describe('Settings hub and sub-pages', () => {
  test('a non-admin hub links every non-admin group to its sub-page', async ({ page }) => {
    await page.goto('/settings');
    await waitForLoading(page);
    await expect(page.getByRole('heading', { level: 1, name: 'Settings' })).toBeVisible();

    const areas = [
      ['Account', '/settings/account'],
      ['Appearance', '/settings/appearance'],
      ['Privacy & security', '/settings/privacy'],
      ['Contacts & fields', '/settings/contacts-fields'],
      ['Tracking & notifications', '/settings/tracking'],
      ['Integrations', '/settings/integrations'],
      ['About', '/settings/about'],
    ] as const;
    const main = page.getByRole('main');
    for (const [name, href] of areas) {
      await expect(main.getByRole('link', { name: new RegExp(name) })).toHaveAttribute(
        'href',
        href,
      );
    }
    // Page-wide: also checks the drawer hides Administration from members.
    await expect(page.getByRole('link', { name: /Administration/ })).toHaveCount(0);
  });

  test('contacts and fields lists field visibility, custom fields and link types', async ({
    page,
  }) => {
    await page.goto('/settings/contacts-fields');
    await waitForLoading(page);
    await expect(page.getByRole('heading', { level: 1, name: 'Contacts & fields' })).toBeVisible();
    await expect(page.getByRole('heading', { level: 2, name: 'Contact Fields' })).toBeVisible();
    await expect(page.getByRole('heading', { level: 2, name: 'Custom Fields' })).toBeVisible();
    await expect(page.getByRole('heading', { level: 2, name: 'Link types' })).toBeVisible();
  });

  test('about renders the build version card', async ({ page }) => {
    await page.goto('/settings/about');
    await waitForLoading(page);
    await expect(page.getByRole('heading', { level: 1, name: 'About' })).toBeVisible();
    await expect(page.getByRole('heading', { level: 2, name: 'About' })).toBeVisible();
    await expect(page.getByText('Version', { exact: true })).toBeVisible();
  });

  for (const route of [
    '/settings/account',
    '/settings/appearance',
    '/settings/privacy',
    '/settings/tracking',
    '/settings/integrations',
    '/settings/administration',
  ]) {
    test(`${route} renders its page heading`, async ({ page }) => {
      await page.goto(route);
      await waitForLoading(page);
      await expect(page.getByRole('heading', { level: 1 })).toBeVisible();
    });
  }
});
