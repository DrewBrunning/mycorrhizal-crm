// Issue #3511: the users module's request contract runs through msw. Handlers
// enforce the exact method, path and body, so a drifting wrapper fails here.
import { describe, expect, test } from 'vitest';
import { errorEnvelope, mockApi, NO_BODY, setupMswServer } from '../test/mswServer';
import {
  confirmTwoFactor,
  disableTwoFactor,
  getFavoriteCountries,
  getTwoFactorStatus,
  regenerateRecoveryCodes,
  setupTwoFactor,
  updateSelfContact,
} from './users';

setupMswServer();

const NO_CONTENT = () => new Response(null, { status: 204 });

// T90: PATCH /users/me/self-contact wrapper. handleResponse (errorHandling.ts)
// reads response.text().
describe('updateSelfContact', () => {
  test('PATCHes the chosen uid to /users/me/self-contact', async () => {
    const calls = mockApi('patch', '/users/me/self-contact', NO_CONTENT(), {
      url: '/api/v1/users/me/self-contact',
      body: { vcard_uid: 'uid-1' },
    });

    await updateSelfContact('uid-1');

    expect(calls).toHaveLength(1);
    expect(calls[0].method).toBe('PATCH');
    expect(calls[0].url).toBe('/api/v1/users/me/self-contact');
    expect(calls[0].body).toEqual({ vcard_uid: 'uid-1' });
  });

  test('sends a null vcard_uid to clear the link', async () => {
    const calls = mockApi('patch', '/users/me/self-contact', NO_CONTENT(), {
      url: '/api/v1/users/me/self-contact',
      body: { vcard_uid: null },
    });

    await updateSelfContact(null);

    expect(calls[0].url).toBe('/api/v1/users/me/self-contact');
    expect(calls[0].body).toEqual({ vcard_uid: null });
  });

  test('throws the backend reason on a failed request', async () => {
    mockApi(
      'patch',
      '/users/me/self-contact',
      errorEnvelope(404, 'NOT_FOUND', 'Contact not found', { reason: 'not yours' }),
      { url: '/api/v1/users/me/self-contact', body: { vcard_uid: 'uid-x' } },
    );

    await expect(updateSelfContact('uid-x')).rejects.toThrow('not yours');
  });
});

// N8 (issue #158): 2FA management API wrappers.
describe('two-factor API', () => {
  test('getTwoFactorStatus GETs /users/2fa/status and maps enabled', async () => {
    const calls = mockApi(
      'get',
      '/users/2fa/status',
      { enabled: true },
      {
        url: '/api/v1/users/2fa/status',
        body: NO_BODY,
      },
    );

    const status = await getTwoFactorStatus();
    expect(status).toEqual({ enabled: true });
    expect(calls[0].method).toBe('GET');
    expect(calls[0].url).toBe('/api/v1/users/2fa/status');
  });

  test('setupTwoFactor POSTs /users/2fa/setup and returns secret + otpauth url', async () => {
    const calls = mockApi(
      'post',
      '/users/2fa/setup',
      { secret: 'JBSWY3DPEHPK3PXP', otpauth_url: 'otpauth://totp/...' },
      { url: '/api/v1/users/2fa/setup', body: NO_BODY },
    );

    const result = await setupTwoFactor();
    expect(result.secret).toBe('JBSWY3DPEHPK3PXP');
    expect(result.otpauth_url).toContain('otpauth://');
    expect(calls[0].method).toBe('POST');
    expect(calls[0].url).toBe('/api/v1/users/2fa/setup');
  });

  test('setupTwoFactor sends no body without a proof, and the proof when given (#1337)', async () => {
    const noProof = mockApi(
      'post',
      '/users/2fa/setup',
      { secret: 'S', otpauth_url: 'otpauth://x' },
      { url: '/api/v1/users/2fa/setup', body: NO_BODY },
    );
    await setupTwoFactor();
    expect(noProof[0].body).toBeUndefined();

    const codeProof = mockApi(
      'post',
      '/users/2fa/setup',
      { secret: 'S', otpauth_url: 'otpauth://x' },
      { url: '/api/v1/users/2fa/setup', body: { code: 'AAAAA-BBBBB-CCCCC' } },
    );
    await setupTwoFactor({ code: 'AAAAA-BBBBB-CCCCC' });
    expect(codeProof[0].body).toEqual({ code: 'AAAAA-BBBBB-CCCCC' });

    const assertionProof = mockApi(
      'post',
      '/users/2fa/setup',
      { secret: 'S', otpauth_url: 'otpauth://x' },
      { url: '/api/v1/users/2fa/setup', body: { assertion: { id: 'cred-id' } } },
    );
    await setupTwoFactor({ assertion: { id: 'cred-id' } });
    expect(assertionProof[0].body).toEqual({ assertion: { id: 'cred-id' } });
  });

  test('confirmTwoFactor POSTs the code and returns the recovery codes', async () => {
    const codes = ['AAAAA-BBBBB-CCCCC', 'DDDDD-EEEEE-FFFFF'];
    const calls = mockApi(
      'post',
      '/users/2fa/confirm',
      { message: 'enabled', recovery_codes: codes },
      { url: '/api/v1/users/2fa/confirm', body: { code: '123456' } },
    );

    const result = await confirmTwoFactor('123456');
    expect(result.recovery_codes).toEqual(codes);
    expect(calls[0].url).toBe('/api/v1/users/2fa/confirm');
    expect(calls[0].body).toEqual({ code: '123456' });
  });

  test('disableTwoFactor POSTs /users/2fa/disable with the code', async () => {
    const calls = mockApi('post', '/users/2fa/disable', NO_CONTENT(), {
      url: '/api/v1/users/2fa/disable',
      body: { code: '123456' },
    });

    await disableTwoFactor('123456');
    expect(calls[0].url).toBe('/api/v1/users/2fa/disable');
    expect(calls[0].body).toEqual({ code: '123456' });
  });

  test('regenerateRecoveryCodes POSTs and returns the fresh codes', async () => {
    const codes = ['GGGGG-HHHHH-IIIII'];
    const calls = mockApi(
      'post',
      '/users/2fa/recovery-codes/regenerate',
      { recovery_codes: codes },
      {
        url: '/api/v1/users/2fa/recovery-codes/regenerate',
        body: { code: '654321' },
      },
    );

    const result = await regenerateRecoveryCodes('654321');
    expect(result.recovery_codes).toEqual(codes);
    expect(calls[0].url).toBe('/api/v1/users/2fa/recovery-codes/regenerate');
    expect(calls[0].body).toEqual({ code: '654321' });
  });

  test('regenerateRecoveryCodes sends a passkey assertion as-is (issue #1354)', async () => {
    const calls = mockApi(
      'post',
      '/users/2fa/recovery-codes/regenerate',
      { recovery_codes: ['A'] },
      {
        url: '/api/v1/users/2fa/recovery-codes/regenerate',
        body: { assertion: { id: 'cred' } },
      },
    );

    await regenerateRecoveryCodes({ assertion: { id: 'cred' } });
    expect(calls[0].body).toEqual({ assertion: { id: 'cred' } });
  });

  test('a failed 2FA call surfaces the backend message', async () => {
    mockApi(
      'post',
      '/users/2fa/confirm',
      errorEnvelope(400, 'INVALID_INPUT', 'x', {
        reason: 'Invalid code. Please try again.',
      }),
      { url: '/api/v1/users/2fa/confirm', body: { code: '000000' } },
    );

    await expect(confirmTwoFactor('000000')).rejects.toThrow('Invalid code. Please try again.');
  });
});

describe('getFavoriteCountries', () => {
  test('GETs /users/favorite-countries and returns the ordered codes', async () => {
    const calls = mockApi(
      'get',
      '/users/favorite-countries',
      {
        favorite_countries: ['NZ', 'JP'],
      },
      {
        url: '/api/v1/users/favorite-countries',
        body: NO_BODY,
      },
    );

    await expect(getFavoriteCountries()).resolves.toEqual(['NZ', 'JP']);
    expect(calls[0].method).toBe('GET');
    expect(calls[0].url).toBe('/api/v1/users/favorite-countries');
  });

  test('a response without the field is an empty list', async () => {
    mockApi(
      'get',
      '/users/favorite-countries',
      {},
      {
        url: '/api/v1/users/favorite-countries',
        body: NO_BODY,
      },
    );
    await expect(getFavoriteCountries()).resolves.toEqual([]);
  });
});
