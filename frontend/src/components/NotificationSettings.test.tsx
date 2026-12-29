import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { SnackbarProvider } from '../context/SnackbarContext';
import NotificationSettings from './NotificationSettings';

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

function mockFetchByUrl(handlers: Record<string, (init?: RequestInit) => unknown>) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      for (const [pattern, respond] of Object.entries(handlers)) {
        if (url.includes(pattern)) {
          return { ok: true, json: async () => respond(init) };
        }
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
}

const emptyHealth = {
  auto_disable_enabled: true,
  failing_threshold: 3,
  disable_threshold: 3,
  email_bounce_handling: 'unavailable' as const,
  channels: [],
};

const emptyConfig = {
  ntfy_url: '',
  ntfy_topic: '',
  ntfy_has_token: false,
  gotify_url: '',
  gotify_has_token: false,
  notify_ntfy: false,
  notify_gotify: false,
  notify_push: false,
  vapid_public_key: 'public-key-abc',
};

test('renders the settings card with all three channels', async () => {
  mockFetchByUrl({
    '/notifications/config': () => emptyConfig,
    '/notifications/push-subscriptions': () => ({ subscriptions: [] }),
    '/notifications/devices': () => ({ devices: [] }),
  });

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByText('Send reminders via ntfy')).toBeInTheDocument());
  expect(screen.getByText('Send reminders via Gotify')).toBeInTheDocument();
  expect(screen.getByText('Send reminders via browser push')).toBeInTheDocument();
  // No devices registered yet.
  expect(screen.getByText('No devices registered yet.')).toBeInTheDocument();
});

test('device-list failures show errors instead of claiming there are no devices', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      if (String(url).includes('/notifications/config')) {
        return { ok: true, json: async () => ({ ...emptyConfig, notify_push: true }) };
      }
      if (String(url).includes('/notifications/health')) {
        return { ok: true, json: async () => emptyHealth };
      }
      throw new Error(`simulated outage: ${url}`);
    }),
  );

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  expect(await screen.findByText('Could not load registered devices.')).toBeInTheDocument();
  expect(screen.getByText('Could not load mobile devices.')).toBeInTheDocument();
  expect(screen.queryByText('No devices registered yet.')).not.toBeInTheDocument();
  expect(screen.queryByText('No mobile devices registered yet.')).not.toBeInTheDocument();
  // Unknown is not zero: a failed list must not disable the push test.
  const testButtons = screen.getAllByRole('button', { name: 'Send test notification' });
  expect(testButtons[testButtons.length - 1]).not.toBeDisabled();
});

test('device-list failures use the shared LoadError, keep the server message and retry in place', async () => {
  let fail = true;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      if (String(url).includes('/notifications/config')) {
        return { ok: true, json: async () => emptyConfig };
      }
      if (String(url).includes('/notifications/health')) {
        return { ok: true, json: async () => emptyHealth };
      }
      if (fail) {
        return {
          ok: false,
          status: 500,
          statusText: 'Internal Server Error',
          json: async () => ({
            error: { code: 'INTERNAL_ERROR', message: 'Simulated outage' },
            request_id: 'req-e2e-3893',
          }),
        };
      }
      if (String(url).includes('/notifications/push-subscriptions')) {
        return { ok: true, json: async () => ({ subscriptions: [] }) };
      }
      if (String(url).includes('/notifications/devices')) {
        return { ok: true, json: async () => ({ devices: [] }) };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  expect(await screen.findAllByText("Couldn't load this data")).toHaveLength(2);
  expect(screen.getAllByText(/Simulated outage.*req-e2e-3893/)).toHaveLength(2);
  expect(screen.getAllByRole('button', { name: 'Retry' })).toHaveLength(2);
  expect(screen.queryByText('No devices registered yet.')).not.toBeInTheDocument();
  expect(screen.queryByText('No mobile devices registered yet.')).not.toBeInTheDocument();

  fail = false;
  fireEvent.click(screen.getAllByRole('button', { name: 'Retry' })[0]);
  expect(await screen.findByText('No devices registered yet.')).toBeInTheDocument();
  expect(screen.queryByText('No mobile devices registered yet.')).not.toBeInTheDocument();
  expect(screen.getAllByRole('button', { name: 'Retry' })).toHaveLength(1);

  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
  expect(await screen.findByText('No mobile devices registered yet.')).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Retry' })).not.toBeInTheDocument();
  expect(screen.queryByText("Couldn't load this data")).not.toBeInTheDocument();
});

test('one failed device list leaves the other list intact', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      if (String(url).includes('/notifications/config')) {
        return { ok: true, json: async () => emptyConfig };
      }
      if (String(url).includes('/notifications/health')) {
        return { ok: true, json: async () => emptyHealth };
      }
      if (String(url).includes('/notifications/push-subscriptions')) {
        return {
          ok: true,
          json: async () => ({
            subscriptions: [
              {
                id: 7,
                endpoint: 'https://push.example.com/x',
                p256dh: 'k',
                auth: 'a',
                device_label: 'Chrome',
                created_at: '2026-01-01T00:00:00Z',
              },
            ],
          }),
        };
      }
      if (String(url).includes('/notifications/devices')) {
        throw new Error('simulated devices outage');
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  expect(await screen.findByText('Chrome')).toBeInTheDocument();
  expect(await screen.findByText('Could not load mobile devices.')).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
  expect(screen.queryByText('No devices registered yet.')).not.toBeInTheDocument();
  expect(screen.queryByText('No mobile devices registered yet.')).not.toBeInTheDocument();
});

test('device lists do not claim to be empty while loading', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string) => {
      if (String(url).includes('/notifications/config')) {
        return Promise.resolve({ ok: true, json: async () => emptyConfig });
      }
      if (String(url).includes('/notifications/health')) {
        return Promise.resolve({ ok: true, json: async () => emptyHealth });
      }
      return new Promise(() => {});
    }),
  );

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  expect(await screen.findByLabelText('ntfy server URL')).toBeInTheDocument();
  expect(screen.queryByText('No devices registered yet.')).not.toBeInTheDocument();
  expect(screen.queryByText('No mobile devices registered yet.')).not.toBeInTheDocument();
});

test('saving posts the channel config and per-user toggles', async () => {
  let putBody: unknown = null;
  mockFetchByUrl({
    '/notifications/config': (init?: RequestInit) => {
      if (init && init.method === 'PUT') {
        putBody = JSON.parse(String(init.body));
        return {
          ntfy_url: 'https://ntfy.example.com',
          ntfy_topic: 'alerts',
          gotify_url: '',
          gotify_has_token: false,
          notify_ntfy: true,
          notify_gotify: false,
          notify_push: false,
          vapid_public_key: 'public-key-abc',
        };
      }
      return emptyConfig;
    },
    '/notifications/push-subscriptions': () => ({ subscriptions: [] }),
    '/notifications/devices': () => ({ devices: [] }),
  });

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByLabelText('ntfy server URL')).toBeInTheDocument());
  // #2536: example URLs and the example topic are literals, not copy.
  expect(screen.getByLabelText('ntfy server URL')).toHaveAttribute('translate', 'no');
  expect(screen.getByLabelText('Topic')).toHaveAttribute('translate', 'no');
  fireEvent.change(screen.getByLabelText('ntfy server URL'), {
    target: { value: 'https://ntfy.example.com' },
  });
  fireEvent.change(screen.getByLabelText('Topic'), { target: { value: 'alerts' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save notification settings' }));

  await waitFor(() => expect(putBody).not.toBeNull());
  expect(putBody).toMatchObject({
    ntfy_url: 'https://ntfy.example.com',
    ntfy_topic: 'alerts',
  });
  // The empty gotify token is omitted from the wire (write-only, keep-stored).
  expect('gotify_token' in (putBody as Record<string, unknown>)).toBe(false);
});

test('warns about a private ntfy URL before it is saved', async () => {
  mockFetchByUrl({
    '/notifications/config': () => emptyConfig,
    '/notifications/push-subscriptions': () => ({ subscriptions: [] }),
    '/notifications/devices': () => ({ devices: [] }),
  });

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByLabelText('ntfy server URL')).toBeInTheDocument());
  expect(screen.queryByText(/WEBHOOK_BLOCK_PRIVATE_URLS/)).not.toBeInTheDocument();

  fireEvent.change(screen.getByLabelText('ntfy server URL'), {
    target: { value: 'http://localhost:8000' },
  });

  await waitFor(() => {
    expect(screen.getByText(/WEBHOOK_BLOCK_PRIVATE_URLS/)).toBeInTheDocument();
  });
});

test('warns about the IPv6 loopback address', async () => {
  mockFetchByUrl({
    '/notifications/config': () => emptyConfig,
    '/notifications/push-subscriptions': () => ({ subscriptions: [] }),
    '/notifications/devices': () => ({ devices: [] }),
  });

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  fireEvent.change(await screen.findByLabelText('ntfy server URL'), {
    target: { value: 'http://[::1]:8000' },
  });

  expect(await screen.findByText(/WEBHOOK_BLOCK_PRIVATE_URLS/)).toBeInTheDocument();
});

test('test notification shows the backend-diagnosed success', async () => {
  let testChannel: unknown = null;
  mockFetchByUrl({
    // Must be registered before /notifications/config so the POST matches this
    // handler, not the config GET/PUT.
    '/notifications/config/test': (init?: RequestInit) => {
      testChannel = init?.body ? JSON.parse(String(init.body)).channel : null;
      return { ok: true };
    },
    '/notifications/config': () => ({
      ntfy_url: 'https://ntfy.example.com',
      ntfy_topic: 'alerts',
      gotify_url: '',
      gotify_has_token: false,
      notify_ntfy: true,
      notify_gotify: false,
      notify_push: false,
      vapid_public_key: 'public-key-abc',
    }),
    '/notifications/push-subscriptions': () => ({ subscriptions: [] }),
    '/notifications/devices': () => ({ devices: [] }),
  });

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() =>
    expect(
      screen.getAllByRole('button', { name: 'Send test notification' })[0],
    ).toBeInTheDocument(),
  );
  fireEvent.click(screen.getAllByRole('button', { name: 'Send test notification' })[0]);

  await waitFor(() => expect(testChannel).not.toBeNull());
  expect(testChannel).toBe('ntfy');
  await waitFor(() =>
    expect(screen.getByText(/Test notification sent via ntfy/)).toBeInTheDocument(),
  );
});

test('test failure surfaces the translated backend reason, not the raw error', async () => {
  mockFetchByUrl({
    '/notifications/config/test': () => ({
      ok: false,
      reason: 'auth_rejected',
      reason_params: { status: 401 },
      error: 'unexpected status 401 from notification endpoint',
    }),
    '/notifications/config': () => ({
      ntfy_url: 'https://ntfy.example.com',
      ntfy_topic: 'alerts',
      gotify_url: '',
      gotify_has_token: false,
      notify_ntfy: true,
      notify_gotify: false,
      notify_push: false,
      vapid_public_key: 'public-key-abc',
    }),
    '/notifications/push-subscriptions': () => ({ subscriptions: [] }),
    '/notifications/devices': () => ({ devices: [] }),
  });

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() =>
    expect(
      screen.getAllByRole('button', { name: 'Send test notification' })[0],
    ).toBeInTheDocument(),
  );
  fireEvent.click(screen.getAllByRole('button', { name: 'Send test notification' })[0]);

  await waitFor(() => {
    expect(
      screen.getByText(/the service rejected the credentials \(HTTP 401\)/),
    ).toBeInTheDocument();
  });
  expect(screen.queryByText(/unexpected status 401 from notification endpoint/)).toBeNull();
});

test('test failure without a reason shows the translated unknown fallback', async () => {
  mockFetchByUrl({
    '/notifications/config/test': () => ({ ok: false }),
    '/notifications/config': () => ({
      ntfy_url: 'https://ntfy.example.com',
      ntfy_topic: 'alerts',
      gotify_url: '',
      gotify_has_token: false,
      notify_ntfy: true,
      notify_gotify: false,
      notify_push: false,
      vapid_public_key: 'public-key-abc',
    }),
    '/notifications/push-subscriptions': () => ({ subscriptions: [] }),
    '/notifications/devices': () => ({ devices: [] }),
  });

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() =>
    expect(
      screen.getAllByRole('button', { name: 'Send test notification' })[0],
    ).toBeInTheDocument(),
  );
  fireEvent.click(screen.getAllByRole('button', { name: 'Send test notification' })[0]);
  expect(await screen.findByText('Test failed: an unexpected error')).toBeInTheDocument();
});

test('test request transport failure surfaces a translated client error', async () => {
  mockFetchByUrl({
    '/notifications/config/test': () => {
      throw new Error('Failed to fetch');
    },
    '/notifications/config': () => ({
      ntfy_url: 'https://ntfy.example.com',
      ntfy_topic: 'alerts',
      gotify_url: '',
      gotify_has_token: false,
      notify_ntfy: true,
      notify_gotify: false,
      notify_push: false,
      vapid_public_key: 'public-key-abc',
    }),
    '/notifications/push-subscriptions': () => ({ subscriptions: [] }),
    '/notifications/devices': () => ({ devices: [] }),
  });

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() =>
    expect(
      screen.getAllByRole('button', { name: 'Send test notification' })[0],
    ).toBeInTheDocument(),
  );
  fireEvent.click(screen.getAllByRole('button', { name: 'Send test notification' })[0]);
  const alert = await screen.findByText(/Test failed: (Couldn't reach the server|You're offline)/);
  expect(alert).toBeInTheDocument();
  expect(screen.queryByText(/Failed to fetch/)).toBeNull();
});

test('registered devices are listed and can be removed', async () => {
  let deleteId: number | null = null;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      if (String(url).includes('/notifications/config')) {
        return { ok: true, json: async () => emptyConfig };
      }
      if (String(url).includes('/notifications/push-subscriptions')) {
        // The DELETE response body is never read, so the branch must run
        // eagerly here rather than inside the lazy json() body.
        if (init && init.method === 'DELETE') {
          deleteId = Number(String(url).split('/').pop());
          return { ok: true, json: async () => ({}) };
        }
        return {
          ok: true,
          json: async () => ({
            subscriptions: [
              {
                id: 7,
                endpoint: 'https://push.example.com/x',
                p256dh: 'k',
                auth: 'a',
                device_label: 'Chrome',
                created_at: '2026-01-01T00:00:00Z',
              },
            ],
          }),
        };
      }
      if (String(url).includes('/notifications/devices')) {
        return { ok: true, json: async () => ({ devices: [] }) };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );

  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByText('Chrome')).toBeInTheDocument());
  // #2673: the remove button names the device it removes.
  expect(screen.getByRole('button', { name: 'Remove device Chrome' })).toBeInTheDocument();
  fireEvent.click(screen.getByTitle('Remove this device'));

  await waitFor(() => expect(deleteId).toBe(7));
  confirmSpy.mockRestore();
});

test('the push enable button is disabled when the browser lacks push support', async () => {
  mockFetchByUrl({
    '/notifications/config': () => emptyConfig,
    '/notifications/push-subscriptions': () => ({ subscriptions: [] }),
    '/notifications/devices': () => ({ devices: [] }),
  });

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByText('Enable browser notifications')).toBeInTheDocument());
  // jsdom has no serviceWorker/PushManager, so the button must be disabled.
  expect(screen.getByRole('button', { name: 'Enable browser notifications' })).toBeDisabled();
});

test('registered mobile devices (M2) are listed, can be removed, and unblock the push test button', async () => {
  let deleteId: number | null = null;
  mockFetchByUrl({
    '/notifications/config': () => ({ ...emptyConfig, notify_push: true }),
    '/notifications/push-subscriptions': () => ({ subscriptions: [] }),
    '/notifications/devices': (init?: RequestInit) => {
      if (init && init.method === 'DELETE') {
        return {};
      }
      return {
        devices: [
          {
            id: 3,
            token: 'fcm-token-abc',
            client: 'fcm',
            device_label: "Drew's Pixel",
            created_at: '2026-01-01T00:00:00Z',
            updated_at: '2026-01-01T00:00:00Z',
          },
        ],
      };
    },
  });
  // The DELETE response body is never read; override fetch for that one case
  // so the id makes it out of the mock (mockFetchByUrl's json() is lazy).
  const realFetch = globalThis.fetch;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      if (String(url).includes('/notifications/devices/') && init?.method === 'DELETE') {
        deleteId = Number(String(url).split('/').pop());
        return { ok: true, json: async () => ({}) };
      }
      return realFetch(url, init);
    }),
  );

  const confirmSpy = vi.spyOn(window, 'confirm').mockReturnValue(true);

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByText("Drew's Pixel")).toBeInTheDocument());
  expect(screen.getByRole('button', { name: "Remove device Drew's Pixel" })).toBeInTheDocument();
  // No browser subscriptions but one mobile device: the push test button must
  // be enabled (M2 design decision 5 — the test button probes both). The
  // three "Send test notification" buttons are ntfy/Gotify/push in that
  // document order; the push one is last.
  const testButtons = screen.getAllByRole('button', { name: 'Send test notification' });
  expect(testButtons[testButtons.length - 1]).not.toBeDisabled();

  fireEvent.click(screen.getByTitle('Remove this device'));
  await waitFor(() => expect(deleteId).toBe(3));

  confirmSpy.mockRestore();
});

test('ntfy access token is sent when entered and omitted when empty', async () => {
  let putBody: Record<string, unknown> | null = null;
  mockFetchByUrl({
    '/notifications/config': (init?: RequestInit) => {
      if (init && init.method === 'PUT') {
        putBody = JSON.parse(String(init.body));
        return { ...emptyConfig, ntfy_has_token: true };
      }
      return emptyConfig;
    },
    '/notifications/push-subscriptions': () => ({ subscriptions: [] }),
    '/notifications/devices': () => ({ devices: [] }),
  });

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByLabelText('ntfy access token')).toBeInTheDocument());
  fireEvent.change(screen.getByLabelText('ntfy access token'), { target: { value: 'tk_abc' } });
  fireEvent.click(screen.getByRole('button', { name: 'Save notification settings' }));

  await waitFor(() => expect(putBody).not.toBeNull());
  expect(putBody).toMatchObject({ ntfy_token: 'tk_abc' });
  // After saving, the field is cleared and a remove control appears.
  await waitFor(() =>
    expect(screen.getByRole('button', { name: 'Remove token' })).toBeInTheDocument(),
  );
  putBody = null;
  fireEvent.click(screen.getByRole('button', { name: 'Remove token' }));
  fireEvent.click(screen.getByRole('button', { name: 'Save notification settings' }));
  await waitFor(() => expect(putBody).not.toBeNull());
  expect(putBody).toMatchObject({ clear_ntfy_token: true });
});

test('a failed config load cannot be saved over the stored configuration', async () => {
  const storedConfig = {
    ...emptyConfig,
    ntfy_url: 'https://ntfy.example.com',
    ntfy_topic: 'alerts',
    notify_ntfy: true,
  };
  let failConfig = true;
  let putCount = 0;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      if (String(url).includes('/notifications/config')) {
        if (init?.method === 'PUT') {
          putCount += 1;
          return { ok: true, json: async () => storedConfig };
        }
        if (failConfig) {
          return {
            ok: false,
            status: 500,
            statusText: 'Internal Server Error',
            json: async () => ({
              error: { code: 'INTERNAL_ERROR', message: 'Simulated outage' },
              request_id: 'req-config-4126',
            }),
          };
        }
        return { ok: true, json: async () => storedConfig };
      }
      if (String(url).includes('/notifications/push-subscriptions')) {
        return {
          ok: true,
          json: async () => ({
            subscriptions: [
              {
                id: 7,
                endpoint: 'https://push.example.com/x',
                p256dh: 'k',
                auth: 'a',
                device_label: 'Chrome',
                created_at: '2026-01-01T00:00:00Z',
              },
            ],
          }),
        };
      }
      if (String(url).includes('/notifications/devices')) {
        return {
          ok: true,
          json: async () => ({
            devices: [
              {
                id: 3,
                token: 'fcm-token-abc',
                client: 'fcm',
                device_label: "Drew's Pixel",
                created_at: '2026-01-01T00:00:00Z',
                updated_at: '2026-01-01T00:00:00Z',
              },
            ],
          }),
        };
      }
      if (String(url).includes('/notifications/health')) {
        return { ok: true, json: async () => emptyHealth };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  expect(await screen.findByText("Couldn't load this data")).toBeInTheDocument();
  expect(screen.getByText(/Simulated outage.*req-config-4126/)).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Save notification settings' })).toBeNull();
  expect(screen.queryAllByRole('button', { name: 'Send test notification' })).toHaveLength(0);
  expect(screen.queryByLabelText('ntfy server URL')).toBeNull();
  // Device lists load separately and stay visible when only the config failed.
  expect(await screen.findByText('Chrome')).toBeInTheDocument();
  expect(screen.getByText("Drew's Pixel")).toBeInTheDocument();
  expect(putCount).toBe(0);

  failConfig = false;
  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
  expect(await screen.findByLabelText('ntfy server URL')).toHaveValue('https://ntfy.example.com');
  expect(screen.getByLabelText('Topic')).toHaveValue('alerts');
  expect(screen.getByRole('button', { name: 'Save notification settings' })).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Save notification settings' }));
  await waitFor(() => expect(putCount).toBe(1));
});

test('retrying a failed config load shows the loading state before rendering the stored config', async () => {
  const storedConfig = {
    ...emptyConfig,
    ntfy_url: 'https://ntfy.example.com',
    ntfy_topic: 'alerts',
  };
  let getCount = 0;
  let resolveRetry: ((value: unknown) => void) | undefined;
  vi.stubGlobal(
    'fetch',
    vi.fn((url: string) => {
      if (String(url).includes('/notifications/config')) {
        getCount += 1;
        if (getCount === 1) {
          return Promise.resolve({
            ok: false,
            status: 500,
            statusText: 'Internal Server Error',
            json: async () => ({
              error: { code: 'INTERNAL_ERROR', message: 'Simulated outage' },
              request_id: 'req-config-retry',
            }),
          });
        }
        return new Promise((resolve) => {
          resolveRetry = resolve;
        });
      }
      if (String(url).includes('/notifications/push-subscriptions')) {
        return Promise.resolve({ ok: true, json: async () => ({ subscriptions: [] }) });
      }
      if (String(url).includes('/notifications/devices')) {
        return Promise.resolve({ ok: true, json: async () => ({ devices: [] }) });
      }
      if (String(url).includes('/notifications/health')) {
        return Promise.resolve({ ok: true, json: async () => emptyHealth });
      }
      return Promise.reject(new Error(`unexpected fetch: ${url}`));
    }),
  );

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  expect(await screen.findByText("Couldn't load this data")).toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
  await waitFor(() => expect(screen.getByRole('progressbar')).toBeInTheDocument());
  resolveRetry?.({ ok: true, json: async () => storedConfig });
  expect(await screen.findByLabelText('ntfy server URL')).toHaveValue('https://ntfy.example.com');
});

test('a successful test notification saves and clears a newly entered ntfy token', async () => {
  const storedConfig = {
    ...emptyConfig,
    ntfy_url: 'https://ntfy.example.com',
    ntfy_topic: 'alerts',
    notify_ntfy: true,
  };
  const savedConfig = { ...storedConfig, ntfy_has_token: true };
  let testChannel: unknown = null;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      if (String(url).includes('/notifications/config/test')) {
        testChannel = init?.body ? JSON.parse(String(init.body)).channel : null;
        return { ok: true, json: async () => ({ ok: true }) };
      }
      if (String(url).includes('/notifications/config')) {
        if (init?.method === 'PUT') {
          return { ok: true, json: async () => savedConfig };
        }
        return { ok: true, json: async () => storedConfig };
      }
      if (String(url).includes('/notifications/push-subscriptions')) {
        return { ok: true, json: async () => ({ subscriptions: [] }) };
      }
      if (String(url).includes('/notifications/devices')) {
        return { ok: true, json: async () => ({ devices: [] }) };
      }
      if (String(url).includes('/notifications/health')) {
        return { ok: true, json: async () => emptyHealth };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByLabelText('ntfy access token')).toBeInTheDocument());
  fireEvent.change(screen.getByLabelText('ntfy access token'), {
    target: { value: 'tk_new_secret' },
  });
  fireEvent.click(screen.getAllByRole('button', { name: 'Send test notification' })[0]);

  await waitFor(() => expect(testChannel).toBe('ntfy'));
  await waitFor(() => expect(screen.getByLabelText('ntfy access token')).toHaveValue(''));
  expect(screen.getByRole('button', { name: 'Remove token' })).toBeInTheDocument();
});

test('testing after removing an ntfy token resets the pending removal to the saved config', async () => {
  const storedConfig = {
    ...emptyConfig,
    ntfy_url: 'https://ntfy.example.com',
    ntfy_topic: 'alerts',
    ntfy_has_token: true,
    notify_ntfy: true,
  };
  const savedConfig = { ...storedConfig, ntfy_has_token: false };
  let putBody: Record<string, unknown> | null = null;
  let testChannel: unknown = null;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      if (String(url).includes('/notifications/config/test')) {
        testChannel = init?.body ? JSON.parse(String(init.body)).channel : null;
        return { ok: true, json: async () => ({ ok: true }) };
      }
      if (String(url).includes('/notifications/config')) {
        if (init?.method === 'PUT') {
          putBody = JSON.parse(String(init.body));
          return { ok: true, json: async () => savedConfig };
        }
        return { ok: true, json: async () => storedConfig };
      }
      if (String(url).includes('/notifications/push-subscriptions')) {
        return { ok: true, json: async () => ({ subscriptions: [] }) };
      }
      if (String(url).includes('/notifications/devices')) {
        return { ok: true, json: async () => ({ devices: [] }) };
      }
      if (String(url).includes('/notifications/health')) {
        return { ok: true, json: async () => emptyHealth };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() =>
    expect(screen.getByRole('button', { name: 'Remove token' })).toBeInTheDocument(),
  );
  fireEvent.click(screen.getByRole('button', { name: 'Remove token' }));
  expect(screen.getByText('The stored token will be removed when you save.')).toBeInTheDocument();
  fireEvent.click(screen.getAllByRole('button', { name: 'Send test notification' })[0]);

  await waitFor(() => expect(testChannel).toBe('ntfy'));
  expect(putBody).toMatchObject({ clear_ntfy_token: true });
  expect(
    screen.getByText(
      'Optional. Needed only if your ntfy server requires authentication to publish.',
    ),
  ).toBeInTheDocument();
  expect(
    screen.queryByText('The stored token will be removed when you save.'),
  ).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Remove token' })).not.toBeInTheDocument();
});

test('a failed test request still shows the config saved by its implicit save', async () => {
  const storedConfig = {
    ...emptyConfig,
    ntfy_url: 'https://ntfy.example.com',
    ntfy_topic: 'alerts',
    notify_ntfy: true,
  };
  const savedConfig = { ...storedConfig, ntfy_has_token: true };
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      if (String(url).includes('/notifications/config/test')) {
        return {
          ok: false,
          status: 500,
          statusText: 'Internal Server Error',
          json: async () => ({
            error: { code: 'INTERNAL_ERROR', message: 'Test endpoint failed' },
            request_id: 'req-test-4125',
          }),
        };
      }
      if (String(url).includes('/notifications/config')) {
        if (init?.method === 'PUT') {
          return { ok: true, json: async () => savedConfig };
        }
        return { ok: true, json: async () => storedConfig };
      }
      if (String(url).includes('/notifications/push-subscriptions')) {
        return { ok: true, json: async () => ({ subscriptions: [] }) };
      }
      if (String(url).includes('/notifications/devices')) {
        return { ok: true, json: async () => ({ devices: [] }) };
      }
      if (String(url).includes('/notifications/health')) {
        return { ok: true, json: async () => emptyHealth };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByLabelText('ntfy access token')).toBeInTheDocument());
  fireEvent.change(screen.getByLabelText('ntfy access token'), {
    target: { value: 'tk_new_secret' },
  });
  fireEvent.click(screen.getAllByRole('button', { name: 'Send test notification' })[0]);

  expect(await screen.findByText(/Test failed:/)).toBeInTheDocument();
  expect(screen.getByLabelText('ntfy access token')).toHaveValue('');
  expect(screen.getByRole('button', { name: 'Remove token' })).toBeInTheDocument();
});

test('Gotify test is enabled with a stored token', async () => {
  const storedConfig = {
    ...emptyConfig,
    gotify_url: 'http://gotify:8080',
    gotify_has_token: true,
    notify_gotify: true,
  };
  let putBody: Record<string, unknown> | null = null;
  let testChannel: unknown = null;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      if (String(url).includes('/notifications/config/test')) {
        testChannel = init?.body ? JSON.parse(String(init.body)).channel : null;
        return { ok: true, json: async () => ({ ok: true }) };
      }
      if (String(url).includes('/notifications/config')) {
        if (init?.method === 'PUT') {
          putBody = JSON.parse(String(init.body));
          return { ok: true, json: async () => storedConfig };
        }
        return { ok: true, json: async () => storedConfig };
      }
      if (String(url).includes('/notifications/push-subscriptions')) {
        return { ok: true, json: async () => ({ subscriptions: [] }) };
      }
      if (String(url).includes('/notifications/devices')) {
        return { ok: true, json: async () => ({ devices: [] }) };
      }
      if (String(url).includes('/notifications/health')) {
        return { ok: true, json: async () => emptyHealth };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() =>
    expect(screen.getAllByRole('button', { name: 'Send test notification' })).toHaveLength(3),
  );
  // ntfy/Gotify/push in document order.
  const gotifyTest = screen.getAllByRole('button', { name: 'Send test notification' })[1];
  expect(gotifyTest).not.toBeDisabled();
  fireEvent.click(gotifyTest);

  await waitFor(() => expect(testChannel).toBe('gotify'));
  expect(putBody).not.toBeNull();
  expect(putBody).toMatchObject({ gotify_url: 'http://gotify:8080' });
  expect(putBody).not.toHaveProperty('gotify_token');
});

test('Gotify test with a typed replacement token saves it before testing', async () => {
  const storedConfig = {
    ...emptyConfig,
    gotify_url: 'http://gotify:8080',
    gotify_has_token: true,
    notify_gotify: true,
  };
  let putBody: Record<string, unknown> | null = null;
  let testChannel: unknown = null;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      if (String(url).includes('/notifications/config/test')) {
        testChannel = init?.body ? JSON.parse(String(init.body)).channel : null;
        return { ok: true, json: async () => ({ ok: true }) };
      }
      if (String(url).includes('/notifications/config')) {
        if (init?.method === 'PUT') {
          putBody = JSON.parse(String(init.body));
          return { ok: true, json: async () => storedConfig };
        }
        return { ok: true, json: async () => storedConfig };
      }
      if (String(url).includes('/notifications/push-subscriptions')) {
        return { ok: true, json: async () => ({ subscriptions: [] }) };
      }
      if (String(url).includes('/notifications/devices')) {
        return { ok: true, json: async () => ({ devices: [] }) };
      }
      if (String(url).includes('/notifications/health')) {
        return { ok: true, json: async () => emptyHealth };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByLabelText('App token')).toBeInTheDocument());
  fireEvent.change(screen.getByLabelText('App token'), { target: { value: 'new-gotify-token' } });
  const gotifyTest = screen.getAllByRole('button', { name: 'Send test notification' })[1];
  expect(gotifyTest).not.toBeDisabled();
  fireEvent.click(gotifyTest);

  await waitFor(() => expect(testChannel).toBe('gotify'));
  expect(putBody).toMatchObject({ gotify_token: 'new-gotify-token' });
});

test('Gotify test stays disabled with no stored or typed token', async () => {
  const storedConfig = {
    ...emptyConfig,
    gotify_url: 'http://gotify:8080',
    gotify_has_token: false,
    notify_gotify: true,
  };
  mockFetchByUrl({
    '/notifications/health': () => emptyHealth,
    '/notifications/config': () => storedConfig,
    '/notifications/push-subscriptions': () => ({ subscriptions: [] }),
    '/notifications/devices': () => ({ devices: [] }),
  });

  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );

  await waitFor(() =>
    expect(screen.getAllByRole('button', { name: 'Send test notification' })).toHaveLength(3),
  );
  expect(screen.getAllByRole('button', { name: 'Send test notification' })[1]).toBeDisabled();
});

// #2673: a device with no label still gets a distinguishing name.
test('unlabelled devices fall back to a generic name in the remove button', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string) => {
      if (String(url).includes('/notifications/config')) {
        return { ok: true, json: async () => emptyConfig };
      }
      if (String(url).includes('/notifications/push-subscriptions')) {
        return {
          ok: true,
          json: async () => ({
            subscriptions: [
              {
                id: 1,
                endpoint: 'https://push.example.com/x',
                p256dh: 'k',
                auth: 'a',
                device_label: '',
                created_at: '2026-01-01T00:00:00Z',
              },
            ],
          }),
        };
      }
      if (String(url).includes('/notifications/devices')) {
        return {
          ok: true,
          json: async () => ({
            devices: [
              {
                id: 2,
                token: 't',
                client: 'fcm',
                device_label: '',
                created_at: '2026-01-01T00:00:00Z',
                updated_at: '2026-01-01T00:00:00Z',
              },
            ],
          }),
        };
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );
  expect(await screen.findByRole('button', { name: 'Remove device Browser' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Remove device FCM' })).toBeInTheDocument();
});
