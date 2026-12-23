import { expect, test as setup } from '@playwright/test';
import { dismissPasskeyOffer } from './fixtures';
import { TEST_USER } from './global-setup';

export const STORAGE_STATE = 'playwright/.auth/user.json';

setup('authenticate', async ({ page }) => {
  // This project uses the base `@playwright/test` page, not the fixtures
  // `page`, so it must arm the passkey-offer handler itself. A password
  // sign-in queues the one-time "Sign in faster with a passkey?" offer; when
  // its async lookup wins the race with the dashboard's first paint, the open
  // modal marks the rest of the app aria-hidden and every role-based locator
  // below (including the dashboard heading) stops being found (#3700).
  await dismissPasskeyOffer(page);
  await page.goto('/');

  await page.getByLabel(/username or email/i).fill(TEST_USER.username);
  await page.getByLabel(/password/i).fill(TEST_USER.password);
  await page.getByRole('button', { name: /login/i }).click();

  // Landing on the dashboard confirms both the cookie and cached user info are set.
  await expect(page.getByRole('heading', { name: /dashboard/i })).toBeVisible({
    timeout: 15000,
  });

  await page.context().storageState({ path: STORAGE_STATE });
});
