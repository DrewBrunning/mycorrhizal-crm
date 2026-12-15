import { afterEach, describe, expect, test, vi } from 'vitest';
import { safeReturnPath } from './returnPath';

// Issue #3748: post-login return paths must be relative, same-origin paths.
describe('safeReturnPath', () => {
  afterEach(() => vi.unstubAllGlobals());

  test.each([
    ['/device?user_code=ABCD-EFGH', '/device?user_code=ABCD-EFGH'],
    ['/contacts/1#notes', '/contacts/1#notes'],
    ['/', '/'],
  ])('keeps the relative path %s', (input, expected) => {
    expect(safeReturnPath(input)).toBe(expected);
  });

  test('falls back to the dashboard for the login page itself', () => {
    expect(safeReturnPath('/login')).toBe('/');
    expect(safeReturnPath('/login?error=oidc_denied')).toBe('/');
  });

  test.each([
    'https://evil.example/device',
    'http://localhost/device',
    'https://app.invalid/device',
    '//evil.example/device',
    '/\\evil.example/device',
    '\\\\evil.example/device',
    'javascript:alert(1)',
    'device?user_code=ABCD-EFGH',
    '/device\nLocation: https://evil.example',
    '',
    null,
    undefined,
  ])('rejects the unsafe target %s', (input) => {
    expect(safeReturnPath(input)).toBe('/');
  });

  test('falls back when URL parsing throws', () => {
    vi.stubGlobal(
      'URL',
      class {
        constructor() {
          throw new TypeError('bad URL');
        }
      },
    );
    expect(safeReturnPath('/device')).toBe('/');
  });

  test('falls back when parsing leaves the app origin', () => {
    vi.stubGlobal(
      'URL',
      class {
        origin = 'https://evil.example';
        pathname = '/device';
        search = '';
        hash = '';
      },
    );
    expect(safeReturnPath('/device')).toBe('/');
  });
});
