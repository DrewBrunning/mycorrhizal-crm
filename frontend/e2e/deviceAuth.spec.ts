import { expect, LOGGED_OUT, test, waitForLoading } from './fixtures';
import { API_BASE_URL, APP_ORIGIN } from './global-setup';

// Issue #3440: RFC 8628 device authorization through the real stack. A
// cookie-less "device" starts a flow and polls; the signed-in user approves
// the code on /device; the device then receives one API token that works and
// shows up under Settings > Account > API tokens.

test.describe('Device authorization', () => {
  test('a device signs in with a code approved on /device', async ({
    page,
    playwright,
    workerUser,
  }) => {
    const device = await playwright.request.newContext({
      baseURL: APP_ORIGIN,
      storageState: LOGGED_OUT,
    });
    const name = `e2e-device-${Date.now()}`;
    try {
      // RFC 8628 §3.1: form-encoded, with a client_id and a scope.
      const started = await device.post(`${API_BASE_URL}/device-auth`, {
        form: { client_id: 'mycorrhizal-e2e', scope: 'api:read', name },
      });
      expect(started.status()).toBe(200);
      const flow = await started.json();
      expect(flow.verification_uri).toMatch(/\/device$/);

      const pending = await device.post(`${API_BASE_URL}/device-auth/token`, {
        form: {
          grant_type: 'urn:ietf:params:oauth:grant-type:device_code',
          device_code: flow.device_code,
          client_id: 'mycorrhizal-e2e',
        },
      });
      expect(pending.status()).toBe(400);
      expect((await pending.json()).error).toBe('authorization_pending');

      // verification_uri_complete prefills the code; the user still confirms it.
      const complete = new URL(flow.verification_uri_complete);
      expect(complete.pathname).toBe('/device');
      await page.goto(complete.pathname + complete.search);
      await waitForLoading(page);
      await expect(page.getByLabel('Code')).toHaveValue(flow.user_code);
      await page.getByRole('button', { name: 'Continue' }).click();
      await expect(page.getByText(flow.user_code, { exact: true })).toBeVisible();
      await expect(page.getByText(name, { exact: false }).first()).toBeVisible();
      // The page is signed in as this worker's own account, not TEST_USER.
      await page.getByLabel('Current password').fill(workerUser.password);
      await page.getByRole('button', { name: 'Approve' }).click();
      await expect(page.getByText(`${name} is signed in`, { exact: false })).toBeVisible();

      // Respect the polling interval, then collect the one token.
      await expect
        .poll(
          async () =>
            (
              await device.post(`${API_BASE_URL}/device-auth/token`, {
                form: {
                  grant_type: 'urn:ietf:params:oauth:grant-type:device_code',
                  device_code: flow.device_code,
                  client_id: 'mycorrhizal-e2e',
                },
              })
            ).status(),
          { intervals: [flow.interval * 1000 + 500], timeout: 30_000 },
        )
        .toBe(200);
    } finally {
      await device.dispose();
    }

    // The issued token is listed in the API-token UI.
    await page.goto('/settings/account');
    await waitForLoading(page);
    await expect(page.getByText(name).first()).toBeVisible();
  });
});
