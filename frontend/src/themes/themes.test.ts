import { expect, test, vi } from 'vitest';

vi.mock('./generated/tokens', async () => (await import('./testTokens')).multiThemeModule());

import {
  buildThemeFor,
  DEFAULT_THEME_ID,
  getThemeDefinition,
  highContrastThemeId,
  isThemeId,
  resolveThemeId,
  THEMES,
  themeSwatches,
} from './index';

test('themes are ordered by group, then sortOrder', () => {
  expect(THEMES.map((t) => t.id)).toEqual(['mycorrhizal', 'sprout', 'bold-contrast', 'dim-light']);
});

test('an unknown or missing id resolves to the default theme', () => {
  expect(resolveThemeId('sprout')).toBe('sprout');
  expect(resolveThemeId('nope')).toBe(DEFAULT_THEME_ID);
  expect(resolveThemeId(null)).toBe(DEFAULT_THEME_ID);
  expect(isThemeId('nope')).toBe(false);
  expect(getThemeDefinition('nope').id).toBe(DEFAULT_THEME_ID);
});

test('the high-contrast theme is found by tier, not by name', () => {
  expect(highContrastThemeId()).toBe('bold-contrast');
});

test('buildThemeFor reads the chosen theme and mode', () => {
  for (const def of THEMES) {
    for (const mode of ['light', 'dark'] as const) {
      const theme = buildThemeFor(def.id, mode);
      const roles = def.tokens[mode];
      expect(theme.palette.mode).toBe(mode);
      expect(theme.palette.primary.main.toLowerCase()).toBe(roles.primary.main.toLowerCase());
      expect(theme.palette.background.default.toLowerCase()).toBe(
        roles.background.default.toLowerCase(),
      );
      expect(theme.palette.text.primary.toLowerCase()).toBe(roles.text.primary.toLowerCase());
    }
  }
  expect(buildThemeFor('sprout', 'light').palette.primary.main).not.toBe(
    buildThemeFor('mycorrhizal', 'light').palette.primary.main,
  );
});

test('the app bar keeps the light-mode brand anchor in dark mode', () => {
  const def = getThemeDefinition('sprout');
  const dark = buildThemeFor('sprout', 'dark');
  expect(dark.palette.brandBar.main).toBe(def.tokens.light.primary.main);
  expect(dark.palette.brandBar.contrastText).toBe(def.tokens.light.primary.contrastText);
});

test('the high-contrast theme widens the focus ring and uses the focus.ring role', () => {
  const def = getThemeDefinition('bold-contrast');
  const theme = buildThemeFor('bold-contrast', 'light');
  const base = theme.components?.MuiButtonBase?.styleOverrides as {
    root: Record<string, { outline: string }>;
  };
  expect(base.root['&.Mui-focusVisible'].outline).toBe(`3px solid ${def.tokens.light.focus.ring}`);
});

test('swatches are background, surface, primary, text of the active mode', () => {
  const r = getThemeDefinition('sprout').tokens.dark;
  expect(themeSwatches('sprout', 'dark')).toEqual([
    r.background.default,
    r.surface.default,
    r.primary.main,
    r.text.primary,
  ]);
});

test('buildThemeFor exposes the active mode avatar palette', () => {
  for (const def of THEMES) {
    for (const mode of ['light', 'dark'] as const) {
      const theme = buildThemeFor(def.id, mode);
      expect(theme.palette.avatar).toEqual(def.tokens[mode].avatar);
    }
  }
});
