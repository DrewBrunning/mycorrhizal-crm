import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, test, vi } from 'vitest';
import './i18n/config';
import ContactFieldsSettingsPage from './ContactFieldsSettingsPage';

// This codebase's vitest has no auto-cleanup and no globals: true (frontend trap #1).
afterEach(cleanup);

// The three cards have their own tests; this file proves the page composes them.
vi.mock('./components/ContactFieldSettings', () => ({
  default: () => <div>Field visibility settings</div>,
}));
vi.mock('./components/CustomFieldsSettings', () => ({
  default: () => <div>Custom fields settings</div>,
}));
vi.mock('./components/LinkFieldTypesSettings', () => ({
  default: () => <div>Link field types settings</div>,
}));

test('renders field visibility, custom fields and link types', () => {
  render(<ContactFieldsSettingsPage />);

  expect(screen.getByRole('heading', { level: 1, name: 'Contacts & fields' })).toBeInTheDocument();
  expect(document.title).toBe('Contacts & fields · Mycorrhizal CRM');
  expect(screen.getByText('Field visibility settings')).toBeInTheDocument();
  expect(screen.getByText('Custom fields settings')).toBeInTheDocument();
  expect(screen.getByText('Link field types settings')).toBeInTheDocument();
});
