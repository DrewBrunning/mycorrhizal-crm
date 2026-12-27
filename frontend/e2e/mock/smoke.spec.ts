import { expect, test } from '@playwright/test';

// Issue #4138: browser smoke for the Vite dev server in mock-API mode. Runs
// without a Go backend through playwright.mock.config.ts (its own port, no
// globalSetup, contract-fixture responses served by the MSW browser worker).
test('sign in against the mock API, then view the dashboard, contacts and a contact', async ({
  page,
}) => {
  await page.goto('/');

  await page.getByLabel(/username or email/i).fill('mockuser');
  await page.getByLabel(/password/i).fill('anything');
  await page.getByRole('button', { name: /login/i }).click();

  await expect(page.getByRole('heading', { name: /dashboard/i })).toBeVisible();

  await page.getByRole('link', { name: /contacts/i }).click();
  await expect(page).toHaveURL(/\/contacts$/);
  await expect(page.getByRole('heading', { name: /contacts/i })).toBeVisible();

  const contactCard = page.locator('[data-contact-id="11"]');
  await expect(contactCard).toBeVisible();
  await contactCard.click();

  await expect(page).toHaveURL(/\/contacts\/11$/);
  await expect(page.getByRole('heading', { name: /Fixture.*Primary/ })).toBeVisible();
});
