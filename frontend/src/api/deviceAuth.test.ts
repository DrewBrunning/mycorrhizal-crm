import { HttpResponse } from 'msw';
import { describe, expect, test } from 'vitest';
import { errorEnvelope, mockApi, setupMswServer } from '../test/mswServer';
import { getErrorMessage } from '../utils/errorHandler';
import { decideDeviceAuth, verifyDeviceAuth } from './deviceAuth';

setupMswServer();

// Issue #3440: the signed-in half of RFC 8628 device authorization.
describe('deviceAuth', () => {
  test('verifyDeviceAuth POSTs the user code and returns the pending client', async () => {
    const calls = mockApi('post', '/device-auth/verify', {
      name: 'Pixel 8a',
      client_id: 'mycorrhizal-cli',
      scopes: ['api:read'],
      created_at: '2026-12-09T10:00:00Z',
      expires_at: '2026-12-09T10:10:00Z',
    });
    const res = await verifyDeviceAuth('WDJB-MJHT');
    expect(calls[0].url).toBe('/api/v1/device-auth/verify');
    expect(calls[0].body).toEqual({ user_code: 'WDJB-MJHT' });
    expect(res.name).toBe('Pixel 8a');
  });

  test('decideDeviceAuth sends the decision with the re-authentication fields', async () => {
    const calls = mockApi('post', '/device-auth/approve', { status: 'approved', name: 'Pixel 8a' });
    const res = await decideDeviceAuth({
      user_code: 'WDJB-MJHT',
      decision: 'approve',
      current_password: 'secret',
      code: '123456',
    });
    expect(calls[0].url).toBe('/api/v1/device-auth/approve');
    expect(calls[0].body).toEqual({
      user_code: 'WDJB-MJHT',
      decision: 'approve',
      current_password: 'secret',
      code: '123456',
    });
    expect(res.status).toBe('approved');
  });

  test('decideDeviceAuth sends a passkey assertion instead of a code', async () => {
    const calls = mockApi('post', '/device-auth/approve', { status: 'approved', name: 'Pixel 8a' });
    await decideDeviceAuth({
      user_code: 'WDJB-MJHT',
      decision: 'approve',
      current_password: 'secret',
      code: 'ignored-when-assertion-present',
      assertion: { id: 'cred-id' },
    });
    expect(calls[0].body).toEqual({
      user_code: 'WDJB-MJHT',
      decision: 'approve',
      current_password: 'secret',
      assertion: { id: 'cred-id' },
    });
  });

  test('decideDeviceAuth omits empty re-authentication fields', async () => {
    const calls = mockApi('post', '/device-auth/approve', { status: 'denied', name: 'Pixel 8a' });
    await decideDeviceAuth({
      user_code: 'WDJB-MJHT',
      decision: 'deny',
      current_password: '',
      code: '',
    });
    expect(calls[0].body).toEqual({ user_code: 'WDJB-MJHT', decision: 'deny' });
  });

  test('verifyDeviceAuth rejects on an error envelope', async () => {
    mockApi('post', '/device-auth/verify', errorEnvelope(400, 'INVALID_INPUT', 'bad code'));
    await expect(verifyDeviceAuth('BBBB-BBBB')).rejects.toThrow();
  });

  test('a lockout 429 surfaces the translated lockout reason', async () => {
    mockApi(
      'post',
      '/device-auth/verify',
      HttpResponse.json(
        {
          error: 'Account temporarily locked',
          message: 'Too many incorrect codes. Please try again later.',
          retry_after: 60,
          reason_code: 'auth_account_locked',
          reason_params: { retry_after: 60 },
        },
        { status: 429 },
      ),
    );
    const err = await verifyDeviceAuth('BBBB-BBBB').catch((e: unknown) => e);
    expect(getErrorMessage(err)).toMatch(/60/);
  });

  test('a lockout 429 without a body still throws a lockout error', async () => {
    mockApi('post', '/device-auth/approve', new HttpResponse('nope', { status: 429 }));
    const err = await decideDeviceAuth({ user_code: 'X', decision: 'deny' }).catch(
      (e: unknown) => e,
    );
    expect(getErrorMessage(err)).toBe('Too many attempts. Please try again later.');
  });
});
