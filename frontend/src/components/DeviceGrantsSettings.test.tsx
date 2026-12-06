import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { SnackbarProvider } from '../context/SnackbarContext';
import DeviceGrantsSettings from './DeviceGrantsSettings';

beforeEach(() => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'test', is_admin: false }),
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
          const result = respond(method, init);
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
  id: 11,
  label: 'Pixel 8a',
  created_at: '2026-11-01T10:00:00Z',
  last_used_at: '2026-12-01T09:00:00Z',
  revoked_at: null,
};
const tablet = {
  id: 12,
  label: 'Work tablet',
  created_at: '2026-10-01T10:00:00Z',
  last_used_at: null,
  revoked_at: null,
};

function renderCard() {
  return render(
    <SnackbarProvider>
      <DeviceGrantsSettings />
    </SnackbarProvider>,
  );
}

test('lists enrolled devices with label and timestamps', async () => {
  mockFetchByUrl({ 'GET /auth/device/grants': () => ({ device_grants: [phone, tablet] }) });

  renderCard();

  expect(await screen.findByText('Pixel 8a')).toBeInTheDocument();
  expect(screen.getByText('Work tablet')).toBeInTheDocument();
  expect(screen.getByText('Never')).toBeInTheDocument();
});

test('shows the empty state when no devices are enrolled', async () => {
  mockFetchByUrl({ 'GET /auth/device/grants': () => ({ device_grants: [] }) });

  renderCard();

  expect(await screen.findByText('No enrolled devices')).toBeInTheDocument();
});

test('revoking one device calls the API and refetches', async () => {
  const getHandler = vi
    .fn()
    .mockReturnValueOnce({ device_grants: [phone, tablet] })
    .mockReturnValueOnce({ device_grants: [tablet] });
  const deleteHandler = vi.fn(() => ({ message: 'Device grant revoked successfully' }));
  mockFetchByUrl({
    'GET /auth/device/grants': getHandler,
    'DELETE /auth/device/grants/11': deleteHandler,
  });

  renderCard();
  await screen.findByText('Pixel 8a');

  fireEvent.click(screen.getByRole('button', { name: 'Revoke Pixel 8a' }));

  await waitFor(() => expect(deleteHandler).toHaveBeenCalled());
  await waitFor(() => expect(screen.queryByText('Pixel 8a')).not.toBeInTheDocument());
  expect(getHandler).toHaveBeenCalledTimes(2);
  expect(screen.getByText('Work tablet')).toBeInTheDocument();
});

test('revoking all devices calls the API and refetches', async () => {
  const getHandler = vi
    .fn()
    .mockReturnValueOnce({ device_grants: [phone, tablet] })
    .mockReturnValueOnce({ device_grants: [] });
  const postHandler = vi.fn(() => ({ revoked: 2 }));
  mockFetchByUrl({
    'GET /auth/device/grants': getHandler,
    'POST /auth/device/grants/revoke-all': postHandler,
  });

  renderCard();
  await screen.findByText('Pixel 8a');

  fireEvent.click(screen.getByRole('button', { name: 'Revoke all devices' }));

  await waitFor(() => expect(postHandler).toHaveBeenCalled());
  expect(await screen.findByText('No enrolled devices')).toBeInTheDocument();
  expect(getHandler).toHaveBeenCalledTimes(2);
});

test('shows a load error', async () => {
  mockFetchByUrl({
    'GET /auth/device/grants': () => ({ ok: false, body: { error: 'boom' } }),
  });

  renderCard();

  expect(await screen.findByRole('alert')).toBeInTheDocument();
});
