// Issue #3511: msw request contract for the admin delivery-health endpoint.
import { describe, expect, test } from 'vitest';
import { errorEnvelope, mockApi, NO_BODY, setupMswServer } from '../test/mswServer';
import { getNotificationChannelHealth, NOTIFICATION_CHANNELS } from './notificationHealth';

setupMswServer();

const GOTIFY_FAILING = {
  channel: 'gotify',
  status: 'failing',
  configured: true,
  reachable: false,
  enabled_user_count: 1,
  device_count: 0,
  undeliverable_device_count: 0,
  fcm_configured: false,
  apns_configured: false,
  last_attempt_at: '2026-08-27T17:40:00Z',
  last_sent_at: '2026-08-27T17:04:00Z',
  last_failed_at: '2026-08-27T17:40:00Z',
  consecutive_failures: 9,
  last_error: 'HTTP 401',
  attempted_count: 12,
  delivered_count: 3,
};

describe('getNotificationChannelHealth', () => {
  test('requests /admin/notification-health and parses the response', async () => {
    const calls = mockApi(
      'get',
      '/admin/notification-health',
      { channels: [GOTIFY_FAILING] },
      {
        url: '/api/v1/admin/notification-health',
        body: NO_BODY,
      },
    );

    const response = await getNotificationChannelHealth();

    expect(calls).toHaveLength(1);
    expect(calls[0].method).toBe('GET');
    expect(calls[0].url).toBe('/api/v1/admin/notification-health');
    expect(response.channels[0].consecutive_failures).toBe(9);
    expect(response.channels[0].last_error).toBe('HTTP 401');
    expect(response.channels[0].attempted_count).toBe(12);
  });

  test('throws on a non-ok response', async () => {
    mockApi('get', '/admin/notification-health', errorEnvelope(403, 'FORBIDDEN', 'forbidden'), {
      url: '/api/v1/admin/notification-health',
      body: NO_BODY,
    });

    await expect(getNotificationChannelHealth()).rejects.toMatchObject({
      status: 403,
      code: 'FORBIDDEN',
    });
  });
});

describe('NOTIFICATION_CHANNELS mirror', () => {
  test('is the frozen backend channel vocabulary, in dispatch order', () => {
    expect(NOTIFICATION_CHANNELS).toEqual(['email', 'ntfy', 'gotify', 'push']);
  });
});
