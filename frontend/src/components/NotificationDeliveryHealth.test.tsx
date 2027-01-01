import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { deferred } from '../testSupport/dialogDismiss';
import { pressAndLoseFocus } from '../testSupport/focus';
import '../i18n/config';
import type { ChannelHealth, NotificationHealth } from '../api/notifications';
import { SnackbarProvider } from '../context/SnackbarContext';
import NotificationDeliveryHealth from './NotificationDeliveryHealth';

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

const base: ChannelHealth = {
  channel: 'ntfy',
  enabled: true,
  state: 'ok',
  consecutive_failures: 0,
  last_success_at: '2026-12-01T06:00:00Z',
  last_failure_at: null,
  reason: '',
  reason_params: {},
  disabled_at: null,
  only_enabled_channel: false,
  devices: [],
};

function health(channels: ChannelHealth[]): NotificationHealth {
  return {
    auto_disable_enabled: true,
    failing_threshold: 3,
    disable_threshold: 10,
    email_bounce_handling: 'unavailable',
    channels,
  };
}

interface Call {
  url: string;
  init?: RequestInit;
}

function mockFetch(responses: Array<() => unknown | Promise<unknown>>) {
  const calls: Call[] = [];
  let i = 0;
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      calls.push({ url, init });
      const body = await responses[Math.min(i, responses.length - 1)]();
      i += 1;
      return { ok: true, json: async () => body };
    }),
  );
  return calls;
}

function renderIt() {
  return render(
    <SnackbarProvider>
      <NotificationDeliveryHealth />
    </SnackbarProvider>,
  );
}

test('empty health says nothing is set up', async () => {
  mockFetch([() => health([])]);
  renderIt();
  expect(await screen.findByText('No channels are set up yet.')).toBeInTheDocument();
});

test('a working channel shows its state and last delivery, no failure details', async () => {
  mockFetch([() => health([base])]);
  renderIt();
  const row = await screen.findByRole('group', { name: 'ntfy' });
  expect(within(row).getByText('Working')).toBeInTheDocument();
  expect(within(row).getByText(/Last delivered/)).toBeInTheDocument();
  expect(within(row).queryByRole('button')).toBeNull();
});

test('a failing channel shows the count and a translated reason', async () => {
  mockFetch([
    () =>
      health([
        {
          ...base,
          state: 'failing',
          consecutive_failures: 4,
          last_failure_at: '2026-12-02T06:00:00Z',
          reason: 'auth_rejected',
          reason_params: { status: 401 },
        },
      ]),
  ]);
  renderIt();
  const row = await screen.findByRole('group', { name: 'ntfy' });
  expect(within(row).getByText('Failing')).toBeInTheDocument();
  expect(within(row).getByText(/4 failed deliveries in a row/)).toBeInTheDocument();
  expect(within(row).getByText(/rejected the credentials \(HTTP 401\)/)).toBeInTheDocument();
});

test('email as the only channel gets a prominent warning instead of being disabled', async () => {
  mockFetch([
    () =>
      health([
        {
          ...base,
          channel: 'email',
          state: 'failing',
          consecutive_failures: 12,
          reason: 'unreachable',
          only_enabled_channel: true,
        },
      ]),
  ]);
  renderIt();
  expect(await screen.findByText(/Email is your only channel/)).toBeInTheDocument();
  expect(screen.getByText(/Bounce and complaint reports/)).toBeInTheDocument();
});

test('a disabled channel explains why and Re-enable sends the request then shows the result', async () => {
  const disabled: ChannelHealth = {
    ...base,
    state: 'disabled',
    consecutive_failures: 10,
    last_failure_at: '2026-12-02T06:00:00Z',
    reason: 'unreachable',
    disabled_at: '2026-12-02T06:00:00Z',
  };
  const calls = mockFetch([() => health([disabled]), () => ({ ok: true, health: health([base]) })]);
  renderIt();
  const row = await screen.findByRole('group', { name: 'ntfy' });
  expect(within(row).getByText('Disabled')).toBeInTheDocument();
  expect(
    within(row).getByText(/Turned off after 10 failed deliveries in a row/),
  ).toBeInTheDocument();

  const button = screen.getByRole('button', { name: 'Re-enable ntfy' });
  fireEvent.click(button);

  await waitFor(() => expect(screen.getByText('Working')).toBeInTheDocument());
  const post = calls[1];
  expect(post.url).toContain('/notifications/health/reenable');
  expect(post.init?.method).toBe('POST');
  expect(JSON.parse(String(post.init?.body))).toEqual({ channel: 'ntfy' });
  expect(
    await screen.findByText('ntfy re-enabled and a test notification was sent.'),
  ).toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Re-enable ntfy' })).toBeNull();
});

test('a failed re-enable test shows the translated reason, never the raw transport error', async () => {
  const disabled: ChannelHealth = {
    ...base,
    state: 'disabled',
    consecutive_failures: 10,
    reason: 'unreachable',
  };
  mockFetch([
    () => health([disabled]),
    () => ({
      ok: false,
      reason: 'unreachable',
      reason_params: {},
      // A legacy/raw diagnostic in the payload must never be rendered.
      error:
        'Post "https://ntfy.invalid.example/": dial tcp: lookup ntfy.invalid.example on 127.0.0.53:53: no such host',
      health: health([{ ...base, consecutive_failures: 1 }]),
    }),
  ]);
  renderIt();
  fireEvent.click(await screen.findByRole('button', { name: 'Re-enable ntfy' }));
  expect(
    await screen.findByText(
      'ntfy re-enabled, but the test failed: the service could not be reached',
    ),
  ).toBeInTheDocument();
  expect(screen.queryByText(/ntfy\.invalid\.example|dial tcp|127\.0\.0\.53/)).toBeNull();
});

test('a failed re-enable test carries the HTTP status into the translated reason', async () => {
  const disabled: ChannelHealth = {
    ...base,
    state: 'disabled',
    consecutive_failures: 10,
    reason: 'auth_rejected',
    reason_params: { status: 401 },
  };
  mockFetch([
    () => health([disabled]),
    () => ({
      ok: false,
      reason: 'auth_rejected',
      reason_params: { status: 401 },
      health: health([{ ...base, consecutive_failures: 1 }]),
    }),
  ]);
  renderIt();
  fireEvent.click(await screen.findByRole('button', { name: 'Re-enable ntfy' }));
  expect(
    await screen.findByText(
      'ntfy re-enabled, but the test failed: the service rejected the credentials (HTTP 401)',
    ),
  ).toBeInTheDocument();
});

test('push devices are listed under the channel and re-enabled individually', async () => {
  const push: ChannelHealth = {
    ...base,
    channel: 'push',
    state: 'failing',
    consecutive_failures: 10,
    reason: 'endpoint_not_found',
    reason_params: { status: 404 },
    devices: [
      {
        kind: 'web',
        id: 7,
        label: 'Laptop',
        state: 'ok',
        consecutive_failures: 0,
        last_success_at: '2026-12-01T06:00:00Z',
        last_failure_at: null,
        reason: '',
        reason_params: {},
        disabled_at: null,
      },
      {
        kind: 'fcm',
        id: 9,
        label: '',
        state: 'disabled',
        consecutive_failures: 10,
        last_success_at: null,
        last_failure_at: '2026-12-02T06:00:00Z',
        reason: 'endpoint_not_found',
        reason_params: { status: 404 },
        disabled_at: '2026-12-02T06:00:00Z',
      },
    ],
  };
  const calls = mockFetch([() => health([push]), () => ({ ok: true, health: health([base]) })]);
  renderIt();
  const laptop = await screen.findByRole('group', { name: 'Laptop' });
  expect(within(laptop).getByText('Working')).toBeInTheDocument();
  const mobile = screen.getByRole('group', { name: 'Mobile device' });
  expect(within(mobile).getByText('Disabled')).toBeInTheDocument();
  expect(within(mobile).getByText(/Nothing delivered yet/)).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Re-enable Mobile device' }));
  await waitFor(() => expect(calls).toHaveLength(2));
  expect(JSON.parse(String(calls[1].init?.body))).toEqual({
    channel: 'push',
    target_kind: 'fcm',
    target_id: 9,
  });
});

test('an apns device is listed as mobile and re-enabled with target_kind apns', async () => {
  const push: ChannelHealth = {
    ...base,
    channel: 'push',
    state: 'failing',
    consecutive_failures: 10,
    reason: 'endpoint_not_found',
    reason_params: { status: 410 },
    devices: [
      {
        kind: 'apns',
        id: 11,
        label: '',
        state: 'disabled',
        consecutive_failures: 10,
        last_success_at: null,
        last_failure_at: '2026-12-02T06:00:00Z',
        reason: 'endpoint_not_found',
        reason_params: { status: 410 },
        disabled_at: '2026-12-02T06:00:00Z',
      },
    ],
  };
  const calls = mockFetch([() => health([push]), () => ({ ok: true, health: health([base]) })]);
  renderIt();
  const mobile = await screen.findByRole('group', { name: 'Mobile device' });
  expect(within(mobile).getByText('Disabled')).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Re-enable Mobile device' }));
  await waitFor(() => expect(calls).toHaveLength(2));
  expect(JSON.parse(String(calls[1].init?.body))).toEqual({
    channel: 'push',
    target_kind: 'apns',
    target_id: 11,
  });
});

test('an unlabelled web device is named Browser and re-enabled with target_kind web', async () => {
  const push: ChannelHealth = {
    ...base,
    channel: 'push',
    state: 'failing',
    consecutive_failures: 10,
    reason: 'endpoint_not_found',
    reason_params: { status: 404 },
    devices: [
      {
        kind: 'web',
        id: 8,
        label: '',
        state: 'disabled',
        consecutive_failures: 10,
        last_success_at: null,
        last_failure_at: '2026-12-02T06:00:00Z',
        reason: 'endpoint_not_found',
        reason_params: { status: 404 },
        disabled_at: '2026-12-02T06:00:00Z',
      },
    ],
  };
  const calls = mockFetch([() => health([push]), () => ({ ok: true, health: health([base]) })]);
  renderIt();
  const browser = await screen.findByRole('group', { name: 'Browser' });
  expect(within(browser).getByText('Disabled')).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: 'Re-enable Browser' }));
  await waitFor(() => expect(calls).toHaveLength(2));
  expect(JSON.parse(String(calls[1].init?.body))).toEqual({
    channel: 'push',
    target_kind: 'web',
    target_id: 8,
  });
});

test('every disabled button has a 44px minimum target', async () => {
  mockFetch([
    () =>
      health([
        {
          ...base,
          state: 'disabled',
          consecutive_failures: 10,
          reason: 'rate_limited',
        },
      ]),
  ]);
  renderIt();
  const button = await screen.findByRole('button', { name: 'Re-enable ntfy' });
  const style = getComputedStyle(button);
  expect(style.minHeight).toBe('44px');
});

test('an unknown reason class from a newer server falls back to generic text', async () => {
  mockFetch([
    () =>
      health([
        {
          ...base,
          state: 'failing',
          consecutive_failures: 5,
          reason: 'brand_new_class',
        },
      ]),
  ]);
  renderIt();
  expect(await screen.findByText(/an unexpected error/)).toBeInTheDocument();
});

test('a load failure is shown as an error', async () => {
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => ({
      ok: false,
      status: 500,
      json: async () => ({ error: { message: 'boom', code: 'INTERNAL' } }),
      text: async () => '',
    })),
  );
  renderIt();
  expect(await screen.findByRole('alert')).toBeInTheDocument();
});

test('a failing re-enable request surfaces an error and keeps the row', async () => {
  const disabled: ChannelHealth = {
    ...base,
    state: 'disabled',
    consecutive_failures: 10,
    reason: 'unreachable',
  };
  let n = 0;
  vi.stubGlobal(
    'fetch',
    vi.fn(async () => {
      n += 1;
      if (n === 1) return { ok: true, json: async () => health([disabled]) };
      return {
        ok: false,
        status: 500,
        json: async () => ({ error: { message: 'boom', code: 'INTERNAL' } }),
        text: async () => '',
      };
    }),
  );
  renderIt();
  fireEvent.click(await screen.findByRole('button', { name: 'Re-enable ntfy' }));
  await waitFor(() => expect(n).toBe(2));
  expect(await screen.findByRole('button', { name: 'Re-enable ntfy' })).toBeInTheDocument();
});

test('every list holds only <li> children, with the group role on an inner element (axe "list")', async () => {
  mockFetch([() => health([base])]);
  const { container } = renderIt();
  const row = await screen.findByRole('group', { name: 'ntfy' });
  expect(row.tagName).toBe('DIV');
  expect(row.parentElement?.tagName).toBe('LI');
  for (const list of container.querySelectorAll('ul')) {
    for (const child of Array.from(list.children)) {
      expect(child.tagName).toBe('LI');
      expect(child.getAttribute('role')).toBeNull();
    }
  }
});

test('a failed re-enable returns focus to its button', async () => {
  const disabled: ChannelHealth = { ...base, state: 'disabled', reason: 'unreachable' };
  const request = deferred<never>();
  mockFetch([() => health([disabled]), () => request.promise]);
  renderIt();
  const button = await screen.findByRole('button', { name: 'Re-enable ntfy' });

  await pressAndLoseFocus(button);
  request.reject(new Error('nope'));

  await waitFor(() => expect(button).toHaveFocus());
});
