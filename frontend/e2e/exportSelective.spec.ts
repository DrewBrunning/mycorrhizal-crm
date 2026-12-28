import * as fs from 'node:fs';
import {
  createTestContact,
  deleteTestContact,
  expect,
  test,
  uniqueToken,
  waitForLoading,
} from './fixtures';
import { API_BASE_URL, E2E_CONTACT_PREFIX } from './global-setup';

// Issue #3514 (part of #3467): the selective export and account-bundle
// downloads through the real Settings -> Data UI against the real backend.
//
// The contract this pins is the one the DataSettingsPage wiring exists for:
//
//   - the default "Download VCF" carries every section but honours the
//     backend's default sensitivity ceiling (a normal field exports, a
//     private one does not);
//   - a custom export only includes a sensitive section after the deliberate
//     reveal, and with the opt-in the private value appears in the bytes;
//   - the account bundle is the documented full-fidelity exception: it keeps
//     the private address, the circle and the tag, and its collection
//     sections are real arrays.
//
// Seed through the API, drive the real buttons, and assert on the downloaded
// bytes -- not on the UI's idea of what it sent.

const VCF_FILENAME = /^mycorrhizal-contacts-\d{4}-\d{2}-\d{2}\.vcf$/;
const BUNDLE_FILENAME = /^mycorrhizal-account-\d{4}-\d{2}-\d{2}\.json$/;

interface SeededExport {
  contact: Awaited<ReturnType<typeof createTestContact>>;
  normalStreet: string;
  privateStreet: string;
  privateCity: string;
  tagId: number;
  tagName: string;
  circleId: string;
  circleName: string;
}

/**
 * One contact with a normal and a private address, a tag (projected into the
 * vCard as CATEGORIES) and a circle membership (bundle-only). Gender and
 * how-we-met are deliberate no-home fields: the vCard formats cannot carry
 * them, so the export-loss preflight has something real to warn about rather
 * than only the policy exclusion of the private address (which is not a
 * fidelity loss and is never reported as one).
 */
async function seedExportData(
  request: Parameters<typeof createTestContact>[0],
): Promise<SeededExport> {
  const token = uniqueToken();
  const normalStreet = `1 Normal ${token}`;
  const privateStreet = `2 Private ${token}`;
  const privateCity = `Privateville ${token}`;
  const tagName = `e2e-export-${token}`;
  const circleName = `E2E Export Circle ${token}`;

  const contact = await createTestContact(request, {
    firstname: `${E2E_CONTACT_PREFIX}Selective`,
    lastname: token,
    gender: 'female',
    how_we_met: `Met at the ${token} export test`,
    emails: [{ type: 'home', value: `export-${token}@example.com` }],
    addresses: [
      {
        type: 'home',
        street: normalStreet,
        city: 'Normalville',
        region: 'IL',
        postal: '61080',
        country: 'USA',
        sensitivity: 'normal',
      },
      {
        type: 'work',
        street: privateStreet,
        city: privateCity,
        region: 'IL',
        postal: '61081',
        country: 'USA',
        sensitivity: 'private',
      },
    ],
  });

  const tagResponse = await request.post(`${API_BASE_URL}/tags`, {
    data: { name: tagName },
  });
  expect(tagResponse.ok(), `failed to create tag: ${tagResponse.status()}`).toBeTruthy();
  const tag = (await tagResponse.json()).tag;

  const tagging = await request.post(`${API_BASE_URL}/tags/${tag.id}/contacts`, {
    data: { contact_vcard_uid: contact.uid },
  });
  expect(tagging.ok(), `failed to tag contact: ${await tagging.text()}`).toBeTruthy();

  const circleResponse = await request.post(`${API_BASE_URL}/circles`, {
    data: { name: circleName },
  });
  expect(circleResponse.ok(), `failed to create circle: ${circleResponse.status()}`).toBeTruthy();
  const circle = await circleResponse.json();
  const circleId = circle.circle?.id ?? circle.id;

  const membership = await request.post(`${API_BASE_URL}/circles/${circleId}/members`, {
    data: { member_vcard_uid: contact.uid },
  });
  expect(membership.ok(), `failed to add circle member: ${await membership.text()}`).toBeTruthy();

  return {
    contact,
    normalStreet,
    privateStreet,
    privateCity,
    tagId: tag.id,
    tagName,
    circleId,
    circleName,
  };
}

async function cleanupExportData(
  request: Parameters<typeof createTestContact>[0],
  seeded: SeededExport,
): Promise<void> {
  await deleteTestContact(request, seeded.contact.ID);
  await request.delete(`${API_BASE_URL}/circles/${seeded.circleId}`).catch(() => {});
  await request.delete(`${API_BASE_URL}/tags/${seeded.tagId}`).catch(() => {});
}

async function openDataSettings(page: Parameters<typeof waitForLoading>[0]): Promise<void> {
  await page.goto('/settings/data');
  await waitForLoading(page);
}

async function readDownload(downloadPath: string): Promise<string> {
  return fs.readFileSync(downloadPath, 'utf8');
}

interface ExportLossHeader {
  format: string;
  count: number;
  truncated: boolean;
  diagnostics: Array<{
    contact_name: string;
    concept: string;
    severity: string;
    bucket: string;
    reason: string;
    message: string;
  }>;
}

function parseLossHeader(response: { headers: () => Record<string, string> }): ExportLossHeader {
  const raw = response.headers()['x-mycorrhizal-export-loss-report'];
  expect(raw, 'the export must carry its loss-report header').toBeTruthy();
  return JSON.parse(decodeURIComponent(raw)) as ExportLossHeader;
}

test.describe('Selective export (Settings → Data)', () => {
  test('default VCF keeps the normal address, withholds the private one, and reports what it loses', async ({
    page,
    request,
  }) => {
    const seeded = await seedExportData(request);

    try {
      await openDataSettings(page);

      const responsePromise = page.waitForResponse(
        (response) =>
          response.request().method() === 'GET' &&
          new URL(response.url()).pathname.endsWith('/api/v1/export/vcf'),
      );
      const downloadPromise = page.waitForEvent('download');
      await page.getByRole('button', { name: 'Download VCF', exact: true }).click();
      const [download, response] = await Promise.all([downloadPromise, responsePromise]);

      expect(download.suggestedFilename()).toMatch(VCF_FILENAME);
      expect(response.status()).toBe(200);
      expect(response.headers()['content-type']).toContain('text/vcard');

      const path = await download.path();
      expect(path, 'the browser must save the VCF to a temp path').toBeTruthy();
      const vcf = await readDownload(path as string);

      // Normal control first, so the absence below is the sensitivity filter
      // and not a broken export or a missing section.
      expect(vcf).toContain(seeded.normalStreet);
      expect(vcf).toContain(`export-${seeded.contact.lastname}@example.com`);
      expect(vcf).toContain(seeded.tagName);
      expect(vcf).toContain(seeded.contact.firstname);
      expect(vcf).not.toContain(seeded.privateStreet);
      expect(vcf).not.toContain(seeded.privateCity);

      // The warning the export produces for fields the format cannot carry
      // (gender / how-we-met, the #442 DATA-02 canaries). The file response
      // carries it in X-Mycorrhizal-Export-Loss-Report; the preflight endpoint
      // runs the same computation for the same selection, which is the
      // documented place a UI reads it from before/after a download.
      const loss = parseLossHeader(response);
      expect(loss.format).toBe('vcard4');
      expect(loss.count).toBeGreaterThan(0);
      expect(loss.diagnostics).toEqual(
        expect.arrayContaining([
          expect.objectContaining({
            vcard_uid: seeded.contact.uid,
            concept: 'crm.how_we_met',
            severity: 'warn',
          }),
        ]),
      );

      const preflight = await request.get(`${API_BASE_URL}/export/preflight?format=vcard4`);
      expect(preflight.ok(), `preflight failed: ${preflight.status()}`).toBeTruthy();
      const preflightBody = (await preflight.json()) as {
        format: string;
        contact_count: number;
        diagnostics: ExportLossHeader['diagnostics'];
      };
      expect(preflightBody.format).toBe('vcard4');
      expect(preflightBody.contact_count).toBeGreaterThan(0);
      expect(preflightBody.diagnostics).toEqual(
        expect.arrayContaining([
          expect.objectContaining({
            contact_name: `${seeded.contact.firstname} ${seeded.contact.lastname}`,
            concept: 'crm.how_we_met',
            severity: 'warn',
            bucket: 'unsupported',
          }),
        ]),
      );

      await expect(page.getByText('Your contacts have been exported successfully.')).toBeVisible();
    } finally {
      await cleanupExportData(request, seeded);
    }
  });

  test('custom export includes the private address only after the sensitive-fields reveal', async ({
    page,
    request,
  }) => {
    const seeded = await seedExportData(request);

    try {
      await openDataSettings(page);

      await page.getByRole('button', { name: 'Custom export...', exact: true }).click();
      const picker = page.getByRole('dialog', { name: 'Export Contacts — Choose Fields' });
      await expect(picker).toBeVisible();

      // Sensitive sections are locked and unchecked until the explicit reveal
      // -- an unchecked box alone is not enough (T9's foot-gun guard).
      const addresses = picker.getByRole('checkbox', { name: 'Addresses' });
      await expect(addresses).toBeDisabled();
      await expect(addresses).not.toBeChecked();

      await picker.getByRole('button', { name: 'Enable sensitive fields' }).click();
      const reveal = page.getByRole('dialog', { name: 'Include sensitive data?' });
      await expect(reveal).toBeVisible();
      await expect(reveal).toContainText(
        'Some of these fields may contain private or sensitive information',
      );
      await reveal.getByRole('button', { name: 'Enable', exact: true }).click();

      await expect(addresses).toBeEnabled();
      await addresses.check();
      await expect(addresses).toBeChecked();

      const responsePromise = page.waitForResponse(
        (response) =>
          response.request().method() === 'GET' &&
          new URL(response.url()).pathname.endsWith('/api/v1/export/vcf'),
      );
      const downloadPromise = page.waitForEvent('download');
      await picker.getByRole('button', { name: 'Export', exact: true }).click();
      const [download, response] = await Promise.all([downloadPromise, responsePromise]);

      const requestURL = new URL(response.url());
      expect(requestURL.searchParams.get('include_sensitive')).toBe('true');
      expect(requestURL.searchParams.get('sections')?.split(',')).toContain('addresses');

      expect(download.suggestedFilename()).toMatch(VCF_FILENAME);
      const path = await download.path();
      expect(path, 'the browser must save the VCF to a temp path').toBeTruthy();
      const vcf = await readDownload(path as string);

      expect(vcf).toContain(seeded.normalStreet);
      expect(vcf).toContain(seeded.privateStreet);
      expect(vcf).toContain(seeded.privateCity);
      expect(vcf).toContain(seeded.tagName);
      await expect(page.getByText('Your contacts have been exported successfully.')).toBeVisible();
    } finally {
      await cleanupExportData(request, seeded);
    }
  });

  test('account bundle download is full-fidelity JSON with every expected section', async ({
    page,
    request,
  }) => {
    const seeded = await seedExportData(request);

    try {
      await openDataSettings(page);

      await page.getByRole('button', { name: 'Export account bundle', exact: true }).click();
      const confirm = page.getByRole('dialog', { name: 'Export account bundle?' });
      await expect(confirm).toBeVisible();
      await expect(confirm).toContainText('full-fidelity backup');
      await expect(confirm).toContainText('unencrypted file');

      const responsePromise = page.waitForResponse(
        (response) =>
          response.request().method() === 'GET' &&
          new URL(response.url()).pathname.endsWith('/api/v1/export/account'),
      );
      const downloadPromise = page.waitForEvent('download');
      await confirm.getByRole('button', { name: 'Download bundle', exact: true }).click();
      const [download, response] = await Promise.all([downloadPromise, responsePromise]);

      expect(download.suggestedFilename()).toMatch(BUNDLE_FILENAME);
      expect(response.status()).toBe(200);
      expect(response.headers()['content-type']).toContain('application/json');

      const headers = response.headers();
      expect(headers['x-mycorrhizal-bundle-version']).toBe('1');
      expect(Number(headers['x-mycorrhizal-bundle-contacts'])).toBeGreaterThanOrEqual(5);
      expect(Number(headers['x-mycorrhizal-bundle-max-bytes'])).toBeGreaterThan(0);

      const path = await download.path();
      expect(path, 'the browser must save the bundle to a temp path').toBeTruthy();
      const raw = await readDownload(path as string);
      const bundle = JSON.parse(raw) as {
        format: string;
        version: number;
        plan: Record<string, unknown> & {
          contacts: Array<{
            uid: string;
            card: {
              addresses?: Array<{ components?: Array<{ kind: string; value: string }> }>;
            };
          }>;
          tags: Array<{ name: string; contact_uids: string[] }>;
          circles: Array<{ name: string; member_uids: string[] }>;
        };
        omitted: { attachments: boolean };
      };

      expect(bundle.format).toBe('mycorrhizal-account');
      expect(bundle.version).toBe(1);
      // Worker users are seeded with the five sample contacts; the bundle is
      // the owner's full-fidelity copy, so it must carry at least those.
      expect(bundle.plan.contacts.length).toBeGreaterThanOrEqual(5);
      for (const section of [
        'relationships',
        'notes',
        'reminders',
        'activities',
        'circles',
        'tags',
        'custom_field_definitions',
        'entities',
      ]) {
        expect(Array.isArray(bundle.plan[section]), `plan.${section} must be an array`).toBe(true);
      }

      const exported = bundle.plan.contacts.find((contact) => contact.uid === seeded.contact.uid);
      expect(exported, 'the seeded contact must be in the bundle').toBeTruthy();
      const addressValues = (exported?.card.addresses ?? []).flatMap((address) =>
        (address.components ?? []).map((component) => component.value),
      );
      // Deliberate full-fidelity exception: the private address that the VCF
      // export withheld is present in the owner's own bundle.
      expect(addressValues).toContain(seeded.normalStreet);
      expect(addressValues).toContain(seeded.privateStreet);

      expect(bundle.plan.tags).toEqual(
        expect.arrayContaining([
          expect.objectContaining({
            name: seeded.tagName,
            contact_uids: expect.arrayContaining([seeded.contact.uid]),
          }),
        ]),
      );
      expect(bundle.plan.circles).toEqual(
        expect.arrayContaining([
          expect.objectContaining({
            name: seeded.circleName,
            member_uids: expect.arrayContaining([seeded.contact.uid]),
          }),
        ]),
      );
      expect(bundle.omitted.attachments).toBe(true);

      await expect(page.getByText('Account bundle downloaded.')).toBeVisible();
    } finally {
      await cleanupExportData(request, seeded);
    }
  });
});
