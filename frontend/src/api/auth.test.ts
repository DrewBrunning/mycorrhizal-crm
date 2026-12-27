import { afterEach, describe, expect, test, vi } from 'vitest';
import {
  AccountDeletionRejectedError,
  AccountDeletionRequiresPromotionError,
  AccountDeletionRequiresReauthError,
  changePassword,
  confirmPasswordReset,
  deleteOwnAccount,
  requestPasswordReset,
} from './auth';

afterEach(() => {
  vi.unstubAllGlobals();
});

const okResponse = (body: unknown) => ({
  ok: true,
  status: 200,
  text: async () => JSON.stringify(body),
});

const errorResponse = () => ({
  ok: false,
  status: 400,
  statusText: 'Bad Request',
  text: async () => JSON.stringify({ error: { message: 'Invalid token' } }),
  json: async () => ({ error: { message: 'Invalid token' } }),
});

describe('requestPasswordReset', () => {
  test('POSTs the email and returns the server message', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce(okResponse({ message: 'Reset email sent.' }));
    vi.stubGlobal('fetch', fetchMock);

    const result = await requestPasswordReset('a@example.com');

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/password-reset/request');
    expect(init.method).toBe('POST');
    expect(JSON.parse(init.body)).toEqual({ email: 'a@example.com' });
    expect(result).toBe('Reset email sent.');
  });

  test('returns the fallback message when the response has no message', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(okResponse({})));
    const result = await requestPasswordReset('a@example.com');
    expect(result).toBe('If an account exists, password reset instructions were sent.');
  });

  test('throws the parsed error message when the response is not ok', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(errorResponse()));
    await expect(requestPasswordReset('a@example.com')).rejects.toThrow('Invalid token');
  });
});

describe('confirmPasswordReset', () => {
  test('POSTs the token and password and returns the server message', async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(okResponse({ message: 'Password reset complete.' }));
    vi.stubGlobal('fetch', fetchMock);

    const result = await confirmPasswordReset('tok-1', 'newpass');

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/password-reset/confirm');
    expect(init.method).toBe('POST');
    expect(JSON.parse(init.body)).toEqual({ token: 'tok-1', password: 'newpass' });
    expect(result).toBe('Password reset complete.');
  });

  test('returns the fallback message when the response has no message', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(okResponse({})));
    const result = await confirmPasswordReset('tok-1', 'newpass');
    expect(result).toBe('Password reset successful.');
  });

  test('throws the parsed error message when the response is not ok', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(errorResponse()));
    await expect(confirmPasswordReset('tok-1', 'newpass')).rejects.toThrow('Invalid token');
  });
});

describe('changePassword', () => {
  test('POSTs the passwords and returns the server message', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce(okResponse({ message: 'Password changed.' }));
    vi.stubGlobal('fetch', fetchMock);

    const result = await changePassword('oldpass', 'newpass');

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/users/change-password');
    expect(init.method).toBe('POST');
    expect(JSON.parse(init.body)).toEqual({ current_password: 'oldpass', new_password: 'newpass' });
    expect(result).toBe('Password changed.');
  });

  test('returns the fallback message when the response has no message', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(okResponse({})));
    const result = await changePassword('oldpass', 'newpass');
    expect(result).toBe('Password updated successfully.');
  });

  test('throws the parsed error message when the response is not ok', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(errorResponse()));
    await expect(changePassword('oldpass', 'wrong')).rejects.toThrow('Invalid token');
  });
});

describe('deleteOwnAccount', () => {
  test('DELETEs with the password and returns the server message', async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(
        okResponse({ message: 'Your account and all its data have been deleted.' }),
      );
    vi.stubGlobal('fetch', fetchMock);

    const result = await deleteOwnAccount('correct-password');

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toContain('/account');
    expect(init.method).toBe('DELETE');
    expect(JSON.parse(init.body)).toEqual({ current_password: 'correct-password' });
    expect(result).toBe('Your account and all its data have been deleted.');
  });

  test('success with a non-JSON body falls back to the default confirmation', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: true,
      status: 200,
      text: async () => 'deleted',
    });
    vi.stubGlobal('fetch', fetchMock);

    expect(await deleteOwnAccount('correct-password')).toBe(
      'Your account and all its data have been deleted.',
    );
  });

  test('includes totp_code and promote_user_id only when given', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce(okResponse({ message: 'done' }));
    vi.stubGlobal('fetch', fetchMock);

    await deleteOwnAccount('correct-password', '123456', 7);

    const [, init] = fetchMock.mock.calls[0];
    expect(JSON.parse(init.body)).toEqual({
      current_password: 'correct-password',
      totp_code: '123456',
      promote_user_id: 7,
    });
  });

  test('throws the parsed error message when the response is not ok', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(errorResponse()));
    await expect(deleteOwnAccount('wrong-password')).rejects.toThrow('Invalid token');
  });

  test('throws AccountDeletionRequiresPromotionError with the candidate list on 409', async () => {
    const body = {
      error: {
        code: 'CONFLICT',
        message: 'You are the only admin; choose another user to promote to admin first',
        details: {
          candidates: [
            { id: 2, username: 'alice' },
            { id: 3, username: 'bob' },
          ],
        },
      },
    };
    const response = {
      ok: false,
      status: 409,
      statusText: 'Conflict',
      text: async () => JSON.stringify(body),
      json: async () => body,
    };
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(response));

    await expect(deleteOwnAccount('correct-password')).rejects.toSatisfy((err: unknown) => {
      expect(err).toBeInstanceOf(AccountDeletionRequiresPromotionError);
      const promotionErr = err as AccountDeletionRequiresPromotionError;
      expect(promotionErr.message).toBe(
        'You are the only admin; choose another user to promote to admin first',
      );
      expect(promotionErr.candidates).toEqual([
        { id: 2, username: 'alice' },
        { id: 3, username: 'bob' },
      ]);
      return true;
    });
  });

  test('a 409 with no candidates falls back to a plain error', async () => {
    const body = { error: { code: 'CONFLICT', message: 'some other conflict' } };
    const response = {
      ok: false,
      status: 409,
      statusText: 'Conflict',
      text: async () => JSON.stringify(body),
      json: async () => body,
    };
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(response));

    await expect(deleteOwnAccount('correct-password')).rejects.toThrow('some other conflict');
  });

  test('prefers a specific details.reason over the generic error message', async () => {
    const body = {
      error: {
        code: 'INVALID_INPUT',
        message: 'generic message',
        details: { reason: 'a more specific reason' },
      },
    };
    const response = {
      ok: false,
      status: 400,
      statusText: 'Bad Request',
      text: async () => JSON.stringify(body),
      json: async () => body,
    };
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(response));

    await expect(deleteOwnAccount('correct-password')).rejects.toThrow('a more specific reason');
  });

  test('a non-JSON error body falls back to the status text', async () => {
    const response = {
      ok: false,
      status: 502,
      statusText: 'Bad Gateway',
      text: async () => 'upstream timeout',
      json: async () => {
        throw new Error('not json');
      },
    };
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(response));

    await expect(deleteOwnAccount('correct-password')).rejects.toThrow('Bad Gateway');
  });

  // Issue #4151: the flat 429 lockout body and MISSING_FIELD must resolve
  // through the shared localized parsing instead of falling through to the
  // generic message or showing the machine field name.
  test('a flat 429 account lockout shows the localized lockout reason with retry time', async () => {
    const response = {
      ok: false,
      status: 429,
      statusText: 'Too Many Requests',
      json: async () => ({
        error: 'Account temporarily locked',
        message: 'Too many failed verification attempts. Please try again later.',
        retry_after: 90,
        retry_after_at: '2026-01-01T00:00:00Z',
        reason_code: 'auth_account_locked',
      }),
      text: async () =>
        JSON.stringify({
          error: 'Account temporarily locked',
          message: 'Too many failed verification attempts. Please try again later.',
          retry_after: 90,
          retry_after_at: '2026-01-01T00:00:00Z',
          reason_code: 'auth_account_locked',
        }),
    };
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(response));

    await expect(deleteOwnAccount('correct-password')).rejects.toThrow(
      'Too many failed attempts. Try again in 90 s',
    );
  });

  test('a MISSING_FIELD shows the localized missing-field message and keeps details.field', async () => {
    const response = {
      ok: false,
      status: 400,
      statusText: 'Bad Request',
      json: async () => ({
        error: {
          code: 'MISSING_FIELD',
          message: "Required field 'totp_code' is missing",
          reason_code: 'validation_missing_field',
          reason_params: { field: 'totp_code' },
          details: { field: 'totp_code' },
        },
      }),
      text: async () =>
        JSON.stringify({
          error: {
            code: 'MISSING_FIELD',
            message: "Required field 'totp_code' is missing",
            reason_code: 'validation_missing_field',
            reason_params: { field: 'totp_code' },
            details: { field: 'totp_code' },
          },
        }),
    };
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(response));

    await expect(deleteOwnAccount('correct-password')).rejects.toSatisfy((err: unknown) => {
      expect(err).toBeInstanceOf(AccountDeletionRejectedError);
      const rejectedErr = err as AccountDeletionRejectedError;
      expect(rejectedErr.message).toBe("Required field 'totp_code' is missing");
      expect(rejectedErr.field).toBe('totp_code');
      return true;
    });
  });

  test('a 400 with details.field oidc_reauth_proof still throws the reauth error', async () => {
    const response = {
      ok: false,
      status: 400,
      statusText: 'Bad Request',
      json: async () => ({
        error: {
          code: 'MISSING_FIELD',
          message: "Required field 'oidc_reauth_proof' is missing",
          reason_code: 'validation_missing_field',
          reason_params: { field: 'oidc_reauth_proof' },
          details: { field: 'oidc_reauth_proof' },
        },
      }),
      text: async () =>
        JSON.stringify({
          error: {
            code: 'MISSING_FIELD',
            message: "Required field 'oidc_reauth_proof' is missing",
            reason_code: 'validation_missing_field',
            reason_params: { field: 'oidc_reauth_proof' },
            details: { field: 'oidc_reauth_proof' },
          },
        }),
    };
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce(response));

    await expect(deleteOwnAccount(undefined)).rejects.toBeInstanceOf(
      AccountDeletionRequiresReauthError,
    );
  });
});
