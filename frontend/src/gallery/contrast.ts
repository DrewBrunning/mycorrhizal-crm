// Contrast maths for the gallery's roles panel. The luminance and ratio formulas
// and the per-tier rules are copies of scripts/themes/color.mjs and
// scripts/themes/standard.mjs (which cannot be imported from src/);
// contrast.test.ts pins both copies to the originals so they cannot drift.
import type { ThemeRoles, ThemeTier } from '../themes/generated/tokens';

const channel = (c: number): number => {
  const v = c / 255;
  return v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4;
};

export function luminance(hex: string): number {
  const n = Number.parseInt(hex.slice(1), 16);
  return (
    0.2126 * channel((n >> 16) & 255) + 0.7152 * channel((n >> 8) & 255) + 0.0722 * channel(n & 255)
  );
}

export function contrast(a: string, b: string): number {
  const la = luminance(a);
  const lb = luminance(b);
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05);
}

export interface Range {
  min: number;
  max: number;
}

const R = (min: number, max = Number.POSITIVE_INFINITY): Range => ({ min, max });

export type ColourRole = 'primary' | 'secondary' | 'success' | 'warning' | 'error' | 'info';

/** Roles drawn as glyphs, so they also carry the text floor. Secondary is fill/non-text only. */
export const TEXT_ROLES: readonly ColourRole[] = ['primary', 'success', 'warning', 'error', 'info'];
/** Every fill role is also a meaningful icon, graph mark, switch track or dot. */
export const NON_TEXT_ROLES: readonly ColourRole[] = [
  'primary',
  'secondary',
  'success',
  'warning',
  'error',
  'info',
];

/** Mirrors RULES in scripts/themes/standard.mjs (contrast ranges only). */
export const TIER_RULES: Record<
  ThemeTier,
  Record<
    | 'textPrimary'
    | 'textSecondary'
    | 'colourAsText'
    | 'contrastText'
    | 'darkAsText'
    | 'nonText'
    | 'focusRing'
    | 'borderStrong'
    | 'borderSubtle'
    | 'onBrandMuted',
    Range
  >
> = {
  standard: {
    textPrimary: R(7),
    textSecondary: R(4.5),
    colourAsText: R(4.5),
    contrastText: R(4.5),
    darkAsText: R(4.5),
    nonText: R(3),
    focusRing: R(3),
    borderStrong: R(3),
    borderSubtle: R(1.2),
    onBrandMuted: R(4.5),
  },
  'high-contrast': {
    textPrimary: R(10, 15),
    textSecondary: R(7),
    colourAsText: R(7),
    contrastText: R(7),
    darkAsText: R(7),
    nonText: R(4.5),
    focusRing: R(4.5),
    borderStrong: R(4.5),
    borderSubtle: R(4.5),
    onBrandMuted: R(7),
  },
  'low-contrast': {
    textPrimary: R(3, 6),
    textSecondary: R(3, 6),
    colourAsText: R(3, 6),
    contrastText: R(3),
    darkAsText: R(3),
    nonText: R(3),
    focusRing: R(3),
    borderStrong: R(3),
    borderSubtle: R(1.2),
    onBrandMuted: R(3),
  },
};

export interface ContrastRow {
  /** Stable key, e.g. `text.primary on background.default`. */
  pair: string;
  ratio: number;
  required: string;
  pass: boolean;
}

const fmt = (r: Range) =>
  r.max === Number.POSITIVE_INFINITY ? `>= ${r.min}` : `${r.min}-${r.max}`;

/** Every contrast pair the standard checks for one mode, with its live ratio and verdict. */
export function contrastRows(roles: ThemeRoles, tier: ThemeTier): ContrastRow[] {
  const rules = TIER_RULES[tier];
  const rows: ContrastRow[] = [];
  const add = (pair: string, fg: string, bg: string, range: Range) => {
    const ratio = contrast(fg, bg);
    rows.push({
      pair,
      ratio,
      required: fmt(range),
      pass: ratio >= range.min && ratio <= range.max,
    });
  };
  const backs: Array<[string, string]> = [
    ['background.default', roles.background.default],
    ['background.paper', roles.background.paper],
    // Dialogs, menus and popovers paint on the raised surface (see theme-standards.md).
    ['surface.raised', roles.surface.raised],
    // Inset wells (<Surface variant="inset">) paint the sunken surface (#3099).
    ['surface.sunken', roles.surface.sunken],
    // Selected and hovered rows paint opaque per-theme colours (#3100). Outlined
    // fields do not sit inside them, so border.strong is not checked there.
    ['action.selected', roles.action.selected],
    ['action.hover', roles.action.hover],
  ];
  for (const [name, bg] of backs) {
    add(`text.primary on ${name}`, roles.text.primary, bg, rules.textPrimary);
    add(`text.secondary on ${name}`, roles.text.secondary, bg, rules.textSecondary);
    for (const role of TEXT_ROLES) {
      add(`${role}.main as text on ${name}`, roles[role].main, bg, rules.colourAsText);
      add(`${role}.dark as text on ${name}`, roles[role].dark, bg, rules.darkAsText);
    }
    // WCAG 1.4.11: fills are also meaningful icons, marks and control colours.
    for (const role of NON_TEXT_ROLES)
      add(`${role}.main as element on ${name}`, roles[role].main, bg, rules.nonText);
    add(`focus.ring on ${name}`, roles.focus.ring, bg, rules.focusRing);
    if (!name.startsWith('action.'))
      add(`border.strong on ${name}`, roles.border.strong, bg, rules.borderStrong);
  }
  for (const role of NON_TEXT_ROLES) {
    add(
      `${role}.contrastText on ${role}.main`,
      roles[role].contrastText,
      roles[role].main,
      rules.contrastText,
    );
    add(
      `${role}.contrastText on ${role}.dark`,
      roles[role].contrastText,
      roles[role].dark,
      rules.contrastText,
    );
  }
  add('text.onBrand on primary.main', roles.text.onBrand, roles.primary.main, rules.contrastText);
  add(
    'text.onBrandMuted on primary.main',
    roles.text.onBrandMuted,
    roles.primary.main,
    rules.onBrandMuted,
  );
  add(
    'border.subtle on background.paper',
    roles.border.subtle,
    roles.background.paper,
    rules.borderSubtle,
  );
  return rows;
}
