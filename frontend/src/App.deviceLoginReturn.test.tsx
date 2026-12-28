import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, test } from 'vitest';
import App from './App';
import { AppThemeProvider } from './AppThemeProvider';
import { AnnouncerProvider } from './context/AnnouncerContext';
import { SnackbarProvider } from './context/SnackbarContext';
import { DateFormatProvider } from './DateFormatProvider';
import i18n from './i18n/config';
import { mockApi, setupMswServer } from './test/mswServer';

setupMswServer();

beforeEach(async () => {
  await i18n.changeLanguage('en');
  localStorage.clear();
  sessionStorage.clear();
});

afterEach(() => {
  cleanup();
  localStorage.clear();
  sessionStorage.clear();
  window.history.replaceState({}, '', '/');
  window.dispatchEvent(new PopStateEvent('popstate'));
});

function renderApp() {
  return render(
    <AppThemeProvider>
      <DateFormatProvider>
        <SnackbarProvider>
          <AnnouncerProvider>
            <App />
          </AnnouncerProvider>
        </SnackbarProvider>
      </DateFormatProvider>
    </AppThemeProvider>,
  );
}

// Issue #3748: opening an RFC 8628 verification_uri_complete while signed out
// must return to /device with the query intact and the code field prefilled.
test('an unauthenticated /device?user_code link returns to the prefilled device page after login', async () => {
  window.history.replaceState({}, '', '/device?user_code=ABCD-EFGH');
  window.dispatchEvent(new PopStateEvent('popstate'));

  mockApi('post', '/login', { language: 'en' });
  mockApi('get', '/users/me', {
    id: 1,
    username: 'alice',
    is_admin: false,
    self_contact_vcard_uid: null,
    language: 'en',
  });
  mockApi('get', '/auth/oidc/config', {
    enabled: false,
    provider_name: 'SSO',
    registration_disabled: false,
  });
  mockApi('get', '/users/2fa/status', { enabled: false });
  mockApi('get', '/webauthn/credentials', { credentials: [] });
  mockApi('get', '/share-grants/notifications', { pending_count: 0, notifications: [] });

  renderApp();

  fireEvent.change(screen.getByLabelText(/username or email/i), { target: { value: 'alice' } });
  fireEvent.change(screen.getByLabelText(/^password/i), { target: { value: 'secret123' } });
  fireEvent.click(screen.getByRole('button', { name: 'Login' }));

  await screen.findByRole('heading', { level: 1, name: 'Sign In a Device' });
  expect(`${window.location.pathname}${window.location.search}`).toBe(
    '/device?user_code=ABCD-EFGH',
  );
  const codeField = screen.getByLabelText(/^Code/) as HTMLInputElement;
  expect(codeField.value).toBe('ABCD-EFGH');
});
