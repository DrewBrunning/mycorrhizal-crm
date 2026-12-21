import { cleanup, render, screen, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router';
import { afterEach, expect, test } from 'vitest';
import './i18n/config';
import SettingsAdministrationPage from './SettingsAdministrationPage';

// This codebase's vitest has no auto-cleanup and no globals: true (frontend trap #1).
afterEach(cleanup);

test('lists the three admin pages with their links', () => {
  render(
    <MemoryRouter initialEntries={['/settings/administration']}>
      <SettingsAdministrationPage />
    </MemoryRouter>,
  );

  expect(screen.getByRole('heading', { level: 1, name: 'Administration' })).toBeInTheDocument();
  expect(document.title).toBe('Administration · Mycorrhizal CRM');

  const links = screen.getAllByRole('link');
  expect(links.map((link) => link.getAttribute('href'))).toEqual([
    '/users',
    '/system-events',
    '/system-status',
  ]);
  expect(within(links[0]).getByRole('heading', { level: 2, name: 'Users' })).toBeInTheDocument();
  expect(
    within(links[1]).getByRole('heading', { level: 2, name: 'System events' }),
  ).toBeInTheDocument();
  expect(
    within(links[2]).getByRole('heading', { level: 2, name: 'System status' }),
  ).toBeInTheDocument();
});
