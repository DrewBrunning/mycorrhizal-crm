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
          const result = await respond(method, init);
          const body =
            result && typeof result === 'object' && 'body' in result ? result.body : result;
          const ok = result && typeof result === 'object' && 'ok' in result ? !!result.ok : true;
          return {
            ok,
            json: async () => body,
            text: async () => JSON.stringify(body),
          };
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
  mockFetchByUrl({
    'GET /auth/device/grants': () => ({ device_grants: [phone, tablet] }),
  });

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
  const deleteHandler = vi.fn(() => ({
    message: 'Device grant revoked successfully',
  }));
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

// #4453: revoking unmounts the row that held keyboard focus.
const watch = { ...phone, id: 13, label: 'Old watch' };

function mockGrantServer(
  initial: (typeof phone | typeof tablet)[],
  failRevoke = false,
  gate?: Promise<void>,
) {
  let grants = [...initial];
  const revoke = (id?: number) => async () => {
    await gate;
    if (failRevoke) return { ok: false, body: { error: 'nope' } };
    const before = grants.length;
    grants = id === undefined ? [] : grants.filter((g) => g.id !== id);
    return { message: 'ok', revoked: before - grants.length };
  };
  mockFetchByUrl({
    'POST /auth/device/grants/revoke-all': revoke(),
    ...Object.fromEntries(initial.map((g) => [`DELETE /auth/device/grants/${g.id}`, revoke(g.id)])),
    'GET /auth/device/grants': () => ({ device_grants: grants }),
  });
}

const button = (name: string) => screen.getByRole('button', { name });

function press(name: string) {
  button(name).focus();
  expect(button(name)).toHaveFocus();
  fireEvent.click(button(name));
}

const heading = () => screen.getByRole('heading', { level: 2 });

test('revoking moves focus to the next row, the previous row, then the heading', async () => {
  mockGrantServer([phone, tablet, watch]);
  renderCard();
  await screen.findByText('Pixel 8a');

  press('Revoke Pixel 8a');
  await waitFor(() => expect(screen.queryByText('Pixel 8a')).not.toBeInTheDocument());
  await waitFor(() => expect(button('Revoke Work tablet')).toHaveFocus());

  press('Revoke Old watch');
  await waitFor(() => expect(screen.queryByText('Old watch')).not.toBeInTheDocument());
  await waitFor(() => expect(button('Revoke Work tablet')).toHaveFocus());

  press('Revoke Work tablet');
  await screen.findByText('No enrolled devices');
  await waitFor(() => expect(heading()).toHaveFocus());
});

test('revoking all devices moves focus to the heading', async () => {
  mockGrantServer([phone, tablet]);
  renderCard();
  await screen.findByText('Pixel 8a');

  press('Revoke all devices');

  await screen.findByText('No enrolled devices');
  await waitFor(() => expect(heading()).toHaveFocus());
});

test.each(['Revoke Pixel 8a', 'Revoke all devices'])(
  'a failed "%s" keeps focus on its button',
  async (name) => {
    let respond = () => {};
    const gate = new Promise<void>((resolve) => {
      respond = resolve;
    });
    mockGrantServer([phone, tablet], true, gate);
    renderCard();
    await screen.findByText('Pixel 8a');

    press(name);
    // A disabled button cannot hold focus; wait for that before failing (#4511).
    await waitFor(() => expect(document.body).toHaveFocus());
    respond();

    await screen.findByRole('alert');
    await waitFor(() => expect(button(name)).toBeEnabled());
    expect(button(name)).toHaveFocus();
  },
);

test('a revoke whose refetch fails moves focus to the heading', async () => {
  let revoked = false;
  mockFetchByUrl({
    'DELETE /auth/device/grants/11': () => {
      revoked = true;
      return { message: 'ok', revoked: 1 };
    },
    'GET /auth/device/grants': () =>
      revoked ? { ok: false, body: { error: 'nope' } } : { device_grants: [phone, tablet] },
  });
  renderCard();
  await screen.findByText('Pixel 8a');

  press('Revoke Pixel 8a');

  await waitFor(() => expect(screen.queryByText('Pixel 8a')).not.toBeInTheDocument());
  await waitFor(() => expect(heading()).toHaveFocus());
});

// The API type leaves `id` optional; such a row cannot be a focus target.
test('focus skips a grant that has no id', async () => {
  const unidentified = { ...phone, id: undefined, label: 'Unidentified' };
  let grants = [phone, unidentified, tablet];
  mockFetchByUrl({
    'DELETE /auth/device/grants/11': () => {
      grants = grants.filter((g) => g !== phone);
      return { message: 'ok', revoked: 1 };
    },
    'GET /auth/device/grants': () => ({ device_grants: grants }),
  });
  renderCard();
  await screen.findByText('Pixel 8a');

  press('Revoke Pixel 8a');

  await waitFor(() => expect(screen.queryByText('Pixel 8a')).not.toBeInTheDocument());
  await waitFor(() => expect(button('Revoke Work tablet')).toHaveFocus());
});

test('a failed revoke leaves focus where the user has since moved it', async () => {
  let respond = () => {};
  const gate = new Promise<void>((resolve) => {
    respond = resolve;
  });
  mockGrantServer([phone, tablet], true, gate);
  renderCard();
  await screen.findByText('Pixel 8a');

  press('Revoke Pixel 8a');
  await waitFor(() => expect(document.body).toHaveFocus());
  button('Revoke Work tablet').focus();
  respond();

  await screen.findByRole('alert');
  await waitFor(() => expect(button('Revoke Pixel 8a')).toBeEnabled());
  expect(button('Revoke Work tablet')).toHaveFocus();
});
