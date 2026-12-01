// Fills the derivable roles of a theme from its key roles (see
// docs/design/theme-standards.md, "Derived roles"). Explicit values in the theme
// file always win; derive only fills what is absent, so it is idempotent.
import {
  colorFromHex,
  composite,
  contrast,
  hexToOklab,
  oklabDistance,
  oklchToHex,
  shiftLightness,
} from './color.mjs';
import { COLOR_ROLES, groundPairs, passes, RULES, STATUS_ROLES } from './grounds.mjs';

export { COLOR_ROLES, STATUS_ROLES };

// Selection grounds (#3100): the floors derive aims for (the checker's constants).
const HOVER_MIN = 0.01;
const SELECTED_HOVER_MIN = 0.01;

// Per-tier floors the derived roles must reach (mirrors the standard table).
const TIER = {
  standard: { subtle: 1.2, ring: 3, muted: 4.5, contrastText: 4.5 },
  'high-contrast': { subtle: 4.5, ring: 4.5, muted: 7, contrastText: 7 },
  'low-contrast': { subtle: 1.2, ring: 3, muted: 3, contrastText: 3 },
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

// Fallback only: shipped themes carry an explicit palette. The fallback keeps a
// new theme usable and cohesive by rotating its primary hue through eight
// lightness steps, then choosing the higher-contrast of the mode's text colour,
// black or white. Each label is nudged until it clears the tier's floor.
const AVATAR_HUES = [0, 28, -28, 58, -58, 118, -118, 180];
const AVATAR_LIGHTNESS = {
  light: [0.88, 0.8, 0.72, 0.64, 0.42, 0.34, 0.26, 0.18],
  dark: [0.82, 0.74, 0.66, 0.58, 0.5, 0.42, 0.34, 0.26],
};

function avatarFill(mode, tier, hue, lightness) {
  const floor = TIER[tier].contrastText;
  const text = getPath(mode, 'text.primary').hex;
  const candidates = ['#FFFFFF', '#000000', text];
  let L = lightness;
  // A mid-lightness fill can miss both black and white; step away from the
  // middle until the best label clears the tier.
  for (let attempt = 0; attempt < 30; attempt++) {
    const hex = oklchToHex({ l: L, c: hue.c, h: hue.h });
    const best = candidates
      .map((c) => ({ c, ratio: contrast(hex, c) }))
      .sort((a, b) => b.ratio - a.ratio)[0];
    if (best.ratio >= floor) return { main: colorFromHex(hex), contrastText: colorFromHex(best.c) };
    L += L >= 0.5 ? 0.02 : -0.02;
    L = Math.max(0, Math.min(1, L));
  }
  const hex = oklchToHex({ l: L, c: hue.c, h: hue.h });
  return { main: colorFromHex(hex), contrastText: colorFromHex('#FFFFFF') };
}

function deriveAvatar(mode, name, tier) {
  if (Array.isArray(mode.avatar) && mode.avatar.length) return mode.avatar;
  const primary = getPath(mode, 'primary.main').oklch;
  const hue = {
    h: primary?.h ?? 0,
    c: Math.max(0.02, Math.min(0.08, primary?.c ?? 0.04)),
  };
  return AVATAR_HUES.map((offset, i) =>
    avatarFill(
      mode,
      tier,
      { h: (hue.h + offset + 360) % 360, c: hue.c },
      AVATAR_LIGHTNESS[name][i],
    ),
  );
}

// #3100: opaque per-mode selected/hover colours. Search OKLCH at primary.main's
// hue (chroma 0..0.06, lightness within +-0.10 of the grounds' mean OKLab L, both
// in 0.002 steps) for candidates that pass every ground rule (except border.strong).
// Selected maximises its minimum distance to the three grounds; hover takes the
// candidate whose minimum distance is closest to half of that. Deterministic.
function deriveSelection(out, tier, dark) {
  const rules = RULES[tier];
  const hex = (p) => getPath(out, p).hex;
  const grounds = ['background.default', 'background.paper', 'surface.raised'].map(hex);
  const meanL = grounds.reduce((s, g) => s + hexToOklab(g)[0], 0) / grounds.length;
  const hue = colorFromHex(hex('primary.main')).oklch.h;
  const pairs = groundPairs(out, rules, { borderStrong: false });
  const groundL = grounds.map((g) => hexToOklab(g)[0]);
  const [lowL, highL] = [Math.min(...groundL), Math.max(...groundL)];
  // Which side of the grounds a colour sits on. Dark modes only allow the light
  // side (a darker-than-page highlight reads as a hole); light modes may go
  // either way, but hover stays on selected's side.
  const sideOf = (c) => {
    const l = hexToOklab(c)[0];
    return l > highL ? 'above' : l < lowL ? 'below' : 'between';
  };
  const minDist = (c) => Math.min(...grounds.map((g) => oklabDistance(c, g)));
  const candidates = [];
  const seen = new Set();
  for (let ci = 0; ci <= 30; ci++) {
    for (let li = -50; li <= 50; li++) {
      const c = oklchToHex({ l: meanL + li * 0.002, c: ci * 0.002, h: hue });
      if (seen.has(c)) continue;
      seen.add(c);
      if (dark && sideOf(c) !== 'above') continue;
      if (pairs.every((p) => passes(p.fg, c, p.range))) candidates.push({ hex: c, d: minDist(c) });
    }
  }
  const pick = (pool, score) => {
    let best = null;
    for (const c of pool) if (!best || score(c) < score(best)) best = c;
    return best;
  };
  out.action ??= {};
  const has = (k) => out.action[k] != null;
  const apart = (other) => (c) => !other || oklabDistance(c.hex, other) >= SELECTED_HOVER_MIN;
  if (!has('selected')) {
    const pool = candidates.filter(apart(has('hover') ? out.action.hover.hex : null));
    const best = pick(pool.length ? pool : candidates, (c) => -c.d);
    out.action.selected = colorFromHex(best ? best.hex : hex('background.paper'));
  }
  if (!has('hover')) {
    const sel = out.action.selected.hex;
    const target = minDist(sel) / 2;
    const sameSide = (c) => sideOf(c.hex) === sideOf(sel);
    let pool = candidates.filter(
      (c) => sameSide(c) && c.d >= HOVER_MIN && apart(sel)(c) && c.d < minDist(sel),
    );
    if (!pool.length) pool = candidates.filter((c) => sameSide(c) && apart(sel)(c));
    if (!pool.length) pool = candidates.filter(apart(sel));
    const best = pick(pool.length ? pool : candidates, (c) => Math.abs(c.d - target));
    out.action.hover = colorFromHex(best ? best.hex : hex('background.paper'));
  }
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

  // surface.sunken is a painted ground (inset wells): start with the documented
  // well, then step back toward background.default in 0.005 OKLab-L steps until
  // every ground rule (min and max bounds) passes. A zero shift is the page itself.
  if (!has('surface.sunken')) {
    const base = hex('background.default');
    const rules = RULES[tier];
    const ok = (g) => groundPairs(out, rules).every((p) => passes(p.fg, g, p.range));
    let steps = Math.round((dark ? 0.03 : 0.025) / 0.005);
    let g = base;
    for (; steps > 0; steps--) {
      g = shiftLightness(base, -0.005 * steps);
      if (ok(g)) break;
    }
    fill('surface.sunken', steps > 0 ? g : base);
  }

  deriveSelection(out, tier, dark);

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

  out.avatar = deriveAvatar(out, name, tier);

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
