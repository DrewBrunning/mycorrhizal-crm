import {
  createTestContact,
  deleteTestContact,
  expect,
  expectLiveAnnouncement,
  searchContact,
  tabTo,
  test,
  waitForLoading,
} from './fixtures';
import { API_BASE_URL } from './global-setup';

// Authenticated via the shared storageState (see playwright.config.ts) — no
// per-test login needed.
//
// Tagged @prod-defaults (issue #274): part of the small subset re-run under
// production-default settings (real rate limit, CardDAV off) — list → search
// → detail → create → edit → delete covers the core CRUD surface a real
// browser session exercises.
test.describe('Contacts', { tag: '@prod-defaults' }, () => {
  test('should display contacts page with filter controls', async ({ page }) => {
    await page.goto('/contacts');

    await expect(page.getByRole('heading', { name: /contacts/i })).toBeVisible();
    await expect(page.getByLabel(/filter by circle/i)).toBeVisible();
    await expect(page.getByLabel(/show archived/i)).toBeVisible();
    await expect(page.getByRole('button', { name: /add/i })).toBeVisible();
  });

  test('should find seeded contacts via search', async ({ page }) => {
    await page.goto('/contacts');
    await waitForLoading(page);

    await searchContact(page, 'Alice');
    await expect(page.getByText('Alice Johnson')).toBeVisible();

    await searchContact(page, 'Bob');
    await expect(page.getByText('Bob Smith')).toBeVisible();
  });

  test('should navigate to contact detail', async ({ page }) => {
    await page.goto('/contacts');
    await waitForLoading(page);

    await searchContact(page, 'Alice');
    await page.getByText('Alice Johnson').click();

    await expect(page).toHaveURL(/\/contacts\/\d+/);
    await expect(page.getByText('alice@example.com')).toBeVisible();
  });

  // #4383: the contact name is a real link, so the list works without a mouse.
  test('should open a contact from the list with the keyboard', async ({ page }) => {
    const contact = await createTestContact(page.request);

    try {
      await page.goto('/contacts');
      await waitForLoading(page);
      await searchContact(page, contact.firstname);

      const link = page.getByRole('link', { name: `${contact.firstname} ${contact.lastname}` });
      await tabTo(page, link);
      await page.keyboard.press('Enter');

      await expect(page).toHaveURL(new RegExp(`/contacts/${contact.ID}$`));
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });

  test('should create a new contact', async ({ page }) => {
    // Unique name per run so repeated runs don't accumulate duplicates.
    const firstname = `E2EFixture${Date.now()}`;
    const lastname = 'Contact';

    await page.goto('/contacts');
    await page.getByRole('button', { name: /add/i }).click();
    await expect(page.getByRole('dialog')).toBeVisible();

    await page.getByLabel(/first.*name/i).fill(firstname);
    await page.getByLabel(/last.*name/i).fill(lastname);
    await page.getByRole('button', { name: /create/i }).click();

    // Lands on the new contact's detail page.
    await expect(page).toHaveURL(/\/contacts\/\d+/);
    await expect(page.getByRole('heading', { name: `${firstname} ${lastname}` })).toBeVisible();
    // Saves are announced politely, not just painted on screen.
    await expectLiveAnnouncement(page, 'status', 'Contact created successfully!');

    // Clean up so runs stay idempotent.
    const contactId = page.url().match(/\/contacts\/(\d+)/)?.[1];
    if (contactId) {
      await deleteTestContact(page.request, contactId);
    }
  });

  test('should edit a contact name', async ({ page }) => {
    const contact = await createTestContact(page.request, { lastname: 'Before' });

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await expect(
        page.getByRole('heading', { name: `${contact.firstname} Before` }),
      ).toBeVisible();

      // Enter profile edit mode via the (hover-revealed) pencil next to the
      // name. Use the .edit-icon class — MUI strips icon data-testids from
      // production builds, but className survives. The name pencil is first.
      await page.locator('.edit-icon').first().click();

      const lastName = page.getByLabel('Last Name', { exact: true });
      await lastName.fill('After');
      // T62 gave the Circles/Tags section pencils `color="primary"` too, so
      // the header card now has more than one primary-coloured icon button —
      // target Save by its accessible name instead of a CSS-class count.
      await page.getByRole('button', { name: 'Save' }).click();

      await expect(page.getByRole('heading', { name: `${contact.firstname} After` })).toBeVisible();
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });

  test('should delete a contact from the detail page', async ({ page }) => {
    const contact = await createTestContact(page.request, { lastname: 'ToDelete' });

    try {
      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);
      await expect(
        page.getByRole('heading', { name: `${contact.firstname} ToDelete` }),
      ).toBeVisible();

      // Deletion is confirmed via a native confirm() dialog.
      page.once('dialog', (dialog) => dialog.accept());

      // #1782: Delete is the last item in the header's More menu (behind a
      // divider) at every width. The test runs at default desktop width
      // (1280×720), where that trigger is the "More" button.
      await page.getByRole('button', { name: 'More' }).click();
      await page.getByRole('menuitem', { name: 'Delete Contact' }).click();

      // Redirects back to the list, and the contact is gone. The delete commit
      // and a follow-up GET can race through SQLite's pooled connections (a WAL
      // read snapshot), so poll briefly rather than asserting a single request.
      await expect(page).toHaveURL(/\/contacts$/);
      await expect
        .poll(
          async () => (await page.request.get(`${API_BASE_URL}/contacts/${contact.ID}`)).status(),
          {
            message: 'the deleted contact must no longer be retrievable',
            timeout: 10000,
          },
        )
        .toBe(404);
    } finally {
      await deleteTestContact(page.request, contact.ID);
    }
  });
});
