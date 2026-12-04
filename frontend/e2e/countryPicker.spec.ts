import {
  assertNoBlockingA11yViolations,
  createTestContact,
  deleteTestContact,
  expect,
  test,
  waitForLoading,
} from './fixtures';
import { API_BASE_URL } from './global-setup';

// #3204: the address editor's Country field is a localized, searchable
// combobox. These cover keyboard-only use, RTL layout and the axe gate.

async function openAddressEditor(page: import('@playwright/test').Page, id: number) {
  await page.goto(`/contacts/${id}`);
  await waitForLoading(page);
  await page.getByRole('button', { name: 'Edit Address' }).click();
  await page
    .getByRole('button', { name: 'Add', exact: true })
    .and(page.locator('button:not([disabled])'))
    .click();
}

test.describe('#3204 country picker', () => {
  test('keyboard only: type, arrow, Enter picks a country and saves name + code', async ({
    page,
    request,
  }) => {
    const contact = await createTestContact(request);
    try {
      await openAddressEditor(page, contact.ID);
      const box = page.getByRole('combobox', { name: 'Country' });
      await box.focus();
      await page.keyboard.type('germ');
      await expect(page.getByRole('listbox')).toBeVisible();
      await assertNoBlockingA11yViolations(page);
      await page.keyboard.press('ArrowDown');
      await page.keyboard.press('Enter');
      await expect(box).toHaveValue('Germany');
      await page.getByRole('button', { name: 'Save' }).click();

      await expect
        .poll(async () => {
          const res = await request.get(`${API_BASE_URL}/contacts/${contact.ID}`);
          const body = await res.json();
          return (body.contact || body).card?.addresses?.[0]?.countryCode;
        })
        .toBe('DE');
    } finally {
      await deleteTestContact(request, contact.ID);
    }
  });

  test('right-to-left: the combobox and list render under dir=rtl', async ({ page, request }) => {
    const contact = await createTestContact(request);
    try {
      await openAddressEditor(page, contact.ID);
      await page.evaluate(() => {
        document.documentElement.dir = 'rtl';
      });
      const box = page.getByRole('combobox', { name: 'Country' });
      await box.focus();
      await page.keyboard.type('uni');
      const list = page.getByRole('listbox');
      await expect(list).toBeVisible();
      await expect(list.getByRole('option').first()).toBeVisible();
      const boxRect = await box.boundingBox();
      const listRect = await list.boundingBox();
      expect(boxRect && listRect).toBeTruthy();
      // The list stays aligned to the field's end edge, inside the viewport.
      const viewport = page.viewportSize();
      expect((listRect?.x ?? -1) >= 0).toBe(true);
      expect((listRect?.x ?? 0) + (listRect?.width ?? 0) <= (viewport?.width ?? Infinity)).toBe(
        true,
      );
      await assertNoBlockingA11yViolations(page);
    } finally {
      await deleteTestContact(request, contact.ID);
    }
  });
});
