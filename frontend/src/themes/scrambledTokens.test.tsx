// #3041: with every theme role replaced by a distinct hot colour, no hex from
// the shipped Mycorrhizal theme may reach the rendered page. A component that
// hard-codes (or caches) a palette colour instead of reading the theme still
// shows its old colour here, so this catches literals that lint cannot.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { AppThemeProvider } from '../AppThemeProvider';
import { getCurrentUser } from '../api/admin';
import { listCircles } from '../api/circles';
import { getContacts } from '../api/contacts';
import { getFieldDefinitions } from '../api/fieldDefinitions';
import { searchAll } from '../api/search';
import { listTags } from '../api/tags';
import ContactsPage from '../ContactsPage';
import ThemeSelect from '../components/ThemeSelect';
import { AnnouncerProvider } from '../context/AnnouncerContext';
import { SnackbarProvider } from '../context/SnackbarContext';
import { DateFormatProvider } from '../DateFormatProvider';

vi.mock('./generated/tokens', async () => (await import('./testTokens')).scrambledModule());
vi.mock('../api/contacts', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/contacts')>()),
  getContacts: vi.fn(),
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
}));

afterEach(() => {
  cleanup();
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
});

/** Every colour in the shipped theme, as the forms a browser or emotion would emit. */
function mycorrhizalForms(): string[] {
  // vitest runs from frontend/; the theme file sits at the repo root.
  const file = resolve(process.cwd(), '../assets/themes/mycorrhizal.json');
  const hexes = new Set<string>();
  const walk = (node: unknown) => {
    if (node && typeof node === 'object') {
      const hex = (node as { hex?: unknown }).hex;
      if (typeof hex === 'string') hexes.add(hex.toLowerCase());
      for (const v of Object.values(node)) walk(v);
    }
  };
  walk(JSON.parse(readFileSync(file, 'utf8')));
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
