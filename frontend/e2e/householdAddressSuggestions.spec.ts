import { createTestContact, deleteTestContact, expect, test } from './fixtures';

// T40:
// contacts who share an address but are not in a household together are
// surfaced as a suggestion on the Households page, and accepting the
// suggestion materializes a real Household with both as members.
test.describe('Address-based household suggestions', () => {
  const sharedAddress = {
    street: '742 Evergreen Terrace',
    city: 'Springfield',
    region: 'IL',
    postal: '62704',
    type: 'home',
  };

  test('suggests a shared-address household and accepting it creates one', async ({ page }) => {
    // First names are made unique per run so a leftover household from a
    // crashed earlier run can never collide with this run's assertions (the
    // compose DB persists until `down -v`).
    const suffix = Date.now().toString();
    const a = await createTestContact(page.request, {
      firstname: `E2EAddrA${suffix}`,
      lastname: 'T40',
      addresses: [sharedAddress],
    });
    const b = await createTestContact(page.request, {
      firstname: `E2EAddrB${suffix}`,
      lastname: 'T40',
      addresses: [sharedAddress],
    });

    try {
      await page.goto('/households');

      // The address-suggestion scan is a backend read that can briefly miss
      // the just-created contacts: the pooled SQLite WAL connections can serve
      // a stale read snapshot right after the creates commit (the exact race
      // T93 documents for merge). Retry the scan until the suggestion appears
      // rather than asserting a single attempt.
      const address = '742 Evergreen Terrace, Springfield, IL, 62704';
      await expect(async () => {
        await page.getByRole('button', { name: /suggest households/i }).click();
        await expect(page.getByText(address)).toBeVisible({ timeout: 2000 });
      }).toPass({ timeout: 15000 });

      // The suggestion card renders the shared address and both members.
      await expect(page.getByText(address)).toBeVisible();
      await expect(page.getByText(new RegExp(`${a.firstname}`))).toBeVisible();
      await expect(page.getByText(new RegExp(`${b.firstname}`))).toBeVisible();

      // Accepting materializes a Household whose generated name joins the
      // members' first names. Member order is deterministic but derived from
      // the members' UUIDs (server-side sort), so match either order.
      await page.getByRole('button', { name: 'Accept' }).click();
      const eitherOrder = new RegExp(
        `(${a.firstname}.*${b.firstname}|${b.firstname}.*${a.firstname})`,
      );
      // Scope to the household card's title (the generated name). A bare
      // getByText also matches the members rows (each shows both names beside
      // its role select), which is two elements and trips strict mode.
      const householdTitle = page.locator('.MuiTypography-h6', { hasText: eitherOrder });
      await expect(householdTitle).toBeVisible();

      // The suggestion is gone from the list (its Accept button with it). The
      // accepted address now lives on the new household (#3163), so the text
      // stays visible exactly once, on the household row -- and persists, with
      // the household, after reload.
      await expect(page.getByRole('button', { name: 'Accept' })).toBeHidden();
      await expect(page.getByText(address)).toHaveCount(1);
      await page.reload();
      await expect(householdTitle).toBeVisible();
      await expect(page.getByText(address)).toHaveCount(1);
    } finally {
      await deleteTestContact(page.request, a.ID);
      await deleteTestContact(page.request, b.ID);
    }
  });
});
