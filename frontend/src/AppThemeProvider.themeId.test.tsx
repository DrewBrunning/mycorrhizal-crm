import { useTheme } from '@mui/material/styles';
import { act, cleanup, render, screen } from '@testing-library/react';
import { afterEach, beforeEach, expect, test, vi } from 'vitest';
import { AppThemeProvider, useThemePreference } from './AppThemeProvider';
import './i18n/config';

vi.mock('./themes/generated/tokens', async () =>
  (await import('./themes/testTokens')).multiThemeModule(),
);

import { getThemeDefinition } from './themes';

function Probe() {
  const theme = useTheme();
  const { themeId, setThemeId, setPreference, mode } = useThemePreference();
  return (
    <>
      <span data-testid="id">{themeId}</span>
      <span data-testid="mode">{mode}</span>
      <span data-testid="primary">{theme.palette.primary.main}</span>
      <button type="button" onClick={() => setThemeId('sprout')}>
        sprout
      </button>
      <button type="button" onClick={() => setThemeId('nope')}>
        bogus
      </button>
      <button type="button" onClick={() => setPreference('dark')}>
        dark
      </button>
    </>
  );
}

function mockMatchMedia(matches: (q: string) => boolean) {
  vi.stubGlobal(
    'matchMedia',
    vi.fn((query: string) => ({
      matches: matches(query),
      media: query,
      addEventListener: () => {},
      removeEventListener: () => {},
      addListener: () => {},
      removeListener: () => {},
    })),
  );
}

beforeEach(() => {
  window.localStorage.clear();
  mockMatchMedia(() => false);
});

afterEach(() => {
  cleanup();
  window.localStorage.clear();
  document.documentElement.removeAttribute('data-theme');
  document.documentElement.removeAttribute('data-color-mode');
  vi.unstubAllGlobals();
});

const renderProbe = () =>
  render(
    <AppThemeProvider>
      <Probe />
    </AppThemeProvider>,
  );

test('defaults to the default theme and marks <html> with data-theme and data-color-mode', () => {
  renderProbe();
  expect(screen.getByTestId('id')).toHaveTextContent('mycorrhizal');
  expect(document.documentElement.getAttribute('data-theme')).toBe('mycorrhizal');
  expect(document.documentElement.getAttribute('data-color-mode')).toBe('light');
  expect(screen.getByTestId('primary')).toHaveTextContent(
    getThemeDefinition('mycorrhizal').tokens.light.primary.main,
  );
});

test('a forced theme is applied and never written to storage', () => {
  render(
    <AppThemeProvider forced={{ themeId: 'sprout', mode: 'dark' }}>
      <Probe />
    </AppThemeProvider>,
  );
  expect(screen.getByTestId('id')).toHaveTextContent('sprout');
  expect(screen.getByTestId('mode')).toHaveTextContent('dark');
  act(() => screen.getByRole('button', { name: 'sprout' }).click());
  act(() => screen.getByRole('button', { name: 'dark' }).click());
  expect(window.localStorage.getItem('themeId')).toBeNull();
  expect(window.localStorage.getItem('themePreference')).toBeNull();
});

test('a stored themeId is applied', () => {
  window.localStorage.setItem('themeId', 'sprout');
  renderProbe();
  expect(screen.getByTestId('id')).toHaveTextContent('sprout');
  expect(document.documentElement.getAttribute('data-theme')).toBe('sprout');
});

test('an unknown stored id falls back to the default theme', () => {
  window.localStorage.setItem('themeId', 'deleted-theme');
  renderProbe();
  expect(screen.getByTestId('id')).toHaveTextContent('mycorrhizal');
});

test('picking a theme re-themes, persists it, and is independent of the mode choice', () => {
  renderProbe();
  const before = screen.getByTestId('primary').textContent;
  act(() => screen.getByText('sprout').click());
  expect(window.localStorage.getItem('themeId')).toBe('sprout');
  expect(document.documentElement.getAttribute('data-theme')).toBe('sprout');
  expect(screen.getByTestId('primary').textContent).toBe(
    getThemeDefinition('sprout').tokens.light.primary.main,
  );
  expect(screen.getByTestId('primary').textContent).not.toBe(before);

  act(() => screen.getByText('dark').click());
  expect(screen.getByTestId('mode')).toHaveTextContent('dark');
  expect(screen.getByTestId('id')).toHaveTextContent('sprout');
  expect(document.documentElement.getAttribute('data-color-mode')).toBe('dark');
  expect(screen.getByTestId('primary').textContent).toBe(
    getThemeDefinition('sprout').tokens.dark.primary.main,
  );
});

test('setting an unknown id stores the default instead', () => {
  renderProbe();
  act(() => screen.getByText('bogus').click());
  expect(screen.getByTestId('id')).toHaveTextContent('mycorrhizal');
  expect(window.localStorage.getItem('themeId')).toBe('mycorrhizal');
});

test('with nothing stored, prefers-contrast: more selects the high-contrast theme', () => {
  mockMatchMedia((q) => q === '(prefers-contrast: more)');
  renderProbe();
  expect(screen.getByTestId('id')).toHaveTextContent('bold-contrast');
  expect(window.localStorage.getItem('themeId')).toBeNull();
});

test('a stored choice beats prefers-contrast', () => {
  mockMatchMedia((q) => q === '(prefers-contrast: more)');
  window.localStorage.setItem('themeId', 'sprout');
  renderProbe();
  expect(screen.getByTestId('id')).toHaveTextContent('sprout');
});
