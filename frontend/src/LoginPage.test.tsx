import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import { AppThemeProvider } from './AppThemeProvider';
import { getHealth, type HealthResponse } from './api/health';
import {
  API_BASE_URL,
  isAuthenticated,
  login2FA,
  loginUser,
  loginWithPasskey,
  loginWithPasskeyPasswordless,
} from './auth';
import { useOIDCConfig } from './hooks/useOIDCConfig';
import { resetServerCapabilities } from './hooks/useServerCapabilities';
import i18n from './i18n/config';
import LoginPage from './LoginPage';
import { isPasskeyOfferPending } from './passkeyOffer';
import { expectValidAriaReferences } from './testSupport/a11y';
import { expectNoA11yViolations } from './testSupport/axe';
import { getTimeFormat, setTimeFormat } from './timeFormat';
import { UserFacingError } from './utils/userFacingError';
import { cancelledError, stubWebAuthn, unstubWebAuthn } from './webauthnTestUtils';

vi.mock('./auth', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./auth')>();
  return {
    ...actual,
    loginUser: vi.fn(),
    login2FA: vi.fn(),
    loginWithPasskey: vi.fn(),
    loginWithPasskeyPasswordless: vi.fn(),
    isAuthenticated: vi.fn(),
  };
});

vi.mock('./api/health', () => ({ getHealth: vi.fn() }));
vi.mock('./hooks/useOIDCConfig', () => ({ useOIDCConfig: vi.fn() }));

const loginUserMock = vi.mocked(loginUser);
const login2FAMock = vi.mocked(login2FA);
const loginWithPasskeyMock = vi.mocked(loginWithPasskey);
const loginWithPasskeyPasswordlessMock = vi.mocked(loginWithPasskeyPasswordless);
const isAuthenticatedMock = vi.mocked(isAuthenticated);
const useOIDCConfigMock = vi.mocked(useOIDCConfig);
const getHealthMock = vi.mocked(getHealth);

function health(capabilities?: string[]): HealthResponse {
  return {
    status: 'healthy',
    timestamp: '2026-01-01T00:00:00Z',
    database: { status: 'healthy', response_time_ms: 1 },
    version: '1.0.0',
    capabilities,
  };
}

beforeEach(() => {
  // A sign-in from the previous test can still be unwinding its async handler
  // after its afterEach ran; start every test with an empty offer queue
  // (issue #3764).
  sessionStorage.clear();
  resetServerCapabilities();
  getHealthMock.mockReset();
  getHealthMock.mockResolvedValue(health(['password_reset']));
  // Module mocks are shared across tests; reset implementations so a
  // mockRejectedValue/mockResolvedValue from one test cannot leak into the
  // next under --sequence.shuffle.
  loginUserMock.mockReset();
  login2FAMock.mockReset();
  loginWithPasskeyMock.mockReset();
  loginWithPasskeyPasswordlessMock.mockReset();
  isAuthenticatedMock.mockReset();
  useOIDCConfigMock.mockReturnValue({
    enabled: false,
    provider_name: 'SSO',
    registration_disabled: false,
  });
});

afterEach(() => {
  cleanup();
  vi.clearAllMocks();
  unstubWebAuthn();
  sessionStorage.clear();
});

function renderLogin(initialEntries: string[] = ['/login']) {
  return render(
    <MemoryRouter initialEntries={initialEntries}>
      <AppThemeProvider>
        <LoginPage setToken={() => {}} />
      </AppThemeProvider>
    </MemoryRouter>,
  );
}

function LocationProbe() {
  const location = useLocation();
  return (
    <div data-testid="location">{`${location.pathname}${location.search}${location.hash}`}</div>
  );
}

function renderLoginWithLocation(initialEntries: string[]) {
  return render(
    <MemoryRouter initialEntries={initialEntries}>
      <AppThemeProvider>
        <LoginPage setToken={() => {}} />
        <LocationProbe />
      </AppThemeProvider>
    </MemoryRouter>,
  );
}

// Issue #3748: an unauthenticated deep link keeps its path and query across
// every web login path, and a stored return path is validated as relative.
describe('LoginPage post-login return path', () => {
  function submitCredentials() {
    fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText(/password/i), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));
  }

  async function expectReturnedToDevice() {
    await waitFor(() => expect(isAuthenticatedMock).toHaveBeenCalled());
    await act(async () => {});
    expect(screen.getByTestId('location')).toHaveTextContent('/device?user_code=ABCD-EFGH');
  }

  test('returns to /device?user_code=… after a password login', async () => {
    loginUserMock.mockResolvedValue({ language: 'en' });
    isAuthenticatedMock.mockReturnValue(true);
    renderLoginWithLocation(['/device?user_code=ABCD-EFGH']);

    submitCredentials();

    await expectReturnedToDevice();
  });

  test('returns to /device?user_code=… after the 2FA step', async () => {
    loginUserMock.mockResolvedValue({ two_factor_required: true });
    login2FAMock.mockResolvedValue({ language: 'en' });
    isAuthenticatedMock.mockReturnValue(true);
    renderLoginWithLocation(['/device?user_code=ABCD-EFGH']);

    submitCredentials();
    await waitFor(() => expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument());
    fireEvent.change(screen.getByLabelText(/verification code/i), { target: { value: '123456' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));

    await expectReturnedToDevice();
  });

  test('returns to /device?user_code=… after a passwordless passkey login', async () => {
    stubWebAuthn();
    loginWithPasskeyPasswordlessMock.mockResolvedValue({ language: 'en' });
    isAuthenticatedMock.mockReturnValue(true);
    renderLoginWithLocation(['/device?user_code=ABCD-EFGH']);

    fireEvent.click(screen.getByRole('button', { name: 'Sign in with a passkey' }));

    await expectReturnedToDevice();
  });

  test('returns to /device?user_code=… after a passkey used as the second factor', async () => {
    stubWebAuthn();
    loginUserMock.mockResolvedValue({ two_factor_required: true, methods: ['totp', 'webauthn'] });
    loginWithPasskeyMock.mockResolvedValue({ language: 'en' });
    isAuthenticatedMock.mockReturnValue(true);
    renderLoginWithLocation(['/device?user_code=ABCD-EFGH']);

    submitCredentials();
    const passkeyButton = await screen.findByRole('button', { name: 'Use a passkey instead' });
    fireEvent.click(passkeyButton);

    await expectReturnedToDevice();
  });

  test('returns to a stored return path after the OIDC second-factor step', async () => {
    login2FAMock.mockResolvedValue({ language: 'en' });
    isAuthenticatedMock.mockReturnValue(true);
    sessionStorage.setItem('oidc_return_path', '/device?user_code=ABCD-EFGH');
    renderLoginWithLocation(['/login?second_factor=totp']);

    fireEvent.change(screen.getByLabelText(/verification code/i), { target: { value: '123456' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));

    await expectReturnedToDevice();
    expect(sessionStorage.getItem('oidc_return_path')).toBeNull();
  });

  test('falls back to the dashboard for an unsafe stored return path', async () => {
    loginUserMock.mockResolvedValue({ language: 'en' });
    isAuthenticatedMock.mockReturnValue(true);
    sessionStorage.setItem('oidc_return_path', 'https://evil.example/device');
    renderLoginWithLocation(['/login']);

    submitCredentials();

    await waitFor(() => expect(screen.getByTestId('location')).toHaveTextContent(/^\/$/));
  });

  test('the SSO button stores the current relative path across the redirect', () => {
    useOIDCConfigMock.mockReturnValue({
      enabled: true,
      provider_name: 'Authentik',
      registration_disabled: false,
    });
    const originalLocation = window.location;
    const fakeLocation = { ...originalLocation, href: originalLocation.href };
    Object.defineProperty(window, 'location', { configurable: true, value: fakeLocation });
    try {
      renderLoginWithLocation(['/device?user_code=ABCD-EFGH']);

      fireEvent.click(screen.getByRole('button', { name: 'Login with Authentik' }));

      expect(fakeLocation.href).toBe(`${API_BASE_URL}/auth/oidc/login`);
      expect(sessionStorage.getItem('oidc_return_path')).toBe('/device?user_code=ABCD-EFGH');
    } finally {
      Object.defineProperty(window, 'location', { configurable: true, value: originalLocation });
    }
  });
});

// N8 (issue #158): the two-step login flow for 2FA-enabled accounts.
describe('LoginPage two-factor step', () => {
  test('shows the 2FA step when the account requires it', async () => {
    loginUserMock.mockResolvedValue({ two_factor_required: true });
    renderLogin();

    fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText(/password/i), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));

    await waitFor(() => expect(screen.getByText('Two-Factor Authentication')).toBeInTheDocument());
    expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument();
    // No session must be considered authenticated yet.
    expect(isAuthenticatedMock).not.toHaveBeenCalled();
    // User info must not have been fetched/cached on the password-only step.
    expect(loginUserMock).toHaveBeenCalledTimes(1);
  });

  test('completes login with the code when 2FA is required', async () => {
    loginUserMock.mockResolvedValue({ two_factor_required: true });
    login2FAMock.mockResolvedValue({ language: 'en', date_format: 'eu', time_format: '24h' });
    isAuthenticatedMock.mockReturnValue(true);
    renderLogin();

    fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText(/password/i), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));

    await waitFor(() => expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument());

    fireEvent.change(screen.getByLabelText(/verification code/i), { target: { value: '123456' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));

    await waitFor(() => expect(login2FAMock).toHaveBeenCalledWith('123456'));
    expect(isAuthenticatedMock).toHaveBeenCalled();
    // Issue #1830: the server's time-format preference is applied at sign-in.
    expect(getTimeFormat()).toBe('24h');
    setTimeFormat('auto');
  });

  test('shows an error and stays on the 2FA step for a rejected code', async () => {
    loginUserMock.mockResolvedValue({ two_factor_required: true });
    login2FAMock.mockRejectedValue(new UserFacingError('Invalid code. Please try again.'));
    renderLogin();

    fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText(/password/i), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));

    await waitFor(() => expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument());

    fireEvent.change(screen.getByLabelText(/verification code/i), { target: { value: '000000' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));

    await waitFor(() =>
      expect(screen.getByText('Invalid code. Please try again.')).toBeInTheDocument(),
    );
    expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument();
  });

  test('"Back to sign in" returns to the credentials form', async () => {
    loginUserMock.mockResolvedValue({ two_factor_required: true });
    renderLogin();

    fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText(/password/i), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));

    await waitFor(() => expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument());
    fireEvent.click(screen.getByText('Back to sign in'));

    expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument();
    expect(screen.queryByLabelText('Verification code *')).not.toBeInTheDocument();
  });
});

// Issue #192: a failed login used to drop keyboard focus to <body> with no
// programmatic link between the error and the fields it concerns.
describe('LoginPage failed-login focus and error association', () => {
  test('moves focus to the error and associates it with both fields on a rejected credentials submit', async () => {
    loginUserMock.mockRejectedValue(new UserFacingError('Invalid username or password'));
    renderLogin();

    const identifierInput = screen.getByLabelText(/username or email/i);
    const passwordInput = screen.getByLabelText(/^password/i);

    fireEvent.change(identifierInput, { target: { value: 'alice' } });
    fireEvent.change(passwordInput, { target: { value: 'wrong' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));

    await screen.findByText('Invalid username or password');
    const alert = screen.getByRole('alert');
    await waitFor(() => expect(document.activeElement).toBe(alert));

    expect(identifierInput).toHaveAttribute('aria-describedby', alert.id);
    expect(passwordInput).toHaveAttribute('aria-describedby', alert.id);
    expect(identifierInput).toHaveAttribute('aria-invalid', 'true');
    expect(passwordInput).toHaveAttribute('aria-invalid', 'true');
  });

  test('moves focus to the error on a rejected 2FA code', async () => {
    loginUserMock.mockResolvedValue({ two_factor_required: true });
    login2FAMock.mockRejectedValue(new UserFacingError('Invalid code. Please try again.'));
    renderLogin();

    fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText(/^password/i), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));

    await waitFor(() => expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument());
    fireEvent.change(screen.getByLabelText(/verification code/i), { target: { value: '000000' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));

    await screen.findByText('Invalid code. Please try again.');
    const alert = screen.getByRole('alert');
    await waitFor(() => expect(document.activeElement).toBe(alert));
  });
});

// DISABLE_REGISTRATION: the register link stayed visible even when the
// server rejects new accounts — only the eventual 403 on submit told you.
describe('LoginPage registration gate', () => {
  test('shows the register link by default', () => {
    renderLogin();
    expect(screen.getByRole('link', { name: /don't have an account/i })).toBeInTheDocument();
  });

  test('hides the register link when the server has registration disabled', () => {
    useOIDCConfigMock.mockReturnValue({
      enabled: false,
      provider_name: 'SSO',
      registration_disabled: true,
    });
    renderLogin();
    expect(screen.queryByRole('link', { name: /don't have an account/i })).not.toBeInTheDocument();
  });
});

// Issue #4390: the reset link is offered only when the server can send mail.
describe('LoginPage forgot password', () => {
  const forgot = () => screen.queryByRole('button', { name: i18n.t('login.forgotPassword') });

  test('is shown when the server can reset passwords, and opens the dialog', async () => {
    renderLogin();
    expect(forgot()).not.toBeInTheDocument();
    fireEvent.click(await screen.findByRole('button', { name: i18n.t('login.forgotPassword') }));
    expect(await screen.findByRole('dialog')).toBeInTheDocument();
  });

  test('is not shown when the server cannot send mail', async () => {
    getHealthMock.mockResolvedValue(health(['login']));
    renderLogin();
    await act(() => Promise.resolve());
    expect(getHealthMock).toHaveBeenCalled();
    expect(forgot()).not.toBeInTheDocument();
  });

  test.each([
    ['the health request fails', () => getHealthMock.mockRejectedValue(new Error('boom'))],
    ['the answer has no capabilities', () => getHealthMock.mockResolvedValue(health(undefined))],
  ])('is shown when %s', async (_name, arrange) => {
    arrange();
    renderLogin();
    expect(
      await screen.findByRole('button', { name: i18n.t('login.forgotPassword') }),
    ).toBeInTheDocument();
  });
});

// OIDC: the login page receives redirect errors as a query param and offers
// the provider button when discovery says SSO is enabled.
describe('LoginPage OIDC', () => {
  // GHSA-vc54-fx27-hrjw: every OIDC redirect error code is a translated
  // message, never the raw i18n key.
  test.each([
    ['oidc_denied', 'login.oidcDenied'],
    ['oidc_no_account', 'login.oidcNoAccount'],
    ['oidc_no_email', 'login.oidcNoEmail'],
    ['oidc_error', 'login.oidcError'],
    ['oidc_link_requires_sign_in', 'login.oidcLinkRequiresSignIn'],
    ['oidc_second_factor_required', 'login.oidcSecondFactorRequired'],
  ])('%s shows its translated message', (code, key) => {
    renderLogin([`/login?error=${code}`]);
    const alert = screen.getByRole('alert');
    expect(i18n.exists(key)).toBe(true);
    expect(alert).toHaveTextContent(i18n.t(key));
    expect(alert).not.toHaveTextContent(key);
  });

  // GHSA-vc54-fx27-hrjw: a single-factor SSO sign-in to an account with a
  // local second factor lands here mid-login; the page opens on the 2FA step
  // and completes through the same /login/2fa call as a password sign-in.
  test('second_factor redirect opens the code step and completes the sign-in', async () => {
    login2FAMock.mockResolvedValue({});
    renderLogin(['/login?second_factor=totp']);

    expect(
      screen.getByRole('heading', { name: i18n.t('login.twoFactorTitle') }),
    ).toBeInTheDocument();
    expect(screen.getByText(i18n.t('login.oidcSecondFactorDescription'))).toBeInTheDocument();
    expect(
      screen.queryByRole('button', { name: i18n.t('login.passkeyOption') }),
    ).not.toBeInTheDocument();

    fireEvent.change(screen.getByLabelText(`${i18n.t('login.twoFactorCode')} *`), {
      target: { value: ' 123456 ' },
    });
    fireEvent.click(screen.getByRole('button', { name: i18n.t('login.loginButton') }));
    await waitFor(() => expect(login2FAMock).toHaveBeenCalledWith('123456'));
    // Wait for finishLogin (authentication + queued passkey offer) to settle;
    // ending the test right after login2FA is called lets the continuation
    // run after afterEach clears sessionStorage and leak into the next test.
    await waitFor(() => expect(isAuthenticatedMock).toHaveBeenCalled());
    expect(loginUserMock).not.toHaveBeenCalled();
  });

  test('second_factor redirect offers the passkey when the account has one', () => {
    stubWebAuthn();
    try {
      renderLogin(['/login?second_factor=totp%2Cwebauthn']);
      expect(
        screen.getByRole('button', { name: i18n.t('login.passkeyOption') }),
      ).toBeInTheDocument();
    } finally {
      unstubWebAuthn();
    }
  });

  test('shows the error for an OIDC redirect failure', () => {
    renderLogin(['/login?error=oidc_denied']);

    expect(screen.getByRole('alert')).toHaveTextContent(i18n.t('login.oidcDenied'));
  });

  test('renders the provider SSO button and starts the OIDC flow', () => {
    useOIDCConfigMock.mockReturnValue({
      enabled: true,
      provider_name: 'Authentik',
      registration_disabled: false,
    });
    const originalLocation = window.location;
    const fakeLocation = { ...originalLocation, href: originalLocation.href };
    Object.defineProperty(window, 'location', { configurable: true, value: fakeLocation });
    try {
      renderLogin();

      fireEvent.click(screen.getByRole('button', { name: 'Login with Authentik' }));

      expect(fakeLocation.href).toBe(`${API_BASE_URL}/auth/oidc/login`);
    } finally {
      Object.defineProperty(window, 'location', { configurable: true, value: originalLocation });
    }
  });
});

// Discussion #2355: passkeys are a passwordless first factor, so the
// credentials step offers them alongside the username/password form.
describe('LoginPage passwordless passkey', () => {
  test('is offered on the credentials step when the browser supports WebAuthn', () => {
    stubWebAuthn();
    renderLogin();
    expect(screen.getByRole('button', { name: 'Sign in with a passkey' })).toBeInTheDocument();
  });

  test('is not offered when the browser lacks WebAuthn', () => {
    renderLogin();
    expect(
      screen.queryByRole('button', { name: 'Sign in with a passkey' }),
    ).not.toBeInTheDocument();
  });

  test('signs in without filling in the username or password', async () => {
    stubWebAuthn();
    loginWithPasskeyPasswordlessMock.mockResolvedValue({ language: 'en', date_format: 'eu' });
    isAuthenticatedMock.mockReturnValue(true);
    renderLogin();

    fireEvent.click(screen.getByRole('button', { name: 'Sign in with a passkey' }));

    await waitFor(() => expect(loginWithPasskeyPasswordlessMock).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(isAuthenticatedMock).toHaveBeenCalled());
    expect(loginUserMock).not.toHaveBeenCalled();
    expect(login2FAMock).not.toHaveBeenCalled();
  });

  test('a dismissed prompt shows the soft message and keeps the credentials form', async () => {
    stubWebAuthn();
    loginWithPasskeyPasswordlessMock.mockRejectedValue(cancelledError());
    renderLogin();

    fireEvent.click(screen.getByRole('button', { name: 'Sign in with a passkey' }));

    expect(await screen.findByText(/Passkey sign-in was cancelled/)).toBeInTheDocument();
    expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument();
  });

  test('a backend rejection shows its message', async () => {
    stubWebAuthn();
    loginWithPasskeyPasswordlessMock.mockRejectedValue(
      new UserFacingError('Passkey could not be verified'),
    );
    renderLogin();

    fireEvent.click(screen.getByRole('button', { name: 'Sign in with a passkey' }));

    expect(await screen.findByText('Passkey could not be verified')).toBeInTheDocument();
  });
});

// Issue #594: the passkey option inside the twoFactor step, driven by the
// `methods` field of /login's response.
describe('LoginPage passkey option', () => {
  async function toTwoFactorStep(methods?: ('totp' | 'webauthn')[]) {
    loginUserMock.mockResolvedValue({ two_factor_required: true, methods });
    renderLogin();
    fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText(/^password/i), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));
    await waitFor(() => expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument());
  }

  test('is offered when methods includes webauthn and the browser supports it', async () => {
    stubWebAuthn();
    await toTwoFactorStep(['totp', 'webauthn']);
    expect(screen.getByRole('button', { name: 'Use a passkey instead' })).toBeInTheDocument();
    // The TOTP field is still there alongside it.
    expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument();
  });

  test('is not offered for a TOTP-only account', async () => {
    stubWebAuthn();
    await toTwoFactorStep(['totp']);
    expect(screen.queryByRole('button', { name: 'Use a passkey instead' })).not.toBeInTheDocument();
  });

  test('is not offered for an older-shaped response with no methods', async () => {
    stubWebAuthn();
    await toTwoFactorStep(undefined);
    expect(screen.queryByRole('button', { name: 'Use a passkey instead' })).not.toBeInTheDocument();
  });

  test('is not offered when the browser lacks WebAuthn', async () => {
    await toTwoFactorStep(['totp', 'webauthn']);
    expect(screen.queryByRole('button', { name: 'Use a passkey instead' })).not.toBeInTheDocument();
  });

  test('a successful passkey ceremony completes the login', async () => {
    stubWebAuthn();
    loginWithPasskeyMock.mockResolvedValue({ language: 'en', date_format: 'eu' });
    isAuthenticatedMock.mockReturnValue(true);
    await toTwoFactorStep(['totp', 'webauthn']);

    fireEvent.click(screen.getByRole('button', { name: 'Use a passkey instead' }));

    await waitFor(() => expect(loginWithPasskeyMock).toHaveBeenCalledTimes(1));
    await waitFor(() => expect(isAuthenticatedMock).toHaveBeenCalled());
    expect(login2FAMock).not.toHaveBeenCalled();
  });

  test('a dismissed prompt shows a soft message and keeps the code field', async () => {
    stubWebAuthn();
    loginWithPasskeyMock.mockRejectedValue(cancelledError());
    await toTwoFactorStep(['totp', 'webauthn']);

    fireEvent.click(screen.getByRole('button', { name: 'Use a passkey instead' }));

    expect(await screen.findByText(/Passkey sign-in was cancelled/)).toBeInTheDocument();
    expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument();
  });

  test('a backend rejection shows its message', async () => {
    stubWebAuthn();
    loginWithPasskeyMock.mockRejectedValue(new UserFacingError('Passkey could not be verified'));
    await toTwoFactorStep(['totp', 'webauthn']);

    fireEvent.click(screen.getByRole('button', { name: 'Use a passkey instead' }));

    expect(await screen.findByText('Passkey could not be verified')).toBeInTheDocument();
  });

  test('an error with no message falls back to the translated failure text', async () => {
    stubWebAuthn();
    loginWithPasskeyMock.mockRejectedValue('weird');
    await toTwoFactorStep(['totp', 'webauthn']);

    fireEvent.click(screen.getByRole('button', { name: 'Use a passkey instead' }));

    expect(await screen.findByText(/Passkey sign-in failed/)).toBeInTheDocument();
  });
});

// #2675 (WCAG 1.3.5): the credential fields carry autocomplete tokens so
// password managers and browsers can fill them.
describe('LoginPage autocomplete tokens', () => {
  test('identifier is a username and the password is the current password', () => {
    renderLogin();
    expect(screen.getByLabelText(/username or email/i)).toHaveAttribute('autocomplete', 'username');
    expect(screen.getByLabelText(/^password/i)).toHaveAttribute('autocomplete', 'current-password');
  });

  test('the 2FA code field asks for a one-time code', async () => {
    loginUserMock.mockResolvedValue({ two_factor_required: true });
    renderLogin();
    fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText(/^password/i), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));
    expect(await screen.findByLabelText(/verification code/i)).toHaveAttribute(
      'autocomplete',
      'one-time-code',
    );
  });
});

test('has no structural axe violations and valid ARIA references', async () => {
  renderLogin();
  expectValidAriaReferences(document.body);
  await expectNoA11yViolations();
});

// The post-login passkey offer is queued by a password (or password + code)
// sign-in only: a passkey sign-in already has one.
describe('LoginPage post-login passkey offer', () => {
  afterEach(() => sessionStorage.clear());

  test('a password-only sign-in queues the offer', async () => {
    loginUserMock.mockResolvedValue({ language: 'en' });
    isAuthenticatedMock.mockReturnValue(true);
    renderLogin();
    fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText(/password/i), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));
    await waitFor(() => expect(isPasskeyOfferPending()).toBe(true));
  });

  test('a password + code sign-in queues the offer', async () => {
    loginUserMock.mockResolvedValue({ two_factor_required: true });
    login2FAMock.mockResolvedValue({ language: 'en' });
    isAuthenticatedMock.mockReturnValue(true);
    renderLogin();
    fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText(/password/i), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));
    await waitFor(() => expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument());
    fireEvent.change(screen.getByLabelText(/verification code/i), { target: { value: '123456' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));
    await waitFor(() => expect(isPasskeyOfferPending()).toBe(true));
  });

  test('a passkey sign-in does not queue the offer', async () => {
    stubWebAuthn();
    loginWithPasskeyPasswordlessMock.mockResolvedValue({ language: 'en' });
    isAuthenticatedMock.mockReturnValue(true);
    renderLogin();
    fireEvent.click(screen.getByRole('button', { name: 'Sign in with a passkey' }));
    await waitFor(() => expect(isAuthenticatedMock).toHaveBeenCalled());
    expect(isPasskeyOfferPending()).toBe(false);
  });
});
