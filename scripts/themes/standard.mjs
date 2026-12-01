#!/usr/bin/env node
// Theme standards checker. docs/design/theme-standards.md is the prose
// contract; this file is the executable one — keep them identical.
//
//   checkTheme(json) -> { ok, failures: [{mode, pair, ratio, required}], advisories }
//   node scripts/themes/standard.mjs assets/themes/*.json   (exit 1 on failure)
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
import { contrast, hexToOklab, simulateVision } from './color.mjs';
import { COLOR_ROLES, deriveTheme, getPath, STATUS_ROLES } from './derive.mjs';

// Colour-vision thresholds (OKLab distance between simulated colours).
export const VISION_MIN_DELTA = 0.1;
export const MONOCHROMACY_MIN_DELTA_L = 0.08;

// A theme may claim its AppBar brand pair is AAA (docs/design/theme-standards.md).
export const AAA_BRAND_MIN = 7;

export const GROUPS = ['everyday', 'seasonal', 'accessibility'];
export const TIERS = ['standard', 'high-contrast', 'low-contrast'];
export const VISIONS = ['protanopia', 'deuteranopia', 'tritanopia', 'monochromacy'];
const CHROMATIC_VISIONS = ['protanopia', 'deuteranopia', 'tritanopia'];

/** Required roles every mode must carry in the theme file (the rest may be derived). */
export const KEY_ROLES = [
  ...COLOR_ROLES.flatMap((r) => [`${r}.main`, `${r}.contrastText`]),
  'background.default',
  'background.paper',
  'surface.default',
  'surface.raised',
  'text.primary',
  'text.secondary',
  'border.strong',
  'divider',
];
export const DERIVABLE_ROLES = [
  ...COLOR_ROLES.map((r) => `${r}.dark`),
  'surface.sunken',
  'border.subtle',
  'focus.ring',
  'text.onBrand',
  'text.onBrandMuted',
];
export const ALL_ROLES = [...KEY_ROLES, ...DERIVABLE_ROLES];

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

const fmt = (r) => (r.max === Infinity ? `>=${r.min}` : `${r.min}-${r.max}`);
const isHex = (v) => typeof v === 'string' && /^#[0-9A-Fa-f]{6}$/.test(v);

/** Structural validation (the hand-written twin of theme.schema.json). */
export function validateShape(t) {
  const errs = [];
  const bad = (m) => errs.push(m);
  if (!t || typeof t !== 'object') return ['theme is not an object'];
  if (typeof t.id !== 'string' || !/^[a-z0-9]+(-[a-z0-9]+)*$/.test(t.id)) bad('id must be kebab-case');
  if (typeof t.label !== 'string' || !t.label) bad('label is required');
  if (!GROUPS.includes(t.group)) bad(`group must be one of ${GROUPS.join('|')}`);
  if (!Number.isInteger(t.sortOrder)) bad('sortOrder must be an integer');
  if (!TIERS.includes(t.tier)) bad(`tier must be one of ${TIERS.join('|')}`);
  if (t.aaaBrandSurface !== undefined && typeof t.aaaBrandSurface !== 'boolean')
    bad('aaaBrandSurface must be a boolean');
  if (t.vision !== undefined && !VISIONS.includes(t.vision)) bad(`vision must be one of ${VISIONS.join('|')}`);
  for (const k of ['borderWidth', 'focusRingWidth'])
    if (t[k] !== undefined && !(Number.isInteger(t[k]) && t[k] > 0)) bad(`${k} must be a positive integer (px)`);
  for (const mode of ['light', 'dark']) {
    if (!t[mode] || typeof t[mode] !== 'object') {
      bad(`${mode} mode is mandatory`);
      continue;
    }
    for (const role of KEY_ROLES) {
      const v = getPath(t[mode], role);
      if (!v) bad(`${mode}.${role} is missing`);
    }
    for (const role of ALL_ROLES) {
      const v = getPath(t[mode], role);
      if (v && !isHex(v.hex)) bad(`${mode}.${role}.hex must be #RRGGBB`);
      if (v && v.oklch !== undefined && !(v.oklch && ['l', 'c', 'h'].every((k) => typeof v.oklch[k] === 'number')))
        bad(`${mode}.${role}.oklch must be {l,c,h}`);
    }
    if (t[mode].avatar !== undefined) {
      if (!Array.isArray(t[mode].avatar) || t[mode].avatar.length !== 8) {
        bad(`${mode}.avatar must be an array of 8 fills`);
      } else {
        for (const [i, fill] of t[mode].avatar.entries()) {
          if (!isHex(fill?.main?.hex)) bad(`${mode}.avatar[${i}].main.hex must be #RRGGBB`);
          if (!isHex(fill?.contrastText?.hex))
            bad(`${mode}.avatar[${i}].contrastText.hex must be #RRGGBB`);
        }
      }
    }
  }
  return errs;
}

/** Hex and oklch must describe the same colour (hex is authoritative). */
const OKLCH_TOLERANCE = 0.02;
function oklchMismatches(mode, name) {
  const out = [];
  for (const role of ALL_ROLES) {
    const v = getPath(mode, role);
    if (!v?.oklch || !isHex(v.hex)) continue;
    const { l, c, h } = v.oklch;
    const hr = (h * Math.PI) / 180;
    const a = hexToOklab(v.hex);
    const d = Math.hypot(a[0] - l, a[1] - c * Math.cos(hr), a[2] - c * Math.sin(hr));
    if (d > OKLCH_TOLERANCE) out.push({ mode: name, pair: `${role}: oklch does not match hex`, ratio: d, required: `<=${OKLCH_TOLERANCE}` });
  }
  return out;
}

function visionReport(mode, vision) {
  const colours = Object.fromEntries(
    [...STATUS_ROLES, 'primary'].map((r) => [r, simulateVision(getPath(mode, `${r}.main`).hex, vision)]),
  );
  const problems = [];
  const dist = (a, b) => (vision === 'monochromacy' ? Math.abs(a[0] - b[0]) : Math.hypot(a[0] - b[0], a[1] - b[1], a[2] - b[2]));
  const min = vision === 'monochromacy' ? MONOCHROMACY_MIN_DELTA_L : VISION_MIN_DELTA;
  const pairs = [];
  for (let i = 0; i < STATUS_ROLES.length; i++)
    for (let j = i + 1; j < STATUS_ROLES.length; j++) pairs.push([STATUS_ROLES[i], STATUS_ROLES[j]]);
  if (CHROMATIC_VISIONS.includes(vision)) for (const s of STATUS_ROLES) pairs.push(['primary', s]);
  for (const [a, b] of pairs) {
    const d = dist(colours[a], colours[b]);
    if (d < min) problems.push({ pair: `${a}.main vs ${b}.main under ${vision}`, ratio: d, required: `>=${min}` });
  }
  return problems;
}

export function checkTheme(input) {
  const failures = [];
  const advisories = [];
  const shape = validateShape(input);
  if (shape.length) {
    return { ok: false, failures: shape.map((m) => ({ mode: null, pair: `schema: ${m}`, ratio: null, required: null })), advisories };
  }
  const t = deriveTheme(input);
  const rules = RULES[t.tier];

  const need = (mode, pair, fg, bg, range) => {
    const ratio = contrast(fg, bg);
    if (ratio < range.min || ratio > range.max) failures.push({ mode, pair, ratio, required: fmt(range) });
  };

  for (const name of ['light', 'dark']) {
    const m = t[name];
    const hex = (p) => getPath(m, p).hex;
    // Text, status colours as text and the focus ring must read on every ground the app paints:
    // the page, the card surface, and the raised surface of dialogs, menus and popovers.
    const backs = [
      ['background.default', hex('background.default')],
      ['background.paper', hex('background.paper')],
      ['surface.raised', hex('surface.raised')],
    ];
    for (const [bn, b] of backs) {
      need(name, `text.primary on ${bn}`, hex('text.primary'), b, rules.textPrimary);
      need(name, `text.secondary on ${bn}`, hex('text.secondary'), b, rules.textSecondary);
      for (const role of TEXT_ROLES) {
        need(name, `${role}.main as text on ${bn}`, hex(`${role}.main`), b, rules.colourAsText);
        // Hover/pressed shades are chosen as text too (statusText.ts's warning.dark/error.dark rows).
        need(name, `${role}.dark as text on ${bn}`, hex(`${role}.dark`), b, rules.darkAsText);
      }
      // WCAG 1.4.11: every fill role is also a meaningful icon/mark/control colour.
      for (const role of NON_TEXT_ROLES)
        need(name, `${role}.main as element on ${bn}`, hex(`${role}.main`), b, rules.nonText);
      need(name, `focus.ring on ${bn}`, hex('focus.ring'), b, rules.focusRing);
      need(name, `border.strong on ${bn}`, hex('border.strong'), b, rules.borderStrong);
    }
    for (const role of COLOR_ROLES) {
      need(name, `${role}.contrastText on ${role}.main`, hex(`${role}.contrastText`), hex(`${role}.main`), rules.contrastText);
      // The hover/pressed fill keeps the same label, on a shade derived away from it.
      need(name, `${role}.contrastText on ${role}.dark`, hex(`${role}.contrastText`), hex(`${role}.dark`), rules.contrastText);
    }
    need(name, 'text.onBrand on primary.main', hex('text.onBrand'), hex('primary.main'), rules.contrastText);
    need(name, 'text.onBrandMuted on primary.main', hex('text.onBrandMuted'), hex('primary.main'), rules.onBrandMuted);
    // Avatar fills are text grounds: the initials are real text, so each fill
    // carries its own label pair rather than borrowing the primary label.
    for (const [i, fill] of m.avatar.entries()) {
      need(
        name,
        `avatar[${i}].contrastText on avatar[${i}].main`,
        fill.contrastText.hex,
        fill.main.hex,
        rules.contrastText,
      );
    }
    // Divider and border.subtle are decorative separators, not component boundaries (WCAG 1.4.11 exempt).
    need(name, 'border.subtle on background.paper', hex('border.subtle'), hex('background.paper'), rules.borderSubtle);
    failures.push(...oklchMismatches(input[name], name));

    if (t.vision) {
      for (const p of visionReport(m, t.vision)) failures.push({ mode: name, ...p });
    } else {
      for (const v of VISIONS) for (const p of visionReport(m, v)) advisories.push({ mode: name, ...p });
    }
  }

  // The AppBar keeps the light-mode brand anchor in both modes, so the claim is
  // on that one pair -- not on the tier's normal text rules.
  if (t.aaaBrandSurface) {
    const ratio = contrast(t.light.primary.contrastText.hex, t.light.primary.main.hex);
    if (ratio < AAA_BRAND_MIN)
      failures.push({
        mode: 'light',
        pair: 'primary.contrastText on primary.main (AAA brand surface)',
        ratio,
        required: `>=${AAA_BRAND_MIN}`,
      });
  }

  const bw = t.borderWidth ?? 1;
  const fw = t.focusRingWidth ?? 2;
  if (bw < rules.borderWidth) failures.push({ mode: null, pair: 'borderWidth', ratio: bw, required: `>=${rules.borderWidth}` });
  if (t.tier === 'high-contrast' && fw < rules.focusRingWidth)
    failures.push({ mode: null, pair: 'focusRingWidth', ratio: fw, required: `>=${rules.focusRingWidth}` });

  return { ok: failures.length === 0, failures, advisories };
}


function main(files) {
  if (!files.length) {
    console.error('usage: standard.mjs <theme.json>...');
    return 2;
  }
  let bad = 0;
  const ids = new Set();
  // The documented glob (assets/themes/*.json) also matches the JSON Schema; it is not a theme.
  for (const f of files.filter((x) => !x.endsWith('.schema.json'))) {
    const t = JSON.parse(readFileSync(f, 'utf8'));
    const r = checkTheme(t);
    if (ids.has(t.id)) {
      console.error(`${f}: duplicate theme id ${t.id}`);
      bad++;
    }
    ids.add(t.id);
    const base = f.split('/').pop().replace(/\.json$/, '');
    if (t.id !== base) {
      console.error(`${f}: id "${t.id}" must equal the file name`);
      bad++;
    }
    if (!r.ok) {
      bad++;
      console.error(`FAIL ${f}`);
      for (const x of r.failures)
        console.error(`  [${x.mode ?? '-'}] ${x.pair}: ${typeof x.ratio === 'number' ? x.ratio.toFixed(2) : x.ratio} (required ${x.required})`);
    } else {
      console.log(`ok   ${f}${r.advisories.length ? ` (${r.advisories.length} advisories)` : ''}`);
    }
  }
  return bad ? 1 : 0;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  process.exit(main(process.argv.slice(2)));
}
