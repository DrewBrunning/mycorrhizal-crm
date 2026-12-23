import type { APIRequestContext, Page } from '@playwright/test';
import {
  assertNoBlockingA11yViolations,
  createTestContact,
  deleteTestContact,
  expect,
  test,
  waitForLoading,
} from './fixtures';
import { API_BASE_URL, E2E_CONTACT_PREFIX } from './global-setup';

// Issue #3376 (part of #3150): the breaking-change migration UI, end to end
// against the real backend. A guarded edit (here: turning a string field with
// existing values into a multi-value field) is refused with a reason code,
// incompatible count and bounded entity ids; the refusal opens the
// define-new-field step, whose review dialog previews migrated/dropped counts,
// applies them in one server transaction, and then offers to retire the old
// field. Nothing is written before the explicit Apply.
//
// The lower layers (CustomFieldsSettings.test.tsx, MigrateFieldDialog.test.tsx,
// the Go lifecycle tests) own the matrix. This spec drives the shipped bundle
// against the real API so a broken server refusal, preview count, or contact
// detail projection is caught.

interface FieldDefinitionRow {
  id: string;
  key: string;
  label: string;
  retired_at?: string | null;
}

async function createStringField(
  request: APIRequestContext,
  label: string,
  key: string,
): Promise<FieldDefinitionRow> {
  const resp = await request.post(`${API_BASE_URL}/field-definitions`, {
    data: {
      label,
      key,
      type: 'string',
      projection: 'internal-only',
      sensitivity: 'normal',
    },
  });
  expect(resp.ok(), `POST field-definitions failed: ${resp.status()}`).toBeTruthy();
  const body = await resp.json();
  return body.field_definition as FieldDefinitionRow;
}

async function setFieldValue(
  request: APIRequestContext,
  contactId: number,
  definitionId: string,
  value: string,
): Promise<void> {
  const resp = await request.put(`${API_BASE_URL}/contacts/${contactId}/field-values`, {
    data: { field_values: [{ field_definition_id: definitionId, value }] },
  });
  expect(resp.ok(), `PUT field-values failed: ${resp.status()}`).toBeTruthy();
}

// Retire (if still active) then purge, so the worker account can reuse nothing
// accidental and a failed test leaves no definitions behind.
async function purgeByKey(request: APIRequestContext, key: string): Promise<void> {
  const listed = await request.get(
    `${API_BASE_URL}/field-definitions?limit=100&include_retired=true`,
  );
  if (!listed.ok()) return;
  const defs: FieldDefinitionRow[] = (await listed.json()).field_definitions ?? [];
  const match = defs.find((d) => d.key === key);
  if (!match) return;
  if (!match.retired_at) {
    await request.delete(`${API_BASE_URL}/field-definitions/${match.id}`).catch(() => {});
  }
  await request
    .delete(
      `${API_BASE_URL}/field-definitions/${match.id}/purge?confirm=${encodeURIComponent(key)}`,
    )
    .catch(() => {});
}

function fieldRow(page: Page, label: string) {
  return page.getByText(label, { exact: true }).locator('..').locator('..');
}

test.describe('Custom field migration (#3376)', { tag: '@v190-web' }, () => {
  test('refused edit -> preview -> apply -> retire shows the value under the new field', async ({
    page,
    request,
  }) => {
    const suffix = Date.now();
    const oldLabel = `E2E Migration School ${suffix}`;
    const oldKey = `e2e_migration_school_${suffix}`;
    const newLabel = `E2E Migration School Multi ${suffix}`;
    // MigrateFieldDialog suggests `<oldKey>_v2` for the new definition.
    const newKey = `${oldKey}_v2`;
    const valueA = `Hogwarts${suffix}`;
    const valueB = `Durmstrang${suffix}`;

    const contactA = await createTestContact(request, {
      firstname: `${E2E_CONTACT_PREFIX}MigrateA`,
      lastname: String(suffix),
    });
    const contactB = await createTestContact(request, {
      firstname: `${E2E_CONTACT_PREFIX}MigrateB`,
      lastname: String(suffix),
    });
    let definition: FieldDefinitionRow | undefined;

    try {
      definition = await createStringField(request, oldLabel, oldKey);
      await setFieldValue(request, contactA.ID, definition.id, valueA);
      await setFieldValue(request, contactB.ID, definition.id, valueB);

      await page.goto('/settings/contacts-fields');
      await waitForLoading(page);

      // --- Edit the string field to multi: the server refuses the shape change ---
      const row = fieldRow(page, oldLabel);
      await row.getByRole('button', { name: 'Edit' }).click();
      const editDialog = page
        .getByRole('dialog')
        .filter({ has: page.getByRole('heading', { name: 'Edit Custom Field' }) });
      await expect(editDialog).toBeVisible();
      const multiToggle = editDialog.getByLabel('Allow multiple values');
      await expect(multiToggle).not.toBeChecked();
      await multiToggle.click();
      await editDialog.getByRole('button', { name: /^save$/i }).click();

      // The refusal names the rule, the count and bounded sample ids -- never
      // the stored values.
      const refusal = editDialog.getByRole('alert');
      await expect(refusal).toBeVisible({ timeout: 15000 });
      await expect(refusal).toContainText(
        "A field definition's type and multi setting cannot be changed once values exist",
      );
      await expect(refusal).toContainText('2 existing values use this field.');
      await expect(refusal).toContainText(
        "A field's type and rules can't change in place. Migrate the values to a new field instead; nothing is lost silently.",
      );
      await expect(refusal).not.toContainText(valueA);
      await expect(refusal).not.toContainText(valueB);

      // --- Follow the refusal into the define-new-field step ---
      await refusal.getByRole('button', { name: 'Migrate to a new field' }).click();
      const defineDialog = page
        .getByRole('dialog')
        .filter({ has: page.getByRole('heading', { name: 'Migrate to a new field' }) });
      await expect(defineDialog).toBeVisible();
      await expect(defineDialog.getByLabel('Key')).toHaveValue(newKey);
      // Nothing has been written yet.
      const beforeApply = await request.get(
        `${API_BASE_URL}/field-definitions?include_retired=true&limit=100`,
      );
      const beforeKeys = ((await beforeApply.json()).field_definitions ?? []).map(
        (d: FieldDefinitionRow) => d.key,
      );
      expect(beforeKeys).not.toContain(newKey);

      await defineDialog.getByLabel('Label').fill(newLabel);
      await defineDialog.getByRole('button', { name: 'Review migration' }).click();

      // --- Review: preview counts, explicit confirmation, then apply ---
      const reviewDialog = page.getByRole('dialog', { name: 'Review migration' });
      await expect(reviewDialog).toBeVisible();
      await expect(
        reviewDialog.getByText('2 values: 2 will be migrated, 0 will be dropped.'),
      ).toBeVisible({
        timeout: 15000,
      });
      await assertNoBlockingA11yViolations(page, '[role="dialog"]');
      // The old field's values stay put until Apply.
      const stillOld = await request.get(`${API_BASE_URL}/contacts/${contactA.ID}/field-values`);
      const stillOldValues = (await stillOld.json()).field_values as Array<{
        field_definition_id: string;
      }>;
      expect(stillOldValues.some((v) => v.field_definition_id === definition.id)).toBe(true);

      await reviewDialog.getByRole('checkbox').check();
      await reviewDialog.getByRole('button', { name: 'Migrate values' }).click();

      const doneDialog = page.getByRole('dialog', { name: 'Migration applied' });
      await expect(doneDialog).toBeVisible({ timeout: 15000 });
      await expect(doneDialog.getByRole('status')).toContainText(
        `Created "${newLabel}": 2 values migrated, 0 dropped.`,
      );

      // --- Accept the offer to retire the old field ---
      await doneDialog.getByRole('button', { name: 'Retire old field' }).click();
      const retireDialog = page.getByRole('dialog', { name: 'Retire field' });
      await expect(retireDialog).toBeVisible();
      await retireDialog.getByRole('button', { name: 'Retire' }).click();
      await expect(retireDialog).toBeHidden({ timeout: 15000 });
      await expect(page.getByText('Custom field retired.')).toBeVisible();

      // The old field is retired (kept, not purged) and the new one is active.
      const after = await request.get(
        `${API_BASE_URL}/field-definitions?include_retired=true&limit=100`,
      );
      const afterDefs: FieldDefinitionRow[] = (await after.json()).field_definitions ?? [];
      expect(afterDefs.find((d) => d.key === oldKey)?.retired_at).toBeTruthy();
      expect(afterDefs.find((d) => d.key === newKey)?.retired_at).toBeFalsy();

      // --- Contact detail shows the migrated value under the new field ---
      await page.goto(`/contacts/${contactA.ID}`);
      await waitForLoading(page);
      await expect(page.getByText(newLabel, { exact: true })).toBeVisible({ timeout: 15000 });
      await expect(page.getByText(valueA, { exact: true })).toBeVisible();
      // The retired field's label no longer renders on the contact.
      await expect(page.getByText(oldLabel, { exact: true })).toHaveCount(0);

      await page.goto(`/contacts/${contactB.ID}`);
      await waitForLoading(page);
      await expect(page.getByText(newLabel, { exact: true })).toBeVisible({ timeout: 15000 });
      await expect(page.getByText(valueB, { exact: true })).toBeVisible();
    } finally {
      await deleteTestContact(request, contactA.ID);
      await deleteTestContact(request, contactB.ID);
      if (definition) await purgeByKey(request, oldKey);
      await purgeByKey(request, newKey);
    }
  });
});
