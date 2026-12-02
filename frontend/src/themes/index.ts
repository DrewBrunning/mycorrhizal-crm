// Theme registry. Every theme is one assets/themes/<id>.json file, turned into
// generated/tokens.ts by scripts/themes/generate.mjs -- adding a theme needs no
// edit here. The user's choice of theme (themeId) is orthogonal to the
// light/dark/system mode choice.
import type { Theme } from '@mui/material/styles';
import { type BuildThemeOptions, buildTheme, type ThemeMode } from './buildTheme';
import {
  DEFAULT_THEME_ID,
  THEME_TOKENS,
  type ThemeGroup,
  type ThemeRoles,
  type ThemeTier,
  type ThemeTokens,
} from './generated/tokens';

export type { ThemeGroup, ThemeMode, ThemeTier };
export { DEFAULT_THEME_ID };

export interface ThemeDefinition {
  id: string;
  label: string;
  description: string;
  group: ThemeGroup;
  sortOrder: number;
  tier: ThemeTier;
  tokens: { light: ThemeRoles; dark: ThemeRoles };
  borderWidth: number;
  focusRingWidth: number;
}

export const THEME_GROUP_ORDER: readonly ThemeGroup[] = ['everyday', 'seasonal', 'accessibility'];

const toDefinition = (t: ThemeTokens): ThemeDefinition => ({
  id: t.id,
  label: t.label,
  description: t.description,
  group: t.group,
  sortOrder: t.sortOrder,
  tier: t.tier,
  tokens: { light: t.light, dark: t.dark },
  borderWidth: t.borderWidth,
  focusRingWidth: t.focusRingWidth,
});

/** Every theme, ordered by group then sortOrder. */
export const THEMES: readonly ThemeDefinition[] = Object.values(THEME_TOKENS)
  .map(toDefinition)
  .sort(
    (a, b) =>
      THEME_GROUP_ORDER.indexOf(a.group) - THEME_GROUP_ORDER.indexOf(b.group) ||
      a.sortOrder - b.sortOrder ||
      a.id.localeCompare(b.id),
  );

export const isThemeId = (id: unknown): id is string =>
  typeof id === 'string' && THEMES.some((t) => t.id === id);

/** An unknown or missing id falls back to the default theme. */
export const resolveThemeId = (id: string | null | undefined): string =>
  isThemeId(id) ? id : DEFAULT_THEME_ID;

export const getThemeDefinition = (id: string): ThemeDefinition =>
  THEMES.find((t) => t.id === resolveThemeId(id)) as ThemeDefinition;

/** The first high-contrast-tier theme, if any shipped (used for prefers-contrast). */
export const highContrastThemeId = (): string | undefined =>
  THEMES.find((t) => t.tier === 'high-contrast')?.id;

export function buildThemeFor(id: string, mode: ThemeMode): Theme {
  const def = getThemeDefinition(id);
  const options: BuildThemeOptions = {
    borderWidth: def.borderWidth,
    focusRingWidth: def.focusRingWidth,
    // The AppBar keeps the light-mode brand anchor in both modes.
    brandBar: {
      main: def.tokens.light.primary.main,
      contrastText: def.tokens.light.primary.contrastText,
      contrastTextMuted: def.tokens.light.text.onBrandMuted,
    },
  };
  return buildTheme(def.tokens[mode], mode, options);
}

/** The four-swatch preview shown in the picker: background, surface, primary, text. */
export function themeSwatches(
  id: string,
  mode: ThemeMode,
): readonly [string, string, string, string] {
  const r = getThemeDefinition(id).tokens[mode];
  return [r.background.default, r.surface.default, r.primary.main, r.text.primary];
}
