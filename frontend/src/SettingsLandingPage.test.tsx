import { cleanup, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, test, vi } from 'vitest';
import './i18n/config';
import { isAdmin } from './auth';
import SettingsLandingPage from './SettingsLandingPage';
import { SETTINGS_AREAS } from './settingsAreas';

// This codebase's vitest has no auto-cleanup and no globals: true (frontend trap #1).
afterEach(cleanup);

vi.mock('./auth', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./auth')>();
  return { ...actual, isAdmin: vi.fn() };
});

const NON_ADMIN_AREAS = [
  {
    id: 'account',
    path: '/settings/account',
    title: 'Account',
    description:
      'Password, two-factor, passkeys, sessions, API tokens, your contact and account deletion.',
  },
  {
    id: 'appearance',
    path: '/settings/appearance',
    title: 'Appearance',
    description: 'Language, date and time formats, theme.',
  },
  {
    id: 'privacy',
    path: '/settings/privacy',
    title: 'Privacy & security',
    description: 'Biometric devices and assistant activity.',
  },
  {
    id: 'contactFields',
    path: '/settings/contacts-fields',
    title: 'Contacts & fields',
    description: 'Field visibility, custom fields and link types.',
  },
  {
    id: 'tracking',
    path: '/settings/tracking',
    title: 'Tracking & notifications',
    description: 'Notifications and birthday reminders.',
  },
  {
    id: 'integrations',
    path: '/settings/integrations',
    title: 'Integrations',
    description: 'Calendar and contact sync, feeds, webhooks, photos and files.',
  },
  {
    id: 'about',
    path: '/settings/about',
    title: 'About',
    description: 'Version and build details.',
  },
] as const;

const ADMIN_AREA = {
  id: 'administration',
  path: '/settings/administration',
  title: 'Administration',
  description: 'User management, system events and system status.',
} as const;

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/settings']}>
      <SettingsLandingPage />
    </MemoryRouter>,
  );
}

test('the settings area registry lists the eight groups in ADR order', () => {
  expect(SETTINGS_AREAS.map((area) => area.id)).toEqual([
    'account',
    'appearance',
    'privacy',
    'contactFields',
    'tracking',
    'integrations',
    'administration',
    'about',
  ]);
  expect(SETTINGS_AREAS.map((area) => area.path)).toEqual([
    '/settings/account',
    '/settings/appearance',
    '/settings/privacy',
    '/settings/contacts-fields',
    '/settings/tracking',
    '/settings/integrations',
    '/settings/administration',
    '/settings/about',
  ]);
  for (const area of SETTINGS_AREAS) {
    expect(area.titleKey).toBe(`settings.sections.${area.id}.title`);
    expect(area.descriptionKey).toBe(`settings.sections.${area.id}.description`);
    expect(area.icon).toBeTruthy();
  }
  const administration = SETTINGS_AREAS.find((area) => area.id === 'administration');
  expect(administration).toMatchObject({
    adminOnly: true,
    alsoMatches: ['/users', '/system-events', '/system-status'],
  });
});

test('a non-admin sees the seven non-admin groups in order with their links', () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  renderPage();

  expect(screen.getByRole('heading', { level: 1, name: 'Settings' })).toBeInTheDocument();
  expect(document.title).toBe('Settings · Mycorrhizal CRM');

  const links = screen.getAllByRole('link');
  expect(links.map((link) => link.getAttribute('href'))).toEqual(
    NON_ADMIN_AREAS.map((area) => area.path),
  );
  for (const [index, area] of NON_ADMIN_AREAS.entries()) {
    const link = links[index];
    expect(within(link).getByRole('heading', { level: 2, name: area.title })).toBeInTheDocument();
    expect(within(link).getByText(area.description)).toBeInTheDocument();
  }
});

test('an admin also sees Administration before About', () => {
  vi.mocked(isAdmin).mockReturnValue(true);
  renderPage();

  const links = screen.getAllByRole('link');
  const hrefs = links.map((link) => link.getAttribute('href'));
  expect(hrefs).toEqual([
    '/settings/account',
    '/settings/appearance',
    '/settings/privacy',
    '/settings/contacts-fields',
    '/settings/tracking',
    '/settings/integrations',
    '/settings/administration',
    '/settings/about',
  ]);
  const administration = links[hrefs.indexOf(ADMIN_AREA.path)];
  expect(
    within(administration).getByRole('heading', { level: 2, name: ADMIN_AREA.title }),
  ).toBeInTheDocument();
  expect(within(administration).getByText(ADMIN_AREA.description)).toBeInTheDocument();
});
