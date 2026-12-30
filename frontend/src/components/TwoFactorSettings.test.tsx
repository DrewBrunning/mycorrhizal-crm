import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { SnackbarProvider } from '../context/SnackbarContext';
import { focusAndClick, installClipboard, restoreClipboard } from '../testSupport/clipboard';
import TwoFactorSettings from './TwoFactorSettings';

beforeEach(() => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'test', is_admin: false }),
  );
});

afterEach(() => {
  cleanup();
  restoreClipboard();
  localStorage.clear();
  vi.unstubAllGlobals();
});

type MockResponse = unknown | { body: unknown; ok?: boolean };

function mockFetchByUrl(handlers: Record<string, (init?: RequestInit) => MockResponse>) {
  const entries = Object.entries(handlers);
  if (!entries.some(([pattern]) => pattern.includes('/webauthn/credentials'))) {
    entries.push(['/webauthn/credentials', () => ({ credentials: [] })]);
  }
  const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
    for (const [pattern, respond] of entries) {
      if (url.includes(pattern)) {
        const result = respond(init);
        const body =
          result && typeof result === 'object' && 'body' in result ? result.body : result;
        const ok = result && typeof result === 'object' && 'ok' in result ? !!result.ok : true;
        const text = JSON.stringify(body);
        return { ok, json: async () => body, text: async () => text };
      }
    }
    throw new Error(`unexpected fetch: ${url}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

const tenCodes = Array.from({ length: 10 }, (_, i) => `CODE-${i}-XXXX-YYYY`);

test('shows the enable button when 2FA is disabled', async () => {
  mockFetchByUrl({ '/users/2fa/status': () => ({ enabled: false }) });

  render(
    <SnackbarProvider>
      <TwoFactorSettings />
    </SnackbarProvider>,
  );

  await waitFor(() => expect(screen.getByText('Two-factor authentication')).toBeInTheDocument());
  expect(screen.getByText('Enable two-factor authentication')).toBeInTheDocument();
});

test('runs the enrollment wizard: setup → QR/key → confirm → recovery codes', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => ({ enabled: false }),
    '/users/2fa/setup': () => ({
      secret: 'JBSWY3DPEHPK3PXP',
      otpauth_url: 'otpauth://totp/mycorrhizal:test?secret=JBSWY3DPEHPK3PXP',
    }),
    '/users/2fa/confirm': (init?: RequestInit) => {
      const body = JSON.parse(String(init?.body));
      // The backend rejects a wrong code; only a "valid" one enables 2FA.
      if (body.code !== '123456') {
        return {
          ok: false,
          body: {
            error: {
              code: 'INVALID_INPUT',
              message: 'x',
              details: { reason: 'Invalid code. Please try again.' },
            },
          },
        };
      }
      return { body: { message: 'enabled', recovery_codes: tenCodes } };
    },
  });

  render(
    <SnackbarProvider>
      <TwoFactorSettings />
    </SnackbarProvider>,
  );

  const enable = await screen.findByText('Enable two-factor authentication');
  fireEvent.click(enable);

  // Setup dialog: QR + manual key visible.
  await waitFor(() => expect(screen.getByDisplayValue('JBSWY3DPEHPK3PXP')).toBeInTheDocument());
  // The QR SVG rendered.
  expect(document.querySelector('svg')).not.toBeNull();

  // A wrong code shows an inline error inside the dialog.
  fireEvent.change(screen.getByLabelText('Verification code *'), { target: { value: '000000' } });
  fireEvent.click(screen.getByText('Enable and continue'));
  await waitFor(() =>
    expect(screen.getByText('Invalid code. Please try again.')).toBeInTheDocument(),
  );

  // The correct code confirms and shows the one-time recovery codes.
  fireEvent.change(screen.getByLabelText('Verification code *'), { target: { value: '123456' } });
  fireEvent.click(screen.getByText('Enable and continue'));

  await waitFor(() =>
    expect(screen.getByText('Two-factor authentication enabled.')).toBeInTheDocument(),
  );

  // Recovery codes are shown exactly once.
  await waitFor(() => expect(screen.getByText('Recovery codes')).toBeInTheDocument());
  for (const code of tenCodes) {
    expect(screen.getByText(code)).toBeInTheDocument();
  }
  fireEvent.click(screen.getByText('Done'));
  await waitFor(() => expect(screen.queryByText('Recovery codes')).not.toBeInTheDocument());
});

test('a missing-code setup response opens the proof dialog with a required code field', async () => {
  let setupCalls = 0;
  const fetchMock = mockFetchByUrl({
    '/users/2fa/status': () => ({ enabled: false }),
    '/users/2fa/setup': () => {
      setupCalls += 1;
      if (setupCalls === 1) {
        return {
          ok: false,
          body: {
            error: {
              code: 'MISSING_FIELD',
              message: "Required field 'code' is missing",
              details: { field: 'code' },
            },
          },
        };
      }
      return {
        secret: 'JBSWY3DPEHPK3PXP',
        otpauth_url: 'otpauth://totp/mycorrhizal:test?secret=JBSWY3DPEHPK3PXP',
      };
    },
  });

  render(
    <SnackbarProvider>
      <TwoFactorSettings />
    </SnackbarProvider>,
  );

  fireEvent.click(await screen.findByText('Enable two-factor authentication'));
  expect(await screen.findByText("Verify it's you")).toBeInTheDocument();
  const code = screen.getByLabelText('Verification or recovery code *');
  expect(code).toBeRequired();
  await waitFor(() => expect(code).toHaveFocus());
  fireEvent.change(code, { target: { value: '123456' } });
  fireEvent.click(screen.getByText('Verify and continue'));

  expect(await screen.findByDisplayValue('JBSWY3DPEHPK3PXP')).toBeInTheDocument();
  const setups = fetchMock.mock.calls.filter(([url]) => String(url).includes('/users/2fa/setup'));
  expect(JSON.parse(String(setups[1]?.[1]?.body))).toEqual({ code: '123456' });
});

test('shows the enabled state with disable and regenerate buttons', async () => {
  mockFetchByUrl({ '/users/2fa/status': () => ({ enabled: true }) });

  render(
    <SnackbarProvider>
      <TwoFactorSettings />
    </SnackbarProvider>,
  );

  await waitFor(() =>
    expect(screen.getByText(/Two-factor authentication is enabled/)).toBeInTheDocument(),
  );
  expect(screen.getByText('Disable')).toBeInTheDocument();
  expect(screen.getByText('Regenerate recovery codes')).toBeInTheDocument();
});

test('disables 2FA after confirming with a code', async () => {
  let status: { enabled: boolean } = { enabled: true };
  mockFetchByUrl({
    '/users/2fa/status': () => status,
    '/users/2fa/disable': () => {
      status = { enabled: false };
      return { message: 'disabled' };
    },
  });

  render(
    <SnackbarProvider>
      <TwoFactorSettings />
    </SnackbarProvider>,
  );

  fireEvent.click(await screen.findByText('Disable'));

  await waitFor(() => expect(screen.getByText(/Enter a current code/)).toBeInTheDocument());
  fireEvent.change(screen.getByLabelText('Verification code *'), { target: { value: '123456' } });
  fireEvent.click(screen.getByText('Confirm'));

  await waitFor(() =>
    expect(screen.getByText('Two-factor authentication disabled.')).toBeInTheDocument(),
  );
  await waitFor(() =>
    expect(screen.getByText('Enable two-factor authentication')).toBeInTheDocument(),
  );
});

test('regenerates recovery codes after confirming with a code', async () => {
  const freshCodes = ['FRESH-AAAA-BBBB', 'FRESH-CCCC-DDDD'];
  mockFetchByUrl({
    '/users/2fa/status': () => ({ enabled: true }),
    '/users/2fa/recovery-codes/regenerate': () => ({ recovery_codes: freshCodes }),
  });

  render(
    <SnackbarProvider>
      <TwoFactorSettings />
    </SnackbarProvider>,
  );

  fireEvent.click(await screen.findByText('Regenerate recovery codes'));

  await waitFor(() => expect(screen.getByText(/Enter a current code/)).toBeInTheDocument());
  fireEvent.change(screen.getByLabelText('Verification code *'), { target: { value: '654321' } });
  fireEvent.click(screen.getByText('Confirm'));

  await waitFor(() => expect(screen.getByText('Recovery codes')).toBeInTheDocument());
  for (const code of freshCodes) {
    expect(screen.getByText(code)).toBeInTheDocument();
  }
});

// Issue #4121: a failed status read used to leave enabled=null and render the
// enabled branch (badge + Disable/Regenerate) over an unknown state.
test('a failed status load shows an error with Retry, never the enabled badge', async () => {
  let fail = true;
  mockFetchByUrl({
    '/users/2fa/status': () =>
      fail
        ? { ok: false, body: { error: { code: 'INTERNAL_ERROR', message: 'status down' } } }
        : { enabled: false },
  });

  render(
    <SnackbarProvider>
      <TwoFactorSettings />
    </SnackbarProvider>,
  );

  expect(await screen.findByText('Retry')).toBeInTheDocument();
  expect(
    screen.getByText("We couldn't load your two-factor settings. Please try again."),
  ).toBeInTheDocument();
  expect(screen.queryByText(/Two-factor authentication is enabled/)).not.toBeInTheDocument();
  expect(screen.queryByText('Disable')).not.toBeInTheDocument();

  fail = false;
  fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
  expect(await screen.findByText('Enable two-factor authentication')).toBeInTheDocument();
  expect(screen.queryByText('Retry')).not.toBeInTheDocument();
});

test('reloads on mycorrhizal:second-factor-changed and demands proof after a passkey is added', async () => {
  let passkeys: Array<{ id: string; name: string; created_at: string }> = [];
  const fetchMock = mockFetchByUrl({
    '/users/2fa/status': () => ({ enabled: false }),
    '/webauthn/credentials': () => ({ credentials: passkeys }),
  });

  render(
    <SnackbarProvider>
      <TwoFactorSettings />
    </SnackbarProvider>,
  );

  const enable = await screen.findByText('Enable two-factor authentication');
  const credentialCalls = () =>
    fetchMock.mock.calls.filter(([url]) => String(url).includes('/webauthn/credentials')).length;
  await waitFor(() => expect(credentialCalls()).toBe(1));

  passkeys = [{ id: 'p1', name: 'Laptop', created_at: '2026-01-01T00:00:00Z' }];
  act(() => {
    window.dispatchEvent(new Event('mycorrhizal:second-factor-changed'));
  });
  await waitFor(() => expect(credentialCalls()).toBe(2));

  fireEvent.click(enable);
  expect(await screen.findByText("Verify it's you")).toBeInTheDocument();
  expect(screen.getByLabelText('Verification or recovery code *')).toBeInTheDocument();
  // No setup request went out without the required proof.
  expect(fetchMock.mock.calls.some(([url]) => String(url).includes('/users/2fa/setup'))).toBe(
    false,
  );
});

// Issue #2920: the disable path used `err instanceof Error && err.message ?
// err.message : …`, so a dropped connection showed "Failed to fetch".
test('a network failure while disabling shows the localized network message', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => ({ enabled: true }),
    '/users/2fa/disable': () => {
      throw new TypeError('Failed to fetch');
    },
  });

  render(
    <SnackbarProvider>
      <TwoFactorSettings />
    </SnackbarProvider>,
  );

  fireEvent.click(await screen.findByText('Disable'));
  await waitFor(() => expect(screen.getByText(/Enter a current code/)).toBeInTheDocument());
  fireEvent.change(screen.getByLabelText('Verification code *'), { target: { value: '123456' } });
  fireEvent.click(screen.getByText('Confirm'));

  expect(
    await screen.findByText("Couldn't reach the server. Check your connection and try again."),
  ).toBeInTheDocument();
  expect(screen.queryByText(/Failed to fetch/)).not.toBeInTheDocument();
});

async function regenerateCodes() {
  mockFetchByUrl({
    '/users/2fa/status': () => ({ enabled: true }),
    '/users/2fa/recovery-codes/regenerate': () => ({ recovery_codes: ['AAAA-1111', 'BBBB-2222'] }),
  });
  render(
    <SnackbarProvider>
      <TwoFactorSettings />
    </SnackbarProvider>,
  );
  fireEvent.click(await screen.findByText('Regenerate recovery codes'));
  fireEvent.change(await screen.findByLabelText('Verification code *'), {
    target: { value: '654321' },
  });
  fireEvent.click(screen.getByText('Confirm'));
}

// --- copy feedback (issue #4436) --------------------------------------------

test.each(['working', 'unavailable', 'denied'] as const)(
  'recovery codes are copied and confirmed when the clipboard is %s',
  async (mode) => {
    const copied = installClipboard(mode);
    await regenerateCodes();
    focusAndClick(await screen.findByRole('button', { name: 'Copy all codes' }));

    expect(await screen.findByRole('button', { name: 'Copied!' })).toBeInTheDocument();
    expect(copied).toEqual(['AAAA-1111\nBBBB-2222']);
    expect(screen.queryByText("Couldn't copy to clipboard")).not.toBeInTheDocument();
  },
);

test('recovery codes that cannot be copied show an error, never "Copied!"', async () => {
  const copied = installClipboard('broken');
  await regenerateCodes();
  focusAndClick(await screen.findByRole('button', { name: 'Copy all codes' }));

  expect(await screen.findByText("Couldn't copy to clipboard")).toBeInTheDocument();
  expect(screen.queryByText('Copied!')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Copied!' })).not.toBeInTheDocument();
  expect(copied).toEqual([]);
});
