import * as fs from 'node:fs/promises';
import type { APIRequestContext } from '@playwright/test';
import { createTestContact, deleteTestContact, expect, test, waitForLoading } from './fixtures';
import { API_BASE_URL, E2E_CONTACT_PREFIX } from './global-setup';

// Issue #3154: one contact as a self-contained Markdown document, downloaded
// from the contact page. The document is built server-side; this spec proves
// the shipped bundle fetches it, names the download from the server's
// Content-Disposition, and that the default (normal-only) view keeps a private
// address out while ?include_sensitive=true -- the REST surface's explicit
// opt-in -- includes it.
//
// The document's full section matrix, partial dates, Markdown-in-values
// escaping and the MCP ceiling live in the Go render/export tests; this is the
// browser half the mocked ContactDetailPage test cannot prove.

interface CustomFieldDefinition {
  id: string;
}

async function createField(
  request: APIRequestContext,
  label: string,
  key: string,
): Promise<CustomFieldDefinition> {
  const resp = await request.post(`${API_BASE_URL}/field-definitions`, {
    data: { label, key, type: 'string', projection: 'internal-only', sensitivity: 'normal' },
  });
  expect(resp.ok(), `POST field-definitions failed: ${resp.status()}`).toBeTruthy();
  return (await resp.json()).field_definition as CustomFieldDefinition;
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

async function purgeField(
  request: APIRequestContext,
  definitionId: string,
  key: string,
): Promise<void> {
  await request.delete(`${API_BASE_URL}/field-definitions/${definitionId}`).catch(() => {});
  await request
    .delete(
      `${API_BASE_URL}/field-definitions/${definitionId}/purge?confirm=${encodeURIComponent(key)}`,
    )
    .catch(() => {});
}

test.describe('Contact Markdown export (#3154)', { tag: '@v190-web' }, () => {
  test('downloads a named document with normal data, withholding a private address unless the sensitive flag is set', async ({
    page,
    request,
  }) => {
    const suffix = Date.now();
    const firstname = `${E2E_CONTACT_PREFIX}Markdown${suffix}`;
    const lastname = 'Export';
    const displayName = `${firstname} ${lastname}`;
    const fieldLabel = `E2E School ${suffix}`;
    const fieldKey = `e2e_markdown_school_${suffix}`;
    const fieldValue = `Hogwarts${suffix}`;
    const normalStreet = `1 Public Road ${suffix}`;
    const privateStreet = `9 Hidden Lane ${suffix}`;

    const contact = await createTestContact(request, {
      firstname,
      lastname,
      addresses: [
        {
          type: 'home',
          street: normalStreet,
          city: 'Openville',
          region: '',
          postal: '',
          country: '',
        },
        {
          type: 'work',
          street: privateStreet,
          city: 'Secretville',
          region: '',
          postal: '',
          country: '',
          sensitivity: 'private',
        },
      ],
    });
    let definition: CustomFieldDefinition | undefined;

    try {
      definition = await createField(request, fieldLabel, fieldKey);
      await setFieldValue(request, contact.ID, definition.id, fieldValue);

      await page.goto(`/contacts/${contact.ID}`);
      await waitForLoading(page);

      // The actions menu is the compact icon button below `lg` and a "More"
      // button at the default 1280px viewport; accept either.
      await page.getByRole('button', { name: /^(More|Actions)$/ }).click();
      const [download] = await Promise.all([
        page.waitForEvent('download'),
        page.getByRole('menuitem', { name: 'Export as Markdown' }).click(),
      ]);
      await expect(page.getByText('Markdown downloaded.')).toBeVisible({ timeout: 15000 });

      expect(download.suggestedFilename()).toBe(`${displayName}.md`);
      const downloadedPath = await download.path();
      expect(downloadedPath).toBeTruthy();
      if (!downloadedPath) throw new Error('the Markdown download produced no file path');
      const text = await fs.readFile(downloadedPath, 'utf8');

      // The reader-facing document names the contact and carries the normal
      // custom field and the public address.
      expect(text).toContain(`# ${displayName}`);
      expect(text).toContain(fieldLabel);
      expect(text).toContain(fieldValue);
      expect(text).toContain(normalStreet);
      // The web download is normal-only unless the user opts in; a private
      // address must not leak through the default action.
      expect(text).not.toContain(privateStreet);

      // The REST surface's explicit opt-in re-admits the private tier.
      const withSensitive = await request.get(
        `${API_BASE_URL}/contacts/${contact.ID}/export.md?include_sensitive=true`,
      );
      expect(withSensitive.ok()).toBeTruthy();
      const sensitiveText = await withSensitive.text();
      expect(sensitiveText).toContain(privateStreet);
      expect(sensitiveText).toContain(fieldValue);
    } finally {
      await deleteTestContact(request, contact.ID);
      if (definition) await purgeField(request, definition.id, fieldKey);
    }
  });
});
