import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, test, vi } from 'vitest';
import '../i18n/config';
import { AppThemeProvider } from '../AppThemeProvider';
import { notifySessionExpired, onSessionRestored } from '../api/sessionExpiry';
import { login2FA, loginUser, logoutAndRedirect } from '../auth';
import { useOIDCConfig } from '../hooks/useOIDCConfig';
import { UserFacingError } from '../utils/userFacingError';
import SessionExpiredGate from './SessionExpiredGate';
import SessionExpiredNotice from './SessionExpiredNotice';

vi.mock('../auth', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../auth')>();
  return {
    ...actual,
    loginUser: vi.fn(),
    login2FA: vi.fn(),
    logoutAndRedirect: vi.fn(),
  };
});

vi.mock('../hooks/useOIDCConfig', () => ({ useOIDCConfig: vi.fn() }));

const loginUserMock = vi.mocked(loginUser);
const login2FAMock = vi.mocked(login2FA);
const logoutAndRedirectMock = vi.mocked(logoutAndRedirect);
const useOIDCConfigMock = vi.mocked(useOIDCConfig);

beforeEach(() => {
  localStorage.clear();
  sessionStorage.clear();
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'alice', is_admin: true }),
  );
  loginUserMock.mockReset();
  login2FAMock.mockReset();
  logoutAndRedirectMock.mockReset();
  useOIDCConfigMock.mockReturnValue({
    enabled: false,
    provider_name: 'SSO',
    registration_disabled: false,
  });
});

afterEach(() => {
  cleanup();
  localStorage.clear();
  sessionStorage.clear();
  vi.clearAllMocks();
});

function renderGate() {
  return render(
    <AppThemeProvider>
      <SessionExpiredNotice />
      <SessionExpiredGate />
    </AppThemeProvider>,
  );
}

// Issue #557: replaces the old `window.location.href = '/login'` hard
// redirect on a 401. These pin the two modes apiFetch can signal and the
// in-place re-authentication flow, none of which should ever navigate away
// or unmount anything.
describe('SessionExpiredGate', () => {
  test('renders nothing until a session-expiry notification arrives', () => {
    renderGate();
    expect(screen.queryByText(/session/i)).not.toBeInTheDocument();
  });

  test('a passive notification shows the app-content notice, not a modal', async () => {
    renderGate();

    notifySessionExpired('passive');

    await waitFor(() => expect(screen.getByText(/your session has expired/i)).toBeInTheDocument());
    // The modal re-auth form must not be open for a passive notification.
    expect(screen.queryByLabelText(/username or email/i)).not.toBeInTheDocument();
  });

  test('a blocking notification opens the re-authentication modal immediately', async () => {
    renderGate();

    notifySessionExpired('blocking');

    await waitFor(() => expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument());
  });

  test('clicking "Sign in" in the app-content notice opens the modal', async () => {
    renderGate();
    notifySessionExpired('passive');
    await waitFor(() => expect(screen.getByText(/your session has expired/i)).toBeInTheDocument());

    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    await waitFor(() => expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument());
  });

  test('a successful sign-in closes the modal and the banner', async () => {
    loginUserMock.mockResolvedValue({});
    renderGate();
    notifySessionExpired('blocking');
    await waitFor(() => expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument());

    fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText(/^password/i), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    await waitFor(() =>
      expect(screen.queryByLabelText(/username or email/i)).not.toBeInTheDocument(),
    );
    expect(screen.queryByText(/your session has expired/i)).not.toBeInTheDocument();
    expect(loginUserMock).toHaveBeenCalledWith('alice', 'secret123');
  });

  test('a two-factor account steps to the code prompt, then closes on success', async () => {
    loginUserMock.mockResolvedValue({ two_factor_required: true });
    login2FAMock.mockResolvedValue({});
    renderGate();
    notifySessionExpired('blocking');
    await waitFor(() => expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument());

    fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText(/^password/i), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    await waitFor(() => expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument());

    fireEvent.change(screen.getByLabelText(/verification code/i), { target: { value: '123456' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));

    await waitFor(() =>
      expect(screen.queryByLabelText(/verification code/i)).not.toBeInTheDocument(),
    );
  });

  test('a failed sign-in shows the error and keeps the modal open', async () => {
    loginUserMock.mockRejectedValue(new UserFacingError('Invalid username or password'));
    renderGate();
    notifySessionExpired('blocking');
    await waitFor(() => expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument());

    fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText(/^password/i), { target: { value: 'wrong' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

    expect(await screen.findByText('Invalid username or password')).toBeInTheDocument();
    expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument();
    expect(screen.getByLabelText(/^password/i)).toBeInTheDocument();
  });

  test('a rejected two-factor code shows the translated error and stays on the step', async () => {
    loginUserMock.mockResolvedValue({ two_factor_required: true });
    login2FAMock.mockRejectedValue(new UserFacingError('Invalid code'));
    renderGate();
    notifySessionExpired('blocking');
    await waitFor(() => expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument());

    fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
    fireEvent.change(screen.getByLabelText(/^password/i), { target: { value: 'secret123' } });
    fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
    await waitFor(() => expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument());

    fireEvent.change(screen.getByLabelText(/verification code/i), { target: { value: '000000' } });
    fireEvent.click(screen.getByRole('button', { name: 'Login' }));

    expect(await screen.findByText('Invalid code. Please try again.')).toBeInTheDocument();
    expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument();
    expect(login2FAMock).toHaveBeenCalledWith('000000');
  });

  test('"Not now" closes the modal but leaves the banner up', async () => {
    renderGate();
    notifySessionExpired('blocking');
    await waitFor(() => expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument());

    fireEvent.click(screen.getByRole('button', { name: 'Not now' }));

    await waitFor(() =>
      expect(screen.queryByLabelText(/username or email/i)).not.toBeInTheDocument(),
    );
    expect(screen.getByText(/your session has expired/i)).toBeInTheDocument();
  });

  test('"Log out" falls back to the documented hard-redirect path', async () => {
    renderGate();
    notifySessionExpired('blocking');
    await waitFor(() => expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument());

    fireEvent.click(screen.getByRole('button', { name: 'Log out' }));

    expect(logoutAndRedirectMock).toHaveBeenCalledTimes(1);
  });

  test('a passive notification never escalates an already-open blocking modal away', async () => {
    renderGate();
    notifySessionExpired('blocking');
    await waitFor(() => expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument());

    notifySessionExpired('passive');

    // Still open -- a later passive event must not silently close the modal
    // the user is already looking at.
    expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument();
  });

  function mockLocation() {
    const originalLocation = window.location;
    const fakeLocation = { replace: vi.fn(), href: '' } as unknown as Location;
    Object.defineProperty(window, 'location', { configurable: true, value: fakeLocation });
    return {
      fakeLocation,
      restore: () =>
        Object.defineProperty(window, 'location', { configurable: true, value: originalLocation }),
    };
  }

  test('a different user reloads at /, drops drafts, and does not notify restored (#4150)', async () => {
    sessionStorage.setItem('mycorrhizal:draft:note-dialog:unassigned', '{"content":"A draft"}');
    loginUserMock.mockImplementation(async () => {
      localStorage.setItem(
        'user_info',
        JSON.stringify({ user_id: 2, username: 'bob', is_admin: false }),
      );
      return {};
    });
    const restored = vi.fn();
    const offRestored = onSessionRestored(restored);
    const { fakeLocation, restore } = mockLocation();
    try {
      renderGate();
      notifySessionExpired('blocking');
      await waitFor(() => expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument());
      fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'bob' } });
      fireEvent.change(screen.getByLabelText(/^password/i), { target: { value: 'secret123' } });
      fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

      await waitFor(() => expect(fakeLocation.replace).toHaveBeenCalledWith('/'));
      expect(sessionStorage.getItem('mycorrhizal:draft:note-dialog:unassigned')).toBeNull();
      expect(restored).not.toHaveBeenCalled();
    } finally {
      offRestored();
      restore();
    }
  });

  test('the same user keeps the page, drafts and notifies restored (#4150)', async () => {
    sessionStorage.setItem('mycorrhizal:draft:note-dialog:unassigned', '{"content":"A draft"}');
    loginUserMock.mockImplementation(async () => {
      localStorage.setItem(
        'user_info',
        JSON.stringify({ user_id: 1, username: 'alice', is_admin: true }),
      );
      return {};
    });
    const restored = vi.fn();
    const offRestored = onSessionRestored(restored);
    const { fakeLocation, restore } = mockLocation();
    try {
      render(
        <AppThemeProvider>
          <input aria-label="Page input" data-testid="page-input" defaultValue="kept" />
          <SessionExpiredGate />
        </AppThemeProvider>,
      );
      notifySessionExpired('blocking');
      await waitFor(() => expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument());
      fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
      fireEvent.change(screen.getByLabelText(/^password/i), { target: { value: 'secret123' } });
      fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

      await waitFor(() => expect(restored).toHaveBeenCalledTimes(1));
      expect(fakeLocation.replace).not.toHaveBeenCalled();
      expect(screen.getByTestId('page-input')).toHaveValue('kept');
      expect(sessionStorage.getItem('mycorrhizal:draft:note-dialog:unassigned')).not.toBeNull();
    } finally {
      offRestored();
      restore();
    }
  });

  test('two-factor re-auth as a different user also reloads and clears drafts (#4150)', async () => {
    sessionStorage.setItem('mycorrhizal:draft:note-dialog:unassigned', '{"content":"A draft"}');
    loginUserMock.mockResolvedValue({ two_factor_required: true });
    login2FAMock.mockImplementation(async () => {
      localStorage.setItem(
        'user_info',
        JSON.stringify({ user_id: 2, username: 'bob', is_admin: false }),
      );
      return {};
    });
    const restored = vi.fn();
    const offRestored = onSessionRestored(restored);
    const { fakeLocation, restore } = mockLocation();
    try {
      renderGate();
      notifySessionExpired('blocking');
      await waitFor(() => expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument());
      fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'bob' } });
      fireEvent.change(screen.getByLabelText(/^password/i), { target: { value: 'secret123' } });
      fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));
      await waitFor(() => expect(screen.getByLabelText(/verification code/i)).toBeInTheDocument());
      fireEvent.change(screen.getByLabelText(/verification code/i), {
        target: { value: '123456' },
      });
      fireEvent.click(screen.getByRole('button', { name: 'Login' }));

      await waitFor(() => expect(fakeLocation.replace).toHaveBeenCalledWith('/'));
      expect(sessionStorage.getItem('mycorrhizal:draft:note-dialog:unassigned')).toBeNull();
      expect(restored).not.toHaveBeenCalled();
    } finally {
      offRestored();
      restore();
    }
  });

  test('when /users/me fails after sign-in the cache is removed and /login is shown (#4150)', async () => {
    sessionStorage.setItem('mycorrhizal:draft:note-dialog:unassigned', '{"content":"A draft"}');
    loginUserMock.mockImplementation(async () => {
      localStorage.removeItem('user_info');
      return {};
    });
    const restored = vi.fn();
    const offRestored = onSessionRestored(restored);
    const { fakeLocation, restore } = mockLocation();
    try {
      renderGate();
      notifySessionExpired('blocking');
      await waitFor(() => expect(screen.getByLabelText(/username or email/i)).toBeInTheDocument());
      fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
      fireEvent.change(screen.getByLabelText(/^password/i), { target: { value: 'secret123' } });
      fireEvent.click(screen.getByRole('button', { name: 'Sign in' }));

      await waitFor(() => expect(fakeLocation.replace).toHaveBeenCalledWith('/login'));
      expect(localStorage.getItem('user_info')).toBeNull();
      expect(sessionStorage.getItem('mycorrhizal:draft:note-dialog:unassigned')).toBeNull();
      expect(restored).not.toHaveBeenCalled();
    } finally {
      offRestored();
      restore();
    }
  });
});
