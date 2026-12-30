import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { silenceAppConsoleErrors } from './testSupport/consoleErrors';
import './i18n/config';
import { AppThemeProvider } from './AppThemeProvider';
import { getCurrentUser } from './api/admin';
import {
  type ApiToken,
  type ApiTokenCreateResponse,
  createApiTokenWithScopes,
  getApiTokens,
  revokeAllApiTokens,
  revokeApiToken,
  rotateApiToken,
} from './api/apiTokens';
import { changePassword } from './api/auth';
import { type Contact, getContacts, getContactsByUid } from './api/contacts';
import { updateDateFormat, updateLanguage, updateSelfContact, updateTimeFormat } from './api/users';
import { fetchAndCacheUserInfo, isAdmin, USER_INFO_CHANGED_EVENT } from './auth';
import { SnackbarProvider } from './context/SnackbarContext';
import { DateFormatProvider, setDateFormatPreference } from './DateFormatProvider';
import i18n from './i18n/config';
import SettingsPage, { type SettingsSection } from './SettingsPage';
import { focusAndClick, installClipboard, restoreClipboard } from './testSupport/clipboard';
import { getTimeFormat, setTimeFormat } from './timeFormat';
import { UserFacingError } from './utils/userFacingError';

// This codebase's vitest setup has no auto-cleanup and no globals: true.
afterEach(() => {
  cleanup();
  restoreClipboard();
});

// These child sections are separately tested (their own *.test.tsx files) and
// each fires its own config fetch on mount — stub them out with markers so
// these tests can focus on section composition and the inline cards.
vi.mock('./components/WebhooksSettings', () => ({
  default: () => <div data-testid="webhooks-settings" />,
}));
vi.mock('./components/FeedsSettings', () => ({
  default: () => <div data-testid="feeds-settings" />,
}));
vi.mock('./components/ImmichSettings', () => ({
  default: () => <div data-testid="immich-settings" />,
}));
vi.mock('./components/NotificationSettings', () => ({
  default: () => <div data-testid="notification-settings" />,
}));
vi.mock('./components/PaperlessSettings', () => ({
  default: () => <div data-testid="paperless-settings" />,
}));
vi.mock('./components/SeafileSettings', () => ({
  default: () => <div data-testid="seafile-settings" />,
}));
vi.mock('./components/NextcloudSettings', () => ({
  default: () => <div data-testid="nextcloud-settings" />,
}));
vi.mock('./components/GeoPulseSettings', () => ({
  default: () => <div data-testid="geo-pulse-settings" />,
}));
vi.mock('./components/CardDAVSyncScopeSettings', () => ({
  default: () => <div data-testid="carddav-sync-scope-settings" />,
}));
vi.mock('./components/CalendarSyncSettings', () => ({
  default: () => <div data-testid="calendar-sync-settings" />,
}));
vi.mock('./components/ContactSyncSettings', () => ({
  default: () => <div data-testid="contact-sync-settings" />,
}));
vi.mock('./components/BirthdayFilterSettings', () => ({
  default: () => <div data-testid="birthday-filter-settings" />,
}));
vi.mock('./components/SessionsSettings', () => ({
  default: () => <div data-testid="sessions-settings" />,
}));
vi.mock('./components/TwoFactorSettings', () => ({
  default: () => <div data-testid="two-factor-settings" />,
}));
vi.mock('./components/PasskeySettings', () => ({
  default: () => <div data-testid="passkey-settings" />,
}));
vi.mock('./components/DAVPasswordSettings', () => ({
  default: () => <div data-testid="dav-password-settings" />,
}));
vi.mock('./components/DeleteAccountSettings', () => ({
  default: () => <div data-testid="delete-account-settings" />,
}));
vi.mock('./components/DeviceGrantsSettings', () => ({
  default: () => <div data-testid="device-grants-settings" />,
}));
vi.mock('./components/AssistantActivitySettings', () => ({
  default: () => <div data-testid="assistant-activity-settings" />,
}));
// Removed from Settings entirely: markers prove it stays off every section.
vi.mock('./components/LinkFieldTypesSettings', () => ({
  default: () => <div data-testid="link-field-types-settings" />,
}));
vi.mock('./components/BuildVersionCard', () => ({
  default: () => <div data-testid="build-version-card" />,
}));
vi.mock('./components/EntitiesFromContactsSettings', () => ({
  default: () => <div data-testid="entities-from-contacts-settings" />,
}));

vi.mock('./api/auth', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/auth')>();
  return { ...actual, changePassword: vi.fn() };
});
vi.mock('./api/apiTokens', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/apiTokens')>();
  return {
    ...actual,
    getApiTokens: vi.fn(),
    createApiTokenWithScopes: vi.fn(),
    revokeApiToken: vi.fn(),
    revokeAllApiTokens: vi.fn(),
    rotateApiToken: vi.fn(),
  };
});
// T90 self-contact picker: these modules fire on mount / on interaction.
vi.mock('./api/contacts', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/contacts')>();
  return { ...actual, getContacts: vi.fn(), getContactsByUid: vi.fn() };
});
vi.mock('./api/users', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/users')>();
  return {
    ...actual,
    updateSelfContact: vi.fn(),
    updateTimeFormat: vi.fn(),
    updateLanguage: vi.fn(),
    updateDateFormat: vi.fn(),
  };
});
vi.mock('./api/admin', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./api/admin')>();
  return { ...actual, getCurrentUser: vi.fn() };
});
vi.mock('./auth', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./auth')>();
  return { ...actual, fetchAndCacheUserInfo: vi.fn(), isAdmin: vi.fn() };
});

// jsdom doesn't implement matchMedia; AppThemeProvider's system-theme
// listener needs it to exist.
beforeEach(() => {
  window.matchMedia =
    window.matchMedia ||
    (() =>
      ({
        matches: false,
        addEventListener: () => {},
        removeEventListener: () => {},
        addListener: () => {},
        removeListener: () => {},
      }) as unknown as MediaQueryList);

  vi.mocked(changePassword).mockReset();
  vi.mocked(getApiTokens).mockReset();
  vi.mocked(createApiTokenWithScopes).mockReset();
  vi.mocked(revokeApiToken).mockReset();
  vi.mocked(revokeAllApiTokens).mockReset();
  vi.mocked(rotateApiToken).mockReset();
  vi.mocked(getApiTokens).mockResolvedValue({ tokens: [] });

  // T90: reset the picker mocks. Default /users/me has no self contact and
  // no contacts resolve.
  vi.mocked(getCurrentUser).mockReset();
  vi.mocked(getCurrentUser).mockResolvedValue({
    id: 1,
    email: 'tester@example.com',
    username: 'tester',
    language: 'en',
    is_admin: false,
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    self_contact_vcard_uid: null,
  });
  vi.mocked(getContacts).mockReset();
  vi.mocked(getContacts).mockResolvedValue({ contacts: [], next_cursor: '', limit: 100 });
  vi.mocked(getContactsByUid).mockReset();
  vi.mocked(getContactsByUid).mockResolvedValue(new Map());
  vi.mocked(updateSelfContact).mockReset();
  vi.mocked(updateLanguage).mockReset();
  vi.mocked(updateLanguage).mockResolvedValue('ok');
  vi.mocked(updateDateFormat).mockReset();
  vi.mocked(updateDateFormat).mockResolvedValue('ok');
  vi.mocked(fetchAndCacheUserInfo).mockReset();
  vi.mocked(isAdmin).mockReset();
  vi.mocked(isAdmin).mockReturnValue(false);
});

function apiToken(overrides: Partial<ApiToken> = {}): ApiToken {
  return {
    id: 1,
    name: 'CI token',
    created_at: '2026-01-01T00:00:00Z',
    last_used_at: null,
    revoked_at: null,
    expires_at: null,
    scope: 'full',
    scopes: ['carddav', 'caldav', 'api:read', 'api:write', 'mcp'],
    ...overrides,
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function contact(overrides: Partial<Contact> = {}): Contact {
  return { ID: 1, firstname: 'First', lastname: 'Last', ...overrides };
}

function renderPage(section: SettingsSection = 'account') {
  return render(
    <AppThemeProvider>
      <DateFormatProvider>
        <SnackbarProvider>
          <SettingsPage section={section} />
        </SnackbarProvider>
      </DateFormatProvider>
    </AppThemeProvider>,
  );
}

// --- Section headings and document titles --------------------------------

const SECTION_TITLES: readonly [SettingsSection, string][] = [
  ['account', 'Account'],
  ['appearance', 'Appearance'],
  ['privacy', 'Privacy & Security'],
  ['tracking', 'Tracking & Notifications'],
  ['integrations', 'Integrations'],
];

test.each(SECTION_TITLES)(
  'section %s renders its own level-1 heading and document title',
  (section, title) => {
    renderPage(section);

    expect(screen.getByRole('heading', { level: 1, name: title })).toBeInTheDocument();
    expect(document.title).toBe(`${title} · Mycorrhizal CRM`);
  },
);

// --- Section composition --------------------------------------------------

const ALL_SECTION_MARKERS = [
  'two-factor-settings',
  'passkey-settings',
  'dav-password-settings',
  'sessions-settings',
  'delete-account-settings',
  'device-grants-settings',
  'assistant-activity-settings',
  'birthday-filter-settings',
  'notification-settings',
  'carddav-sync-scope-settings',
  'calendar-sync-settings',
  'contact-sync-settings',
  'feeds-settings',
  'webhooks-settings',
  'immich-settings',
  'paperless-settings',
  'geo-pulse-settings',
  'seafile-settings',
  'nextcloud-settings',
];

function expectOnlyMarkers(...present: string[]) {
  for (const marker of ALL_SECTION_MARKERS) {
    if (present.includes(marker)) {
      expect(screen.getByTestId(marker)).toBeInTheDocument();
    } else {
      expect(screen.queryByTestId(marker)).not.toBeInTheDocument();
    }
  }
}

test('the account section shows only the account cards', async () => {
  renderPage('account');

  expect(screen.getByRole('heading', { level: 2, name: 'Your contact' })).toBeInTheDocument();
  expect(screen.getByRole('heading', { level: 2, name: 'Change password' })).toBeInTheDocument();
  expect(screen.getByRole('button', { name: /create token/i })).toBeInTheDocument();
  await waitFor(() => expect(screen.getByText(/no api tokens/i)).toBeInTheDocument());
  expectOnlyMarkers(
    'two-factor-settings',
    'passkey-settings',
    'dav-password-settings',
    'sessions-settings',
    'delete-account-settings',
  );

  // Appearance cards stay off the account section.
  expect(screen.queryByRole('combobox', { name: 'Language' })).not.toBeInTheDocument();
  expect(screen.queryByRole('combobox', { name: 'Date format' })).not.toBeInTheDocument();
  expect(screen.queryByRole('combobox', { name: 'Time format' })).not.toBeInTheDocument();
  expect(screen.queryByRole('combobox', { name: 'Theme' })).not.toBeInTheDocument();
});

test('the appearance section shows only the appearance cards', async () => {
  renderPage('appearance');

  expect(screen.getByRole('heading', { level: 1, name: 'Appearance' })).toBeInTheDocument();
  expect(screen.getByRole('heading', { level: 2, name: 'Appearance' })).toBeInTheDocument();
  expect(screen.getByRole('combobox', { name: 'Language' })).toBeInTheDocument();
  expect(screen.getByRole('combobox', { name: 'Date format' })).toBeInTheDocument();
  expect(screen.getByRole('combobox', { name: 'Time format' })).toBeInTheDocument();
  expect(screen.getByRole('combobox', { name: 'Theme' })).toBeInTheDocument();
  expectOnlyMarkers();

  expect(screen.queryByRole('heading', { level: 2, name: 'Your contact' })).not.toBeInTheDocument();
  expect(
    screen.queryByRole('heading', { level: 2, name: 'Change password' }),
  ).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /create token/i })).not.toBeInTheDocument();
});

test.each(SECTION_TITLES.filter(([section]) => section !== 'account'))(
  'section %s makes no token, current-user or contacts request',
  async (section, title) => {
    renderPage(section);
    await screen.findByRole('heading', { level: 1, name: title });
    await act(async () => {});

    expect(getApiTokens).not.toHaveBeenCalled();
    expect(getCurrentUser).not.toHaveBeenCalled();
    expect(getContacts).not.toHaveBeenCalled();
    expect(getContactsByUid).not.toHaveBeenCalled();
  },
);

test('the privacy section shows only the privacy cards', () => {
  renderPage('privacy');

  expectOnlyMarkers('device-grants-settings', 'assistant-activity-settings');
  expect(screen.queryByRole('heading', { level: 2, name: 'Your contact' })).not.toBeInTheDocument();
  expect(screen.queryByRole('combobox', { name: 'Language' })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /create token/i })).not.toBeInTheDocument();
});

test('the tracking section shows only the tracking cards', () => {
  renderPage('tracking');

  expectOnlyMarkers('birthday-filter-settings', 'notification-settings');
  expect(screen.queryByRole('heading', { level: 2, name: 'Your contact' })).not.toBeInTheDocument();
  expect(screen.queryByRole('combobox', { name: 'Language' })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /create token/i })).not.toBeInTheDocument();
});

test('the integrations section shows only the integration cards', () => {
  renderPage('integrations');

  expectOnlyMarkers(
    'carddav-sync-scope-settings',
    'calendar-sync-settings',
    'contact-sync-settings',
    'feeds-settings',
    'webhooks-settings',
    'immich-settings',
    'paperless-settings',
    'geo-pulse-settings',
    'seafile-settings',
    'nextcloud-settings',
  );
  expect(screen.queryByRole('heading', { level: 2, name: 'Your contact' })).not.toBeInTheDocument();
  expect(screen.queryByRole('combobox', { name: 'Language' })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /create token/i })).not.toBeInTheDocument();
  expect(getApiTokens).not.toHaveBeenCalled();
});

test.each(SECTION_TITLES)(
  'section %s leaves removed panels off Settings (even for admins)',
  (section) => {
    vi.mocked(isAdmin).mockReturnValue(true);
    renderPage(section);

    expect(screen.queryByTestId('link-field-types-settings')).not.toBeInTheDocument();
    expect(screen.queryByTestId('build-version-card')).not.toBeInTheDocument();
    expect(screen.queryByTestId('entities-from-contacts-settings')).not.toBeInTheDocument();
    expect(screen.queryByRole('link', { name: 'View system status' })).not.toBeInTheDocument();
  },
);

// --- Language ---------------------------------------------------------------

test('the language select shows the active language even when the detected tag is regional', async () => {
  // Before a preference is saved, i18n.language is the browser's tag (en-US);
  // the select used to bind to it, match no option and render blank (and MUI
  // warned "out-of-range value" on every render).
  await i18n.changeLanguage('en-US');
  try {
    renderPage('appearance');
    expect(screen.getByRole('combobox', { name: 'Language' })).toHaveTextContent('English');
  } finally {
    await i18n.changeLanguage('en');
  }
});

test('changing the language updates i18n and syncs to the backend', async () => {
  try {
    renderPage('appearance');
    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Language' }));
    fireEvent.click(within(screen.getByRole('listbox')).getByRole('option', { name: 'Deutsch' }));

    await waitFor(() => expect(updateLanguage).toHaveBeenCalledWith('de'));
    expect(i18n.resolvedLanguage).toBe('de');
  } finally {
    await i18n.changeLanguage('en');
  }
});

test('changing the date format shows the new format and syncs to the backend', async () => {
  setDateFormatPreference('eu');
  try {
    renderPage('appearance');
    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Date format' }));
    fireEvent.click(
      within(screen.getByRole('listbox')).getByRole('option', { name: 'ISO (YYYY-MM-DD)' }),
    );

    await waitFor(() => expect(updateDateFormat).toHaveBeenCalledWith('iso'));
    expect(screen.getByRole('combobox', { name: 'Date format' })).toHaveTextContent(
      'ISO (YYYY-MM-DD)',
    );
  } finally {
    setDateFormatPreference('eu');
  }
});

// --- Time format (issue #1830) ------------------------------------------

test('the Time format control offers Automatic / 12-hour / 24-hour and persists the choice', async () => {
  vi.mocked(updateTimeFormat).mockReset();
  vi.mocked(updateTimeFormat).mockResolvedValue('ok');
  setTimeFormat('auto');
  try {
    renderPage('appearance');

    const select = screen.getByRole('combobox', { name: 'Time format' });
    expect(select).toHaveTextContent('Automatic (follows your language)');

    fireEvent.mouseDown(select);
    const listbox = within(screen.getByRole('listbox'));
    expect(listbox.getAllByRole('option').map((o) => o.textContent)).toEqual([
      'Automatic (follows your language)',
      '12-hour (3:30 PM)',
      '24-hour (15:30)',
    ]);
    fireEvent.click(listbox.getByRole('option', { name: '24-hour (15:30)' }));

    await waitFor(() => expect(updateTimeFormat).toHaveBeenCalledWith('24h'));
    expect(getTimeFormat()).toBe('24h');
    expect(window.localStorage.getItem('timeFormat')).toBe('24h');
    expect(screen.getByRole('combobox', { name: 'Time format' })).toHaveTextContent('24-hour');
  } finally {
    setTimeFormat('auto');
  }
});

test('a failed backend sync keeps the local time-format choice', async () => {
  vi.mocked(updateTimeFormat).mockReset();
  vi.mocked(updateTimeFormat).mockRejectedValue(new UserFacingError('offline'));
  const errorSpy = silenceAppConsoleErrors();
  setTimeFormat('auto');
  try {
    renderPage('appearance');
    fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Time format' }));
    fireEvent.click(within(screen.getByRole('listbox')).getByRole('option', { name: /^12-hour/ }));

    await waitFor(() => expect(errorSpy).toHaveBeenCalled());
    expect(getTimeFormat()).toBe('12h');
  } finally {
    errorSpy.mockRestore();
    setTimeFormat('auto');
  }
});

// --- Password change ---------------------------------------------------

// #4237: OIDC accounts have no local password, so the card (which can only
// ever answer "Current password is incorrect") must stay hidden. An older
// server that omits the field behaves as today (shown).
test.each([
  { has_password: false, shown: false },
  { has_password: true, shown: true },
  { has_password: undefined, shown: true },
])(
  'the change-password card is shown only for accounts with a local password (has_password=$has_password)',
  async ({ has_password, shown }) => {
    const base = {
      id: 1,
      email: 'tester@example.com',
      username: 'tester',
      language: 'en',
      is_admin: false,
      created_at: '2026-01-01T00:00:00Z',
      updated_at: '2026-01-01T00:00:00Z',
      self_contact_vcard_uid: null,
    };
    vi.mocked(getCurrentUser).mockResolvedValue(
      has_password === undefined ? base : { ...base, has_password },
    );
    renderPage('account');

    await waitFor(() => expect(getCurrentUser).toHaveBeenCalledTimes(1));
    await act(async () => {});
    if (shown) {
      expect(
        screen.getByRole('heading', { level: 2, name: 'Change password' }),
      ).toBeInTheDocument();
      expect(screen.getByLabelText('Current password *')).toBeInTheDocument();
    } else {
      expect(
        screen.queryByRole('heading', { level: 2, name: 'Change password' }),
      ).not.toBeInTheDocument();
      expect(screen.queryByLabelText('Current password *')).not.toBeInTheDocument();
    }
  },
);

// #2675 (WCAG 1.3.5): the change-password fields declare their purpose.
test('the change-password fields carry autocomplete tokens', () => {
  renderPage();
  expect(screen.getByLabelText('Current password *')).toHaveAttribute(
    'autocomplete',
    'current-password',
  );
  expect(screen.getByLabelText('New password *')).toHaveAttribute('autocomplete', 'new-password');
  expect(screen.getByLabelText('Confirm new password *')).toHaveAttribute(
    'autocomplete',
    'new-password',
  );
});

test('changing the password submits current/new and shows the success message', async () => {
  vi.mocked(changePassword).mockResolvedValue('Password updated successfully.');
  renderPage();

  fireEvent.change(screen.getByLabelText('Current password *'), { target: { value: 'old-pass' } });
  fireEvent.change(screen.getByLabelText('New password *'), { target: { value: 'new-pass-123' } });
  fireEvent.change(screen.getByLabelText('Confirm new password *'), {
    target: { value: 'new-pass-123' },
  });
  fireEvent.click(screen.getByRole('button', { name: /update password/i }));

  await waitFor(() => expect(changePassword).toHaveBeenCalledWith('old-pass', 'new-pass-123'));
  await waitFor(() =>
    expect(screen.getByText('Password updated successfully.')).toBeInTheDocument(),
  );

  // The form clears the sensitive fields after a successful change.
  expect((screen.getByLabelText('Current password *') as HTMLInputElement).value).toBe('');
  expect((screen.getByLabelText('New password *') as HTMLInputElement).value).toBe('');
});

test('a mismatched confirmation is rejected before calling the API', async () => {
  renderPage();

  fireEvent.change(screen.getByLabelText('Current password *'), { target: { value: 'old-pass' } });
  fireEvent.change(screen.getByLabelText('New password *'), { target: { value: 'new-pass-123' } });
  fireEvent.change(screen.getByLabelText('Confirm new password *'), {
    target: { value: 'does-not-match' },
  });
  fireEvent.click(screen.getByRole('button', { name: /update password/i }));

  await waitFor(() => expect(screen.getByText(/do not match/i)).toBeInTheDocument());
  expect(changePassword).not.toHaveBeenCalled();
});

test('a rejected password change surfaces the server error', async () => {
  vi.mocked(changePassword).mockRejectedValue(new UserFacingError('current password is incorrect'));
  renderPage();

  fireEvent.change(screen.getByLabelText('Current password *'), { target: { value: 'wrong' } });
  fireEvent.change(screen.getByLabelText('New password *'), { target: { value: 'new-pass-123' } });
  fireEvent.change(screen.getByLabelText('Confirm new password *'), {
    target: { value: 'new-pass-123' },
  });
  fireEvent.click(screen.getByRole('button', { name: /update password/i }));

  await waitFor(() =>
    expect(screen.getByText('current password is incorrect')).toBeInTheDocument(),
  );
});

// --- API tokens ----------------------------------------------------------

test('shows the empty state when there are no API tokens', async () => {
  renderPage();
  await waitFor(() => expect(screen.getByText(/no api tokens/i)).toBeInTheDocument());
});

test('lists an existing token with its scope and status', async () => {
  vi.mocked(getApiTokens).mockResolvedValue({
    tokens: [apiToken({ name: 'Sync script', scope: 'carddav' })],
  });
  renderPage();

  await waitFor(() => expect(screen.getByText('Sync script')).toBeInTheDocument());
  // The token description is user content, so the pseudo-locale scan must be
  // able to exempt it (issue #2883).
  expect(screen.getByText('Sync script')).toHaveAttribute('data-user-content');
  expect(screen.getByText('Contacts sync (CardDAV)')).toBeInTheDocument();
  expect(screen.getByText('Active')).toBeInTheDocument();
});

test('distinguishes read-only and read-write API and MCP token scopes (issue #3735)', async () => {
  vi.mocked(getApiTokens).mockResolvedValue({
    tokens: [
      apiToken({ id: 1, name: 'mcp-read', scope: 'custom', scopes: ['mcp', 'api:read'] }),
      apiToken({
        id: 2,
        name: 'mcp-write',
        scope: 'custom',
        scopes: ['mcp', 'api:read', 'api:write'],
      }),
    ],
  });
  renderPage();

  await waitFor(() => expect(screen.getByText('mcp-read')).toBeInTheDocument());
  const readRow = screen.getByText('mcp-read').closest('tr') as HTMLElement;
  const writeRow = screen.getByText('mcp-write').closest('tr') as HTMLElement;

  expect(within(readRow).getByText('API (read only)')).toBeInTheDocument();
  expect(within(readRow).getByText('MCP / AI assistant')).toBeInTheDocument();
  expect(within(readRow).queryByText('API (read and write)')).not.toBeInTheDocument();
  expect(
    within(readRow).queryByText('MCP / AI assistant (write tools available)'),
  ).not.toBeInTheDocument();

  expect(within(writeRow).getByText('API (read and write)')).toBeInTheDocument();
  expect(within(writeRow).queryByText('API (read only)')).not.toBeInTheDocument();
  expect(
    within(writeRow).getByText('MCP / AI assistant (write tools available)'),
  ).toBeInTheDocument();
});

test('a revoked token is labeled and has no revoke action', async () => {
  vi.mocked(getApiTokens).mockResolvedValue({
    tokens: [apiToken({ name: 'Old token', revoked_at: '2026-01-02T00:00:00Z' })],
  });
  renderPage();

  await waitFor(() => expect(screen.getByText('Old token')).toBeInTheDocument());
  expect(screen.getByText('Revoked')).toBeInTheDocument();
  // /revoke/i alone would also match the page-level "Revoke all" button, so
  // scope to the per-row action's own accessible name.
  expect(screen.queryByRole('button', { name: /revoke token/i })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: /rotate token/i })).not.toBeInTheDocument();
});

test('creating a token shows the secret exactly once and refreshes the list', async () => {
  const created = { ...apiToken({ id: 5, name: 'New token' }), token: 'mcrh_live_abc123' };
  vi.mocked(createApiTokenWithScopes).mockResolvedValue(created);

  renderPage();
  await waitFor(() => expect(screen.getByText(/no api tokens/i)).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /create token/i }));
  fireEvent.change(screen.getByLabelText(/description/i), { target: { value: 'New token' } });
  fireEvent.click(screen.getByRole('button', { name: /^create$/i }));

  await waitFor(() =>
    expect(createApiTokenWithScopes).toHaveBeenCalledWith(
      'New token',
      90,
      ['carddav', 'caldav', 'api:read', 'api:write', 'mcp'],
      false,
    ),
  );
  await waitFor(() => expect(screen.getByDisplayValue('mcrh_live_abc123')).toBeInTheDocument());
  await waitFor(() => expect(getApiTokens).toHaveBeenCalledTimes(2));

  // "Exactly once": closing the dialog must not leave the plaintext in the DOM.
  fireEvent.click(screen.getByRole('button', { name: /done, i saved it/i }));
  await waitFor(() =>
    expect(screen.queryByDisplayValue('mcrh_live_abc123')).not.toBeInTheDocument(),
  );
});

// #4152: repeated Enter must not create two tokens (the first secret would be
// lost). Both key presses share the synchronous in-flight guard.
test('repeated Enter while creating an API token sends only one create request', async () => {
  const pending = deferred<ApiTokenCreateResponse>();
  vi.mocked(createApiTokenWithScopes).mockReturnValue(pending.promise);

  renderPage();
  await waitFor(() => expect(screen.getByText(/no api tokens/i)).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /create token/i }));
  const dialog = await screen.findByRole('dialog');
  const description = within(dialog).getByLabelText(/description/i);
  fireEvent.change(description, { target: { value: 'Only once' } });

  act(() => {
    fireEvent.keyDown(description, { key: 'Enter' });
    fireEvent.keyDown(description, { key: 'Enter' });
  });

  await waitFor(() => expect(createApiTokenWithScopes).toHaveBeenCalledTimes(1));
  expect(createApiTokenWithScopes).toHaveBeenCalledTimes(1);

  // Every dialog control is locked while the create is pending, so it cannot
  // be dismissed and lose the one-time secret.
  expect(within(dialog).getByLabelText(/description/i)).toBeDisabled();
  expect(within(dialog).getByRole('combobox', { name: 'Expires in' })).toHaveAttribute(
    'aria-disabled',
    'true',
  );
  expect(within(dialog).getByRole('combobox', { name: 'Access' })).toHaveAttribute(
    'aria-disabled',
    'true',
  );
  expect(within(dialog).getByRole('switch', { name: 'Never expires' })).toBeDisabled();
  expect(within(dialog).getByRole('button', { name: /^create$/i })).toBeDisabled();
  expect(within(dialog).getByRole('button', { name: /^cancel$/i })).toBeDisabled();

  await act(async () => {
    pending.resolve({ ...apiToken({ id: 21, name: 'Only once' }), token: 'mcrh_live_only_once' });
    await Promise.resolve();
  });
  await waitFor(() => expect(screen.getByDisplayValue('mcrh_live_only_once')).toBeInTheDocument());
  expect(createApiTokenWithScopes).toHaveBeenCalledTimes(1);
});

test('after a failed token create the user can submit again', async () => {
  vi.mocked(createApiTokenWithScopes)
    .mockRejectedValueOnce(new UserFacingError('Name is already taken'))
    .mockResolvedValueOnce({
      ...apiToken({ id: 22, name: 'Retry token' }),
      token: 'mcrh_live_retry',
    });

  renderPage();
  await waitFor(() => expect(screen.getByText(/no api tokens/i)).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /create token/i }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByLabelText(/description/i), {
    target: { value: 'Retry token' },
  });
  fireEvent.click(within(dialog).getByRole('button', { name: /^create$/i }));

  await waitFor(() => expect(screen.getByText('Name is already taken')).toBeInTheDocument());
  expect(createApiTokenWithScopes).toHaveBeenCalledTimes(1);
  const retry = within(dialog).getByRole('button', { name: /^create$/i });
  expect(retry).toBeEnabled();
  expect(within(dialog).getByLabelText(/description/i)).toBeEnabled();

  fireEvent.click(retry);
  await waitFor(() => expect(createApiTokenWithScopes).toHaveBeenCalledTimes(2));
  await waitFor(() => expect(screen.getByDisplayValue('mcrh_live_retry')).toBeInTheDocument());
});

test('Escape is ignored while a token create is pending and the secret still opens', async () => {
  const pending = deferred<ApiTokenCreateResponse>();
  vi.mocked(createApiTokenWithScopes).mockReturnValue(pending.promise);

  renderPage();
  await waitFor(() => expect(screen.getByText(/no api tokens/i)).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /create token/i }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByLabelText(/description/i), {
    target: { value: 'Pending token' },
  });
  fireEvent.click(within(dialog).getByRole('button', { name: /^create$/i }));
  await waitFor(() => expect(createApiTokenWithScopes).toHaveBeenCalledTimes(1));

  fireEvent.keyDown(dialog, { key: 'Escape' });
  // Give MUI's 225ms exit transition time to unmount a cancelled dialog.
  await act(async () => {
    await new Promise((resolve) => setTimeout(resolve, 300));
  });
  expect(screen.getByRole('heading', { name: 'Create app password' })).toBeInTheDocument();

  await act(async () => {
    pending.resolve({ ...apiToken({ id: 23, name: 'Pending token' }), token: 'mcrh_live_pending' });
    await Promise.resolve();
  });
  await waitFor(() => expect(screen.getByDisplayValue('mcrh_live_pending')).toBeInTheDocument());
});

test('rotating a token twice quickly sends only one request', async () => {
  vi.mocked(getApiTokens).mockResolvedValue({
    tokens: [apiToken({ id: 4, name: 'Quick rotate' })],
  });
  const pending = deferred<ApiTokenCreateResponse>();
  vi.mocked(rotateApiToken).mockReturnValue(pending.promise);

  renderPage();
  await screen.findByText('Quick rotate');

  fireEvent.click(screen.getByRole('button', { name: /rotate token/i }));
  const dialog = await screen.findByRole('dialog');
  const rotate = within(dialog).getByRole('button', { name: /^rotate$/i });
  act(() => {
    fireEvent.click(rotate);
    fireEvent.click(rotate);
  });

  await waitFor(() => expect(rotateApiToken).toHaveBeenCalledTimes(1));
  expect(rotateApiToken).toHaveBeenCalledTimes(1);
  expect(within(dialog).getByRole('button', { name: /^rotate$/i })).toBeDisabled();
  expect(within(dialog).getByRole('button', { name: /^cancel$/i })).toBeDisabled();

  // Escape cannot dismiss the rotate dialog while its secret is pending.
  fireEvent.keyDown(dialog, { key: 'Escape' });
  await act(async () => {
    await new Promise((resolve) => setTimeout(resolve, 300));
  });
  expect(screen.getByRole('heading', { name: 'Rotate token' })).toBeInTheDocument();

  await act(async () => {
    pending.resolve({
      ...apiToken({ id: 4, name: 'Quick rotate' }),
      token: 'mcrh_live_quick_rotate',
    });
    await Promise.resolve();
  });
  await waitFor(() =>
    expect(screen.getByDisplayValue('mcrh_live_quick_rotate')).toBeInTheDocument(),
  );
  expect(rotateApiToken).toHaveBeenCalledTimes(1);
});

test('the created-token dialog shows only the DAV URLs for its scopes', async () => {
  const created = {
    ...apiToken({
      id: 6,
      name: 'Contacts only',
      scope: 'custom',
      scopes: ['carddav'],
    }),
    token: 'mcrh_live_carddav_only',
  };
  vi.mocked(createApiTokenWithScopes).mockResolvedValue(created);

  renderPage();
  await waitFor(() => expect(screen.getByText(/no api tokens/i)).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /create token/i }));
  fireEvent.change(screen.getByLabelText(/description/i), { target: { value: 'Contacts only' } });
  fireEvent.click(screen.getByRole('button', { name: /^create$/i }));

  await screen.findByDisplayValue('mcrh_live_carddav_only');
  expect(screen.getByLabelText('CardDAV server URL')).toBeInTheDocument();
  expect(screen.queryByLabelText('CalDAV server URL')).not.toBeInTheDocument();
});

test('revoking a token requires confirmation before calling the API', async () => {
  vi.mocked(getApiTokens).mockResolvedValue({ tokens: [apiToken({ id: 3, name: 'To Revoke' })] });
  vi.mocked(revokeApiToken).mockResolvedValue(undefined);

  renderPage();
  await waitFor(() => expect(screen.getByText('To Revoke')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /revoke token/i }));
  expect(revokeApiToken).not.toHaveBeenCalled();
  expect(screen.getByText(/revoke token/i)).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: /^revoke$/i }));

  await waitFor(() => expect(revokeApiToken).toHaveBeenCalledWith(3));
});

test('revoke-all is disabled with no active tokens and requires confirmation once enabled', async () => {
  vi.mocked(getApiTokens).mockResolvedValue({
    tokens: [apiToken({ id: 9, name: 'Revoked already', revoked_at: '2026-01-02T00:00:00Z' })],
  });
  renderPage();
  await waitFor(() => expect(screen.getByText('Revoked already')).toBeInTheDocument());

  expect(screen.getByRole('button', { name: /revoke all/i })).toBeDisabled();
});

test('revoke-all confirms before calling the API and shows the revoked count', async () => {
  vi.mocked(getApiTokens).mockResolvedValue({
    tokens: [apiToken({ id: 1, name: 'One' }), apiToken({ id: 2, name: 'Two' })],
  });
  vi.mocked(revokeAllApiTokens).mockResolvedValue({ revoked: 2 });

  renderPage();
  await waitFor(() => expect(screen.getByText('One')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /^revoke all$/i }));
  expect(revokeAllApiTokens).not.toHaveBeenCalled();
  const dialog = screen.getByRole('dialog');
  expect(within(dialog).getByText(/revoke all tokens/i)).toBeInTheDocument();

  fireEvent.click(within(dialog).getByRole('button', { name: /^revoke all$/i }));

  await waitFor(() => expect(revokeAllApiTokens).toHaveBeenCalledTimes(1));
  await waitFor(() => expect(screen.getByText(/2 tokens revoked/i)).toBeInTheDocument());
});

test('rotating a token shows the new secret exactly once and refreshes the list', async () => {
  vi.mocked(getApiTokens).mockResolvedValue({
    tokens: [apiToken({ id: 4, name: 'Long runner' })],
  });
  const rotated = { ...apiToken({ id: 8, name: 'Long runner' }), token: 'mcrh_live_rotated456' };
  vi.mocked(rotateApiToken).mockResolvedValue(rotated);

  renderPage();
  await waitFor(() => expect(screen.getByText('Long runner')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /rotate token/i }));
  expect(rotateApiToken).not.toHaveBeenCalled();
  expect(screen.getByText(/rotating "long runner"/i)).toBeInTheDocument();

  fireEvent.click(screen.getByRole('button', { name: /^rotate$/i }));

  await waitFor(() => expect(rotateApiToken).toHaveBeenCalledWith(4));
  await waitFor(() => expect(screen.getByDisplayValue('mcrh_live_rotated456')).toBeInTheDocument());
  // "Token rotated" (dialog heading) vs. the "Token rotated successfully"
  // snackbar -- match the heading specifically to avoid ambiguity.
  expect(screen.getByRole('heading', { name: 'Token rotated' })).toBeInTheDocument();
  await waitFor(() => expect(getApiTokens).toHaveBeenCalledTimes(2));

  // "Exactly once": closing the dialog must not leave the plaintext in the DOM.
  fireEvent.click(screen.getByRole('button', { name: /done, i saved it/i }));
  await waitFor(() =>
    expect(screen.queryByDisplayValue('mcrh_live_rotated456')).not.toBeInTheDocument(),
  );
});

// --- Self contact picker (T90) ----------------------------------------------

test('shows the current self-contact in the picker (T90)', async () => {
  const me = contact({ ID: 7, uid: 'uid-me', firstname: 'Me', lastname: 'Contact' });
  vi.mocked(getCurrentUser).mockResolvedValue({
    id: 1,
    email: 'a@b.c',
    username: 'u',
    language: 'en',
    is_admin: false,
    created_at: '',
    updated_at: '',
    self_contact_vcard_uid: 'uid-me',
  });
  vi.mocked(getContactsByUid).mockResolvedValue(new Map([['uid-me', me]]));

  renderPage();

  await waitFor(() => expect(screen.getByDisplayValue('Me Contact')).toBeInTheDocument());
  expect(screen.getByRole('button', { name: /clear/i })).toBeInTheDocument();
});

test('selecting a contact patches the self contact and refreshes the cache (T90)', async () => {
  const bob = contact({ ID: 3, uid: 'uid-bob', firstname: 'Bob', lastname: 'Smith' });
  vi.mocked(getContacts).mockResolvedValue({ contacts: [bob], next_cursor: '', limit: 100 });

  renderPage();

  const input = await screen.findByLabelText('Which contact is you?');
  fireEvent.change(input, { target: { value: 'Bob' } });
  fireEvent.click(await screen.findByText('Bob Smith'));

  await waitFor(() => expect(updateSelfContact).toHaveBeenCalledWith('uid-bob'));
  await waitFor(() => expect(fetchAndCacheUserInfo).toHaveBeenCalled());
});

test('the clear button patches a null self contact (T90)', async () => {
  const me = contact({ ID: 7, uid: 'uid-me', firstname: 'Me', lastname: 'Contact' });
  vi.mocked(getCurrentUser).mockResolvedValue({
    id: 1,
    email: 'a@b.c',
    username: 'u',
    language: 'en',
    is_admin: false,
    created_at: '',
    updated_at: '',
    self_contact_vcard_uid: 'uid-me',
  });
  vi.mocked(getContactsByUid).mockResolvedValue(new Map([['uid-me', me]]));

  renderPage();

  fireEvent.click(await screen.findByRole('button', { name: /clear/i }));

  await waitFor(() => expect(updateSelfContact).toHaveBeenCalledWith(null));
  await waitFor(() => expect(fetchAndCacheUserInfo).toHaveBeenCalled());
});

test('a failed self-contact lookup leaves the picker empty and the page usable (T90)', async () => {
  vi.mocked(getCurrentUser).mockRejectedValue(new Error('boom'));
  renderPage();

  await waitFor(() => expect(getCurrentUser).toHaveBeenCalled());
  await act(async () => {});
  expect(getContactsByUid).not.toHaveBeenCalled();
  expect(screen.getByRole('heading', { level: 1, name: 'Account' })).toBeInTheDocument();
});

test('self-contact lookups settling after unmount do not update state (T90)', async () => {
  let rejectUser!: (error: Error) => void;
  vi.mocked(getCurrentUser).mockReturnValue(
    new Promise((_resolve, reject) => {
      rejectUser = reject;
    }),
  );
  const first = renderPage();
  await waitFor(() => expect(getCurrentUser).toHaveBeenCalled());
  first.unmount();
  rejectUser(new Error('late failure'));

  let resolveContacts!: (contacts: Map<string, Contact>) => void;
  vi.mocked(getCurrentUser).mockReset();
  vi.mocked(getCurrentUser).mockResolvedValue({
    id: 1,
    email: 'tester@example.com',
    username: 'tester',
    language: 'en',
    is_admin: false,
    created_at: '2026-01-01T00:00:00Z',
    updated_at: '2026-01-01T00:00:00Z',
    self_contact_vcard_uid: 'uid-me',
  });
  vi.mocked(getContactsByUid).mockReturnValue(
    new Promise((resolve) => {
      resolveContacts = resolve;
    }),
  );
  const second = renderPage();
  await waitFor(() => expect(getContactsByUid).toHaveBeenCalledWith(['uid-me']));
  second.unmount();
  resolveContacts(new Map());

  await act(async () => {});
  // Only the self-contact effect asks for the current user; the DAV password
  // card (the other caller) is stubbed out in this file.
  expect(getCurrentUser).toHaveBeenCalledTimes(1);
});

test('a failed self-contact save surfaces the error and keeps the old selection (T90)', async () => {
  const me = contact({ ID: 7, uid: 'uid-me', firstname: 'Me', lastname: 'Contact' });
  vi.mocked(getCurrentUser).mockResolvedValue({
    id: 1,
    email: 'a@b.c',
    username: 'u',
    language: 'en',
    is_admin: false,
    created_at: '',
    updated_at: '',
    self_contact_vcard_uid: 'uid-me',
  });
  vi.mocked(getContactsByUid).mockResolvedValue(new Map([['uid-me', me]]));
  vi.mocked(updateSelfContact).mockRejectedValue(
    new UserFacingError("Couldn't update your self contact."),
  );

  renderPage();
  await waitFor(() => expect(screen.getByDisplayValue('Me Contact')).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /clear/i }));

  await waitFor(() => expect(updateSelfContact).toHaveBeenCalledWith(null));
  await waitFor(() =>
    expect(screen.getByText("Couldn't update your self contact.")).toBeInTheDocument(),
  );
  expect(screen.getByDisplayValue('Me Contact')).toBeInTheDocument();
  expect(fetchAndCacheUserInfo).not.toHaveBeenCalled();
});

test('the create-token dialog closes from Escape or Cancel without creating a token', async () => {
  renderPage('account');
  await waitFor(() => expect(screen.getByText(/no api tokens/i)).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /create token/i }));
  let dialog = await screen.findByRole('dialog');
  expect(within(dialog).getByText('Create app password')).toBeInTheDocument();
  fireEvent.keyDown(dialog, { key: 'Escape' });
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /create token/i }));
  dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: /^cancel$/i }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  expect(createApiTokenWithScopes).not.toHaveBeenCalled();
});

test('the create-token dialog expiry, never-expires and scope controls feed the submitted token', async () => {
  const created = { ...apiToken({ id: 12, name: 'Enter token' }), token: 'mcrh_live_enter' };
  vi.mocked(createApiTokenWithScopes).mockResolvedValue(created);
  renderPage('account');
  await waitFor(() => expect(screen.getByText(/no api tokens/i)).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /create token/i }));
  const dialog = await screen.findByRole('dialog');
  fireEvent.change(within(dialog).getByLabelText('Description'), {
    target: { value: 'Enter token' },
  });

  fireEvent.mouseDown(within(dialog).getByRole('combobox', { name: 'Expires in' }));
  fireEvent.click(within(screen.getByRole('listbox')).getByRole('option', { name: '30 days' }));

  fireEvent.mouseDown(within(dialog).getByRole('combobox', { name: 'Access' }));
  fireEvent.click(
    within(screen.getByRole('listbox')).getByRole('option', {
      name: 'Contacts sync (CardDAV)',
    }),
  );
  const neverExpires = within(dialog).getByRole('switch', { name: 'Never expires' });
  expect(neverExpires).toBeEnabled();
  fireEvent.click(neverExpires);
  expect(neverExpires).toBeChecked();

  fireEvent.mouseDown(within(dialog).getByRole('combobox', { name: 'Access' }));
  fireEvent.click(
    within(screen.getByRole('listbox')).getByRole('option', { name: 'API / automation' }),
  );
  expect(within(dialog).getByRole('switch', { name: 'Never expires' })).not.toBeChecked();
  expect(within(dialog).getByRole('switch', { name: 'Never expires' })).toBeDisabled();

  fireEvent.keyDown(within(dialog).getByLabelText('Description'), { key: 'Enter' });
  await waitFor(() =>
    expect(createApiTokenWithScopes).toHaveBeenCalledWith(
      'Enter token',
      30,
      ['api:read', 'api:write'],
      false,
    ),
  );
});

test('Escape closes the one-time token dialog and removes the secret', async () => {
  const created = { ...apiToken({ id: 13, name: 'Once' }), token: 'mcrh_live_once' };
  vi.mocked(createApiTokenWithScopes).mockResolvedValue(created);
  renderPage('account');
  await waitFor(() => expect(screen.getByText(/no api tokens/i)).toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /create token/i }));
  fireEvent.change(screen.getByLabelText(/description/i), { target: { value: 'Once' } });
  fireEvent.click(screen.getByRole('button', { name: /^create$/i }));

  await screen.findByDisplayValue('mcrh_live_once');
  const dialog = screen
    .getByRole('heading', { name: 'Token created' })
    .closest('[role="dialog"]') as HTMLElement;
  fireEvent.keyDown(dialog, { key: 'Escape' });
  await waitFor(() => expect(screen.queryByDisplayValue('mcrh_live_once')).not.toBeInTheDocument());
});

test('the revoke, revoke-all and rotate dialogs dismiss from Cancel and Escape without calling the API', async () => {
  vi.mocked(getApiTokens).mockResolvedValue({
    tokens: [apiToken({ id: 14, name: 'Runner' })],
  });
  renderPage('account');
  await screen.findByText('Runner');

  fireEvent.click(screen.getByRole('button', { name: /revoke token/i }));
  let dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: /^cancel$/i }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /revoke token/i }));
  dialog = await screen.findByRole('dialog');
  fireEvent.keyDown(dialog, { key: 'Escape' });
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /^revoke all$/i }));
  dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: /^cancel$/i }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /^revoke all$/i }));
  dialog = await screen.findByRole('dialog');
  fireEvent.keyDown(dialog, { key: 'Escape' });
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  fireEvent.click(screen.getByRole('button', { name: /rotate token/i }));
  dialog = await screen.findByRole('dialog');
  fireEvent.click(within(dialog).getByRole('button', { name: /^cancel$/i }));
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /rotate token/i }));
  dialog = await screen.findByRole('dialog');
  fireEvent.keyDown(dialog, { key: 'Escape' });
  await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());

  expect(revokeApiToken).not.toHaveBeenCalled();
  expect(revokeAllApiTokens).not.toHaveBeenCalled();
  expect(rotateApiToken).not.toHaveBeenCalled();
});

// #2920: each token action's failure is worded by getErrorMessageOr, so a
// network failure names the condition rather than the raw "Failed to fetch".
test.each([
  {
    action: 'create',
    run: () => {
      vi.mocked(createApiTokenWithScopes).mockRejectedValue(new TypeError('Failed to fetch'));
      fireEvent.click(screen.getByRole('button', { name: /create token/i }));
      fireEvent.change(screen.getByLabelText(/description/i), { target: { value: 'New' } });
      fireEvent.click(screen.getByRole('button', { name: /^create$/i }));
    },
  },
  {
    action: 'revoke',
    run: () => {
      vi.mocked(revokeApiToken).mockRejectedValue(new TypeError('Failed to fetch'));
      fireEvent.click(screen.getByRole('button', { name: /revoke token/i }));
      fireEvent.click(screen.getByRole('button', { name: /^revoke$/i }));
    },
  },
  {
    action: 'revoke all',
    run: () => {
      vi.mocked(revokeAllApiTokens).mockRejectedValue(new TypeError('Failed to fetch'));
      fireEvent.click(screen.getByRole('button', { name: /^revoke all$/i }));
      fireEvent.click(
        within(screen.getByRole('dialog')).getByRole('button', { name: /^revoke all$/i }),
      );
    },
  },
  {
    action: 'rotate',
    run: () => {
      vi.mocked(rotateApiToken).mockRejectedValue(new TypeError('Failed to fetch'));
      fireEvent.click(screen.getByRole('button', { name: /rotate token/i }));
      fireEvent.click(screen.getByRole('button', { name: /^rotate$/i }));
    },
  },
])('a failed token $action shows the translated network error (#2920)', async ({ run }) => {
  vi.mocked(getApiTokens).mockResolvedValue({ tokens: [apiToken({ id: 4, name: 'Runner' })] });
  renderPage();
  await waitFor(() => expect(screen.getByText('Runner')).toBeInTheDocument());

  run();

  expect(
    await screen.findByText("Couldn't reach the server. Check your connection and try again."),
  ).toBeInTheDocument();
  expect(screen.queryByText('Failed to fetch')).not.toBeInTheDocument();
});

test('reads the cached username again when cached user info changes (#4129)', async () => {
  localStorage.setItem(
    'user_info',
    JSON.stringify({ user_id: 1, username: 'old-name', is_admin: true }),
  );
  vi.mocked(createApiTokenWithScopes).mockResolvedValue({
    ...apiToken({ id: 20, name: 'Sync' }),
    token: 'mcrh_live_sync',
    scope: 'carddav',
    scopes: ['carddav'],
  });
  renderPage('account');
  await waitFor(() => expect(screen.getByText(/no api tokens/i)).toBeInTheDocument());
  fireEvent.click(screen.getByRole('button', { name: /create token/i }));
  fireEvent.change(screen.getByLabelText(/description/i), { target: { value: 'Sync' } });
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Access' }));
  fireEvent.click(
    within(screen.getByRole('listbox')).getByRole('option', {
      name: 'Contacts sync (CardDAV)',
    }),
  );
  fireEvent.click(screen.getByRole('button', { name: /^create$/i }));
  await waitFor(() => expect(screen.getByDisplayValue('old-name')).toBeInTheDocument());

  act(() => {
    localStorage.setItem(
      'user_info',
      JSON.stringify({ user_id: 1, username: 'new-name', is_admin: true }),
    );
    window.dispatchEvent(new Event(USER_INFO_CHANGED_EVENT));
  });

  expect(await screen.findByDisplayValue('new-name')).toBeInTheDocument();
  localStorage.removeItem('user_info');
});

test('a corrupt cached username and an unrelated storage event are tolerated (#4129)', async () => {
  localStorage.setItem('user_info', '{not json');
  renderPage('account');
  await waitFor(() => expect(screen.getByText(/no api tokens/i)).toBeInTheDocument());
  act(() => {
    window.dispatchEvent(new StorageEvent('storage', { key: 'unrelated' }));
    window.dispatchEvent(new StorageEvent('storage', { key: 'user_info' }));
    window.dispatchEvent(new StorageEvent('storage', { key: null }));
  });
  expect(screen.getByRole('heading', { level: 1, name: 'Account' })).toBeInTheDocument();
  localStorage.removeItem('user_info');
});

async function createAndRevealToken() {
  vi.mocked(createApiTokenWithScopes).mockResolvedValue({
    ...apiToken({ id: 5, name: 'New token' }),
    token: 'mcrh_live_abc123',
  });
  renderPage();
  await screen.findByText(/no api tokens/i);
  fireEvent.click(screen.getByRole('button', { name: /create token/i }));
  fireEvent.change(screen.getByLabelText(/description/i), { target: { value: 'New token' } });
  fireEvent.click(screen.getByRole('button', { name: /^create$/i }));
  await screen.findByDisplayValue('mcrh_live_abc123');
}

// --- copy feedback (issue #4436) --------------------------------------------

test.each(['working', 'unavailable', 'denied'] as const)(
  'API tokens are copied and confirmed when the clipboard is %s',
  async (mode) => {
    const copied = installClipboard(mode);
    await createAndRevealToken();
    focusAndClick(await screen.findByRole('button', { name: 'Copy' }));

    expect(await screen.findByRole('button', { name: 'Copied!' })).toBeInTheDocument();
    expect(copied).toEqual(['mcrh_live_abc123']);
    expect(screen.queryByText("Couldn't copy to clipboard")).not.toBeInTheDocument();
  },
);

test('API tokens that cannot be copied show an error, never "Copied!"', async () => {
  const copied = installClipboard('broken');
  await createAndRevealToken();
  focusAndClick(await screen.findByRole('button', { name: 'Copy' }));

  expect(await screen.findByText("Couldn't copy to clipboard")).toBeInTheDocument();
  expect(screen.queryByText('Copied!')).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: 'Copied!' })).not.toBeInTheDocument();
  expect(copied).toEqual([]);
});
