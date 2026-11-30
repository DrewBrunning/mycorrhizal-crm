// Fills the derivable roles of a theme from its key roles (see
// docs/design/theme-standards.md, "Derived roles"). Explicit values in the theme
// file always win; derive only fills what is absent, so it is idempotent.
import { colorFromHex, composite, contrast, hexToOklab, shiftLightness } from './color.mjs';

export const STATUS_ROLES = ['success', 'warning', 'error', 'info'];
export const COLOR_ROLES = ['primary', 'secondary', ...STATUS_ROLES];

// Per-tier floors the derived roles must reach (mirrors the standard table).
const TIER = {
  standard: { subtle: 1.2, ring: 3, muted: 4.5 },
  'high-contrast': { subtle: 4.5, ring: 4.5, muted: 7 },
  'low-contrast': { subtle: 1.2, ring: 3, muted: 3 },
};

export const getPath = (obj, path) => path.split('.').reduce((o, k) => (o == null ? o : o[k]), obj);

function setPath(obj, path, value) {
  const keys = path.split('.');
  let o = obj;
  for (const k of keys.slice(0, -1)) o = o[k] ??= {};
  o[keys.at(-1)] = value;
}

/** Normalise a role value to { oklch, hex } with the hex authoritative. */
const norm = (v) => colorFromHex(v.hex);

function stepUntil(start, direction, ok) {
  let delta = 0;
  let hex = start;
  for (let i = 0; i < 100 && !ok(hex); i++) {
    delta += direction * 0.01;
    hex = shiftLightness(start, delta);
  }
  return hex;
}

function deriveMode(mode, name, tier) {
  const out = structuredClone(mode);
  const floors = TIER[tier];
  const dark = name === 'dark';
  const has = (p) => getPath(out, p) != null;
  const hex = (p) => getPath(out, p).hex;
  const fill = (p, h) => {
    if (!has(p)) setPath(out, p, colorFromHex(h));
  };

  // Hover/pressed variant of every fill: move OKLab L away from the label colour
  // (darker under a light label, lighter under a dark label) so the same
  // contrastText keeps its contrast in the interaction state.
  for (const role of COLOR_ROLES) {
    const labelL = hexToOklab(hex(`${role}.contrastText`))[0];
    fill(`${role}.dark`, shiftLightness(hex(`${role}.main`), labelL < 0.5 ? 0.05 : -0.05));
  }

  fill('surface.sunken', shiftLightness(hex('background.default'), dark ? -0.03 : -0.025));

  if (!has('border.subtle')) {
    const paper = hex('background.paper');
    const start = shiftLightness(paper, dark ? 0.1 : -0.08);
    fill('border.subtle', stepUntil(start, dark ? 1 : -1, (c) => contrast(c, paper) >= floors.subtle));
  }

  if (!has('focus.ring')) {
    const main = hex('primary.main');
    const backs = [hex('background.default'), hex('background.paper')];
    const ok = backs.every((b) => contrast(main, b) >= floors.ring);
    fill('focus.ring', ok ? main : hex('border.strong'));
  }

  fill('text.onBrand', hex('primary.contrastText'));
  if (!has('text.onBrandMuted')) {
    const base = hex('primary.main');
    const on = hex('text.onBrand');
    let alpha = 0.7;
    let muted = composite(on, base, alpha);
    while (contrast(muted, base) < floors.muted && alpha < 1) {
      alpha = Math.min(1, alpha + 0.05);
      muted = composite(on, base, alpha);
    }
    fill('text.onBrandMuted', muted);
  }

  // Normalise every value so oklch always matches hex.
  const walk = (o) => {
    for (const [k, v] of Object.entries(o)) {
      if (v && typeof v === 'object' && 'hex' in v) o[k] = norm(v);
      else if (v && typeof v === 'object') walk(v);
    }
  };
  walk(out);
  return out;
}

/** deriveTheme(theme) -> theme with every derivable role present. Never mutates input. */
export function deriveTheme(theme) {
  const tier = theme.tier ?? 'standard';
  if (!TIER[tier]) return structuredClone(theme);
  return {
    ...structuredClone(theme),
    light: deriveMode(theme.light, 'light', tier),
    dark: deriveMode(theme.dark, 'dark', tier),
  };
}
