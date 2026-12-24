import * as path from 'node:path';
import { expect, type Page, test } from '@playwright/test';
import { dismissPasskeyOffer } from '../passkeyOffer';

/**
 * Generates the screenshots the user documentation embeds
 * (docs/assets/screenshots/, 1280x800) and the four README screenshots
 * (assets/screenshots/, 1440x900). Issues #2244 and #3207.
 *
 * Needs the demo stack's credentials in the environment:
 *   DOCS_BASE_URL   origin of the stack (default http://localhost:7300)
 *   DOCS_USERNAME   the seeded user
 *   DOCS_PASSWORD   its password (docker exec ... cat /app/data/credentials.json)
 * scripts/docs-screenshots.sh reads them from the running stack.
 */
const OUT = path.resolve(import.meta.dirname, '../../../docs/assets/screenshots');
const README_OUT = path.resolve(import.meta.dirname, '../../../assets/screenshots');
const README_VIEWPORT = { width: 1440, height: 900 };

// The rich v1.2.0 "Nadia" persona the README's detail and Prep View shots feature.
const README_CONTACT = 'Nadia';

// A contact in the demo manifest (backend/cmd/pentestseed, `demo` profile).
const FEATURED_CONTACT = 'Marcus Bell';

const username = process.env.DOCS_USERNAME;
const password = process.env.DOCS_PASSWORD;

async function login(page: Page) {
  await dismissPasskeyOffer(page);
  await page.goto('/');
  await page.getByLabel(/username or email/i).fill(username as string);
  await page.getByLabel(/password/i).fill(password as string);
  await page.getByRole('button', { name: /login/i }).click();
  await expect(page.getByRole('heading', { name: /dashboard/i })).toBeVisible({
    timeout: 20000,
  });
}

async function shot(page: Page, name: string, outDir = OUT) {
  // Let fonts, images and the post-navigation fetches settle so the PNG is stable.
  // Background polling can keep the network from ever idling, so cap the wait.
  await page.waitForLoadState('networkidle', { timeout: 5000 }).catch(() => {});
  await page.screenshot({ path: path.join(outDir, `${name}.png`) });
}

test.describe('documentation screenshots', () => {
  test.skip(
    !username || !password,
    'set DOCS_USERNAME and DOCS_PASSWORD (see scripts/docs-screenshots.sh)',
  );

  test('capture', async ({ page }) => {
    test.setTimeout(180_000);
    await login(page);

    await page.goto('/contacts');
    await expect(page.getByRole('heading', { name: /contacts/i }).first()).toBeVisible();
    await shot(page, 'contacts-list');

    // The demo profile's first contact in the list (clean, deterministic names).
    await page.getByText(FEATURED_CONTACT).first().click();
    await expect(page).toHaveURL(/\/contacts\/[^/]+$/);
    await expect(page.getByRole('heading', { name: FEATURED_CONTACT }).first()).toBeVisible();
    await shot(page, 'contact-detail');

    // The import dialog, opened from the Contacts page.
    await page.goto('/contacts');
    await page.getByRole('button', { name: /^import$/i }).click();
    await expect(page.getByRole('dialog')).toBeVisible();
    await shot(page, 'import-dialog');

    for (const [route, name] of [
      ['/network', 'network'],
      ['/activities', 'activities'],
      ['/notes', 'notes'],
      ['/occasions', 'occasions'],
    ] as const) {
      await page.goto(route);
      if (name === 'network') {
        // Show the whole graph, centred, rather than the page's top with the graph cut off.
        await page.getByLabel(/show entire network/i).check();
        await page.waitForTimeout(4500);
        await page
          .locator('canvas')
          .first()
          .evaluate((el) => el.scrollIntoView({ block: 'center' }));
        await page.waitForTimeout(500);
      }
      await shot(page, name);
    }
  });

  test('capture README screenshots', async ({ page }) => {
    test.setTimeout(180_000);
    await page.setViewportSize(README_VIEWPORT);
    await login(page);

    // Locate the featured contact's id through the API with the session cookies.
    const res = await page.request.get(
      `/api/v1/contacts?search=${encodeURIComponent(README_CONTACT)}&limit=25`,
    );
    expect(res.ok()).toBeTruthy();
    const body = await res.json();
    const list: Array<{ id?: number; firstname?: string; lastname?: string }> = Array.isArray(body)
      ? body
      : (body.contacts ?? []);
    const hit = list.find((c) =>
      `${c.firstname ?? ''} ${c.lastname ?? ''}`
        .toLowerCase()
        .includes(README_CONTACT.toLowerCase()),
    );
    expect(hit?.id, `no demo contact matching ${README_CONTACT}`).toBeTruthy();
    const contactId = hit?.id;

    await page.goto('/');
    await expect(page.getByRole('heading', { name: /dashboard/i })).toBeVisible();
    await page.waitForTimeout(800);
    await shot(page, 'dashboard', README_OUT);

    await page.goto(`/contacts/${contactId}`);
    await expect(
      page.getByRole('heading', { name: new RegExp(README_CONTACT) }).first(),
    ).toBeVisible();
    await page.waitForTimeout(800);
    await shot(page, 'contact-detail', README_OUT);

    await page.goto('/network');
    // The default view is the focus contact's 2-hop neighbourhood; the README shows the whole graph.
    await page.getByLabel(/show entire network/i).check();
    // The network graph is a force layout: let it cool down before shooting.
    await page.waitForTimeout(4500);
    await shot(page, 'network-graph', README_OUT);

    await page.goto(`/contacts/${contactId}/prep`);
    await page.waitForTimeout(800);
    await shot(page, 'prep-view', README_OUT);
  });
});
