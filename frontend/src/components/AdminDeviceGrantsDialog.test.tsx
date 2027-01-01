import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { deferred } from '../testSupport/dialogDismiss';
import { pressAndLoseFocus } from '../testSupport/focus';
import '../i18n/config';
import { SnackbarProvider } from '../context/SnackbarContext';
import AdminDeviceGrantsDialog from './AdminDeviceGrantsDialog';

beforeEach(() => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'admin', is_admin: true }),
  );
});

afterEach(() => {
  cleanup();
  localStorage.clear();
  vi.unstubAllGlobals();
});

type MockResponse = unknown | { body: unknown; ok?: boolean };

function mockFetchByUrl(
  handlers: Record<string, (method: string, init?: RequestInit) => MockResponse>,
) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      const method = (init?.method || 'GET').toUpperCase();
      for (const [pattern, respond] of Object.entries(handlers)) {
        const [pMethod, pUrl] = pattern.includes(' ') ? pattern.split(' ') : ['', pattern];
        if (url.includes(pUrl) && (!pMethod || pMethod === method)) {
          const result = await respond(method, init);
          const body =
            result && typeof result === 'object' && 'body' in result ? result.body : result;
          const ok = result && typeof result === 'object' && 'ok' in result ? !!result.ok : true;
          return { ok, json: async () => body, text: async () => JSON.stringify(body) };
        }
      }
      throw new Error(`unexpected fetch: ${method} ${url}`);
    }),
  );
}

const phone = {
  id: 21,
  label: 'Pixel 8a',
  created_at: '2026-11-01T10:00:00Z',
  last_used_at: '2026-12-01T09:00:00Z',
  revoked_at: null,
};
const tablet = {
  id: 22,
  label: 'Work tablet',
  created_at: '2026-10-01T10:00:00Z',
  last_used_at: null,
  revoked_at: null,
};

function renderDialog(onClose = vi.fn()) {
  return render(
    <SnackbarProvider>
      <AdminDeviceGrantsDialog userId={7} username="alice" onClose={onClose} />
    </SnackbarProvider>,
  );
}

test('lists a target user’s enrolled devices', async () => {
  mockFetchByUrl({
    'GET /admin/users/7/device-grants': () => ({ device_grants: [phone, tablet] }),
  });

  renderDialog();

  expect(await screen.findByText('Pixel 8a')).toBeInTheDocument();
  expect(screen.getByText('Work tablet')).toBeInTheDocument();
  expect(screen.getByText('Never')).toBeInTheDocument();
  expect(screen.getByRole('heading', { name: 'Enrolled devices for alice' })).toBeInTheDocument();
});

test('shows an empty state for an account with no enrolled devices', async () => {
  mockFetchByUrl({
    'GET /admin/users/7/device-grants': () => ({ device_grants: [] }),
  });

  renderDialog();

  expect(await screen.findByText('No enrolled devices')).toBeInTheDocument();
});

test('revoking one device uses the admin endpoint and refetches', async () => {
  const getHandler = vi
    .fn()
    .mockReturnValueOnce({ device_grants: [phone, tablet] })
    .mockReturnValueOnce({ device_grants: [tablet] });
  const deleteHandler = vi.fn(() => ({ message: 'Device grant revoked successfully' }));
  mockFetchByUrl({
    'GET /admin/users/7/device-grants': getHandler,
    'DELETE /admin/users/7/device-grants/21': deleteHandler,
  });

  renderDialog();
  await screen.findByText('Pixel 8a');

  fireEvent.click(screen.getByRole('button', { name: 'Revoke Pixel 8a' }));

  await waitFor(() => expect(deleteHandler).toHaveBeenCalled());
  await waitFor(() => expect(screen.queryByText('Pixel 8a')).not.toBeInTheDocument());
  expect(getHandler).toHaveBeenCalledTimes(2);
});

test('revoking all devices uses the admin revoke-all endpoint and refetches', async () => {
  const getHandler = vi
    .fn()
    .mockReturnValueOnce({ device_grants: [phone, tablet] })
    .mockReturnValueOnce({ device_grants: [] });
  const postHandler = vi.fn(() => ({ revoked: 2 }));
  mockFetchByUrl({
    'GET /admin/users/7/device-grants': getHandler,
    'POST /admin/users/7/device-grants/revoke-all': postHandler,
  });

  renderDialog();
  await screen.findByText('Pixel 8a');

  fireEvent.click(screen.getByRole('button', { name: 'Revoke all devices' }));

  await waitFor(() => expect(postHandler).toHaveBeenCalled());
  expect(await screen.findByText('No enrolled devices')).toBeInTheDocument();
});

test('closes through the close button', async () => {
  const onClose = vi.fn();
  mockFetchByUrl({
    'GET /admin/users/7/device-grants': () => ({ device_grants: [] }),
  });

  renderDialog(onClose);
  await screen.findByText('No enrolled devices');
  fireEvent.click(screen.getByRole('button', { name: 'Close' }));

  expect(onClose).toHaveBeenCalled();
});

test.each([
  ['row revoke', 'DELETE /admin/users/7/device-grants/21', /Pixel 8a/],
  ['revoke all', 'POST /admin/users/7/device-grants/revoke-all', /all/i],
])('a failed %s returns focus to its button', async (_name, route, label) => {
  const gate = deferred<void>();
  mockFetchByUrl({
    [route]: async () => {
      await gate.promise;
      return { ok: false, body: { error: 'nope' } };
    },
    'GET /admin/users/7/device-grants': () => ({ device_grants: [phone, tablet] }),
  });
  renderDialog();
  await screen.findByText('Pixel 8a');
  const button = screen.getByRole('button', { name: label });

  await pressAndLoseFocus(button);
  gate.resolve();

  await waitFor(() => expect(button).toHaveFocus());
});
