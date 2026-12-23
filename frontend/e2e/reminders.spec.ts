import {
  createTestContact,
  deleteTestContact,
  expect,
  stableClick,
  test,
  waitForLoading,
} from './fixtures';
import { expectFocusNotLost } from './focusOrder';

// Authenticated via the shared storageState (see playwright.config.ts).
// Each test runs against its own throwaway contact.
//
// waitForLoading + stableClick here for the same reason timeline.spec.ts needs
// them: the contact detail page mounts every panel eagerly and a section above
// Reminders (ConnectionsPanel) can defer its own fetch behind an
// IntersectionObserver, shifting the page mid-click. Without them the click on
// "Add Reminder" intermittently lands on the wrong element under parallel load.
test.describe('Reminders', () => {
  test('should create a reminder from a contact detail page', async ({ page }) => {
    const contact = await createTestContact(page.request);

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);

      await stableClick(page.getByRole('button', { name: /add.*reminder/i }));
      await expect(page.getByRole('dialog')).toBeVisible();

      await page.getByRole('textbox', { name: /message/i }).fill('E2E Test Reminder');
      await page.getByRole('button', { name: /save|create/i }).click();

      // Dialog closes and the reminder shows up in the list.
      await expect(page.getByRole('dialog')).toBeHidden();
      await expect(page.getByText('E2E Test Reminder')).toBeVisible();
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });

  test('should show reminder form fields', async ({ page }) => {
    const contact = await createTestContact(page.request);

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);

      await stableClick(page.getByRole('button', { name: /add.*reminder/i }));
      await expect(page.getByRole('dialog')).toBeVisible();

      await expect(page.getByRole('textbox', { name: /message/i })).toBeVisible();
      await expect(page.getByLabel(/date/i).first()).toBeVisible();

      await page.keyboard.press('Escape');
      await expect(page.getByRole('dialog')).toBeHidden();
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });

  test('deleting a reminder keeps focus on the page', async ({ page }) => {
    const contact = await createTestContact(page.request);

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);

      await stableClick(page.getByRole('button', { name: /add.*reminder/i }));
      await expect(page.getByRole('dialog')).toBeVisible();
      await page.getByRole('textbox', { name: /message/i }).fill('E2E Delete Reminder');
      await page.getByRole('button', { name: /save|create/i }).click();
      await expect(page.getByRole('dialog')).toBeHidden();
      await expect(page.getByText('E2E Delete Reminder')).toBeVisible();

      await page.getByRole('button', { name: 'Delete E2E Delete Reminder' }).click();
      const confirm = page.getByRole('dialog');
      await expect(confirm).toBeVisible();
      await confirm.getByRole('button', { name: /^Delete$/ }).click();
      await expect(confirm).toBeHidden();
      await expect(page.getByText('E2E Delete Reminder')).toHaveCount(0);

      // #2920 item 7: the reminder card and its Delete button are gone; focus
      // must not fall to <body> (#2918).
      await expectFocusNotLost(page, 'reminder delete');
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });
});
