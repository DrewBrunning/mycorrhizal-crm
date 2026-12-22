import { DEFAULT_ENABLED_CONTACT_FIELDS } from '../src/contactFields';
import {
  createTestContact,
  deleteTestContact,
  expect,
  type Locator,
  type Page,
  stableClick,
  test,
  waitForLoading,
} from './fixtures';
import { API_BASE_URL } from './global-setup';

// Custom field definitions (Settings -> Contacts & fields -> "Custom Fields", T7) and the
// Preferred languages contact field (opt-in, not in
// DEFAULT_ENABLED_CONTACT_FIELDS) had zero Playwright coverage before this
// file. Preferred languages toggles the worker user's account-level
// field-visibility setting. Every worker authenticates as its own user
// (issue #1480), so that toggle/restore can't interleave with any other
// spec's, and no lock or serial mode is needed.

async function getEnabledFields(page: Page): Promise<string[] | null> {
  const resp = await page.request.get(`${API_BASE_URL}/users/enabled-contact-fields`);
  expect(resp.ok(), `GET enabled-contact-fields failed: ${resp.status()}`).toBeTruthy();
  const body = await resp.json();
  return body.enabled_contact_fields ?? null;
}

async function setEnabledFields(page: Page, fields: string[] | null): Promise<void> {
  const resp = await page.request.patch(`${API_BASE_URL}/users/enabled-contact-fields`, {
    data: { fields: fields ?? null },
  });
  expect(resp.ok(), `PATCH enabled-contact-fields failed: ${resp.status()}`).toBeTruthy();
}

// Enables 'preferredLanguages' for the duration of one test, returning a
// restore callback. Base must be the *default* set when the user has never
// configured one, not [] (an empty array would hide emails/phones/... too).
async function withPreferredLanguagesEnabled(page: Page): Promise<() => Promise<void>> {
  const original = await getEnabledFields(page);
  const base = original ?? (DEFAULT_ENABLED_CONTACT_FIELDS as unknown as string[]);
  await setEnabledFields(page, [...base, 'preferredLanguages']);
  return () => setEnabledFields(page, original);
}

// ContactInformation's EditableArrayField row: the caption Typography lives
// two boxes up from its containing row (caption -> flex column -> row box,
// which also holds the hover-only Edit button). Same helper as
// linkFieldTypeEditors.spec.ts.
// The Contacts & fields page has several "Add" buttons (one per card); scope to
// the Custom Fields card by its heading.
function customFieldsCard(page: Page): Locator {
  return page
    .locator('.MuiCard-root')
    .filter({ has: page.getByRole('heading', { name: 'Custom Fields', exact: true }) });
}

function fieldRow(page: Page, label: string): Locator {
  return page.getByText(label, { exact: true }).locator('..').locator('..');
}

// DELETE retires (ADR 0046); a test that must free its key retires then purges.
async function purgeDefinition(
  request: import('@playwright/test').APIRequestContext,
  id: string,
  key: string,
) {
  await request.delete(`${API_BASE_URL}/field-definitions/${id}`).catch(() => {});
  await request
    .delete(`${API_BASE_URL}/field-definitions/${id}/purge?confirm=${encodeURIComponent(key)}`)
    .catch(() => {});
}

test.describe('Custom field definitions (Settings -> Contacts & fields)', () => {
  test('create, edit, retire, restore, and purge a custom field definition', async ({
    page,
    request,
  }) => {
    const label = `E2E Custom Field ${Date.now()}`;
    const key = `e2e_custom_field_${Date.now()}`;
    const updatedLabel = `${label} (renamed)`;
    let created = false;

    try {
      await page.goto('/settings/contacts-fields');
      await waitForLoading(page);

      await customFieldsCard(page).getByRole('button', { name: 'Add' }).click();
      const dialog = page.getByRole('dialog');
      await expect(dialog).toBeVisible();
      await expect(dialog.getByText('Add Custom Field')).toBeVisible();

      await dialog.getByLabel('Label').fill(label);
      await dialog.getByLabel('Key').fill(key);
      await dialog.getByRole('button', { name: /^save$/i }).click();
      await expect(dialog).toBeHidden();
      created = true;

      // The new definition appears in the list, with its type/sensitivity chips.
      const row = page.getByText(label, { exact: true }).locator('..').locator('..');
      await expect(row).toBeVisible();
      await expect(row.getByText('String', { exact: true })).toBeVisible();

      // Edit: rename it.
      await row.getByRole('button', { name: 'Edit' }).click();
      const editDialog = page.getByRole('dialog');
      await expect(editDialog.getByText('Edit Custom Field')).toBeVisible();
      // Key is read-only once created.
      await expect(editDialog.getByLabel('Key')).toBeDisabled();
      const labelField = editDialog.getByLabel('Label');
      await labelField.fill(updatedLabel);
      await editDialog.getByRole('button', { name: /^save$/i }).click();
      await expect(editDialog).toBeHidden();

      await expect(page.getByText(updatedLabel, { exact: true })).toBeVisible();
      await expect(page.getByText(label, { exact: true })).toHaveCount(0);

      // Retire: confirm dialog, then it moves to the Retired fields section.
      await customFieldsCard(page)
        .getByRole('button', { name: `Retire ${updatedLabel}` })
        .click();
      const confirmDialog = page.getByRole('dialog', { name: 'Retire field' });
      await expect(confirmDialog).toBeVisible();
      await confirmDialog.getByRole('button', { name: 'Retire' }).click();
      await expect(confirmDialog).toBeHidden();
      const retired = page.getByRole('region', { name: 'Retired fields' });
      await expect(retired.getByText(updatedLabel, { exact: true })).toBeVisible();

      // Restore brings it back to the active list.
      await retired.getByRole('button', { name: `Restore ${updatedLabel}` }).click();
      await expect(page.getByRole('region', { name: 'Retired fields' })).toHaveCount(0);
      await expect(page.getByText(updatedLabel, { exact: true })).toBeVisible();

      // Retire again, then purge: needs the exact key typed.
      await customFieldsCard(page)
        .getByRole('button', { name: `Retire ${updatedLabel}` })
        .click();
      await page
        .getByRole('dialog', { name: 'Retire field' })
        .getByRole('button', { name: 'Retire' })
        .click();
      await page
        .getByRole('region', { name: 'Retired fields' })
        .getByRole('button', { name: `Delete permanently: ${updatedLabel}` })
        .click();
      const purgeDialog = page.getByRole('dialog', { name: 'Delete field permanently?' });
      const purgeButton = purgeDialog.getByRole('button', { name: 'Delete permanently' });
      await expect(purgeButton).toBeDisabled();
      await purgeDialog.getByLabel(/Type .* to confirm/).fill(key);
      await purgeButton.click();
      await expect(purgeDialog).toBeHidden();
      await expect(page.getByText(updatedLabel, { exact: true })).toHaveCount(0);
      created = false;
    } finally {
      // Best-effort cleanup if the test failed before the UI delete step.
      if (created) {
        const resp = await request.get(`${API_BASE_URL}/field-definitions?include_retired=true`);
        if (resp.ok()) {
          const body = await resp.json();
          const defs = body.field_definitions ?? body.definitions ?? [];
          const match = defs.find((d: { key: string; id: string }) => d.key === key);
          if (match) {
            await purgeDefinition(request, match.id, key);
          }
        }
      }
    }
  });

  test('label is required to save a new custom field', async ({ page }) => {
    await page.goto('/settings/contacts-fields');
    await waitForLoading(page);

    await customFieldsCard(page).getByRole('button', { name: 'Add' }).click();
    const dialog = page.getByRole('dialog', { name: 'Add Custom Field' });
    await expect(dialog).toBeVisible();

    // Leave the label blank, only fill the key, and try to save.
    await dialog.getByLabel('Key').fill(`e2e_missing_label_${Date.now()}`);
    await dialog.getByRole('button', { name: /^save$/i }).click();

    // The dialog stays open and shows the client-side validation message.
    await expect(dialog).toBeVisible();
    await expect(dialog.getByText('Label is required.')).toBeVisible();

    // The typed key arms the discard guard, so Cancel asks first.
    await dialog.getByRole('button', { name: /cancel/i }).click();
    const discard = page.getByRole('dialog', { name: 'Discard unsaved changes?' });
    await expect(discard).toBeVisible();
    await discard.getByRole('button', { name: /^discard$/i }).click();
    await expect(dialog).toBeHidden();
  });

  test('reordering moves a custom field definition up (issue #1210)', async ({ page, request }) => {
    const suffix = Date.now();
    const labelA = `E2E Reorder A ${suffix}`;
    const labelB = `E2E Reorder B ${suffix}`;
    const keyA = `e2e_reorder_a_${suffix}`;
    const keyB = `e2e_reorder_b_${suffix}`;

    async function rank(label: string): Promise<number> {
      const resp = await request.get(
        `${API_BASE_URL}/field-definitions?limit=100&include_retired=true`,
      );
      expect(resp.ok(), `GET field-definitions failed: ${resp.status()}`).toBeTruthy();
      const defs: Array<{ label: string }> = (await resp.json()).field_definitions ?? [];
      return defs.findIndex((d) => d.label === label);
    }

    try {
      await page.goto('/settings/contacts-fields');
      await waitForLoading(page);

      // Create two definitions; each create refreshes the list, so both are
      // present afterward. B is created last and lands at the tail.
      for (const [label, key] of [
        [labelA, keyA],
        [labelB, keyB],
      ] as const) {
        await customFieldsCard(page).getByRole('button', { name: 'Add' }).click();
        const dialog = page.getByRole('dialog');
        await expect(dialog).toBeVisible();
        await dialog.getByLabel('Label').fill(label);
        await dialog.getByLabel('Key').fill(key);
        await dialog.getByRole('button', { name: /^save$/i }).click();
        await expect(dialog).toBeHidden();
        await expect(page.getByText(label, { exact: true })).toBeVisible();
      }

      // B is last, so moving it up must put it above A.
      const before = await rank(labelB);
      expect(before).toBeGreaterThan(0);
      expect(await rank(labelA)).toBe(before - 1);

      const rowB = page.getByRole('listitem').filter({ hasText: labelB });
      await Promise.all([
        page.waitForResponse(
          (r) => r.url().includes('/field-definitions/reorder') && r.request().method() === 'PUT',
        ),
        rowB.getByLabel(`Move ${labelB} up`).click(),
      ]);

      expect(await rank(labelB)).toBe(before - 1);
      expect(await rank(labelA)).toBe(before);
    } finally {
      for (const key of [keyA, keyB]) {
        const resp = await request.get(
          `${API_BASE_URL}/field-definitions?limit=100&include_retired=true`,
        );
        if (resp.ok()) {
          const defs: Array<{ key: string; id: string }> =
            (await resp.json()).field_definitions ?? [];
          const match = defs.find((d) => d.key === key);
          if (match) {
            await purgeDefinition(request, match.id, key);
          }
        }
      }
    }
  });
});

test.describe('Preferred languages contact field', () => {
  test('add, edit, and remove a preferred language on a contact', async ({ page }) => {
    const restore = await withPreferredLanguagesEnabled(page);
    let contact: Awaited<ReturnType<typeof createTestContact>> | undefined;
    try {
      contact = await createTestContact(page.request, {
        firstname: 'E2EPreferredLang',
        lastname: String(Date.now()),
      });

      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);

      const languageRow = fieldRow(page, 'Preferred languages');
      await languageRow.hover();
      await stableClick(languageRow.getByLabel('Edit'));
      await stableClick(page.getByText('Add', { exact: true }));

      await page.getByLabel('Language').fill('fr-CA');
      // Preferred languages also carries an optional usage-context
      // multi-select (work/private/school/...).
      const contextsInput = page.getByRole('combobox', { name: 'Contexts' });
      await contextsInput.click();
      await contextsInput.fill('work');
      await page.keyboard.press('Enter');

      await page.getByRole('button', { name: 'Save' }).click();
      await expect(page.getByText('Save').first()).toBeHidden();

      // Saved value + context render in the display view.
      await expect(page.getByText('fr-CA (work)')).toBeVisible();

      // Edit again: change the language value.
      await languageRow.hover();
      await stableClick(languageRow.getByLabel('Edit'));
      await page.getByLabel('Language').fill('es-MX');
      await page.getByRole('button', { name: 'Save' }).click();
      await expect(page.getByText('Save').first()).toBeHidden();
      await expect(page.getByText('es-MX (work)')).toBeVisible();
      await expect(page.getByText('fr-CA (work)')).toHaveCount(0);

      // Remove the row entirely.
      await languageRow.hover();
      await stableClick(languageRow.getByLabel('Edit'));
      await page.getByLabel('Delete').click();
      await page.getByRole('button', { name: 'Save' }).click();
      await expect(page.getByText('Save').first()).toBeHidden();
      await expect(page.getByText('es-MX (work)')).toHaveCount(0);
    } finally {
      if (contact) await deleteTestContact(page.request, contact.ID);
      await restore();
    }
  });
});
