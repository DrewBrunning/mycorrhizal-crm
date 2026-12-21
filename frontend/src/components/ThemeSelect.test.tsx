import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import '../i18n/config';
import { AppThemeProvider } from '../AppThemeProvider';
import ThemeSelect from './ThemeSelect';

vi.mock('../themes/generated/tokens', async () =>
  (await import('../themes/testTokens')).multiThemeModule(),
);

beforeEach(() => window.localStorage.clear());
afterEach(() => {
  cleanup();
  window.localStorage.clear();
});

const renderPicker = () =>
  render(
    <AppThemeProvider>
      <ThemeSelect />
    </AppThemeProvider>,
  );

test('lists every theme under its group heading, ordered, with a swatch preview each', () => {
  renderPicker();
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Colour theme' }));
  const text = screen.getByRole('listbox').textContent ?? '';
  const order = [
    'Everyday',
    'Mycorrhizal',
    'Seasonal',
    'sprout',
    'Accessibility',
    'bold-contrast',
    'dim-light',
  ];
  const positions = order.map((s) => text.indexOf(s));
  expect(positions.every((p) => p >= 0)).toBe(true);
  expect([...positions].sort((a, b) => a - b)).toEqual(positions);
  for (const id of ['mycorrhizal', 'sprout', 'bold-contrast', 'dim-light']) {
    expect(screen.getAllByTestId(`theme-swatches-${id}`)[0].children).toHaveLength(4);
  }
});

test('every option shows its theme description under the name', () => {
  renderPicker();
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Colour theme' }));
  for (const id of ['mycorrhizal', 'sprout', 'bold-contrast', 'dim-light']) {
    const label = id === 'mycorrhizal' ? 'Mycorrhizal' : id;
    const option = screen.getByRole('option', { name: (name) => name.startsWith(label) });
    expect(option).toHaveTextContent(
      id === 'mycorrhizal' ? 'Moss green on warm cream.' : `${id} description.`,
    );
  }
});

test('choosing a theme persists it and re-themes', () => {
  renderPicker();
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Colour theme' }));
  fireEvent.click(screen.getByRole('option', { name: /sprout/ }));
  expect(window.localStorage.getItem('themeId')).toBe('sprout');
  expect(document.documentElement.getAttribute('data-theme')).toBe('sprout');
});

test('the low-contrast theme states its trade-off after selection, not in its menu row', () => {
  renderPicker();
  expect(screen.queryByRole('note')).toBeNull();
  fireEvent.mouseDown(screen.getByRole('combobox', { name: 'Colour theme' }));
  // The option row is name + short description only, matching Android (#3871).
  expect(screen.getByRole('option', { name: /dim-light/ })).not.toHaveTextContent(/WCAG AA/);
  expect(screen.queryByRole('note')).toBeNull();
  fireEvent.click(screen.getByRole('option', { name: /dim-light/ }));
  expect(screen.getByRole('note')).toHaveTextContent(/WCAG AA/);
});
