// The ground rules shared by derive.mjs (which steps derived grounds until they
// pass) and standard.mjs (which checks every theme). One list, so the two cannot
// drift: every text, status, non-text and focus pair a painted ground must carry.
import { contrast } from './color.mjs';

export const STATUS_ROLES = ['success', 'warning', 'error', 'info'];
export const COLOR_ROLES = ['primary', 'secondary', ...STATUS_ROLES];

/**
 * Colour roles with two distinct jobs in the app. Text roles are drawn as glyphs,
 * so they are held to the text floor; every fill role is also drawn as a meaningful
 * non-text element (icon, graph mark, switch track, dot), so `main` must clear the
 * 3:1 non-text floor on every painted ground even when it is not text-legible.
 * Secondary is deliberately fill/non-text only (see docs/design/theme-standards.md).
 */
export const TEXT_ROLES = ['primary', ...STATUS_ROLES];
export const NON_TEXT_ROLES = COLOR_ROLES;

// [min, max] contrast ranges per tier. max === Infinity means no upper bound.
const R = (min, max = Infinity) => ({ min, max });
export const RULES = {
  standard: {
    textPrimary: R(7), textSecondary: R(4.5), colourAsText: R(4.5), contrastText: R(4.5),
    darkAsText: R(4.5), nonText: R(3), focusRing: R(3), borderStrong: R(3), borderSubtle: R(1.2),
    onBrandMuted: R(4.5), borderWidth: 1, focusRingWidth: 1,
  },
  'high-contrast': {
    textPrimary: R(10, 15), textSecondary: R(7), colourAsText: R(7), contrastText: R(7),
    darkAsText: R(7), nonText: R(4.5), focusRing: R(4.5), borderStrong: R(4.5), borderSubtle: R(4.5),
    onBrandMuted: R(7), borderWidth: 2, focusRingWidth: 3,
  },
  'low-contrast': {
    textPrimary: R(3, 6), textSecondary: R(3, 6), colourAsText: R(3, 6), contrastText: R(3),
    darkAsText: R(3), nonText: R(3), focusRing: R(3), borderStrong: R(3), borderSubtle: R(1.2),
    onBrandMuted: R(3), borderWidth: 1, focusRingWidth: 1,
  },
};

const hexOf = (m, p) => p.split('.').reduce((o, k) => o[k], m).hex;

/**
 * Every pair a painted ground must carry: [{ label, fg, range }]. The pair is
 * reported as `${label} on ${groundName}`. `border.strong` is left out for the
 * selection grounds (outlined fields do not sit inside selected rows).
 */
export function groundPairs(m, rules, { borderStrong = true } = {}) {
  const hex = (p) => hexOf(m, p);
  const out = [
    { label: 'text.primary', fg: hex('text.primary'), range: rules.textPrimary },
    { label: 'text.secondary', fg: hex('text.secondary'), range: rules.textSecondary },
  ];
  for (const role of TEXT_ROLES) {
    out.push({ label: `${role}.main as text`, fg: hex(`${role}.main`), range: rules.colourAsText });
    // Hover/pressed shades are chosen as text too (statusText.ts's warning.dark/error.dark rows).
    out.push({ label: `${role}.dark as text`, fg: hex(`${role}.dark`), range: rules.darkAsText });
  }
  // WCAG 1.4.11: every fill role is also a meaningful icon/mark/control colour.
  for (const role of NON_TEXT_ROLES)
    out.push({ label: `${role}.main as element`, fg: hex(`${role}.main`), range: rules.nonText });
  out.push({ label: 'focus.ring', fg: hex('focus.ring'), range: rules.focusRing });
  if (borderStrong) out.push({ label: 'border.strong', fg: hex('border.strong'), range: rules.borderStrong });
  return out;
}

export const passes = (fg, bg, range) => {
  const r = contrast(fg, bg);
  return r >= range.min && r <= range.max;
};
