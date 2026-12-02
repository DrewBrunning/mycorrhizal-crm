// The accessibility spec's theme matrix (#3041, Part 4). By default it is the
// shipped default theme in light and dark -- test names unchanged. With
// A11Y_ALL_THEMES=1 (release battery: e2e-tests.yml `all_themes`) it expands to
// every assets/themes/*.json id x light|dark, so a new theme file joins the
// matrix with no edit here.
import { readdirSync, readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { DEFAULT_THEME_ID } from '../src/themes/generated/tokens';

export interface ThemeVariant {
  /** Shown in test titles: "light" / "dark", or "<id> <mode>" under A11Y_ALL_THEMES. */
  name: string;
  /** `themeId` to store; undefined keeps the app default. */
  themeId?: string;
  mode: 'light' | 'dark';
  /** The theme file's tier; `text.primary` floors are tier-specific. */
  tier: string;
  /** The theme file's narrow AppBar-pair AAA claim. */
  aaaBrandSurface: boolean;
  /** low-contrast tier knowingly fails AA, so axe `color-contrast` is skipped for it only. */
  skipColorContrast: boolean;
}

const MODES = ['light', 'dark'] as const;

export function themeVariants(allThemes: boolean, themesDir?: string): ThemeVariant[] {
  // Playwright runs from frontend/; the theme files sit at the repo root.
  const dir = themesDir ?? resolve(process.cwd(), '../assets/themes');
  if (!allThemes) {
    const def = JSON.parse(readFileSync(join(dir, `${DEFAULT_THEME_ID}.json`), 'utf8')) as {
      tier?: string;
      aaaBrandSurface?: boolean;
    };
    return MODES.map((mode) => ({
      name: mode,
      mode,
      tier: def.tier ?? 'standard',
      skipColorContrast: false,
      aaaBrandSurface: def.aaaBrandSurface === true,
    }));
  }
  const themes = readdirSync(dir)
    .filter((f) => f.endsWith('.json') && f !== 'theme.schema.json')
    .sort()
    .map(
      (f) =>
        JSON.parse(readFileSync(join(dir, f), 'utf8')) as {
          id: string;
          tier: string;
          aaaBrandSurface?: boolean;
        },
    );
  return themes.flatMap((t) =>
    MODES.map((mode) => ({
      name: `${t.id} ${mode}`,
      themeId: t.id,
      mode,
      tier: t.tier,
      skipColorContrast: t.tier === 'low-contrast',
      aaaBrandSurface: t.aaaBrandSurface === true,
    })),
  );
}

/**
 * #3041: the AAA brand-surface claim is declared per theme with
 * `aaaBrandSurface` (the checker enforces the >= 7:1 pair). `tier` separately
 * carries the theme's AA/AAA/neither claim for the token rules: standard
 * themes may still claim the AppBar pair, and a high-contrast theme may
 * decline. The rendered AAA scan follows the declaration, never the tier or
 * the theme id.
 */
export function claimsAaaBrandSurface(variant: ThemeVariant): boolean {
  return variant.aaaBrandSurface;
}

export const ALL_THEMES = process.env.A11Y_ALL_THEMES === '1';
export const THEME_VARIANTS = themeVariants(ALL_THEMES);
export const variantFor = (name: string): ThemeVariant => {
  const v = THEME_VARIANTS.find((x) => x.name === name);
  if (v) return v;
  // Specs that pin a plain mode ("light" / "dark") keep working under
  // A11Y_ALL_THEMES: they run against the app's default theme.
  if (name === 'light' || name === 'dark')
    return {
      name,
      mode: name,
      tier: 'standard',
      skipColorContrast: false,
      aaaBrandSurface: false,
    };
  throw new Error(`unknown theme variant ${name}`);
};
