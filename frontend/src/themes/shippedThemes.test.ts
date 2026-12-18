// The shipped accessibility tiers, read from the real generated tokens rather
// than the test fixtures. These pin the wiring the issues call for: the OS
// "more contrast" preference resolves to the high-contrast theme, the
// low-contrast theme is never that target, and the high-contrast widths reach
// MUI's focus ring, outlined surfaces and text-field outline.
import type { Theme } from '@mui/material/styles';
import { expect, test } from 'vitest';
import de from '../i18n/locales/de.json';
import en from '../i18n/locales/en.json';
import es from '../i18n/locales/es.json';
import fr from '../i18n/locales/fr.json';
import it from '../i18n/locales/it.json';
import nl from '../i18n/locales/nl.json';
import { THEME_TOKENS } from './generated/tokens';
import { buildThemeFor, getThemeDefinition, highContrastThemeId, THEMES } from './index';

function staticOverride(theme: Theme, component: string, slot: string): Record<string, unknown> {
  const components = theme.components as unknown as
    | Record<string, { styleOverrides?: Record<string, unknown> }>
    | undefined;
  const override = components?.[component]?.styleOverrides?.[slot];
  if (override === undefined || typeof override === 'function') {
    throw new Error(`${component}.${slot} has no static style override`);
  }
  return override as Record<string, unknown>;
}

test('the shipped high-contrast theme is the OS contrast-preference target', () => {
  expect(THEME_TOKENS['high-contrast']).toBeDefined();
  expect(highContrastThemeId()).toBe('high-contrast');
});

test('the shipped low-contrast theme is not auto-selected', () => {
  expect(THEME_TOKENS['low-contrast']).toBeDefined();
  expect(THEMES.filter((t) => t.tier === 'low-contrast').map((t) => t.id)).toEqual([
    'low-contrast',
  ]);
  expect(highContrastThemeId()).not.toBe('low-contrast');
});

test('the high-contrast widths reach the focus ring, surfaces and text fields', () => {
  const def = getThemeDefinition('high-contrast');
  expect(def.borderWidth).toBe(2);
  expect(def.focusRingWidth).toBe(3);

  const theme = buildThemeFor('high-contrast', 'light');

  const focus = staticOverride(theme, 'MuiButtonBase', 'root')['&.Mui-focusVisible'] as {
    outline: string;
  };
  expect(focus.outline).toBe(`3px solid ${def.tokens.light.focus.ring}`);

  expect(staticOverride(theme, 'MuiPaper', 'outlined').borderWidth).toBe(2);

  const inputRoot = staticOverride(theme, 'MuiOutlinedInput', 'root');
  const notchedOutline = inputRoot['& .MuiOutlinedInput-notchedOutline'] as
    | { borderWidth?: number }
    | undefined;
  expect(notchedOutline?.borderWidth).toBe(2);
});

test('the default theme keeps the 1px text-field outline', () => {
  const theme = buildThemeFor('mycorrhizal', 'light');
  const inputRoot = staticOverride(theme, 'MuiOutlinedInput', 'root');
  const notchedOutline = inputRoot['& .MuiOutlinedInput-notchedOutline'] as
    | { borderWidth?: number }
    | undefined;
  expect(notchedOutline?.borderWidth).toBe(1);
});

type Palette = { names: Record<string, string>; descriptions: Record<string, string> };
const palette = (locale: unknown): Palette =>
  (locale as { settings: { theme: { palette: Palette } } }).settings.theme.palette;

test('every shipped theme has a name and description in every locale', () => {
  for (const [code, locale] of Object.entries({ en, de, es, fr, it, nl })) {
    const p = palette(locale);
    for (const id of Object.keys(THEME_TOKENS)) {
      expect(p.names[id], `${code} names.${id}`).toBeTruthy();
      expect(p.descriptions?.[id], `${code} descriptions.${id}`).toBeTruthy();
    }
  }
});

test('the English strings equal the theme files (one source of truth)', () => {
  const p = palette(en);
  for (const t of Object.values(THEME_TOKENS)) {
    expect(p.names[t.id]).toBe(t.label);
    expect(p.descriptions?.[t.id]).toBe((t as { description?: string }).description);
  }
});
