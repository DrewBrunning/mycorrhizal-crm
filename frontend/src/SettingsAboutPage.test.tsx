import { cleanup, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, test, vi } from 'vitest';
import './i18n/config';
import { isAdmin } from './auth';
import SettingsAboutPage from './SettingsAboutPage';

// This codebase's vitest has no auto-cleanup and no globals: true (frontend trap #1).
afterEach(cleanup);

vi.mock('./auth', async (importOriginal) => {
  const actual = await importOriginal<typeof import('./auth')>();
  return { ...actual, isAdmin: vi.fn() };
});

// The build card has its own fetch-level tests; this file only proves the
// page composes it.
vi.mock('./components/BuildVersionCard', () => ({
  default: () => <div data-testid="build-version-card">Build version card</div>,
}));

function renderPage() {
  return render(
    <MemoryRouter initialEntries={['/settings/about']}>
      <SettingsAboutPage />
    </MemoryRouter>,
  );
}

test('an admin sees the build card and the system status link', () => {
  vi.mocked(isAdmin).mockReturnValue(true);
  renderPage();

  expect(screen.getByTestId('build-version-card')).toBeInTheDocument();
  expect(screen.getByRole('heading', { level: 1, name: 'About' })).toBeInTheDocument();
  expect(document.title).toBe('About · Mycorrhizal CRM');
  expect(screen.getByRole('link', { name: 'View system status' })).toHaveAttribute(
    'href',
    '/system-status',
  );
});

test('a non-admin sees the build card but not the system status link', () => {
  vi.mocked(isAdmin).mockReturnValue(false);
  renderPage();

  expect(screen.getByTestId('build-version-card')).toBeInTheDocument();
  expect(screen.queryByRole('link', { name: 'View system status' })).not.toBeInTheDocument();
});
