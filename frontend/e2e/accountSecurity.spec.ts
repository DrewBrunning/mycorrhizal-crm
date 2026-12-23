import type { APIRequestContext, Page } from '@playwright/test';
import {
  deleteThrowawayUser,
  expect,
  LOGGED_OUT,
  loginUser,
  makeThrowawayUser,
  type ThrowawayUser,
  test,
  waitForLoading,
} from './fixtures';
import { API_BASE_URL, APP_ORIGIN } from './global-setup';

// Issue #3513: the account-security surface (password rotation, signing out
// other devices, self-service deletion) had backend/controller coverage but no
// Playwright journey through the shipped artifact. These three tests register a
// disposable account, drive the real Settings UI, and assert the server state
// the UI claims to have changed -- not just what the page happens to render.
test.use({ storageState: LOGGED_OUT });

const ROTATED_PASSWORD = 'RotatedThrowaway456!';

async function registerThrowaway(page: Page, user: ThrowawayUser): Promise<void> {
  const response = await page.request.post(`${API_BASE_URL}/register`, { data: user });
  expect(response.ok(), `registration failed: ${response.status()} ${await response.text()}`).toBe(
    true,
  );
}

async function apiContext(
  playwright: typeof import('playwright-core'),
): Promise<APIRequestContext> {
  return playwright.request.newContext({ baseURL: APP_ORIGIN, storageState: LOGGED_OUT });
}

async function loginViaApi(
  context: APIRequestContext,
  user: ThrowawayUser,
  password: string,
): Promise<number> {
  const response = await context.post(`${API_BASE_URL}/login`, {
    data: { identifier: user.username, password },
  });
  return response.status();
}

test.describe('Account security', () => {
  test('changes the password: old credentials 401, new credentials 200', async ({
    page,
    playwright,
  }) => {
    const user = makeThrowawayUser('account_pw');
    await registerThrowaway(page, user);

    const oldPasswordClient = await apiContext(playwright);
    const newPasswordClient = await apiContext(playwright);
    try {
      await loginUser(page, user);
      await page.goto('/settings/account');
      await waitForLoading(page);

      await page.getByLabel(/^current password/i).fill(user.password);
      await page.getByLabel(/^new password/i).fill(ROTATED_PASSWORD);
      await page.getByLabel(/^confirm new password/i).fill(ROTATED_PASSWORD);
      await page.getByRole('button', { name: 'Update password' }).click();

      await expect(page.getByText(/Password updated successfully/)).toBeVisible({
        timeout: 10000,
      });

      // The old password must no longer mint a session...
      expect(await loginViaApi(oldPasswordClient, user, user.password)).toBe(401);
      // ...and the new one must.
      expect(await loginViaApi(newPasswordClient, user, ROTATED_PASSWORD)).toBe(200);
      expect((await newPasswordClient.get(`${API_BASE_URL}/users/me`)).status()).toBe(200);
    } finally {
      await oldPasswordClient.dispose();
      await newPasswordClient.dispose();
      await deleteThrowawayUser(user.username);
    }
  });

  test('signs out other sessions while the current session survives', async ({
    page,
    playwright,
  }) => {
    const user = makeThrowawayUser('account_sessions');
    await registerThrowaway(page, user);

    const otherDevice = await apiContext(playwright);
    try {
      // A real second login, minted through the API before the browser signs
      // in, so "log out all other devices" has a server-side session row to
      // revoke and the page's first sessions fetch already sees both.
      expect(await loginViaApi(otherDevice, user, user.password)).toBe(200);
      expect((await otherDevice.get(`${API_BASE_URL}/users/me`)).status()).toBe(200);
      await loginUser(page, user);

      await page.goto('/settings/account');
      await waitForLoading(page);

      // Pin the precondition at the server before trusting the UI: this
      // browser's session is current and exactly one other session is live.
      const list = await page.request.get(`${API_BASE_URL}/sessions`);
      expect(list.status()).toBe(200);
      const { sessions } = (await list.json()) as {
        sessions: Array<{ current: boolean }>;
      };
      expect(sessions.filter((session) => session.current)).toHaveLength(1);
      expect(sessions.filter((session) => !session.current)).toHaveLength(1);

      const signOutOthers = page.getByRole('button', { name: 'Log out all other devices' });
      await expect(signOutOthers).toBeVisible({ timeout: 10000 });
      await signOutOthers.click();

      await expect(page.getByText(/other sessions? revoked/i)).toBeVisible({ timeout: 10000 });

      // The second session is dead at the server, and the current one is not.
      expect((await otherDevice.get(`${API_BASE_URL}/users/me`)).status()).toBe(401);
      expect((await page.request.get(`${API_BASE_URL}/users/me`)).status()).toBe(200);
      await expect(signOutOthers).toBeHidden();
    } finally {
      await otherDevice.dispose();
      await deleteThrowawayUser(user.username);
    }
  });

  test('deletes the account after confirmation; the credentials no longer authenticate', async ({
    page,
    playwright,
  }) => {
    const user = makeThrowawayUser('account_delete');
    await registerThrowaway(page, user);

    const anonymous = await apiContext(playwright);
    try {
      await loginUser(page, user);
      await page.goto('/settings/account');
      await waitForLoading(page);

      await page.getByRole('button', { name: 'Delete my account' }).click();
      const dialog = page.getByRole('dialog').filter({ hasText: 'Delete your account?' });
      await expect(dialog).toBeVisible();

      // The deletion is gated on re-proving the password; submitting requires
      // it, so the confirmation is more than a click-through.
      const confirm = dialog.getByRole('button', { name: 'Permanently delete my account' });
      await expect(confirm).toBeDisabled();
      await dialog.getByLabel(/^current password/i).fill(user.password);
      await expect(confirm).toBeEnabled();
      await confirm.click();

      await expect(page).toHaveURL(/\/login$/, { timeout: 15000 });
      await expect(page.getByRole('heading', { name: /login/i })).toBeVisible();

      // The account is gone, so the same credentials cannot sign in again.
      expect(await loginViaApi(anonymous, user, user.password)).toBe(401);
    } finally {
      await anonymous.dispose();
      // Idempotent: if the test already deleted the account, the admin lookup
      // simply finds no matching user and does nothing.
      await deleteThrowawayUser(user.username);
    }
  });
});
