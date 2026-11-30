// #3041: with every theme role replaced by a distinct hot colour, no hex from
// the shipped Mycorrhizal theme may reach the rendered page. A component that
// hard-codes (or caches) a palette colour instead of reading the theme still
// shows its old colour here, so this catches literals that lint cannot.
import { cleanup, render, screen } from '@testing-library/react';
import mycorrhizalTheme from '@themes/mycorrhizal.json';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { AppThemeProvider } from '../AppThemeProvider';
import { getCurrentUser } from '../api/admin';
import { getApiTokens } from '../api/apiTokens';
import { listCircles } from '../api/circles';
import { getContacts, getContactsByUid } from '../api/contacts';
import { getFieldDefinitions } from '../api/fieldDefinitions';
import { searchAll } from '../api/search';
import { listTags } from '../api/tags';
import {
  getTwoFactorStatus,
  updateDAVPasswordPolicy,
  updateSelfContact,
  updateTimeFormat,
} from '../api/users';
import { fetchAndCacheUserInfo, isAdmin } from '../auth';
import ContactDetailPage from '../ContactDetailPage';
import ContactsPage from '../ContactsPage';
import ThemeSelect from '../components/ThemeSelect';
import { AnnouncerProvider } from '../context/AnnouncerContext';
import { SnackbarProvider } from '../context/SnackbarContext';
import { DateFormatProvider } from '../DateFormatProvider';
import SettingsPage from '../SettingsPage';

vi.mock('./generated/tokens', async () => (await import('./testTokens')).scrambledModule());
vi.mock('../api/contacts', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/contacts')>()),
  getContacts: vi.fn(),
  getContactsByUid: vi.fn(),
}));
vi.mock('../api/circles', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/circles')>()),
  listCircles: vi.fn(),
}));
vi.mock('../api/tags', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/tags')>()),
  listTags: vi.fn(),
}));
vi.mock('../api/fieldDefinitions', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/fieldDefinitions')>()),
  getFieldDefinitions: vi.fn(),
}));
vi.mock('../api/admin', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/admin')>()),
  getCurrentUser: vi.fn(),
}));
vi.mock('../api/search', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/search')>()),
  searchAll: vi.fn(),
}));
vi.mock('../auth', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../auth')>()),
  isAuthenticated: vi.fn(() => true),
  fetchAndCacheUserInfo: vi.fn(),
  isAdmin: vi.fn(() => false),
}));

// SettingsPage mounts these sibling sections; each fetches its own endpoints,
// which this file does not mock. Stub them out so the page under test is the
// one whose colours are inspected (same list as SettingsPage.test.tsx).
vi.mock('../components/WebhooksSettings', () => ({ default: () => null }));
vi.mock('../components/FeedsSettings', () => ({ default: () => null }));
vi.mock('../components/ImmichSettings', () => ({ default: () => null }));
vi.mock('../components/NotificationSettings', () => ({ default: () => null }));
vi.mock('../components/PaperlessSettings', () => ({ default: () => null }));
vi.mock('../components/SeafileSettings', () => ({ default: () => null }));
vi.mock('../components/NextcloudSettings', () => ({ default: () => null }));
vi.mock('../components/LinkFieldTypesSettings', () => ({ default: () => null }));
vi.mock('../components/GeoPulseSettings', () => ({ default: () => null }));
vi.mock('../components/CardDAVSyncScopeSettings', () => ({ default: () => null }));
vi.mock('../components/SessionsSettings', () => ({ default: () => null }));

vi.mock('../api/apiTokens', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/apiTokens')>()),
  getApiTokens: vi.fn(),
  createApiTokenWithScopes: vi.fn(),
  revokeApiToken: vi.fn(),
  revokeAllApiTokens: vi.fn(),
  rotateApiToken: vi.fn(),
}));
vi.mock('../api/webauthn', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/webauthn')>()),
  listPasskeys: vi.fn().mockResolvedValue([]),
}));
vi.mock('../api/users', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/users')>()),
  updateSelfContact: vi.fn(),
  updateTimeFormat: vi.fn(),
  getTwoFactorStatus: vi.fn(),
  updateDAVPasswordPolicy: vi.fn(),
}));

afterEach(() => {
  cleanup();
  vi.unstubAllGlobals();
  window.localStorage.clear();
});

beforeEach(() => {
  vi.mocked(getCurrentUser).mockResolvedValue({ enabled_contact_fields: null } as never);
  vi.mocked(listCircles).mockResolvedValue({
    circles: [],
    members: [],
    next_cursor: '',
    limit: 100,
  } as never);
  vi.mocked(listTags).mockResolvedValue({
    tags: [],
    contacts: [],
    next_cursor: '',
    limit: 100,
  } as never);
  vi.mocked(getFieldDefinitions).mockResolvedValue({ field_definitions: [] } as never);
  vi.mocked(searchAll).mockResolvedValue({
    query: '',
    resolved_relation: '',
    contacts: [],
    notes: [],
    activities: [],
  } as never);
  vi.mocked(getContacts).mockResolvedValue({
    contacts: [
      { ID: 1, uid: 'u1', firstname: 'Alice', lastname: '', archived: false, is_favorite: true },
    ],
    next_cursor: '',
    limit: 50,
    total: 1,
  } as never);
  vi.mocked(getContactsByUid).mockResolvedValue(new Map());
  vi.mocked(getApiTokens).mockResolvedValue({ tokens: [] } as never);
  vi.mocked(getTwoFactorStatus).mockResolvedValue({ enabled: false } as never);
  vi.mocked(updateDAVPasswordPolicy).mockResolvedValue(undefined as never);
  vi.mocked(updateSelfContact).mockResolvedValue(undefined as never);
  vi.mocked(updateTimeFormat).mockResolvedValue('ok' as never);
  vi.mocked(fetchAndCacheUserInfo).mockResolvedValue(undefined as never);
  vi.mocked(isAdmin).mockReturnValue(false);
});

/** Every colour in the shipped theme, as the forms a browser or emotion would emit. */
function mycorrhizalForms(): string[] {
  // Read through the @themes alias, not a path relative to the working
  // directory: Stryker runs vitest from a copy of frontend/ (nightly #3082),
  // where a parent-directory path does not exist. The alias is resolved by
  // walking up to the repo root in vitest.config.ts, from both locations.
  const hexes = new Set<string>();
  const walk = (node: unknown) => {
    if (node && typeof node === 'object') {
      const hex = (node as { hex?: unknown }).hex;
      if (typeof hex === 'string') hexes.add(hex.toLowerCase());
      for (const v of Object.values(node)) walk(v);
    }
  };
  walk(mycorrhizalTheme);
  return [...hexes].flatMap((h) => {
    const [r, g, b] = [1, 3, 5].map((i) => Number.parseInt(h.slice(i, i + 2), 16));
    return [h, `rgb(${r}, ${g}, ${b})`, `rgb(${r},${g},${b})`];
  });
}

/** Everything colour-bearing in the document: emotion's <style> rules plus inline styles. */
function renderedStyles(): string {
  const css = [...document.querySelectorAll('style')]
    .map((s) => s.textContent ?? '')
    .join('\n')
    .toLowerCase();
  const inline = [...document.querySelectorAll('[style]')]
    .map((e) => e.getAttribute('style') ?? '')
    .join('\n')
    .toLowerCase();
  return `${css}\n${inline}`;
}

function expectNoMycorrhizalColours() {
  const styles = renderedStyles();
  // Sanity: the scrambled theme did reach the page.
  expect(styles).toMatch(/#[0-9a-f]{6}|rgb\(/);
  const leaked = mycorrhizalForms().filter((form) => styles.includes(form));
  expect(leaked).toEqual([]);
}

test('Contacts renders only scrambled-theme colours', async () => {
  render(
    <AppThemeProvider>
      <MemoryRouter initialEntries={['/contacts']}>
        <DateFormatProvider>
          <SnackbarProvider>
            <AnnouncerProvider>
              <Routes>
                <Route path="/contacts" element={<ContactsPage />} />
              </Routes>
            </AnnouncerProvider>
          </SnackbarProvider>
        </DateFormatProvider>
      </MemoryRouter>
    </AppThemeProvider>,
  );
  expect(await screen.findByText('Alice')).toBeInTheDocument();
  expectNoMycorrhizalColours();
});

test('the Settings theme picker renders only scrambled-theme colours', () => {
  render(
    <AppThemeProvider>
      <ThemeSelect />
    </AppThemeProvider>,
  );
  expect(screen.getByRole('combobox')).toBeInTheDocument();
  expectNoMycorrhizalColours();
});

test('the full Settings page renders only scrambled-theme colours', async () => {
  render(
    <AppThemeProvider>
      <MemoryRouter initialEntries={['/settings']}>
        <DateFormatProvider>
          <SnackbarProvider>
            <Routes>
              <Route path="/settings" element={<SettingsPage />} />
            </Routes>
          </SnackbarProvider>
        </DateFormatProvider>
      </MemoryRouter>
    </AppThemeProvider>,
  );

  expect(await screen.findByText('Appearance')).toBeInTheDocument();
  expectNoMycorrhizalColours();
});

function jsonResponse(body: unknown): Response {
  return {
    ok: true,
    status: 200,
    statusText: 'OK',
    json: async () => body,
    text: async () => JSON.stringify(body),
  } as Response;
}

/** The page's mount-time happy path, reduced to the shapes it dereferences. */
function stubContactDetailApi() {
  const record = {
    id: 1,
    uid: 'alice-uid',
    etag: 'e-1',
    revision: 1,
    gender: '',
    photo: '',
    archived: false,
    is_favorite: false,
    card: {
      name: { components: [{ kind: 'given', value: 'Alice' }] },
      emails: [],
      phones: [],
      keywords: [],
    },
    crm: { kind: 'human' },
  };
  vi.stubGlobal(
    'fetch',
    vi.fn(async (input: RequestInfo | URL) => {
      const url =
        typeof input === 'string' ? input : input instanceof URL ? input.toString() : input.url;
      const path = new URL(url, 'http://localhost').pathname;
      if (path === '/api/v1/contacts/1') return jsonResponse(record);
      // The health-score endpoint returns a required object, unlike the
      // collection endpoints below: an empty {} is not a tolerated envelope --
      // ContactHeader would dereference a missing facet. Returning one made
      // this test fail whenever the fetch won the race against the first paint
      // (about 4 runs in 10, #3082).
      if (path === '/api/v1/contacts/1/score') {
        const facet = (reasonCode: string, reasonParams: Record<string, number>) => ({
          value: 50,
          weight: 20,
          reason: 'stub',
          reason_code: reasonCode,
          reason_params: reasonParams,
        });
        return jsonResponse({
          contact_id: 1,
          score: 50,
          band: 'moss',
          recency: facet('recency_days', { days: 2, interval_days: 30 }),
          frequency: facet('frequency_count', { count: 3, window_days: 90 }),
          closeness: facet('closeness_unknown', {}),
          reach_out: facet('reach_out_none', {}),
          last_updated: facet('last_updated_days', { days: 1 }),
          ambient: false,
          target: null,
        });
      }
      if (path === '/api/v1/contacts/1/field-visibility') {
        return jsonResponse({
          overrides: {},
          hide_empty: 'inherit',
          defaults: { fields: {}, hide_empty: false },
          resolved: { fields: {}, hide_empty: false },
        });
      }
      if (path === '/api/v1/users/me') return jsonResponse({ enabled_contact_fields: null });
      // Everything else is an auxiliary collection this colour test does not
      // exercise. Answer with a real error rather than a bare `{}`: several
      // panels treat a truthy response as a full payload and crash on a
      // missing field, which made this test fail whenever a fetch won the
      // race against the assertion (about 4 runs in 10, #3082).
      return {
        ok: false,
        status: 404,
        statusText: 'Not Found',
        json: async () => ({
          error: { message: 'endpoint not stubbed by this test', code: 'not_found' },
        }),
        text: async () => '{"error":{"message":"endpoint not stubbed by this test"}}',
      } as Response;
    }),
  );
}

test('Contact detail renders only scrambled-theme colours', async () => {
  stubContactDetailApi();
  render(
    <AppThemeProvider>
      <MemoryRouter initialEntries={['/contacts/1']}>
        <DateFormatProvider>
          <SnackbarProvider>
            <AnnouncerProvider>
              <Routes>
                <Route path="/contacts/:id" element={<ContactDetailPage />} />
              </Routes>
            </AnnouncerProvider>
          </SnackbarProvider>
        </DateFormatProvider>
      </MemoryRouter>
    </AppThemeProvider>,
  );

  expect(await screen.findByText('Alice')).toBeInTheDocument();
  expectNoMycorrhizalColours();
});
