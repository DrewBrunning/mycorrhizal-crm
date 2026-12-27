import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router';
import { afterEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { logoutAndRedirect } from '../auth';
import { SnackbarProvider } from '../context/SnackbarContext';
import de from '../i18n/locales/de.json';
import en from '../i18n/locales/en.json';
import es from '../i18n/locales/es.json';
import fr from '../i18n/locales/fr.json';
import it from '../i18n/locales/it.json';
import nl from '../i18n/locales/nl.json';
import {
  cancelledError,
  requestOptionsWire,
  stubWebAuthn,
  unstubWebAuthn,
} from '../webauthnTestUtils';
import DeleteAccountSettings from './DeleteAccountSettings';

vi.mock('../auth', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../auth')>();
  return {
    ...actual,
    logoutAndRedirect: vi.fn(),
  };
});

const logoutAndRedirectMock = vi.mocked(logoutAndRedirect);

afterEach(() => {
  cleanup();
  unstubWebAuthn();
  vi.unstubAllGlobals();
  vi.clearAllMocks();
});

function jsonResponse(body: unknown, status = 200) {
  return {
    ok: status >= 200 && status < 300,
    status,
    text: async () => JSON.stringify(body),
    json: async () => body,
  };
}

function mockFetchByUrl(
  handlers: Record<string, (init?: RequestInit) => ReturnType<typeof jsonResponse>>,
) {
  vi.stubGlobal(
    'fetch',
    vi.fn(async (url: string, init?: RequestInit) => {
      for (const [pattern, respond] of Object.entries(handlers)) {
        if (url.includes(pattern)) {
          return respond(init);
        }
      }
      if (url.includes('/webauthn/credentials')) {
        return jsonResponse({ credentials: [] });
      }
      throw new Error(`unexpected fetch: ${url}`);
    }),
  );
}

function LocationProbe() {
  return <output data-testid="location">{useLocation().search}</output>;
}

function renderComponent(path = '/settings/account') {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <SnackbarProvider>
        <DeleteAccountSettings />
        <LocationProbe />
      </SnackbarProvider>
    </MemoryRouter>,
  );
}

test('the confirm button stays disabled until a password is entered', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  const confirmButton = await screen.findByText('Permanently delete my account');
  expect(confirmButton.closest('button')).toBeDisabled();

  fireEvent.change(screen.getByLabelText('Current password *'), {
    target: { value: 'my-password' },
  });
  expect(confirmButton.closest('button')).not.toBeDisabled();
});

test('shows a TOTP field only when the account has 2FA enabled, and it accepts input', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: true }),
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  const totpField = await screen.findByLabelText('Verification or recovery code *');
  fireEvent.change(totpField, { target: { value: '123456' } });
  expect(totpField).toHaveValue('123456');
});

test('cancel closes the dialog and clears the entered password', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  fireEvent.change(await screen.findByLabelText('Current password *'), {
    target: { value: 'my-password' },
  });
  fireEvent.click(screen.getByText('Cancel'));

  await waitFor(() =>
    expect(screen.queryByLabelText('Current password *')).not.toBeInTheDocument(),
  );

  fireEvent.click(screen.getByText('Delete my account'));
  expect(await screen.findByLabelText('Current password *')).toHaveValue('');
});

test('escape closes the dialog without submitting', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  const passwordField = await screen.findByLabelText('Current password *');
  fireEvent.keyDown(passwordField, { key: 'Escape', code: 'Escape' });

  await waitFor(() =>
    expect(screen.queryByLabelText('Current password *')).not.toBeInTheDocument(),
  );
});

test('a plain rejection (e.g. wrong password) shows the error message inline', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
    '/account': () =>
      jsonResponse(
        {
          error: {
            code: 'INVALID_INPUT',
            message: 'Current password is incorrect',
          },
        },
        400,
      ),
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  fireEvent.change(await screen.findByLabelText('Current password *'), {
    target: { value: 'wrong-password' },
  });
  fireEvent.click(screen.getByText('Permanently delete my account'));

  await screen.findByText('Current password is incorrect');
  expect(logoutAndRedirectMock).not.toHaveBeenCalled();
});

test('does not show a TOTP field when 2FA is disabled', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  await screen.findByLabelText('Current password *');
  expect(screen.queryByLabelText('Verification or recovery code *')).not.toBeInTheDocument();
});

test('a 409 with candidates renders a promotion picker; picking one and resubmitting succeeds', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
    '/account': (init?: RequestInit) => {
      const body = JSON.parse(String(init?.body));
      if (body.promote_user_id === undefined) {
        return jsonResponse(
          {
            error: {
              code: 'CONFLICT',
              message: 'choose someone',
              details: { candidates: [{ id: 2, username: 'alice' }] },
            },
          },
          409,
        );
      }
      return jsonResponse({
        message: 'Your account and all its data have been deleted.',
      });
    },
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  fireEvent.change(await screen.findByLabelText('Current password *'), {
    target: { value: 'my-password' },
  });
  fireEvent.click(screen.getByText('Permanently delete my account'));

  await screen.findByText(/You are the only admin/);
  expect(screen.getByText('Permanently delete my account').closest('button')).toBeDisabled();

  // MUI Select renders a hidden combobox trigger keyed by its label id.
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Promote to admin' }));
  fireEvent.click(await screen.findByRole('option', { name: 'alice' }));

  fireEvent.click(screen.getByText('Permanently delete my account'));

  await waitFor(() => expect(logoutAndRedirectMock).toHaveBeenCalledTimes(1));
});

const newCodeHelpText =
  'Your last code has been used. Enter a new one from your authenticator app.';

function twoFactorPromotionResponse() {
  return jsonResponse(
    {
      error: {
        code: 'CONFLICT',
        message: 'choose someone',
        details: {
          candidates: [
            { id: 2, username: 'alice' },
            { id: 3, username: 'bob' },
          ],
        },
      },
    },
    409,
  );
}

async function submitTwoFactorPromotionError() {
  fireEvent.click(screen.getByText('Delete my account'));
  fireEvent.change(await screen.findByLabelText('Current password *'), {
    target: { value: 'my-password' },
  });
  fireEvent.change(await screen.findByLabelText('Verification or recovery code *'), {
    target: { value: '123456' },
  });
  fireEvent.click(screen.getByText('Permanently delete my account'));
  await screen.findByText(/You are the only admin/);
}

async function chooseAdmin(username: string) {
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Promote to admin' }));
  fireEvent.click(await screen.findByRole('option', { name: username }));
}

test('TC1: a 409 with two-factor on clears the used code, keeps the password, and asks for a new code', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: true }),
    '/account': () => twoFactorPromotionResponse(),
  });
  renderComponent();

  await submitTwoFactorPromotionError();

  expect(screen.getByLabelText('Current password *')).toHaveValue('my-password');
  expect(screen.getByLabelText('Verification or recovery code *')).toHaveValue('');
  expect(screen.getByText(newCodeHelpText)).toBeInTheDocument();
  expect(
    screen.queryByText('6-digit code from your authenticator app, or a recovery code.'),
  ).not.toBeInTheDocument();
  // Focus moves to the cleared field so its help text is announced.
  await waitFor(() =>
    expect(screen.getByLabelText('Verification or recovery code *')).toHaveFocus(),
  );
  expect(screen.getByLabelText('Verification or recovery code *')).toHaveAccessibleDescription(
    newCodeHelpText,
  );
});

test('TC2: after the 409 the delete button waits for a new code once an admin is chosen', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: true }),
    '/account': () => twoFactorPromotionResponse(),
  });
  renderComponent();

  await submitTwoFactorPromotionError();
  await chooseAdmin('alice');

  expect(screen.getByText('Permanently delete my account').closest('button')).toBeDisabled();

  fireEvent.change(screen.getByLabelText('Verification or recovery code *'), {
    target: { value: '654321' },
  });
  expect(screen.getByText('Permanently delete my account').closest('button')).not.toBeDisabled();
});

test('TC3: the new code, password, and chosen admin are sent after the 409', async () => {
  const bodies: Array<Record<string, unknown>> = [];
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: true }),
    '/account': (init?: RequestInit) => {
      const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
      bodies.push(body);
      if (body.promote_user_id === undefined) {
        return twoFactorPromotionResponse();
      }
      return jsonResponse({
        message: 'Your account and all its data have been deleted.',
      });
    },
  });
  renderComponent();

  await submitTwoFactorPromotionError();
  await chooseAdmin('alice');
  fireEvent.change(screen.getByLabelText('Verification or recovery code *'), {
    target: { value: '654321' },
  });
  fireEvent.click(screen.getByText('Permanently delete my account'));

  await waitFor(() => expect(logoutAndRedirectMock).toHaveBeenCalledTimes(1));
  expect(bodies).toEqual([
    { current_password: 'my-password', totp_code: '123456' },
    {
      current_password: 'my-password',
      totp_code: '654321',
      promote_user_id: 2,
    },
  ]);
});

test('TC4: without two-factor there is no code field or new-code text, and choosing an admin is enough', async () => {
  const bodies: Array<Record<string, unknown>> = [];
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
    '/account': (init?: RequestInit) => {
      const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
      bodies.push(body);
      if (body.promote_user_id === undefined) {
        return jsonResponse(
          {
            error: {
              code: 'CONFLICT',
              message: 'choose someone',
              details: {
                candidates: [
                  { id: 2, username: 'alice' },
                  { id: 3, username: 'bob' },
                ],
              },
            },
          },
          409,
        );
      }
      return jsonResponse({
        message: 'Your account and all its data have been deleted.',
      });
    },
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  fireEvent.change(await screen.findByLabelText('Current password *'), {
    target: { value: 'my-password' },
  });
  fireEvent.click(screen.getByText('Permanently delete my account'));
  await screen.findByText(/You are the only admin/);

  expect(screen.queryByLabelText('Verification or recovery code *')).not.toBeInTheDocument();
  expect(screen.queryByText(newCodeHelpText)).not.toBeInTheDocument();

  await chooseAdmin('alice');
  expect(screen.getByText('Permanently delete my account').closest('button')).not.toBeDisabled();
  fireEvent.click(screen.getByText('Permanently delete my account'));

  await waitFor(() => expect(logoutAndRedirectMock).toHaveBeenCalledTimes(1));
  expect(bodies).toEqual([
    { current_password: 'my-password' },
    { current_password: 'my-password', promote_user_id: 2 },
  ]);
});

test('TC5: a rejected new code shows the error and keeps the picker and chosen admin', async () => {
  let calls = 0;
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: true }),
    '/account': () => {
      calls += 1;
      if (calls === 1) {
        return twoFactorPromotionResponse();
      }
      return jsonResponse(
        {
          error: {
            code: 'INVALID_INPUT',
            message: 'Invalid verification code',
          },
        },
        400,
      );
    },
  });
  renderComponent();

  await submitTwoFactorPromotionError();
  await chooseAdmin('alice');
  fireEvent.change(screen.getByLabelText('Verification or recovery code *'), {
    target: { value: '999999' },
  });
  fireEvent.click(screen.getByText('Permanently delete my account'));

  await screen.findByText('Invalid verification code');
  expect(screen.getByText(/You are the only admin/)).toBeInTheDocument();
  expect(screen.getByRole('combobox', { name: 'Promote to admin' })).toHaveTextContent('alice');
  expect(screen.getByLabelText('Verification or recovery code *')).toHaveValue('999999');
  expect(logoutAndRedirectMock).not.toHaveBeenCalled();
});

async function submitTwiceWithSecondCandidates(
  second: Array<{ id: number; username: string }>,
  bodies: Array<Record<string, unknown>>,
) {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: true }),
    '/account': (init?: RequestInit) => {
      bodies.push(JSON.parse(String(init?.body)) as Record<string, unknown>);
      if (bodies.length === 1) {
        return twoFactorPromotionResponse();
      }
      if (bodies.length === 2) {
        return jsonResponse(
          {
            error: {
              code: 'CONFLICT',
              message: 'choose someone',
              details: { candidates: second },
            },
          },
          409,
        );
      }
      return jsonResponse({
        message: 'Your account and all its data have been deleted.',
      });
    },
  });
  renderComponent();

  await submitTwoFactorPromotionError();
  await chooseAdmin('alice');
  const codeField = screen.getByLabelText('Verification or recovery code *');
  fireEvent.change(codeField, { target: { value: '654321' } });
  const submit = screen.getByRole('button', {
    name: 'Permanently delete my account',
  });
  submit.focus();
  fireEvent.click(submit);
  await waitFor(() => expect(codeField).toHaveValue(''));
  await waitFor(() => expect(codeField).toHaveFocus());
  fireEvent.change(codeField, { target: { value: '111111' } });
}

test('a second 409 drops a chosen admin who is no longer a candidate', async () => {
  const bodies: Array<Record<string, unknown>> = [];
  await submitTwiceWithSecondCandidates([{ id: 3, username: 'bob' }], bodies);

  const submit = screen.getByRole('button', {
    name: 'Permanently delete my account',
  });
  expect(submit).toBeDisabled();

  await chooseAdmin('bob');
  fireEvent.click(submit);

  await waitFor(() => expect(logoutAndRedirectMock).toHaveBeenCalledTimes(1));
  expect(bodies[2]).toEqual({
    current_password: 'my-password',
    totp_code: '111111',
    promote_user_id: 3,
  });
});

test('a second 409 keeps a chosen admin who is still a candidate', async () => {
  await submitTwiceWithSecondCandidates([{ id: 2, username: 'alice' }], []);

  expect(screen.getByRole('combobox', { name: 'Promote to admin' })).toHaveTextContent('alice');
  expect(screen.getByRole('button', { name: 'Permanently delete my account' })).not.toBeDisabled();
});

test('TC6: cancelling after the 409 and reopening resets the fields, picker, and help text', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: true }),
    '/account': () => twoFactorPromotionResponse(),
  });
  renderComponent();

  await submitTwoFactorPromotionError();
  fireEvent.click(screen.getByText('Cancel'));
  await waitFor(() =>
    expect(screen.queryByLabelText('Current password *')).not.toBeInTheDocument(),
  );

  fireEvent.click(screen.getByText('Delete my account'));
  expect(await screen.findByLabelText('Current password *')).toHaveValue('');
  expect(screen.getByLabelText('Verification or recovery code *')).toHaveValue('');
  expect(screen.queryByText(/You are the only admin/)).not.toBeInTheDocument();
  expect(
    screen.getByText('6-digit code from your authenticator app, or a recovery code.'),
  ).toBeInTheDocument();
  expect(screen.queryByText(newCodeHelpText)).not.toBeInTheDocument();
});

test('TC7: en has the used-code help text', () => {
  expect(en.settings.deleteAccount.totpCodeAgain).toBe(newCodeHelpText);
});

test.each([
  ['de', de],
  ['es', es],
  ['fr', fr],
  ['it', it],
  ['nl', nl],
])('TC7: %s has a translated used-code help text', (_locale, translations) => {
  const text: unknown = translations.settings.deleteAccount.totpCodeAgain;
  expect(typeof text).toBe('string');
  expect(text).not.toBe('');
  expect(text).not.toBe(en.settings.deleteAccount.totpCodeAgain);
});

// Issue #4028: an account created by OIDC sign-in has no password and confirms
// by signing in at the provider again.
function mockPasswordless(extra: Parameters<typeof mockFetchByUrl>[0] = {}) {
  mockFetchByUrl({
    ...extra,
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
    '/users/me': () => jsonResponse({ id: 1, has_password: false }),
    '/auth/oidc/config': () => jsonResponse({ enabled: true, provider_name: 'Authelia' }),
  });
}

test('a password-less account is sent to the provider instead of asked for a password', async () => {
  const assign = vi.fn();
  vi.stubGlobal('location', { ...window.location, assign });
  const start = vi.fn(() => jsonResponse({ authorization_url: 'https://idp.example/auth?x=1' }));
  mockPasswordless({ '/account/reauth/oidc': start });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  const signIn = await screen.findByRole('button', {
    name: 'Sign in again with Authelia',
  });
  expect(screen.queryByLabelText('Current password *')).not.toBeInTheDocument();
  expect(screen.getByText('Permanently delete my account').closest('button')).toBeDisabled();

  fireEvent.click(signIn);
  await waitFor(() => expect(assign).toHaveBeenCalledWith('https://idp.example/auth?x=1'));
  expect(start).toHaveBeenCalledWith(expect.objectContaining({ method: 'POST', body: '{}' }));
});

test('a failure to start the sign-in is shown', async () => {
  mockPasswordless({
    '/account/reauth/oidc': () => jsonResponse({ error: { message: 'Too many requests' } }, 429),
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  fireEvent.click(await screen.findByRole('button', { name: 'Sign in again with Authelia' }));
  expect(await screen.findByText('Too many requests')).toBeInTheDocument();
});

test('returning from a successful sign-in reopens the dialog and deletes without a password', async () => {
  const del = vi.fn((_init?: RequestInit) => jsonResponse({ message: 'ok' }));
  mockPasswordless({ '/account': del });
  renderComponent('/settings/account?oidc_reauth=ok');

  expect(await screen.findByText(/Your identity is confirmed/)).toBeInTheDocument();
  expect(screen.getByTestId('location')).toHaveTextContent('');
  const confirm = screen
    .getByText('Permanently delete my account')
    .closest('button') as HTMLButtonElement;
  await waitFor(() => expect(confirm).not.toBeDisabled());
  fireEvent.click(confirm);

  await waitFor(() => expect(logoutAndRedirectMock).toHaveBeenCalled());
  expect(del.mock.calls[0]?.[0]).toMatchObject({
    method: 'DELETE',
    body: '{}',
  });
});

test('returning from a failed sign-in says so and offers to try again', async () => {
  mockPasswordless();
  renderComponent('/settings/account?oidc_reauth=failed');

  expect(await screen.findByText(/sign-in could not be confirmed/i)).toBeInTheDocument();
  expect(
    await screen.findByRole('button', { name: 'Sign in again with Authelia' }),
  ).toBeInTheDocument();
});

test('an expired confirmation asks for a new sign-in', async () => {
  mockPasswordless({
    '/account': () =>
      jsonResponse(
        {
          error: {
            message: 'missing',
            details: { field: 'oidc_reauth_proof' },
          },
        },
        400,
      ),
  });
  renderComponent('/settings/account?oidc_reauth=ok');

  const confirm = (await screen.findByText('Permanently delete my account')).closest(
    'button',
  ) as HTMLButtonElement;
  await waitFor(() => expect(confirm).not.toBeDisabled());
  fireEvent.click(confirm);

  expect(await screen.findByText(/confirmation has expired/i)).toBeInTheDocument();
  expect(screen.getByRole('button', { name: 'Sign in again with Authelia' })).toBeInTheDocument();
  expect(confirm).toBeDisabled();
});

// Issue #4023: the submit button is disabled while the request runs, which
// drops focus in a browser (jsdom does not blur it). Each outcome must place
// focus on a control to act on next.
function errorResponse(status: number, details?: Record<string, unknown>) {
  return jsonResponse({ error: { message: 'Rejected', details } }, status);
}

async function submitWithPassword(totp: boolean) {
  fireEvent.click(screen.getByText('Delete my account'));
  fireEvent.change(await screen.findByLabelText('Current password *'), {
    target: { value: 'my-password' },
  });
  if (totp) {
    fireEvent.change(await screen.findByLabelText('Verification or recovery code *'), {
      target: { value: '123456' },
    });
  }
  fireEvent.click(screen.getByRole('button', { name: 'Permanently delete my account' }));
}

test('a promotion 409 without two-factor focuses the admin picker', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
    '/account': () => twoFactorPromotionResponse(),
  });
  renderComponent();

  await submitWithPassword(false);

  await waitFor(() =>
    expect(screen.getByRole('combobox', { name: 'Promote to admin' })).toHaveFocus(),
  );
});

test.each([
  ['current_password', 'Current password *'],
  ['totp_code', 'Verification or recovery code *'],
])('a rejected %s focuses its field', async (field, label) => {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: true }),
    '/account': () => errorResponse(400, { field, reason: 'Rejected' }),
  });
  renderComponent();

  await submitWithPassword(true);

  await screen.findByText('Rejected');
  await waitFor(() => expect(screen.getByLabelText(label)).toHaveFocus());
});

test('an error that names no field focuses the delete button to retry', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
    '/account': () => errorResponse(500),
  });
  renderComponent();

  await submitWithPassword(false);

  await screen.findByText('Rejected');
  await waitFor(() =>
    expect(screen.getByRole('button', { name: 'Permanently delete my account' })).toHaveFocus(),
  );
});

test('an expired confirmation focuses the sign-in button', async () => {
  mockPasswordless({
    '/account': () => errorResponse(400, { field: 'oidc_reauth_proof' }),
  });
  renderComponent('/settings/account?oidc_reauth=ok');

  const confirm = await screen.findByRole('button', { name: 'Permanently delete my account' });
  await waitFor(() => expect(confirm).not.toBeDisabled());
  fireEvent.click(confirm);

  await screen.findByText(/confirmation has expired/i);
  await waitFor(() =>
    expect(screen.getByRole('button', { name: 'Sign in again with Authelia' })).toHaveFocus(),
  );
});

test('a failure to start the sign-in returns focus to the sign-in button', async () => {
  mockPasswordless({ '/account/reauth/oidc': () => errorResponse(429) });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  const signIn = await screen.findByRole('button', { name: 'Sign in again with Authelia' });
  fireEvent.click(signIn);

  await screen.findByText('Rejected');
  await waitFor(() => expect(signIn).toHaveFocus());
});

test('a request that never gets a response focuses the delete button to retry', async () => {
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
    '/account': () => {
      throw new TypeError('Failed to fetch');
    },
  });
  renderComponent();

  await submitWithPassword(false);

  await waitFor(() =>
    expect(screen.getByRole('button', { name: 'Permanently delete my account' })).toHaveFocus(),
  );
});

// Issue #4069: a passkey-only account still has a second factor, so the dialog
// must show the second-factor step, accept a recovery code, and offer a
// passkey assertion.
const passkey = { id: 'p1', name: 'Phone', created_at: '2026-01-01T00:00:00Z' };

test('passkey-only account: shows the second-factor step and can delete with a passkey assertion', async () => {
  stubWebAuthn();
  const bodies: Array<Record<string, unknown>> = [];
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
    '/webauthn/credentials': () => jsonResponse({ credentials: [passkey] }),
    '/webauthn/assert/begin': () => jsonResponse(requestOptionsWire),
    '/account': (init) => {
      bodies.push(JSON.parse(String(init?.body)) as Record<string, unknown>);
      return jsonResponse({ message: 'Your account and all its data have been deleted.' });
    },
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  expect(await screen.findByLabelText('Verification or recovery code *')).toBeInTheDocument();
  expect(
    screen.getByText('6-digit code from your authenticator app, or a recovery code.'),
  ).toBeInTheDocument();
  const passkeyButton = await screen.findByRole('button', {
    name: 'Verify with a passkey instead',
  });
  fireEvent.change(screen.getByLabelText('Current password *'), {
    target: { value: 'my-password' },
  });
  fireEvent.click(passkeyButton);

  await waitFor(() => expect(logoutAndRedirectMock).toHaveBeenCalledTimes(1));
  expect(bodies[0]).toMatchObject({
    current_password: 'my-password',
    assertion: { id: 'cred-id' },
  });
  expect(bodies[0]).not.toHaveProperty('totp_code');
});

test('passkey-only account: a recovery code is accepted as the second-factor proof', async () => {
  const bodies: Array<Record<string, unknown>> = [];
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
    '/webauthn/credentials': () => jsonResponse({ credentials: [passkey] }),
    '/account': (init) => {
      bodies.push(JSON.parse(String(init?.body)) as Record<string, unknown>);
      return jsonResponse({ message: 'Your account and all its data have been deleted.' });
    },
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  fireEvent.change(await screen.findByLabelText('Current password *'), {
    target: { value: 'my-password' },
  });
  fireEvent.change(await screen.findByLabelText('Verification or recovery code *'), {
    target: { value: 'AAAAA-BBBBB-CCCCC' },
  });
  fireEvent.click(screen.getByRole('button', { name: 'Permanently delete my account' }));

  await waitFor(() => expect(logoutAndRedirectMock).toHaveBeenCalledTimes(1));
  expect(bodies[0]).toEqual({
    current_password: 'my-password',
    totp_code: 'AAAAA-BBBBB-CCCCC',
  });
});

test('passkey-only account: a cancelled passkey prompt shows the cancelled message and refocuses', async () => {
  stubWebAuthn({
    get: () => {
      throw cancelledError();
    },
  });
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
    '/users/me': () => jsonResponse({ id: 1, has_password: true }),
    '/webauthn/credentials': () => jsonResponse({ credentials: [passkey] }),
    '/webauthn/assert/begin': () => jsonResponse(requestOptionsWire),
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  fireEvent.change(await screen.findByLabelText('Current password *'), {
    target: { value: 'my-password' },
  });
  const passkeyButton = await screen.findByRole('button', {
    name: 'Verify with a passkey instead',
  });
  fireEvent.click(passkeyButton);

  await screen.findByText('The passkey prompt was cancelled or timed out.');
  await waitFor(() => expect(passkeyButton).toHaveFocus());
});

test('passkey-only account: a failed passkey prompt shows the fallback error', async () => {
  stubWebAuthn({
    get: () => {
      throw new Error('passkey failed');
    },
  });
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
    '/users/me': () => jsonResponse({ id: 1, has_password: true }),
    '/webauthn/credentials': () => jsonResponse({ credentials: [passkey] }),
    '/webauthn/assert/begin': () => jsonResponse(requestOptionsWire),
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  fireEvent.change(await screen.findByLabelText('Current password *'), {
    target: { value: 'my-password' },
  });
  fireEvent.click(await screen.findByRole('button', { name: 'Verify with a passkey instead' }));

  await screen.findByText("We couldn't delete your account. Please try again.");
});

test('passwordless account with a passkey keeps the passkey option disabled until confirmed', async () => {
  stubWebAuthn();
  mockPasswordless({
    '/webauthn/credentials': () => jsonResponse({ credentials: [passkey] }),
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  const passkeyButton = await screen.findByRole('button', {
    name: 'Verify with a passkey instead',
  });
  expect(passkeyButton).toBeDisabled();
});

// Issue #4121: the status read is no longer fire-and-forget at mount. When it
// fails the code field is optional and never blocks deletion; the server still
// enforces the proof, and a missing-code rejection then makes it required.
test('a failed status read shows an optional code field and sends totp_code when filled', async () => {
  const bodies: Array<Record<string, unknown>> = [];
  mockFetchByUrl({
    '/users/2fa/status': () =>
      jsonResponse({ error: { code: 'INTERNAL_ERROR', message: 'status down' } }, 500),
    '/account': (init?: RequestInit) => {
      bodies.push(JSON.parse(String(init?.body)) as Record<string, unknown>);
      return jsonResponse({ message: 'ok' });
    },
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  fireEvent.change(await screen.findByLabelText('Current password *'), {
    target: { value: 'my-password' },
  });
  const code = await screen.findByLabelText('Verification or recovery code (optional)');
  expect(code).not.toBeRequired();
  fireEvent.change(code, { target: { value: '123456' } });
  fireEvent.click(screen.getByRole('button', { name: 'Permanently delete my account' }));

  await waitFor(() => expect(logoutAndRedirectMock).toHaveBeenCalledTimes(1));
  expect(bodies).toEqual([{ current_password: 'my-password', totp_code: '123456' }]);
});

test('a same-page 2FA change reloads the status and shows a required code field', async () => {
  const bodies: Array<Record<string, unknown>> = [];
  let enabled = false;
  let statusCalls = 0;
  mockFetchByUrl({
    '/users/2fa/status': () => {
      statusCalls += 1;
      return jsonResponse({ enabled });
    },
    '/account': (init?: RequestInit) => {
      bodies.push(JSON.parse(String(init?.body)) as Record<string, unknown>);
      return jsonResponse({ message: 'ok' });
    },
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  fireEvent.change(await screen.findByLabelText('Current password *'), {
    target: { value: 'my-password' },
  });
  expect(screen.queryByLabelText(/Verification.*code/)).not.toBeInTheDocument();
  await waitFor(() => expect(statusCalls).toBe(1));

  enabled = true;
  act(() => {
    window.dispatchEvent(new Event('mycorrhizal:second-factor-changed'));
  });
  await waitFor(() => expect(statusCalls).toBe(2));

  const code = await screen.findByLabelText('Verification or recovery code *');
  expect(code).toBeRequired();
  fireEvent.change(code, { target: { value: '123456' } });
  fireEvent.click(screen.getByRole('button', { name: 'Permanently delete my account' }));

  await waitFor(() => expect(logoutAndRedirectMock).toHaveBeenCalledTimes(1));
  expect(bodies).toEqual([{ current_password: 'my-password', totp_code: '123456' }]);
});

test('a missing totp_code rejection shows, requires and focuses the code field', async () => {
  let calls = 0;
  const bodies: Array<Record<string, unknown>> = [];
  mockFetchByUrl({
    '/users/2fa/status': () => jsonResponse({ enabled: false }),
    '/account': (init?: RequestInit) => {
      calls += 1;
      bodies.push(JSON.parse(String(init?.body)) as Record<string, unknown>);
      if (calls === 1) {
        return jsonResponse(
          {
            error: {
              code: 'MISSING_FIELD',
              message: "Required field 'totp_code' is missing",
              details: { field: 'totp_code' },
            },
          },
          400,
        );
      }
      return jsonResponse({ message: 'ok' });
    },
  });
  renderComponent();

  await submitWithPassword(false);

  const code = await screen.findByLabelText('Verification or recovery code *');
  expect(code).toBeRequired();
  await waitFor(() => expect(code).toHaveFocus());
  fireEvent.change(code, { target: { value: '654321' } });
  fireEvent.click(screen.getByRole('button', { name: 'Permanently delete my account' }));

  await waitFor(() => expect(logoutAndRedirectMock).toHaveBeenCalledTimes(1));
  expect(bodies[1]).toEqual({ current_password: 'my-password', totp_code: '654321' });
});

test('a missing totp_code rejection keeps the typed code in the optional field', async () => {
  let calls = 0;
  mockFetchByUrl({
    '/users/2fa/status': () =>
      jsonResponse({ error: { code: 'INTERNAL_ERROR', message: 'status down' } }, 500),
    '/account': () => {
      calls += 1;
      if (calls === 1) {
        return jsonResponse(
          {
            error: {
              code: 'MISSING_FIELD',
              message: "Required field 'totp_code' is missing",
              details: { field: 'totp_code' },
            },
          },
          400,
        );
      }
      return jsonResponse({ message: 'ok' });
    },
  });
  renderComponent();

  fireEvent.click(screen.getByText('Delete my account'));
  fireEvent.change(await screen.findByLabelText('Current password *'), {
    target: { value: 'my-password' },
  });
  const optional = await screen.findByLabelText('Verification or recovery code (optional)');
  fireEvent.change(optional, { target: { value: '654321' } });
  fireEvent.click(screen.getByRole('button', { name: 'Permanently delete my account' }));

  const required = await screen.findByLabelText('Verification or recovery code *');
  expect(required).toBeRequired();
  expect(required).toHaveValue('654321');
  await waitFor(() => expect(required).toHaveFocus());
});
