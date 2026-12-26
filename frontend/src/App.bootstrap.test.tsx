import { act, cleanup, render, screen, waitFor } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import App from './App';
import { AppThemeProvider } from './AppThemeProvider';
import { fetchAndCacheUserInfo, startOidcLogin } from './auth';
import { AnnouncerProvider } from './context/AnnouncerContext';
import { SnackbarProvider } from './context/SnackbarContext';
import { DateFormatProvider, setDateFormatPreference, useDateFormat } from './DateFormatProvider';
import i18n from './i18n/config';

vi.mock('./auth', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./auth')>();
  return { ...actual, fetchAndCacheUserInfo: vi.fn() };
});
vi.mock('./api/client', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/client')>();
  return { ...actual, apiFetch: vi.fn().mockRejectedValue(new Error('test: network disabled')) };
});

const fetchMock = vi.mocked(fetchAndCacheUserInfo);
const user = { user_id: 1, username: 'alice', is_admin: false, self_contact_vcard_uid: null };

beforeEach(async () => {
  fetchMock.mockReset();
  window.history.replaceState({}, '', '/');
  window.dispatchEvent(new PopStateEvent('popstate'));
  await i18n.changeLanguage('en');
});

afterEach(async () => {
  cleanup();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
  localStorage.clear();
  sessionStorage.clear();
  setDateFormatPreference('eu');
  window.history.replaceState({}, '', '/');
  window.dispatchEvent(new PopStateEvent('popstate'));
  await i18n.changeLanguage('en');
  // @ts-expect-error -- restore jsdom's "no matchMedia" default
  delete window.matchMedia;
});

function renderApp(extra?: React.ReactNode) {
  return render(
    <AppThemeProvider>
      <DateFormatProvider>
        <SnackbarProvider>
          <AnnouncerProvider>
            <App />
            {extra}
          </AnnouncerProvider>
        </SnackbarProvider>
      </DateFormatProvider>
    </AppThemeProvider>,
  );
}

function mockDesktopViewport() {
  window.matchMedia = ((query: string) => ({
    matches: false,
    media: query,
    onchange: null,
    addListener: () => {},
    removeListener: () => {},
    addEventListener: () => {},
    removeEventListener: () => {},
    dispatchEvent: () => false,
  })) as unknown as typeof window.matchMedia;
}

// #2718
test('a signed-out visit with empty storage never probes /users/me', async () => {
  renderApp();
  // Flush mount effects and their microtasks deterministically. A wall-clock
  // sleep can miss a probe deferred past the sleep, or false-pass on a hang.
  await act(async () => {});
  expect(fetchMock).not.toHaveBeenCalled();
});

test('renders the login page when localStorage is blocked (#4135)', () => {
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
    renderApp();
    expect(screen.getByRole('heading', { level: 1, name: 'Login' })).toBeInTheDocument();
  } finally {
    getItem.mockRestore();
    setItem.mockRestore();
    removeItem.mockRestore();
  }
});

test('returning from the SSO redirect probes /users/me once to restore the session', async () => {
  sessionStorage.setItem('oidc_pending', '1');
  fetchMock.mockResolvedValue(null);
  renderApp();
  await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1));
  expect(sessionStorage.getItem('oidc_pending')).toBeNull();
});

test('returning from the SSO redirect restores a stored relative return path', async () => {
  sessionStorage.setItem('oidc_pending', '1');
  sessionStorage.setItem('oidc_return_path', '/device?user_code=ABCD-EFGH');
  fetchMock.mockImplementation(async () => {
    localStorage.setItem('user_info', JSON.stringify(user));
    return user;
  });
  renderApp();
  await waitFor(() =>
    expect(`${window.location.pathname}${window.location.search}`).toBe(
      '/device?user_code=ABCD-EFGH',
    ),
  );
  expect(sessionStorage.getItem('oidc_return_path')).toBeNull();
});

test('returning from the SSO redirect keeps the return path for the same account (#4150)', async () => {
  localStorage.setItem('user_info', JSON.stringify(user));
  vi.stubGlobal('location', { href: '' });
  startOidcLogin('/device?user_code=ABCD-EFGH');
  vi.unstubAllGlobals();
  fetchMock.mockImplementation(async () => {
    localStorage.setItem('user_info', JSON.stringify(user));
    return user;
  });
  renderApp();
  await waitFor(() =>
    expect(`${window.location.pathname}${window.location.search}`).toBe(
      '/device?user_code=ABCD-EFGH',
    ),
  );
});

test('returning from the SSO redirect goes to / when the account differs (#4150)', async () => {
  localStorage.setItem('user_info', JSON.stringify(user));
  vi.stubGlobal('location', { href: '' });
  startOidcLogin('/contacts/5');
  vi.unstubAllGlobals();
  const other = { user_id: 2, username: 'bob', is_admin: false, self_contact_vcard_uid: null };
  fetchMock.mockImplementation(async () => {
    localStorage.setItem('user_info', JSON.stringify(other));
    return other;
  });
  renderApp();
  await waitFor(() => expect(fetchMock).toHaveBeenCalled());
  await waitFor(() => expect(window.location.pathname).toBe('/'));
});

test('startup /users/me promoting the cached user to admin reveals Administration nav (#4129)', async () => {
  const actualAuth = await vi.importActual<typeof import('./auth')>('./auth');
  vi.mocked(fetchAndCacheUserInfo).mockImplementation(() => actualAuth.fetchAndCacheUserInfo());
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => ({ id: 1, username: 'alice', is_admin: true }),
    }),
  );
  localStorage.setItem('user_info', JSON.stringify(user));
  mockDesktopViewport();
  window.history.pushState({}, '', '/settings');
  window.dispatchEvent(new PopStateEvent('popstate'));
  renderApp();
  expect(await screen.findByRole('link', { name: 'Administration' })).toBeInTheDocument();
});

test('cached-session startup applies date_format to a rendered date without reload (#4133)', async () => {
  const actualAuth = await vi.importActual<typeof import('./auth')>('./auth');
  vi.mocked(fetchAndCacheUserInfo).mockImplementation(() => actualAuth.fetchAndCacheUserInfo());
  vi.stubGlobal(
    'fetch',
    vi.fn().mockResolvedValueOnce({
      ok: true,
      json: async () => ({
        id: 1,
        username: 'alice',
        is_admin: false,
        date_format: 'us',
      }),
    }),
  );
  localStorage.setItem('user_info', JSON.stringify(user));
  setDateFormatPreference('eu');
  function DateProbe() {
    const { formatDate } = useDateFormat();
    return <span data-testid="date-probe">{formatDate('2026-01-15')}</span>;
  }
  renderApp(<DateProbe />);
  expect(screen.getByTestId('date-probe')).toHaveTextContent('15.01.2026');
  await waitFor(() => expect(screen.getByTestId('date-probe')).toHaveTextContent('01/15/2026'));
});

// #2685
test('a signed-in browser applies the account language from /users/me on load', async () => {
  localStorage.setItem('user_info', JSON.stringify(user));
  await i18n.changeLanguage('en-US');
  fetchMock.mockResolvedValue({ ...user, language: 'de' });
  renderApp();
  await waitFor(() => expect(i18n.resolvedLanguage).toBe('de'));
  expect(document.documentElement.lang).toBe('de');
});

test('a failed refresh leaves the stored language alone', async () => {
  localStorage.setItem('user_info', JSON.stringify(user));
  await i18n.changeLanguage('fr');
  fetchMock.mockResolvedValue(null);
  renderApp();
  await waitFor(() => expect(fetchMock).toHaveBeenCalled());
  expect(i18n.resolvedLanguage).toBe('fr');
});

test('switching language keeps <html lang> in sync (WCAG 3.1.1)', async () => {
  await i18n.changeLanguage('fr');
  expect(document.documentElement.lang).toBe('fr');
  await i18n.changeLanguage('it');
  expect(document.documentElement.lang).toBe('it');
});
