import * as fs from 'node:fs';
import * as path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  deleteThrowawayUser,
  dismissPasskeyOffer,
  expect,
  LOGGED_OUT,
  loginUser,
  makeThrowawayUser,
  test,
  waitForLoading,
} from './fixtures';
import { API_BASE_URL } from './global-setup';

// Issue #3473: browser coverage for the vCard/bundle edge of the
// import/export family. The CSV wizard is pinned by importExport.spec.ts and
// the Go round-trip; this spec drives the vCard download and the account
// bundle through the shipped UI against the real backend.
//
// The import fixture is the RFC 6350 baseline card (the external oracle used
// by the Go adapter tests). A TEL line is added in memory because the golden
// card itself only carries FN/N/EMAIL and the export assertion must cover the
// phone line too.

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const VCF_FIXTURE = path.resolve(__dirname, '../../docs/golden-fixtures/rfc6350-baseline.v4.vcf');

const PHONE = '+1 555 0100';
const EMAIL = 'jdoe@example.com';

function baselineVcfWithPhone(): string {
  const original = fs.readFileSync(VCF_FIXTURE, 'utf8');
  return original.replace('END:VCARD', `TEL;TYPE=cell:${PHONE}\nEND:VCARD`);
}

async function contactIdByFN(request: import('@playwright/test').APIRequestContext, fn: string) {
  const response = await request.get(
    `${API_BASE_URL}/contacts?search=${encodeURIComponent(fn)}&limit=20`,
  );
  expect(response.ok(), `contact search failed: ${await response.text()}`).toBeTruthy();
  const body = await response.json();
  const match = (body.contacts ?? []).find(
    (c: { firstname?: string; lastname?: string }) =>
      `${c.firstname ?? ''} ${c.lastname ?? ''}`.trim() === fn,
  );
  expect(match, `imported contact ${fn} must be searchable`).toBeTruthy();
  return match as { id: number; uid: string };
}

test.describe('vCard import and export', () => {
  test('imports the RFC 6350 card, then downloads a vCard carrying FN, EMAIL and TEL', async ({
    page,
    request,
  }) => {
    let contact: { id: number; uid: string } | undefined;
    try {
      await page.goto('/settings/data');
      await waitForLoading(page);

      await page
        .getByRole('button', { name: /import contacts/i })
        .first()
        .click();
      const dialog = page.getByRole('dialog');
      await expect(dialog).toBeVisible();

      await dialog.locator('#import-file-input').setInputFiles({
        name: 'rfc6350-baseline.v4.vcf',
        mimeType: 'text/vcard',
        buffer: Buffer.from(baselineVcfWithPhone()),
      });

      // A VCF without unknown X- properties goes straight to review.
      await expect(dialog.getByText('1 to create')).toBeVisible({ timeout: 15000 });
      await dialog.getByRole('button', { name: /apply decisions?/i }).click();
      await expect(dialog.getByText('1 contact created')).toBeVisible({ timeout: 15000 });
      await dialog.getByRole('button', { name: /^done$/i }).click();
      await expect(dialog).toBeHidden();

      contact = await contactIdByFN(request, 'J. Doe');

      // Download the contact's card through the real contact page.
      await page.goto(`/contacts/${contact.id}`);
      await waitForLoading(page);
      await page.getByRole('button', { name: /^(More|Actions)$/ }).click();
      const downloadPromise = page.waitForEvent('download');
      await page.getByRole('menuitem', { name: 'Export as vCard 4.0' }).click();
      const download = await downloadPromise;
      const filePath = await download.path();
      expect(filePath, 'the vCard download must produce a file').toBeTruthy();
      const vcf = fs.readFileSync(filePath as string, 'utf8');

      expect(vcf).toMatch(/^FN;?[^:]*:J\. Doe$/m);
      expect(vcf).toMatch(new RegExp(`^EMAIL[^:]*:${EMAIL}$`, 'm'));
      expect(vcf).toMatch(/^TEL[^:]*:\+1 555 0100$/m);
    } finally {
      if (contact) await request.delete(`${API_BASE_URL}/contacts/${contact.id}`).catch(() => {});
    }
  });

  test('exports an account bundle and imports it into a throwaway user', async ({
    page,
    request,
    browser,
  }) => {
    const throwaway = makeThrowawayUser('bundle_target');
    let throwawayContext: import('@playwright/test').BrowserContext | undefined;
    try {
      // --- Export: the Data settings button and its confirmation download. ---
      await page.goto('/settings/data');
      await waitForLoading(page);
      await page.getByRole('button', { name: 'Export account bundle' }).click();
      const confirm = page.getByRole('dialog');
      await expect(confirm).toBeVisible();
      await expect(confirm.getByText(/full-fidelity backup/i)).toBeVisible();
      const downloadPromise = page.waitForEvent('download');
      await confirm.getByRole('button', { name: 'Download bundle' }).click();
      const download = await downloadPromise;
      const bundlePath = await download.path();
      expect(bundlePath, 'the account bundle download must produce a file').toBeTruthy();
      const bundleBytes = fs.readFileSync(bundlePath as string);
      expect(bundleBytes.length).toBeGreaterThan(0);

      // --- Import: a fresh account walks the shared source wizard. ---
      const registered = await request.post(`${API_BASE_URL}/register`, { data: throwaway });
      expect(
        registered.ok(),
        `throwaway registration should succeed: ${await registered.text()}`,
      ).toBeTruthy();

      throwawayContext = await browser.newContext({ storageState: LOGGED_OUT });
      const target = await throwawayContext.newPage();
      // A fresh context lacks the `page` fixture's handler for the post-sign-in
      // passkey offer (#3832): it opens as a modal over the dashboard, hiding
      // the heading loginUser waits for, so the first attempt timed out when
      // the offer's passkey lookup landed before the heading was asserted.
      await dismissPasskeyOffer(target);
      await loginUser(target, throwaway);
      await target.goto('/settings/data');
      await waitForLoading(target);

      await target.getByRole('button', { name: 'Import account bundle' }).click();
      const dialog = target.getByRole('dialog');
      await expect(dialog).toBeVisible();
      await dialog.locator('#mycorrhizal-file-input').setInputFiles({
        name: 'account-bundle.json',
        mimeType: 'application/json',
        buffer: bundleBytes,
      });

      // The upload step offers Start import once the bundle has been parsed.
      await expect(dialog.getByRole('button', { name: 'Start import' })).toBeVisible({
        timeout: 30000,
      });
      await dialog.getByRole('button', { name: 'Start import' }).click();

      // Fetch + preview are server-side and polled; the Review step exposes
      // the bulk action controls before the final Import.
      await expect(dialog.getByText('Apply to all:')).toBeVisible({ timeout: 60000 });
      await dialog.getByRole('button', { name: 'Import', exact: true }).click();
      await expect(dialog.getByText('Import complete')).toBeVisible({ timeout: 60000 });

      const listed = await target.request.get(`${API_BASE_URL}/contacts?limit=50`);
      expect(listed.ok(), `throwaway contact list failed: ${await listed.text()}`).toBeTruthy();
      const { contacts } = await listed.json();
      expect(
        (contacts ?? []).length,
        'the imported bundle must land real contacts in the throwaway account',
      ).toBeGreaterThan(0);
    } finally {
      await throwawayContext?.close().catch(() => undefined);
      await deleteThrowawayUser(throwaway.username);
    }
  });
});

test.describe('contact subscription failure banner', () => {
  test('a 403 from the subscription URL shows the translated auth-expiry banner', async ({
    page,
    request,
    workerUser,
  }) => {
    // Point the subscription at this stack's own CardDAV endpoint with the
    // account password: DAV deliberately answers 403 for an account password
    // (app passwords only), so no external network is needed. The sync maps
    // 401/403 to the permanent auth-expiry state.
    // Make the 403 deterministic rather than relying on the account default:
    // with the DAV account-password policy off the server answers 403 to it.
    const policy = await request.patch(`${API_BASE_URL}/users/dav-password-policy`, {
      data: { allow: false },
    });
    expect(policy.ok(), `dav-password-policy update failed: ${await policy.text()}`).toBeTruthy();

    const created = await request.post(`${API_BASE_URL}/contact-subscriptions`, {
      data: {
        name: `e2e-403-${Date.now()}`,
        url: 'http://127.0.0.1:8080/carddav/',
        username: workerUser.username,
        password: workerUser.password,
        sync_enabled: false,
      },
    });
    expect(created.ok(), `subscription create failed: ${await created.text()}`).toBeTruthy();
    const subscription = await created.json();
    const id = subscription.contact_subscription?.id ?? subscription.id;

    try {
      const sync = await request.post(`${API_BASE_URL}/contact-subscriptions/${id}/sync`);
      expect(sync.ok(), 'a 403 from the CardDAV server must fail the sync request').toBeFalsy();

      await page.goto('/settings/integrations');
      await waitForLoading(page);
      await expect(
        page.getByText(
          'The saved password or token was rejected. Update the credentials, then sync again to resume.',
        ),
      ).toBeVisible({ timeout: 15000 });
    } finally {
      await request.delete(`${API_BASE_URL}/contact-subscriptions/${id}`).catch(() => undefined);
    }
  });
});
