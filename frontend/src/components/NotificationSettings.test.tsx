import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import { SnackbarProvider } from '../context/SnackbarContext';
import i18n from '../i18n/config';
import { browserSupportsPush, subscribeBrowserPush } from '../pushSubscription';
import { deferred } from '../testSupport/dialogDismiss';
import { pressAndLoseFocus } from '../testSupport/focus';
import { formatDateTime } from '../timeFormat';
import NotificationSettings from './NotificationSettings';

// jsdom has no push support; the default stays "unsupported" as before.
vi.mock('../pushSubscription', () => ({
  browserSupportsPush: vi.fn(() => false),
  subscribeBrowserPush: vi.fn(),
}));
const supportsPush = vi.mocked(browserSupportsPush);
const subscribePush = vi.mocked(subscribeBrowserPush);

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
        return {
          ok: true,
          json: async () => ({ ...emptyConfig, notify_push: true }),
        };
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
  const testButtons = screen.getAllByRole('button', {
    name: 'Send test notification',
  });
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
  fireEvent.change(screen.getByLabelText('Topic'), {
    target: { value: 'alerts' },
  });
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
  const testButtons = screen.getAllByRole('button', {
    name: 'Send test notification',
  });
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
  fireEvent.change(screen.getByLabelText('ntfy access token'), {
    target: { value: 'tk_abc' },
  });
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
        return Promise.resolve({
          ok: true,
          json: async () => ({ subscriptions: [] }),
        });
      }
      if (String(url).includes('/notifications/devices')) {
        return Promise.resolve({
          ok: true,
          json: async () => ({ devices: [] }),
        });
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
  const gotifyTest = screen.getAllByRole('button', {
    name: 'Send test notification',
  })[1];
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
  fireEvent.change(screen.getByLabelText('App token'), {
    target: { value: 'new-gotify-token' },
  });
  const gotifyTest = screen.getAllByRole('button', {
    name: 'Send test notification',
  })[1];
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
  expect(screen.getByRole('button', { name: 'Remove device Android device' })).toBeInTheDocument();
});

const CREATED = '2026-01-01T00:00:00Z';
const browserSub = (id: number, device_label = '', created_at = CREATED) => ({
  id,
  endpoint: `https://push.example.com/${id}`,
  p256dh: 'k',
  auth: 'a',
  device_label,
  created_at,
});
const mobileDevice = (id: number, client: string, device_label = '', created_at = CREATED) => ({
  id,
  token: `t${id}`,
  client,
  device_label,
  created_at,
  updated_at: created_at,
});

type Sub = ReturnType<typeof browserSub>;
type Device = ReturnType<typeof mobileDevice>;

// A small server holding both device lists, so a DELETE changes the next GET.
function mockDeviceServer(initial: { subs?: Sub[]; devices?: Device[]; failDelete?: boolean }) {
  let subs = initial.subs ?? [];
  let devices = initial.devices ?? [];
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: string, init?: RequestInit) => {
      const url = String(input);
      const respond = (body: unknown, ok = true) => ({
        ok,
        status: ok ? 200 : 500,
        json: async () => body,
      });
      if (init?.method === 'DELETE') {
        if (initial.failDelete) return respond({ error: 'nope' }, false);
        const id = Number(url.split('/').pop());
        if (url.includes('/push-subscriptions/')) subs = subs.filter((s) => s.id !== id);
        else devices = devices.filter((d) => d.id !== id);
        return respond({});
      }
      if (url.includes('/notifications/config')) return respond(emptyConfig);
      if (url.includes('/notifications/push-subscriptions')) {
        return respond({ subscriptions: subs });
      }
      if (url.includes('/notifications/devices')) return respond({ devices });
      if (url.includes('/notifications/health')) return respond(emptyHealth);
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
}

function renderSettings() {
  render(
    <SnackbarProvider>
      <NotificationSettings />
    </SnackbarProvider>,
  );
}

// #4452: devices without a label showed "Browser" / "FCM" / "APNS" everywhere.
describe('unlabelled device names (#4452)', () => {
  beforeEach(async () => {
    await i18n.changeLanguage('en');
  });
  afterEach(async () => {
    vi.restoreAllMocks();
    await i18n.changeLanguage('en');
  });

  // The three places one device's name appears: row text, remove button, and
  // the confirmation prompt.
  async function namesOf() {
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
    renderSettings();
    const buttons = await screen.findAllByTitle(i18n.t('notifications.settings.push.removeDevice'));
    expect(buttons).toHaveLength(1);
    fireEvent.click(buttons[0]);
    expect(confirm).toHaveBeenCalledTimes(1);
    const rowText = buttons[0].closest('li')?.querySelector('.MuiListItemText-primary');
    return {
      row: rowText?.textContent ?? '',
      button: buttons[0].getAttribute('aria-label') ?? '',
      prompt: String(confirm.mock.calls[0][0]),
    };
  }

  const expectNamed = (names: Awaited<ReturnType<typeof namesOf>>, name: string) => {
    expect(names).toEqual({
      row: name,
      button: i18n.t('notifications.settings.push.removeDeviceNamed', { name }),
      prompt: i18n.t('notifications.settings.deleteDeviceConfirm', {
        label: name,
      }),
    });
  };

  test.each([
    ['fcm', 'Android device'],
    ['apns', 'Apple device'],
    ['carrier-pigeon', 'Device'],
  ])('an unlabelled %s registration is named "%s"', async (client, name) => {
    mockDeviceServer({ devices: [mobileDevice(2, client)] });
    expectNamed(await namesOf(), name);
  });

  test('an unlabelled browser subscription is named "Browser"', async () => {
    mockDeviceServer({ subs: [browserSub(1)] });
    expectNamed(await namesOf(), 'Browser');
  });

  // Only locales whose word differs from English: de/it/nl also say "Browser".
  test.each([
    ['es', /^navegador/i],
    ['fr', /^navigateur/i],
  ])('an unlabelled browser subscription is translated in %s', async (lng, expected) => {
    await i18n.changeLanguage(lng);
    mockDeviceServer({ subs: [browserSub(1)] });
    const names = await namesOf();
    expect(names.row).toMatch(expected);
    expectNamed(names, names.row);
  });

  test.each(
    ['de', 'es', 'fr', 'it', 'nl'].flatMap((lng) => [
      [lng, 'fcm', /android/i, 'Android device'] as const,
      [lng, 'apns', /apple/i, 'Apple device'] as const,
    ]),
  )('in %s an unlabelled %s registration is translated', async (lng, client, brand, english) => {
    await i18n.changeLanguage(lng);
    mockDeviceServer({ devices: [mobileDevice(2, client)] });
    const names = await namesOf();
    expect(names.row).toMatch(brand);
    expect(names.row).not.toBe(english);
    expectNamed(names, names.row);
  });

  test.each(['fcm', 'apns', 'carrier-pigeon'])('a label always wins for %s', async (client) => {
    await i18n.changeLanguage('fr');
    mockDeviceServer({ devices: [mobileDevice(2, client, 'Work phone')] });
    expectNamed(await namesOf(), 'Work phone');
  });

  test('a label always wins for a browser subscription', async () => {
    await i18n.changeLanguage('fr');
    mockDeviceServer({ subs: [browserSub(1, 'Firefox at home')] });
    expectNamed(await namesOf(), 'Firefox at home');
  });

  test('two unlabelled devices of one kind are told apart by registration date', async () => {
    const later = '2026-03-04T05:06:00Z';
    mockDeviceServer({
      devices: [mobileDevice(2, 'fcm'), mobileDevice(3, 'fcm', '', later)],
    });
    renderSettings();
    expect(await screen.findByText(formatDateTime(new Date(CREATED)))).toBeInTheDocument();
    expect(screen.getByText(formatDateTime(new Date(later)))).toBeInTheDocument();
    expect(screen.getAllByText('Android device')).toHaveLength(2);
  });
});

// #4453: removing a device unmounts the row that held keyboard focus.
describe.each([
  {
    list: 'browser',
    title: 'Registered devices',
    empty: 'No devices registered yet.',
    lists: (labels: string[]) => ({
      subs: labels.map((l, i) => browserSub(i + 1, l)),
    }),
  },
  {
    list: 'mobile',
    title: 'Mobile devices',
    empty: 'No mobile devices registered yet.',
    lists: (labels: string[]) => ({
      devices: labels.map((l, i) => mobileDevice(i + 1, 'fcm', l)),
    }),
  },
])('focus after removing a $list device (#4453)', ({ title, empty, lists }) => {
  beforeEach(() => {
    vi.spyOn(window, 'confirm').mockReturnValue(true);
  });
  afterEach(() => {
    vi.restoreAllMocks();
  });

  const removeButton = (label: string) =>
    screen.getByRole('button', { name: `Remove device ${label}` });

  function press(label: string) {
    const button = removeButton(label);
    button.focus();
    expect(button).toHaveFocus();
    fireEvent.click(button);
  }

  test('moves to the next row, the previous row, then the list or card heading', async () => {
    mockDeviceServer(lists(['One', 'Two', 'Three']));
    renderSettings();
    await screen.findByText('One');

    press('One');
    await waitFor(() => expect(screen.queryByText('One')).not.toBeInTheDocument());
    await waitFor(() => expect(removeButton('Two')).toHaveFocus());

    press('Three');
    await waitFor(() => expect(screen.queryByText('Three')).not.toBeInTheDocument());
    await waitFor(() => expect(removeButton('Two')).toHaveFocus());

    press('Two');
    await screen.findByText(empty);
    // Either the list's own title or the card's h2 is a valid fallback.
    const headings = [
      screen.getByText(title),
      screen.getByRole('heading', { level: 2, name: 'Notifications' }),
    ];
    await waitFor(() => expect(headings).toContain(document.activeElement));
  });

  test('a failed removal keeps the row and its focus', async () => {
    mockDeviceServer({ ...lists(['One', 'Two']), failDelete: true });
    renderSettings();
    await screen.findByText('One');

    press('One');

    await screen.findByText('nope');
    expect(removeButton('One')).toHaveFocus();
  });
});

test('a failed browser removal does not move focus when the list reloads later (#4453)', async () => {
  vi.spyOn(window, 'confirm').mockReturnValue(true);
  supportsPush.mockReturnValue(true);
  subscribePush.mockResolvedValue({
    endpoint: 'https://push.example.com/9',
    p256dh: 'k',
    auth: 'a',
  });
  mockDeviceServer({
    subs: [browserSub(1, 'One'), browserSub(2, 'Two')],
    failDelete: true,
  });
  try {
    renderSettings();
    await screen.findByText('One');
    fireEvent.click(screen.getByRole('button', { name: 'Remove device One' }));
    await screen.findByText('nope');

    const enable = await screen.findByRole('button', {
      name: 'Enable browser notifications',
    });
    enable.focus();
    fireEvent.click(enable);

    await screen.findByText('Browser notifications enabled');
    await waitFor(() => expect(enable).toBeEnabled());
    expect(screen.getByRole('button', { name: 'Remove device Two' })).not.toHaveFocus();
    expect(enable).toHaveFocus();
  } finally {
    supportsPush.mockReset();
    subscribePush.mockReset();
    vi.restoreAllMocks();
  }
});

describe('keyboard focus after a failed request (#4567)', () => {
  const ready = {
    ...emptyConfig,
    ntfy_url: 'https://ntfy.example.com',
    ntfy_topic: 'crm',
    gotify_url: 'https://gotify.example.com',
    gotify_has_token: true,
    notify_ntfy: true,
    notify_gotify: true,
    notify_push: true,
  };

  async function renderReady(gate: Promise<never>) {
    vi.stubGlobal(
      'fetch',
      vi.fn(async (url: string, init?: RequestInit) => {
        const method = init?.method ?? 'GET';
        if (method !== 'GET') return gate;
        const body = url.includes('/notifications/config')
          ? ready
          : url.includes('/push-subscriptions')
            ? { subscriptions: [{ id: 1, endpoint: 'https://push.example.com/a' }] }
            : url.includes('/notifications/health')
              ? emptyHealth
              : { devices: [] };
        return { ok: true, json: async () => body };
      }),
    );
    render(
      <SnackbarProvider>
        <NotificationSettings />
      </SnackbarProvider>,
    );
    await screen.findByText('Send reminders via ntfy');
  }

  test.each([
    ['save', () => screen.getByRole('button', { name: /^Save/ })],
    ['ntfy test', () => screen.getAllByRole('button', { name: 'Send test notification' })[0]],
    ['gotify test', () => screen.getAllByRole('button', { name: 'Send test notification' })[1]],
    ['push test', () => screen.getAllByRole('button', { name: 'Send test notification' })[2]],
  ])('%s', async (_name, find) => {
    const request = deferred<never>();
    await renderReady(request.promise);
    await waitFor(() => expect(find()).toBeEnabled());
    const button = find();

    await pressAndLoseFocus(button);
    request.reject(new Error('nope'));

    await waitFor(() => expect(button).toHaveFocus());
  });

  test('enable push', async () => {
    supportsPush.mockReturnValue(true);
    const request = deferred<never>();
    subscribePush.mockReturnValue(request.promise);
    await renderReady(new Promise<never>(() => {}));
    const button = screen.getByRole('button', { name: /enable.*browser/i });

    await pressAndLoseFocus(button);
    request.reject(new Error('push denied'));

    await waitFor(() => expect(button).toHaveFocus());
    supportsPush.mockReturnValue(false);
  });
});
