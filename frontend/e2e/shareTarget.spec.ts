import type { Page } from '@playwright/test';
import { createTestContact, deleteTestContact, expect, test, uniqueToken } from './fixtures';
import { API_BASE_URL } from './global-setup';

// Issue #3519: the Web Share Target journey, end to end, through the REAL
// service worker.
//
// This runs against the production artifact (the all-in-one image on :7300),
// never the dev server: `frontend-dev` does not compile service-worker.ts into
// a real /service-worker.js (frontend/AGENTS.md), so there is no worker to
// intercept the POST and the test would prove nothing. The manifest declares
// share_target as a multipart `POST /share` (public/manifest.json); the worker
// reads the form, parks the sanitised draft in the Cache API under a random
// single-use key and 303-redirects to /share?key=…, where the SPA prefills the
// Add Note dialog. The text must never appear in the URL.
//
// The assertions deliberately go through the API: the point is that what the
// user shared is what was persisted, not merely that a dialog rendered.
//
// Chromium exercises the real POST-through-worker path. Firefox runs the same
// spec when the full cross-browser suite is enabled (E2E_ALL_BROWSERS=1, see
// playwright.config.ts / issue #1479); the PR's run/not-run matrix records what
// actually ran locally.

const SHARE_PATH = '/share';

/**
 * Submits the form the operating system's share sheet submits: a same-origin
 * multipart POST to the manifest's share_target action. Using a real form
 * submission (not page.request, which bypasses service workers) is what makes
 * the worker's `fetch` listener the thing under test.
 */
async function submitShareForm(page: Page, fields: Record<string, string>): Promise<void> {
  await page.evaluate((values) => {
    const form = document.createElement('form');
    form.method = 'POST';
    form.action = '/share';
    form.enctype = 'multipart/form-data';
    form.style.display = 'none';
    for (const [name, value] of Object.entries(values)) {
      const input = document.createElement('input');
      input.type = 'hidden';
      input.name = name;
      input.value = value;
      form.appendChild(input);
    }
    document.body.appendChild(form);
    form.submit();
  }, fields);
}

/**
 * The worker only exists (and only receives the POST) once it has registered
 * and claimed the page. Without this guard a pass could be nginx answering or
 * the SPA loading the bare /share route.
 */
async function expectControlledByServiceWorker(page: Page): Promise<void> {
  await expect
    .poll(() => page.evaluate(() => Boolean(navigator.serviceWorker.controller)), {
      message: 'the service worker must control the page before the share POST',
      timeout: 15000,
    })
    .toBe(true);
}

// Issue #3468: the chromium project blocks service workers by default so
// context.route() cannot be bypassed; this spec is about the worker, so it opts
// back in (like serviceWorker.spec.ts).
test.use({ serviceWorkers: 'allow' });

test.describe('Web Share Target through the service worker', () => {
  test('persists a shared title, text and url as a note on the chosen contact', async ({
    page,
    request,
  }) => {
    const token = uniqueToken();
    const title = `Shared title ${token}`;
    const text = `Shared body ${token}`;
    const url = `https://example.com/shared/${token}`;
    // Mirrors composeSharedDraft: subject, blank line, body, blank line, url.
    const expectedDraft = `${title}\n\n${text}\n\n${url}`;

    const contact = await createTestContact(request, { lastname: 'ShareTarget' });
    try {
      await page.goto('/');
      await expectControlledByServiceWorker(page);

      await submitShareForm(page, { title, text, url });

      // A 303 from the worker lands on /share?key=<uuid>. This URL is the
      // hand-off proof: nginx has no POST handler for /share and the SPA cannot
      // read a POST body, so a key can only have come from the worker itself.
      await page.waitForURL(
        (target) => target.pathname === SHARE_PATH && target.searchParams.has('key'),
        { timeout: 15000 },
      );
      const shareKey = new URL(page.url()).searchParams.get('key') ?? '';
      expect(shareKey).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/);
      // The shared text is untrusted: it is parked in the Cache API, never put
      // in a URL (and therefore never in a server log or Referer).
      expect(page.url()).not.toContain(token);

      const dialog = page.getByRole('dialog', { name: 'Add Note' });
      await expect(dialog).toBeVisible({ timeout: 15000 });
      await expect(dialog.getByLabel(/^Content/)).toHaveValue(expectedDraft);

      // Assign the shared note to a contact, exactly as the user would.
      await dialog.getByLabel('Assign to contact').fill(contact.firstname);
      await page.getByRole('option', { name: `${contact.firstname} ${contact.lastname}` }).click();
      await dialog.getByRole('button', { name: 'Save' }).click();

      // Issue #3582: a successful save closes the dialog and lands on the notes
      // page. The dialog's own discard guard used to suspend that navigation,
      // leaving the user on /share with an empty dialog.
      await page.waitForURL((target) => target.pathname === '/notes', { timeout: 15000 });
      await expect(page.getByRole('dialog', { name: 'Add Note' })).toHaveCount(0);

      // And the shared payload persisted exactly once on the chosen contact.
      // Retry the API probe: the save request may still be settling.
      let notes: Array<{ content?: string; contact_id?: number | null }> = [];
      await expect
        .poll(
          async () => {
            const response = await request.get(
              `${API_BASE_URL}/contacts/${contact.ID}/notes?limit=50`,
            );
            expect(response.ok(), `GET contact notes: ${response.status()}`).toBeTruthy();
            ({ notes = [] } = await response.json());
            return notes.filter((note) => note.content === expectedDraft).length;
          },
          { message: 'the shared draft must be persisted as a note', timeout: 15000 },
        )
        .toBe(1);
      const persisted = notes.find((note) => note.content === expectedDraft);
      expect(persisted, `persisted note missing: ${JSON.stringify(notes)}`).toBeTruthy();
      expect(persisted?.contact_id).toBe(contact.ID);
    } finally {
      await deleteTestContact(request, contact.ID);
    }
  });

  test('an empty share shows the recovery message instead of opening a note', async ({ page }) => {
    await page.goto('/');
    await expectControlledByServiceWorker(page);

    // Whitespace/control characters sanitise away to nothing, so the worker has
    // no draft to park and still redirects to /share -- without a key. This is
    // the share-level failure surface the SPA owns.
    await submitShareForm(page, { title: '   ', text: '\u0000\u0001', url: '' });

    await page.waitForURL(
      (target) => target.pathname === SHARE_PATH && !target.searchParams.has('key'),
      { timeout: 15000 },
    );

    await expect(
      page.getByRole('status').filter({
        hasText: 'This shared text is no longer available. Share it again to start a new note.',
      }),
    ).toBeVisible();
    await expect(page.getByRole('dialog')).toHaveCount(0);

    // The recovery path hands the user back to the app.
    await page.getByRole('button', { name: 'Back to dashboard' }).click();
    await page.waitForURL((target) => target.pathname === '/', { timeout: 15000 });
  });
});
