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

// #3097: the top-bar search field draws its typed text in
// `brandBar.contrastText` (light primary.contrastText) and its placeholder,
// resting border and icons in `brandBar.contrastTextMuted` (light
// text.onBrandMuted), both straight on the bar's `primary.main`. This file
// mocks the generated tokens, so the shipped pairs are read from the real
// module and the theme files' `aaaBrandSurface` claim through the @themes alias.
const shippedThemeFiles = import.meta.glob<{ id: string; aaaBrandSurface?: boolean }>(
  '@themes/*.json',
  { eager: true, import: 'default' },
);

test('every shipped theme keeps the top-bar search field pairs readable', async () => {
  const { THEME_TOKENS: shipped } =
    await vi.importActual<typeof import('./generated/tokens')>('./generated/tokens');
  // The standard's own per-tier floors (low-contrast knowingly sits at 3:1).
  const { contrast, TIER_RULES } = await import('../gallery/contrast');
  const claims = new Map(
    Object.values(shippedThemeFiles)
      .filter((f) => typeof f.id === 'string')
      .map((f) => [f.id, f.aaaBrandSurface === true]),
  );
  const shippedIds = Object.keys(shipped);
  expect(shippedIds.length).toBeGreaterThan(0);
  expect([...claims.keys()].sort()).toEqual([...shippedIds].sort());

  const failures: string[] = [];
  for (const def of Object.values(shipped)) {
    const { primary, text } = def.light;
    const aaa = claims.get(def.id) === true;
    const typed = contrast(primary.contrastText, primary.main);
    const rules = TIER_RULES[def.tier];
    const typedFloor = Math.max(rules.contrastText.min, aaa ? 7 : 0);
    if (typed < typedFloor)
      failures.push(`${def.id}: contrastText on primary.main ${typed.toFixed(2)} < ${typedFloor}`);
    const muted = contrast(text.onBrandMuted, primary.main);
    const mutedFloor = rules.onBrandMuted.min;
    if (muted < mutedFloor)
      failures.push(`${def.id}: onBrandMuted on primary.main ${muted.toFixed(2)} < ${mutedFloor}`);
  }
  expect(failures).toEqual([]);
});

test('buildThemeFor carries the muted brand-bar foreground (light anchor in both modes)', () => {
  for (const def of THEMES) {
    for (const mode of ['light', 'dark'] as const) {
      const brandBar = buildThemeFor(def.id, mode).palette.brandBar as {
        contrastTextMuted?: string;
      };
      expect(brandBar.contrastTextMuted).toBe(def.tokens.light.text.onBrandMuted);
    }
  }
});
