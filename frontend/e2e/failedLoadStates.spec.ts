import type { Page, Route } from '@playwright/test';
import { expect, test } from './fixtures';

// Issue #1779: when a page's data fails to load, the page must say so (shared
// LoadError: role=alert + Retry) instead of presenting an empty state ("No
// notes", "No circles yet", ...) that tells the user their data is gone.
//
// Every /api/v1 data request is answered with a 500 in the backend's real
// error envelope; auth, session, config and health calls pass through so the
// app shell still boots. Each listed route must then show a visible error
// alert and none of its empty-state copy. Route-stubbed (no seeded data), so it
// is fast and deterministic per PR.
test.describe('Failed load states', { tag: '@failure-modes' }, () => {
  // Calls the shell needs to render at all, or that are not page data.
  const PASS_THROUGH =
    /^\/api\/v1\/(auth|health|config|users\/me|preferences|sessions|webauthn\/(?!credentials))/;

  async function failAllDataApis(page: Page) {
    await page.route(
      (url) => url.pathname.startsWith('/api/v1/') && !PASS_THROUGH.test(url.pathname),
      (route: Route) =>
        route.fulfill({
          status: 500,
          contentType: 'application/json',
          body: JSON.stringify({
            error: { code: 'INTERNAL_ERROR', message: 'Simulated outage' },
            request_id: 'req-e2e-1779',
            timestamp: '2026-10-20T00:00:00Z',
          }),
        }),
    );
  }

  // /users is admin-only and the per-worker e2e accounts are not admins; its failed-load state is
  // covered by src/loadFailure.test.tsx.

  // Empty-state copy (en) that would be a lie on a failed load.
  const EMPTY_COPY =
    /No unfiled notes|No notes yet|No activities yet|No one else here yet|No events yet|No passkeys yet|No webhooks|No custom fields|No address books|No calendar|No households|No circles yet|No tags yet|No incoming|No outgoing|No audit|No events|No users|No legacy circles|No link types yet|No feeds yet|No channels are set up/i;

  const routes: Array<{ path: string; name: string; shared?: boolean }> = [
    { path: '/notes', name: 'Notes', shared: true },
    { path: '/activities', name: 'Activities', shared: true },
    { path: '/occasions', name: 'Occasions', shared: true },
    { path: '/settings/account', name: 'Account settings', shared: true },
    // Data settings no longer mounts the shared LoadError cards; its remaining
    // cards show their own error alerts, so any alert will do here.
    { path: '/settings/data', name: 'Data settings' },
    // Hosts the calendar, contact-sync and webhook cards moved off Data.
    { path: '/settings/integrations', name: 'Integration settings', shared: true },
    // Hosts the custom-field and link-field-type cards.
    { path: '/settings/contacts-fields', name: 'Contact field settings', shared: true },
    // #3893 TC5: the birthday-filter, notification and delivery-health cards show their own
    // error alerts, not the shared LoadError.
    { path: '/settings/tracking', name: 'Tracking settings' },
    { path: '/households', name: 'Households', shared: true },
    { path: '/circles', name: 'Circles', shared: true },
    { path: '/circles?tab=tags', name: 'Tags', shared: true },
    { path: '/shares', name: 'Shares', shared: true },
    { path: '/audit', name: 'Audit log', shared: true },
    { path: '/system-events', name: 'System events', shared: true },
    { path: '/circle-tag-triage', name: 'Circle and tag triage', shared: true },
    // Already correct before #1779; pinned so they stay that way.
    { path: '/', name: 'Dashboard' },
    { path: '/contacts', name: 'Contacts' },
    { path: '/network', name: 'Network' },
  ];

  for (const { path, name, shared } of routes) {
    test(`${name} (${path}): a 500 shows an error alert, not an empty state`, async ({ page }) => {
      await failAllDataApis(page);
      await page.goto(path);

      // Pages on the shared LoadError carry its title. The rows without `shared` (Data and
      // Tracking settings and the three pinned pages) have their own error UI, so any alert will do there.
      const alert = shared
        ? page
            .getByRole('alert')
            .filter({ hasText: /couldn.t load this data/i })
            .first()
        : page.getByRole('alert').first();
      await expect(alert).toBeVisible();
      // Settle first: asserting the empty copy is absent while a skeleton is still up proves nothing.
      await page.waitForLoadState('networkidle');
      await expect(page.locator('body')).not.toContainText(EMPTY_COPY);
    });
  }

  // #3893 TC5: the device lists load separately from the notification config, so the alert
  // above the card does not make "No devices registered yet." true.
  test('Tracking settings (/settings/tracking): failed device lists do not claim there are no devices', async ({
    page,
  }) => {
    await failAllDataApis(page);
    await page.goto('/settings/tracking');
    await expect(page.getByRole('alert').first()).toBeVisible();
    await page.waitForLoadState('networkidle');
    // The card itself rendered, so the absence below is about its device lists.
    await expect(page.getByRole('heading', { level: 2, name: 'Notifications' })).toBeVisible();
    await expect(page.getByRole('main')).not.toContainText(/No (mobile )?devices registered yet/);
  });

  test('Retry refetches in place once the API recovers (no reload)', async ({ page }) => {
    await failAllDataApis(page);
    await page.goto('/notes');
    const alert = page.getByRole('alert').filter({ hasText: /couldn.t load this data/i });
    await expect(alert).toBeVisible();
    await expect(alert).toContainText('req-e2e-1779');

    await page.unrouteAll({ behavior: 'ignoreErrors' });
    await alert.getByRole('button', { name: 'Retry' }).click();
    await expect(alert).toBeHidden();
    // The recovered, genuinely-empty-or-populated list: the failure copy is gone.
    await expect(page.getByRole('heading', { name: 'Notes' })).toBeVisible();
  });
});
