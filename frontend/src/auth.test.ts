import { afterEach, describe, expect, test, vi } from 'vitest';
import {
  API_BASE_URL,
  consumeOidcReturnPath,
  fetchAndCacheUserInfo,
  getCachedSelfContactVCardUID,
  isAdmin,
  login2FA,
  loginUser,
  loginWithPasskey,
  loginWithPasskeyPasswordless,
  logoutAndRedirect,
  shouldProbeSession,
  startOidcLogin,
} from './auth';
import { getTimeFormat, setTimeFormat } from './timeFormat';
import { requestOptionsWire, stubWebAuthn, unstubWebAuthn } from './webauthnTestUtils';

afterEach(() => {
  vi.unstubAllGlobals();
  unstubWebAuthn();
  sessionStorage.clear();
  localStorage.removeItem(USER_INFO_KEY);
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
    });
    expect(localStorage.getItem(USER_INFO_KEY)).toBeNull();
    expect(sessionStorage.getItem('mycorrhizal:draft:note-dialog:unassigned')).toBeNull();
    expect(sessionStorage.getItem('unrelated')).toBe('keep');
    expect(fakeLocation.href).toBe('/idp/logout');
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
