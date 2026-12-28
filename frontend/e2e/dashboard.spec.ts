import {
  createTestContact,
  deleteTestContact,
  expect,
  tabTo,
  test,
  waitForLoading,
} from './fixtures';
import { API_BASE_URL } from './global-setup';

// Authenticated via the shared storageState (see playwright.config.ts).
//
// Tagged @prod-defaults (issue #274): part of the small subset re-run under
// production-default settings (real rate limit, CardDAV off) — the dashboard
// is the post-login landing page, and the navigation tests cover the sidebar
// the whole session depends on.
test.describe('Dashboard', { tag: '@prod-defaults' }, () => {
  test('should display dashboard', async ({ page }) => {
    await page.goto('/');
    await expect(page.getByRole('heading', { name: /dashboard/i })).toBeVisible();
  });

  test('should display three dashboard sections', async ({ page }) => {
    await page.goto('/');
    await waitForLoading(page);

    await expect(page.getByText('Upcoming birthdays').first()).toBeVisible();
    await expect(page.getByText('Upcoming reminders').first()).toBeVisible();
    await expect(page.getByText('Stay in touch').first()).toBeVisible();
  });

  test('should render the Stay in touch section', async ({ page }) => {
    await page.goto('/');
    await waitForLoading(page);

    const stayInTouchSection = page.getByText('Stay in touch').locator('..');
    await expect(stayInTouchSection).toBeVisible();
  });

  // #4383: the reminder title is a real link, so it works without a mouse.
  test('should open a reminder contact with the keyboard', async ({ page }) => {
    const contact = await createTestContact(page.request);
    const message = `Keyboard reminder ${contact.firstname}`;

    try {
      const response = await page.request.post(`${API_BASE_URL}/contacts/${contact.ID}/reminders`, {
        data: {
          message,
          by_mail: false,
          // Overdue by a day, so it is within the dashboard's capped list.
          remind_at: new Date(Date.now() - 24 * 60 * 60 * 1000).toISOString(),
          recurrence: 'once',
          reoccur_from_completion: false,
          contact_id: contact.ID,
        },
      });
      expect(response.ok(), `failed to create reminder: ${response.status()}`).toBeTruthy();

      await page.goto('/');
      await waitForLoading(page);
      await tabTo(page, page.getByRole('link', { name: message }));
      await page.keyboard.press('Enter');

      await expect(page).toHaveURL(new RegExp(`/contacts/${contact.ID}$`));
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });
});

test.describe('Navigation', { tag: '@prod-defaults' }, () => {
  test('should navigate to contacts from sidebar', async ({ page }) => {
    await page.goto('/');
    await page.getByRole('link', { name: /contacts/i }).click();
    await expect(page).toHaveURL(/\/contacts/);
    await expect(page.getByRole('heading', { name: /contacts/i })).toBeVisible();
  });

  test('should navigate to activities from sidebar', async ({ page }) => {
    await page.goto('/');
    await page.getByRole('link', { name: /activities/i }).click();
    await expect(page).toHaveURL(/\/activities/);
  });

  test('should navigate to settings from sidebar', async ({ page }) => {
    await page.goto('/');
    // The sidebar is a flat list — one item goes straight to /settings,
    // there is no submenu to expand. Its i18n key is `nav.profile` but the
    // rendered label is "Settings" (a stale key name from before a rename).
    await page.locator('.MuiDrawer-root a[href="/settings"]').click();
    await expect(page).toHaveURL(/\/settings/);
  });
});
