import { afterEach, describe, expect, test, vi } from 'vitest';
import {
  API_BASE_URL,
  consumeOidcReturnPath,
  fetchAndCacheUserInfo,
  getCachedSelfContactVCardUID,
  getCachedUserId,
  getToken,
  isAdmin,
  isAuthenticated,
  login2FA,
  loginUser,
  loginWithPasskey,
  loginWithPasskeyPasswordless,
  logoutAndRedirect,
  shouldProbeSession,
  startOidcLogin,
  USER_INFO_CHANGED_EVENT,
} from './auth';
import { getDateFormat, setDateFormatPreference } from './DateFormatProvider';
import { getTimeFormat, setTimeFormat } from './timeFormat';
import * as safeStorage from './utils/safeStorage';
import { requestOptionsWire, stubWebAuthn, unstubWebAuthn } from './webauthnTestUtils';

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  unstubWebAuthn();
  sessionStorage.clear();
  localStorage.removeItem(USER_INFO_KEY);
  setDateFormatPreference('eu');
  setTimeFormat('auto');
});

const USER_INFO_KEY = 'user_info';

describe('getCachedSelfContactVCardUID', () => {
  test('returns null when nothing is cached', () => {
    localStorage.removeItem(USER_INFO_KEY);
    expect(getCachedSelfContactVCardUID()).toBeNull();
  });

  test('returns the cached self-contact uid', () => {
    localStorage.setItem(
      USER_INFO_KEY,
      JSON.stringify({
        user_id: 1,
        username: 'u',
        is_admin: false,
        self_contact_vcard_uid: 'uid-1',
      }),
    );
    expect(getCachedSelfContactVCardUID()).toBe('uid-1');
  });

  test('treats a cache with no self contact as unset', () => {
    localStorage.setItem(
      USER_INFO_KEY,
      JSON.stringify({ user_id: 1, username: 'u', is_admin: false }),
    );
    expect(getCachedSelfContactVCardUID()).toBeNull();
  });

  test('returns null for a corrupt cache', () => {
    localStorage.setItem(USER_INFO_KEY, '{not json');
    expect(getCachedSelfContactVCardUID()).toBeNull();
  });
});

describe('fetchAndCacheUserInfo', () => {
  test('caches the self-contact uid returned by /users/me', async () => {
    // /users/me (models.CurrentUserResponse, backend/models/dtos.go) serializes
    // with lowercase JSON tags -- mock the real wire shape, not PascalCase.
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => ({
        id: 1,
        username: 'u',
        is_admin: false,
        self_contact_vcard_uid: 'uid-9',
      }),
    });
    vi.stubGlobal('fetch', fetchMock);

    const info = await fetchAndCacheUserInfo();

    expect(fetchMock).toHaveBeenCalledWith(`${API_BASE_URL}/users/me`, {
      credentials: 'include',
    });
    expect(info?.self_contact_vcard_uid).toBe('uid-9');
    const cached = JSON.parse(localStorage.getItem(USER_INFO_KEY) || '{}');
    expect(cached.self_contact_vcard_uid).toBe('uid-9');
  });

  // #2685: the account's saved UI language is handed back to the caller (it is
  // not part of the cached identity).
  test('returns the account language without caching it', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 1, username: 'u', is_admin: false, language: 'de' }),
      }),
    );

    const info = await fetchAndCacheUserInfo();

    expect(info?.language).toBe('de');
    expect(JSON.parse(localStorage.getItem(USER_INFO_KEY) || '{}').language).toBeUndefined();
  });

  test('caches a null self contact when the server has none', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => ({ id: 1, username: 'u', is_admin: false }),
    });
    vi.stubGlobal('fetch', fetchMock);

    const info = await fetchAndCacheUserInfo();

    expect(info?.self_contact_vcard_uid).toBeNull();
    const cached = JSON.parse(localStorage.getItem(USER_INFO_KEY) || '{}');
    expect(cached.self_contact_vcard_uid).toBeNull();
  });

  test('returns null (and leaves the cache alone) when the request fails', async () => {
    localStorage.setItem(USER_INFO_KEY, JSON.stringify({ self_contact_vcard_uid: 'uid-old' }));
    const json = vi.fn();
    const fetchMock = vi.fn().mockResolvedValueOnce({ ok: false, json });
    vi.stubGlobal('fetch', fetchMock);

    const info = await fetchAndCacheUserInfo();
    expect(info).toBeNull();
    // A failed response is not parsed: a non-ok body must not refresh the cache.
    expect(json).not.toHaveBeenCalled();
    expect(JSON.parse(localStorage.getItem(USER_INFO_KEY) || '{}').self_contact_vcard_uid).toBe(
      'uid-old',
    );
  });

  test('returns null when the network request throws', async () => {
    const fetchMock = vi.fn().mockRejectedValueOnce(new Error('offline'));
    vi.stubGlobal('fetch', fetchMock);

    expect(await fetchAndCacheUserInfo()).toBeNull();
  });

  // Regression test for the case mismatch where auth.ts read data.ID/data.Username
  // (PascalCase) against a lowercase `id`/`username` wire response: both fields
  // silently came back undefined and JSON.stringify dropped them from the cache.
  test('populates user_id and username from the lowercase /users/me response', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => ({ id: 42, username: 'bob', is_admin: true, self_contact_vcard_uid: null }),
    });
    vi.stubGlobal('fetch', fetchMock);

    const info = await fetchAndCacheUserInfo();

    expect(info?.user_id).toBe(42);
    expect(info?.username).toBe('bob');
    expect(info?.is_admin).toBe(true);
    const cached = JSON.parse(localStorage.getItem(USER_INFO_KEY) || '{}');
    expect(cached.user_id).toBe(42);
    expect(cached.username).toBe('bob');
    expect(cached.is_admin).toBe(true);
  });

  test('defaults a missing admin flag to false', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 7, username: 'carol' }),
      }),
    );

    const info = await fetchAndCacheUserInfo();

    expect(info?.is_admin).toBe(false);
    expect(JSON.parse(localStorage.getItem(USER_INFO_KEY) || '{}').is_admin).toBe(false);
  });

  test('drops a non-string language instead of returning it', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 1, username: 'u', is_admin: false, language: 42 }),
      }),
    );

    expect((await fetchAndCacheUserInfo())?.language).toBeUndefined();
    expect(JSON.parse(localStorage.getItem(USER_INFO_KEY) || '{}').language).toBeUndefined();
  });

  test('/users/me syncs date_format into the local preference', async () => {
    setDateFormatPreference('eu');
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 1, username: 'u', is_admin: false, date_format: 'us' }),
      }),
    );
    await fetchAndCacheUserInfo();
    expect(getDateFormat()).toBe('us');

    // An unsupported or absent value leaves the existing preference alone.
    setDateFormatPreference('eu');
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 1, username: 'u', is_admin: false, date_format: 'bogus' }),
      }),
    );
    await fetchAndCacheUserInfo();
    expect(getDateFormat()).toBe('eu');

    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 1, username: 'u', is_admin: false }),
      }),
    );
    await fetchAndCacheUserInfo();
    expect(getDateFormat()).toBe('eu');
  });

  test('dispatches user-info-changed only when cached user info changes', async () => {
    const listener = vi.fn();
    window.addEventListener('mycorrhizal:user-info-changed', listener);
    try {
      vi.stubGlobal(
        'fetch',
        vi.fn().mockResolvedValue({
          ok: true,
          json: async () => ({ id: 1, username: 'u', is_admin: false }),
        }),
      );
      await fetchAndCacheUserInfo();
      listener.mockClear();

      await fetchAndCacheUserInfo();
      expect(listener).not.toHaveBeenCalled();

      vi.stubGlobal(
        'fetch',
        vi.fn().mockResolvedValueOnce({
          ok: true,
          json: async () => ({ id: 1, username: 'u', is_admin: true }),
        }),
      );
      await fetchAndCacheUserInfo();
      expect(listener).toHaveBeenCalledTimes(1);
    } finally {
      window.removeEventListener('mycorrhizal:user-info-changed', listener);
    }
  });

  test('clears session drafts when /users/me returns a different user id', async () => {
    localStorage.setItem(
      USER_INFO_KEY,
      JSON.stringify({ user_id: 1, username: 'old', is_admin: false }),
    );
    sessionStorage.setItem('mycorrhizal:draft:note-dialog:unassigned', '{"content":"old draft"}');
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 2, username: 'new', is_admin: false }),
      }),
    );

    await fetchAndCacheUserInfo();

    expect(sessionStorage.getItem('mycorrhizal:draft:note-dialog:unassigned')).toBeNull();
    expect(JSON.parse(localStorage.getItem(USER_INFO_KEY) || '{}').user_id).toBe(2);
  });

  test('tolerates a corrupt or non-numeric cached id and clears old drafts', async () => {
    sessionStorage.setItem('mycorrhizal:draft:note-dialog:unassigned', '{"content":"old draft"}');
    localStorage.setItem(USER_INFO_KEY, '{not json');
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 4, username: 'new', is_admin: false }),
      }),
    );
    await fetchAndCacheUserInfo();
    expect(sessionStorage.getItem('mycorrhizal:draft:note-dialog:unassigned')).toBeNull();
    expect(JSON.parse(localStorage.getItem(USER_INFO_KEY) || '{}').user_id).toBe(4);

    sessionStorage.setItem('mycorrhizal:draft:note-dialog:unassigned', '{"content":"old draft"}');
    localStorage.setItem(USER_INFO_KEY, JSON.stringify({ user_id: '4', username: 'old' }));
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 5, username: 'new', is_admin: false }),
      }),
    );
    await fetchAndCacheUserInfo();
    expect(sessionStorage.getItem('mycorrhizal:draft:note-dialog:unassigned')).toBeNull();
    expect(JSON.parse(localStorage.getItem(USER_INFO_KEY) || '{}').user_id).toBe(5);
  });

  test('loginUser clears a previous cached user when /users/me fails', async () => {
    localStorage.setItem(
      USER_INFO_KEY,
      JSON.stringify({ user_id: 1, username: 'old', is_admin: true }),
    );
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValueOnce({
          ok: true,
          json: async () => ({ language: 'en', date_format: 'eu' }),
        })
        .mockResolvedValueOnce({ ok: false, status: 500 }),
    );

    await loginUser('new', 'password');

    expect(localStorage.getItem(USER_INFO_KEY)).toBeNull();
  });
});

// N8 (issue #158): two-step login for 2FA-enabled accounts.
describe('two-factor login', () => {
  test('loginUser reports two_factor_required without caching user info', async () => {
    localStorage.removeItem(USER_INFO_KEY);
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => ({ two_factor_required: true }),
    });
    vi.stubGlobal('fetch', fetchMock);

    const result = await loginUser('alice', 'correct-password');

    expect(result.two_factor_required).toBe(true);
    expect(localStorage.getItem(USER_INFO_KEY)).toBeNull();
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  test('loginUser caches user info when 2FA is not required', async () => {
    localStorage.removeItem(USER_INFO_KEY);
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce({
        ok: true,
        json: async () => ({ language: 'en', date_format: 'eu' }),
      })
      .mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 1, username: 'alice', is_admin: false }),
      });
    vi.stubGlobal('fetch', fetchMock);

    const result = await loginUser('alice', 'correct-password');

    expect(result.two_factor_required).toBeUndefined();
    expect(result.language).toBe('en');
    expect(JSON.parse(localStorage.getItem(USER_INFO_KEY) || '{}').username).toBe('alice');

    // The login request itself: exact URL, cookie credentials, JSON body.
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toBe(`${API_BASE_URL}/login`);
    expect(init).toMatchObject({
      method: 'POST',
      credentials: 'include',
      headers: { 'Content-Type': 'application/json' },
    });
    expect(JSON.parse(init.body)).toEqual({
      identifier: 'alice',
      password: 'correct-password',
    });
  });

  // Issue #1830: the time-format preference rides the login response and is
  // kept in step with /users/me, so a change made on another device lands here.
  test('login returns time_format and /users/me syncs it into the local preference', async () => {
    setTimeFormat('auto');
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce({
        ok: true,
        json: async () => ({ language: 'en', date_format: 'eu', time_format: '24h' }),
      })
      .mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 1, username: 'alice', is_admin: false, time_format: '24h' }),
      });
    vi.stubGlobal('fetch', fetchMock);
    try {
      const result = await loginUser('alice', 'correct-password');
      expect(result.time_format).toBe('24h');
      expect(getTimeFormat()).toBe('24h');

      // An already-signed-in session re-reads it on the next /users/me.
      fetchMock.mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 1, username: 'alice', is_admin: false, time_format: '12h' }),
      });
      await fetchAndCacheUserInfo();
      expect(getTimeFormat()).toBe('12h');
    } finally {
      setTimeFormat('auto');
    }
  });

  test('a flat error message is used when there is no error envelope and no reason code', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: false,
        status: 401,
        json: async () => ({ message: 'Server says no', reason_code: 'unknown_code' }),
      }),
    );

    await expect(loginUser('alice', 'pw')).rejects.toThrow('Server says no');
  });

  test('login2FA posts the code and caches user info on success', async () => {
    localStorage.removeItem(USER_INFO_KEY);
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce({
        ok: true,
        json: async () => ({ language: 'de', date_format: 'eu' }),
      })
      .mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 1, username: 'alice', is_admin: false }),
      });
    vi.stubGlobal('fetch', fetchMock);

    const result = await login2FA('123456');

    expect(result.language).toBe('de');
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toBe(`${API_BASE_URL}/login/2fa`);
    expect(init).toMatchObject({
      method: 'POST',
      credentials: 'include',
      headers: { 'Content-Type': 'application/json' },
    });
    expect(JSON.parse(init.body)).toEqual({ code: '123456' });
    expect(JSON.parse(localStorage.getItem(USER_INFO_KEY) || '{}').user_id).toBe(1);
  });

  test('login2FA throws when the code is rejected', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce({ ok: false, status: 400 });
    vi.stubGlobal('fetch', fetchMock);

    await expect(login2FA('000000')).rejects.toThrow('Invalid code');
  });

  test('login2FA surfaces the backend lockout message on 429', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: false,
      status: 429,
      json: async () => ({ message: 'Account temporarily locked. Try again in 60 seconds.' }),
    });
    vi.stubGlobal('fetch', fetchMock);

    await expect(login2FA('000000')).rejects.toThrow(
      'Account temporarily locked. Try again in 60 seconds.',
    );
  });
});

// Issue #594: passkey as the alternative second factor.
describe('passkey login', () => {
  test('loginUser passes through the available second-factor methods', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ two_factor_required: true, methods: ['totp', 'webauthn'] }),
      }),
    );
    const result = await loginUser('alice', 'pw');
    expect(result.methods).toEqual(['totp', 'webauthn']);
  });

  test('loginUser treats an older-shaped 2FA response (no methods) as TOTP only', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ two_factor_required: true }),
      }),
    );
    expect((await loginUser('alice', 'pw')).methods).toEqual(['totp']);
  });

  test('loginWithPasskey runs begin → get() → finish and caches user info', async () => {
    localStorage.removeItem(USER_INFO_KEY);
    const { get } = stubWebAuthn();
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce({ ok: true, json: async () => requestOptionsWire })
      .mockResolvedValueOnce({
        ok: true,
        json: async () => ({ language: 'de', date_format: 'eu' }),
      })
      .mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 5, username: 'alice', is_admin: false }),
      });
    vi.stubGlobal('fetch', fetchMock);

    const result = await loginWithPasskey();

    expect(fetchMock.mock.calls[0][0]).toBe(`${API_BASE_URL}/webauthn/login/begin`);
    expect(fetchMock.mock.calls[0][1]).toEqual({
      method: 'POST',
      credentials: 'include',
    });
    expect(get).toHaveBeenCalledTimes(1);
    expect(fetchMock.mock.calls[1][0]).toBe(`${API_BASE_URL}/webauthn/login/finish`);
    expect(fetchMock.mock.calls[1][1]).toMatchObject({
      method: 'POST',
      credentials: 'include',
      headers: { 'Content-Type': 'application/json' },
    });
    expect(JSON.parse(fetchMock.mock.calls[1][1].body)).toMatchObject({ id: 'cred-id' });
    expect(result).toEqual({ language: 'de', date_format: 'eu', time_format: undefined });
    expect(JSON.parse(localStorage.getItem(USER_INFO_KEY) || '{}').user_id).toBe(5);
  });

  test('a failed begin surfaces the backend message and never prompts the browser', async () => {
    const { get } = stubWebAuthn();
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: false,
        json: async () => ({ error: { message: 'No passkey is registered for this account' } }),
      }),
    );
    await expect(loginWithPasskey()).rejects.toThrow('No passkey is registered');
    expect(get).not.toHaveBeenCalled();
  });

  test('an empty ceremony token is refused before prompting', async () => {
    const { get } = stubWebAuthn();
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ ...requestOptionsWire, ceremony_token: '' }),
      }),
    );
    await expect(loginWithPasskeyPasswordless()).rejects.toThrow(
      'Unable to start passkey sign-in.',
    );
    expect(get).not.toHaveBeenCalled();
  });

  test('a rejected assertion throws the backend message', async () => {
    stubWebAuthn();
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValueOnce({ ok: true, json: async () => requestOptionsWire })
        .mockResolvedValueOnce({
          ok: false,
          json: async () => ({ error: { message: 'Passkey could not be verified' } }),
        }),
    );
    await expect(loginWithPasskey()).rejects.toThrow('Passkey could not be verified');
  });

  test('a lockout (429) surfaces its top-level message', async () => {
    stubWebAuthn();
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValueOnce({ ok: true, json: async () => requestOptionsWire })
        .mockResolvedValueOnce({
          ok: false,
          status: 429,
          json: async () => ({ message: 'Too many failed login attempts.' }),
        }),
    );
    await expect(loginWithPasskey()).rejects.toThrow('Too many failed login attempts.');
  });

  test('an unreadable error body falls back to the generic message', async () => {
    stubWebAuthn();
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: false,
        json: async () => {
          throw new Error('not json');
        },
      }),
    );
    await expect(loginWithPasskey()).rejects.toThrow('Unable to start passkey sign-in.');
  });

  test('a dismissed browser prompt propagates the DOMException', async () => {
    stubWebAuthn({
      get: () => {
        throw new DOMException('cancelled', 'NotAllowedError');
      },
    });
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({ ok: true, json: async () => requestOptionsWire }),
    );
    await expect(loginWithPasskey()).rejects.toMatchObject({ name: 'NotAllowedError' });
  });
});

// Discussion #2355: a discoverable passkey signs in without a username or
// password. The server returns a one-use ceremony token with the options.
describe('passwordless passkey login', () => {
  const passwordlessOptions = {
    ...requestOptionsWire,
    ceremony_token: 'ceremony-token-1',
  };

  test('runs begin → get() → finish with the ceremony token and caches user info', async () => {
    localStorage.removeItem(USER_INFO_KEY);
    const { get } = stubWebAuthn();
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce({ ok: true, json: async () => passwordlessOptions })
      .mockResolvedValueOnce({
        ok: true,
        json: async () => ({ language: 'de', date_format: 'eu' }),
      })
      .mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id: 5, username: 'alice', is_admin: false }),
      });
    vi.stubGlobal('fetch', fetchMock);

    const result = await loginWithPasskeyPasswordless();

    expect(fetchMock.mock.calls[0][0]).toBe(`${API_BASE_URL}/webauthn/login/passwordless/begin`);
    expect(fetchMock.mock.calls[0][1]).toEqual({
      method: 'POST',
      credentials: 'include',
    });
    expect(get).toHaveBeenCalledTimes(1);
    expect(fetchMock.mock.calls[1][0]).toBe(`${API_BASE_URL}/webauthn/login/passwordless/finish`);
    expect(fetchMock.mock.calls[1][1]).toMatchObject({
      method: 'POST',
      credentials: 'include',
      headers: { 'Content-Type': 'application/json' },
    });
    expect(JSON.parse(fetchMock.mock.calls[1][1].body)).toMatchObject({
      ceremony_token: 'ceremony-token-1',
      assertion: { id: 'cred-id' },
    });
    expect(result).toEqual({ language: 'de', date_format: 'eu', time_format: undefined });
    expect(JSON.parse(localStorage.getItem(USER_INFO_KEY) || '{}').user_id).toBe(5);
  });

  test('a failed begin surfaces the backend message and never prompts the browser', async () => {
    const { get } = stubWebAuthn();
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: false,
        json: async () => ({ error: { message: 'Passkeys are not configured' } }),
      }),
    );
    await expect(loginWithPasskeyPasswordless()).rejects.toThrow('Passkeys are not configured');
    expect(get).not.toHaveBeenCalled();
  });

  test('a begin response without a ceremony token is refused before prompting', async () => {
    const { get } = stubWebAuthn();
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({ ok: true, json: async () => requestOptionsWire }),
    );
    await expect(loginWithPasskeyPasswordless()).rejects.toThrow(
      'Unable to start passkey sign-in.',
    );
    expect(get).not.toHaveBeenCalled();
  });

  test('a rejected assertion throws the backend message', async () => {
    stubWebAuthn();
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValueOnce({ ok: true, json: async () => passwordlessOptions })
        .mockResolvedValueOnce({
          ok: false,
          json: async () => ({ error: { message: 'Passkey could not be verified' } }),
        }),
    );
    await expect(loginWithPasskeyPasswordless()).rejects.toThrow('Passkey could not be verified');
  });

  test('a failed finish without a readable body falls back to the localized message', async () => {
    stubWebAuthn();
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValueOnce({ ok: true, json: async () => passwordlessOptions })
        .mockResolvedValueOnce({ ok: false, json: async () => ({}) }),
    );
    await expect(loginWithPasskeyPasswordless()).rejects.toThrow('Passkey could not be verified.');
  });

  test('a lockout (429) surfaces its top-level message', async () => {
    stubWebAuthn();
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValueOnce({ ok: true, json: async () => passwordlessOptions })
        .mockResolvedValueOnce({
          ok: false,
          status: 429,
          json: async () => ({ message: 'Too many failed login attempts.' }),
        }),
    );
    await expect(loginWithPasskeyPasswordless()).rejects.toThrow('Too many failed login attempts.');
  });

  test('a dismissed browser prompt propagates the DOMException', async () => {
    stubWebAuthn({
      get: () => {
        throw new DOMException('cancelled', 'NotAllowedError');
      },
    });
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({ ok: true, json: async () => passwordlessOptions }),
    );
    await expect(loginWithPasskeyPasswordless()).rejects.toMatchObject({ name: 'NotAllowedError' });
  });
});

// Issue #4150: drafts belong to the account that wrote them; the refresh that
// learns a different identity must clear them, and only then.
describe('fetchAndCacheUserInfo account changes', () => {
  const DRAFT_KEY = 'mycorrhizal:draft:note-dialog:unassigned';

  async function refreshAs(id: number) {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValueOnce({
        ok: true,
        json: async () => ({ id, username: 'u', is_admin: false }),
      }),
    );
    await fetchAndCacheUserInfo();
  }

  test.each([
    ['a different account', JSON.stringify({ user_id: 1 }), null],
    ['a corrupt cache', '{not json', null],
    ['the same account', JSON.stringify({ user_id: 2 }), 'draft'],
    ['no previous account', null, 'draft'],
  ])('after %s the draft is %s', async (_label, previous, expected) => {
    if (previous !== null) localStorage.setItem(USER_INFO_KEY, previous);
    sessionStorage.setItem(DRAFT_KEY, 'draft');

    await refreshAs(2);

    expect(sessionStorage.getItem(DRAFT_KEY)).toBe(expected);
  });

  // Issue #4129: the current tab is told only when the identity really changed.
  test('announces a changed identity once, not an unchanged refresh', async () => {
    const listener = vi.fn();
    window.addEventListener(USER_INFO_CHANGED_EVENT, listener);
    try {
      await refreshAs(2);
      expect(listener).toHaveBeenCalledTimes(1);
      await refreshAs(2);
      expect(listener).toHaveBeenCalledTimes(1);
    } finally {
      window.removeEventListener(USER_INFO_CHANGED_EVENT, listener);
    }
  });
});

describe('getCachedUserId', () => {
  test('returns the cached numeric id, or null when absent/corrupt/missing', () => {
    localStorage.removeItem(USER_INFO_KEY);
    expect(getCachedUserId()).toBeNull();
    localStorage.setItem(
      USER_INFO_KEY,
      JSON.stringify({ user_id: 9, username: 'u', is_admin: false }),
    );
    expect(getCachedUserId()).toBe(9);
    localStorage.setItem(USER_INFO_KEY, '{not json');
    expect(getCachedUserId()).toBeNull();
    localStorage.setItem(USER_INFO_KEY, JSON.stringify({ user_id: '9' }));
    expect(getCachedUserId()).toBeNull();
  });
});

describe('isAdmin', () => {
  test('is false without cached user info', () => {
    localStorage.removeItem(USER_INFO_KEY);
    expect(isAdmin()).toBe(false);
  });

  test('reads the cached admin flag and treats corrupt cache as non-admin', () => {
    localStorage.setItem(
      USER_INFO_KEY,
      JSON.stringify({ user_id: 1, username: 'u', is_admin: true }),
    );
    expect(isAdmin()).toBe(true);
    localStorage.setItem(
      USER_INFO_KEY,
      JSON.stringify({ user_id: 1, username: 'u', is_admin: false }),
    );
    expect(isAdmin()).toBe(false);
    localStorage.setItem(USER_INFO_KEY, '{not json');
    expect(isAdmin()).toBe(false);
  });
});

describe('logoutAndRedirect', () => {
  test('clears cached user info and every session draft before navigating', async () => {
    const fetchMock = vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => ({ redirect_url: '/idp/logout' }),
    });
    vi.stubGlobal('fetch', fetchMock);
    localStorage.setItem(USER_INFO_KEY, JSON.stringify({ user_id: 1, username: 'u' }));
    sessionStorage.setItem('mycorrhizal:draft:note-dialog:unassigned', '{"content":"draft"}');
    sessionStorage.setItem('unrelated', 'keep');

    const originalLocation = window.location;
    const fakeLocation = { href: '' } as Location;
    Object.defineProperty(window, 'location', { configurable: true, value: fakeLocation });
    try {
      await logoutAndRedirect();
    } finally {
      Object.defineProperty(window, 'location', { configurable: true, value: originalLocation });
    }

    // A provider logout URL is followed verbatim, not replaced by the /login
    // fallback, and the POST carries the session cookie.
    expect(fetchMock).toHaveBeenCalledWith(`${API_BASE_URL}/logout`, {
      method: 'POST',
      credentials: 'include',
      signal: expect.any(AbortSignal),
    });
    expect(localStorage.getItem(USER_INFO_KEY)).toBeNull();
    expect(sessionStorage.getItem('mycorrhizal:draft:note-dialog:unassigned')).toBeNull();
    expect(sessionStorage.getItem('unrelated')).toBe('keep');
    expect(fakeLocation.href).toBe('/idp/logout');
  });

  test('clears local state even when /logout never resolves', async () => {
    vi.useFakeTimers();
    vi.stubGlobal(
      'fetch',
      vi.fn(() => new Promise(() => {})),
    );
    localStorage.setItem(USER_INFO_KEY, JSON.stringify({ user_id: 1, username: 'u' }));
    sessionStorage.setItem('mycorrhizal:draft:note-dialog:unassigned', '{"content":"draft"}');
    const originalLocation = window.location;
    const fakeLocation = { href: '' } as Location;
    Object.defineProperty(window, 'location', { configurable: true, value: fakeLocation });
    const navigation = logoutAndRedirect();
    try {
      await vi.advanceTimersByTimeAsync(5000);
      expect(localStorage.getItem(USER_INFO_KEY)).toBeNull();
      expect(sessionStorage.getItem('mycorrhizal:draft:note-dialog:unassigned')).toBeNull();
      await navigation;
      expect(fakeLocation.href).toBe('/login');
    } finally {
      vi.useRealTimers();
      Object.defineProperty(window, 'location', { configurable: true, value: originalLocation });
    }
  });

  test('times out when /logout sends headers but its body never completes', async () => {
    vi.useFakeTimers();
    const json = vi.fn(() => new Promise(() => {}));
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => ({ ok: true, json })),
    );
    localStorage.setItem(USER_INFO_KEY, JSON.stringify({ user_id: 1, username: 'u' }));
    const originalLocation = window.location;
    const fakeLocation = { href: '' } as Location;
    Object.defineProperty(window, 'location', { configurable: true, value: fakeLocation });
    const navigation = logoutAndRedirect();
    try {
      await vi.advanceTimersByTimeAsync(5000);
      expect(localStorage.getItem(USER_INFO_KEY)).toBeNull();
      await navigation;
      expect(fakeLocation.href).toBe('/login');
    } finally {
      vi.useRealTimers();
      Object.defineProperty(window, 'location', { configurable: true, value: originalLocation });
    }
  });

  test('aborts the unanswered /logout request when the timeout fires', async () => {
    vi.useFakeTimers();
    const fetchMock = vi.fn((_url: string, _init: RequestInit) => new Promise(() => {}));
    vi.stubGlobal('fetch', fetchMock);
    vi.stubGlobal('location', { href: '' });

    const navigation = logoutAndRedirect();
    const signal = fetchMock.mock.calls[0][1].signal as AbortSignal;
    expect(signal.aborted).toBe(false);
    await vi.advanceTimersByTimeAsync(5000);
    await navigation;

    expect(signal.aborted).toBe(true);
  });

  test('leaves no timeout pending once /logout has answered', async () => {
    vi.useFakeTimers();
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce({ ok: true, json: async () => ({}) }));
    vi.stubGlobal('location', { href: '' });

    await logoutAndRedirect();

    expect(vi.getTimerCount()).toBe(0);
  });

  test('falls back to /login when the server returns no redirect URL', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValueOnce({ ok: true, json: async () => ({}) }));
    const originalLocation = window.location;
    const fakeLocation = { href: '' } as Location;
    Object.defineProperty(window, 'location', { configurable: true, value: fakeLocation });
    try {
      await logoutAndRedirect();
    } finally {
      Object.defineProperty(window, 'location', { configurable: true, value: originalLocation });
    }
    expect(fakeLocation.href).toBe('/login');
  });
});

// #2718: a plain signed-out visit must not probe /users/me (a guaranteed 401).
describe('shouldProbeSession', () => {
  afterEach(() => {
    sessionStorage.clear();
    localStorage.clear();
  });

  test('is false for an empty browser', () => {
    expect(shouldProbeSession()).toBe(false);
  });

  test('is true for a browser with a cached user', () => {
    localStorage.setItem(USER_INFO_KEY, JSON.stringify({ user_id: 1 }));
    expect(shouldProbeSession()).toBe(true);
  });

  test('is true once after the SSO round trip, then false again', () => {
    sessionStorage.setItem('oidc_pending', '1');
    expect(shouldProbeSession()).toBe(true);
    expect(shouldProbeSession()).toBe(false);
  });

  test('fails closed when session storage throws and no user is cached', () => {
    vi.stubGlobal('sessionStorage', {
      getItem: vi.fn(() => {
        throw new DOMException('blocked', 'SecurityError');
      }),
      removeItem: vi.fn(),
      clear: vi.fn(),
    });
    expect(shouldProbeSession()).toBe(false);
  });
});

describe('startOidcLogin', () => {
  test('leaves the one-shot hint and navigates to the provider login', () => {
    const fakeLocation = { href: '' };
    vi.stubGlobal('location', fakeLocation);
    startOidcLogin();
    expect(fakeLocation.href).toBe(`${API_BASE_URL}/auth/oidc/login`);
    expect(sessionStorage.getItem('oidc_pending')).toBe('1');
    expect(sessionStorage.getItem('oidc_return_path')).toBeNull();
  });

  // Issue #3748: the return path survives the full-page OIDC round trip.
  test('stores a validated relative return path', () => {
    const fakeLocation = { href: '' };
    vi.stubGlobal('location', fakeLocation);
    startOidcLogin('/device?user_code=ABCD-EFGH');
    expect(fakeLocation.href).toBe(`${API_BASE_URL}/auth/oidc/login`);
    expect(sessionStorage.getItem('oidc_return_path')).toBe('/device?user_code=ABCD-EFGH');
  });

  test('does not store an unsafe return path', () => {
    const fakeLocation = { href: '' };
    vi.stubGlobal('location', fakeLocation);
    startOidcLogin('https://evil.example/device');
    expect(sessionStorage.getItem('oidc_return_path')).toBeNull();
  });

  test('defaults to the current relative browser location', () => {
    const fakeLocation = {
      href: '',
      pathname: '/device',
      search: '?user_code=ABCD-EFGH',
      hash: '#approve',
    };
    vi.stubGlobal('location', fakeLocation);
    startOidcLogin();
    expect(sessionStorage.getItem('oidc_return_path')).toBe('/device?user_code=ABCD-EFGH#approve');
  });

  test('stores the cached user id with the return path for the same account', () => {
    localStorage.setItem(
      USER_INFO_KEY,
      JSON.stringify({ user_id: 7, username: 'a', is_admin: false }),
    );
    vi.stubGlobal('location', { href: '' });
    startOidcLogin('/contacts/5');
    expect(consumeOidcReturnPath()).toBe('/contacts/5');
  });

  test('drops a stored return path when the returned account differs', () => {
    localStorage.setItem(
      USER_INFO_KEY,
      JSON.stringify({ user_id: 7, username: 'a', is_admin: false }),
    );
    vi.stubGlobal('location', { href: '' });
    startOidcLogin('/contacts/5');
    localStorage.setItem(
      USER_INFO_KEY,
      JSON.stringify({ user_id: 8, username: 'b', is_admin: false }),
    );
    expect(consumeOidcReturnPath()).toBe('/');
  });
});

describe('startOidcLogin stale round-trip state', () => {
  test('a root target drops the return path and account of an abandoned attempt', () => {
    vi.stubGlobal('location', { href: '' });
    sessionStorage.setItem('oidc_return_path', '/contacts/5');
    sessionStorage.setItem('oidc_return_user_id', '7');

    startOidcLogin('/');

    expect(sessionStorage.getItem('oidc_return_path')).toBeNull();
    expect(sessionStorage.getItem('oidc_return_user_id')).toBeNull();
  });

  test('with no cached user, a stale account id is not kept for the new path', () => {
    vi.stubGlobal('location', { href: '' });
    sessionStorage.setItem('oidc_return_user_id', '7');

    startOidcLogin('/contacts/5');

    expect(sessionStorage.getItem('oidc_return_path')).toBe('/contacts/5');
    expect(sessionStorage.getItem('oidc_return_user_id')).toBeNull();
  });

  test('consuming removes the stored account id', () => {
    sessionStorage.setItem('oidc_return_path', '/contacts/5');
    sessionStorage.setItem('oidc_return_user_id', '7');

    consumeOidcReturnPath();

    expect(sessionStorage.getItem('oidc_return_user_id')).toBeNull();
  });
});

describe('consumeOidcReturnPath', () => {
  test('returns null when nothing was stored', () => {
    expect(consumeOidcReturnPath()).toBeNull();
  });

  test('returns the validated path at most once', () => {
    sessionStorage.setItem('oidc_return_path', '/device?user_code=ABCD-EFGH');
    expect(consumeOidcReturnPath()).toBe('/device?user_code=ABCD-EFGH');
    expect(consumeOidcReturnPath()).toBeNull();
  });

  test('sanitizes a tampered stored target', () => {
    sessionStorage.setItem('oidc_return_path', 'https://evil.example/device');
    expect(consumeOidcReturnPath()).toBe('/');
  });

  test('fails closed when session storage throws', () => {
    vi.stubGlobal('sessionStorage', {
      getItem: vi.fn(() => {
        throw new DOMException('blocked', 'SecurityError');
      }),
      removeItem: vi.fn(),
    });
    expect(consumeOidcReturnPath()).toBeNull();
  });
});

describe('interactive sign-in clears the cache when /users/me fails', () => {
  test('login2FA clears a previous cached user', async () => {
    localStorage.setItem(
      USER_INFO_KEY,
      JSON.stringify({ user_id: 1, username: 'old', is_admin: true }),
    );
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValueOnce({
          ok: true,
          json: async () => ({ language: 'en' }),
        })
        .mockResolvedValueOnce({ ok: false, status: 500 }),
    );
    await login2FA('123456');
    expect(localStorage.getItem(USER_INFO_KEY)).toBeNull();
  });

  test('loginWithPasskey clears a previous cached user', async () => {
    stubWebAuthn();
    localStorage.setItem(
      USER_INFO_KEY,
      JSON.stringify({ user_id: 1, username: 'old', is_admin: true }),
    );
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValueOnce({ ok: true, json: async () => requestOptionsWire })
        .mockResolvedValueOnce({
          ok: true,
          json: async () => ({ language: 'en' }),
        })
        .mockResolvedValueOnce({ ok: false, status: 500 }),
    );
    await loginWithPasskey();
    expect(localStorage.getItem(USER_INFO_KEY)).toBeNull();
  });

  test('loginWithPasskeyPasswordless clears a previous cached user', async () => {
    stubWebAuthn();
    localStorage.setItem(
      USER_INFO_KEY,
      JSON.stringify({ user_id: 1, username: 'old', is_admin: true }),
    );
    vi.stubGlobal(
      'fetch',
      vi
        .fn()
        .mockResolvedValueOnce({
          ok: true,
          json: async () => ({ ...requestOptionsWire, ceremony_token: 'ceremony-token-1' }),
        })
        .mockResolvedValueOnce({
          ok: true,
          json: async () => ({ language: 'en' }),
        })
        .mockResolvedValueOnce({ ok: false, status: 500 }),
    );
    await loginWithPasskeyPasswordless();
    expect(localStorage.getItem(USER_INFO_KEY)).toBeNull();
  });
});

describe('storage blocked', () => {
  test('getToken, isAuthenticated, isAdmin and fetchAndCacheUserInfo use in-memory storage', async () => {
    const getItem = vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('blocked', 'SecurityError');
    });
    const setItem = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('blocked', 'SecurityError');
    });
    const removeItem = vi.spyOn(Storage.prototype, 'removeItem').mockImplementation(() => {
      throw new DOMException('blocked', 'SecurityError');
    });
    try {
      expect(getToken()).toBeNull();
      expect(isAuthenticated()).toBe(false);
      expect(isAdmin()).toBe(false);

      vi.stubGlobal(
        'fetch',
        vi.fn().mockResolvedValueOnce({
          ok: true,
          json: async () => ({ id: 3, username: 'bob', is_admin: true }),
        }),
      );
      const info = await fetchAndCacheUserInfo();

      expect(info?.user_id).toBe(3);
      expect(getToken()).toBe('cookie-auth');
      expect(isAuthenticated()).toBe(true);
      expect(isAdmin()).toBe(true);
    } finally {
      getItem.mockRestore();
      setItem.mockRestore();
      removeItem.mockRestore();
      // The blocked writes left a user in safeStorage's module-level memory
      // fallback, which `localStorage.removeItem` cannot reach. Clear it so
      // later tests (in shuffled order) start signed out.
      safeStorage.removeItem(USER_INFO_KEY);
    }
  });
});
