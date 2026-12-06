import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { colorFromHex, composite, contrast, hexToOklab, oklabDistance, shiftLightness } from './color.mjs';
import { COLOR_ROLES, deriveTheme, getPath } from './derive.mjs';
import { NON_TEXT_ROLES, RULES, TEXT_ROLES } from './standard.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const load = (n) => JSON.parse(readFileSync(join(here, 'testdata', `${n}.json`), 'utf8'));

test('derive fills every derivable role and is idempotent', () => {
  const once = deriveTheme(load('pass-protanopia'));
  for (const m of ['light', 'dark']) {
    assert.ok(once[m].surface.sunken.hex && once[m].border.subtle.hex && once[m].focus.ring.hex);
    assert.ok(once[m].text.onBrand.hex && once[m].text.onBrandMuted.hex && once[m].primary.dark.hex);
  }
  assert.deepEqual(deriveTheme(once), once);
});

test('derive never overrides an explicit value and never mutates its input', () => {
  const t = load('pass-standard');
  const before = JSON.stringify(t);
  const d = deriveTheme({ ...t, light: { ...t.light, border: { ...t.light.border, subtle: { hex: '#123456' } } } });
  assert.equal(d.light.border.subtle.hex, '#123456');
  assert.equal(JSON.stringify(t), before);
});

test('surface.sunken sits 0.025 (light) / 0.03 (dark) OKLab L below background.default', () => {
  const d = deriveTheme({ ...load('pass-standard'), light: stripped('light'), dark: stripped('dark') });
  const dl = hexToOklab(d.light.background.default.hex)[0] - hexToOklab(d.light.surface.sunken.hex)[0];
  const dd = hexToOklab(d.dark.background.default.hex)[0] - hexToOklab(d.dark.surface.sunken.hex)[0];
  assert.ok(Math.abs(dl - 0.025) < 0.004, `light ${dl}`);
  assert.ok(Math.abs(dd - 0.03) < 0.004, `dark ${dd}`);
});

function stripped(mode) {
  const m = structuredClone(load('pass-standard')[mode]);
  delete m.surface.sunken;
  delete m.border.subtle;
  delete m.focus;
  delete m.text.onBrand;
  delete m.text.onBrandMuted;
  return m;
}

test('border.subtle is at least 1.2:1 against the paper and focus.ring at least 3:1', () => {
  const d = deriveTheme({ ...load('pass-standard'), light: stripped('light'), dark: stripped('dark') });
  for (const m of ['light', 'dark']) {
    assert.ok(contrast(d[m].border.subtle.hex, d[m].background.paper.hex) >= 1.2);
    assert.ok(contrast(d[m].focus.ring.hex, d[m].background.paper.hex) >= 3);
  }
});

test('focus.ring falls back to border.strong when primary is under 3:1', () => {
  const t = load('pass-standard');
  t.light.primary.main = { hex: '#C8D8C8' };
  delete t.light.focus;
  const d = deriveTheme(t);
  assert.equal(d.light.focus.ring.hex, t.light.border.strong.hex);
});

test('text.onBrandMuted is onBrand at >=70% over primary and reaches 4.5:1 (7:1 for high contrast)', () => {
  const std = deriveTheme({ ...load('pass-standard'), light: stripped('light'), dark: stripped('dark') });
  for (const m of ['light', 'dark']) {
    assert.ok(contrast(std[m].text.onBrandMuted.hex, std[m].primary.main.hex) >= 4.5);
  }
  const hc = deriveTheme(load('pass-high-contrast'));
  for (const m of ['light', 'dark']) {
    assert.ok(contrast(hc[m].text.onBrandMuted.hex, hc[m].primary.main.hex) >= 7);
  }
  const p = std.light.primary.main.hex;
  const on = std.light.text.onBrand.hex;
  const muted = std.light.text.onBrandMuted.hex;
  assert.ok([0.7, 0.75, 0.8, 0.85, 0.9, 0.95, 1].some((a) => composite(on, p, a) === muted));
});

test('high-contrast derive steps border.subtle to 4.5:1', () => {
  const hc = deriveTheme(load('pass-high-contrast'));
  for (const m of ['light', 'dark']) assert.ok(contrast(hc[m].border.subtle.hex, hc[m].background.paper.hex) >= 4.5);
});

test('hover/pressed shades move away from the label so its contrast never drops', () => {
  const t = load('pass-standard');
  for (const m of ['light', 'dark']) for (const role of COLOR_ROLES) delete t[m][role].dark;
  const d = deriveTheme(t);
  for (const m of ['light', 'dark']) {
    for (const role of COLOR_ROLES) {
      const labelL = hexToOklab(d[m][role].contrastText.hex)[0];
      const mainL = hexToOklab(d[m][role].main.hex)[0];
      const darkL = hexToOklab(d[m][role].dark.hex)[0];
      const moved = labelL < 0.5 ? darkL > mainL : darkL < mainL;
      assert.ok(moved, `${m} ${role}: hover moved toward its label`);
      assert.ok(
        contrast(d[m][role].contrastText.hex, d[m][role].dark.hex) >= 4.5,
        `${m} ${role}: label on hover is below AA`,
      );
    }
  }
});

// #3099: surface.sunken is a painted ground (inset wells), so derive steps it back
// toward background.default in 0.005 OKLab-L steps until every ground rule passes.
function sunkenFailures(m) {
  const rules = RULES.standard;
  const g = m.surface.sunken.hex;
  const out = [];
  const need = (pair, fg, range) => {
    if (contrast(fg, g) < range.min) out.push(pair);
  };
  need('text.primary', m.text.primary.hex, rules.textPrimary);
  need('text.secondary', m.text.secondary.hex, rules.textSecondary);
  for (const r of TEXT_ROLES) {
    need(`${r}.main`, m[r].main.hex, rules.colourAsText);
    need(`${r}.dark`, m[r].dark.hex, rules.darkAsText);
  }
  for (const r of NON_TEXT_ROLES) need(`${r}.main element`, m[r].main.hex, rules.nonText);
  need('focus.ring', m.focus.ring.hex, rules.focusRing);
  need('border.strong', m.border.strong.hex, rules.borderStrong);
  return out;
}

test('surface.sunken steps back toward background.default until every ground rule passes', () => {
  const light = stripped('light');
  // On the page this clears 4.5:1 (4.75); on the default 0.025 well it is 4.42:1.
  light.text.secondary = { hex: '#746C63' };
  const d = deriveTheme({ ...load('pass-standard'), light, dark: stripped('dark') });
  const bg = d.light.background.default.hex;
  const shift = hexToOklab(bg)[0] - hexToOklab(d.light.surface.sunken.hex)[0];
  assert.deepEqual(sunkenFailures(d.light), [], `sunken ${d.light.surface.sunken.hex}`);
  assert.ok(shift > 0 && shift < 0.025 - 0.004, `still a well, but shallower than 0.025: ${shift}`);
  // The loop stops at the first passing 0.005 step: one step deeper still fails.
  const deeper = { ...d.light, surface: { ...d.light.surface, sunken: { hex: shiftLightness(bg, -(shift + 0.005)) } } };
  assert.notDeepEqual(sunkenFailures(deeper), [], `one step deeper (${deeper.surface.sunken.hex}) also passes`);
  // A theme that already passes keeps the documented 0.025 / 0.03 well (covered above).
  assert.equal(sunkenFailures(deriveTheme(load('pass-standard')).light).length, 0);
});

// #3100: opaque selected/hover colours, searched in OKLCH at primary.main's hue
// (C 0..0.06, L within ±0.10 of the grounds' mean OKLab L, 0.002 steps).
const SELECTION_GROUNDS = ['background.default', 'background.paper', 'surface.raised'];
const minGroundDistance = (m, hex) =>
  Math.min(...SELECTION_GROUNDS.map((g) => oklabDistance(hex, getPath(m, g).hex)));
const shippedThemes = () => {
  const dir = join(here, '..', '..', 'assets', 'themes');
  return readdirSync(dir)
    .filter((f) => f.endsWith('.json') && f !== 'theme.schema.json')
    .map((f) => JSON.parse(readFileSync(join(dir, f), 'utf8')));
};

test('selection colours are derived deterministically (#3100)', () => {
  const t = load('pass-standard');
  const a = deriveTheme(t);
  const b = deriveTheme(structuredClone(t));
  for (const m of ['light', 'dark']) {
    for (const g of ['selected', 'hover']) {
      assert.match(a[m].action?.[g]?.hex ?? '', /^#[0-9A-F]{6}$/, `${m}.action.${g} not derived`);
      assert.equal(a[m].action[g].hex, b[m].action[g].hex, `${m}.action.${g} differs between runs`);
    }
  }
  // Idempotent like every other derived role.
  assert.deepEqual(deriveTheme(a), a);
});

test('an explicit selection colour is kept; only the missing one is derived (#3100)', () => {
  const t = load('pass-standard');
  const before = JSON.stringify(t);
  t.dark.action = { selected: { hex: '#252017' } };
  const d = deriveTheme(t);
  assert.equal(d.dark.action.selected.hex, '#252017');
  assert.match(d.dark.action.hover?.hex ?? '', /^#[0-9A-F]{6}$/);
  t.dark.action = { hover: { hex: '#201C15' } };
  assert.equal(deriveTheme(t).dark.action.hover.hex, '#201C15');
  delete t.dark.action;
  assert.equal(JSON.stringify(t), before, 'derive mutated its input');
});

test('derived selection colours stay inside the search space (#3100)', () => {
  for (const t of [load('pass-standard'), ...shippedThemes()]) {
    const d = deriveTheme(t);
    for (const m of ['light', 'dark']) {
      const meanL =
        SELECTION_GROUNDS.reduce((s, g) => s + hexToOklab(getPath(d[m], g).hex)[0], 0) / 3;
      const hue = colorFromHex(d[m].primary.main.hex).oklch.h;
      for (const g of ['selected', 'hover']) {
        const c = colorFromHex(d[m].action[g].hex).oklch;
        const tag = `${t.id}/${m} action.${g} ${d[m].action[g].hex}`;
        assert.ok(c.c <= 0.06 + 0.005, `${tag}: chroma ${c.c}`);
        assert.ok(Math.abs(c.l - meanL) <= 0.1 + 0.005, `${tag}: L ${c.l} vs mean ${meanL}`);
        if (c.c > 0.015) {
          const dh = Math.abs(((c.h - hue + 540) % 360) - 180);
          assert.ok(dh <= 6, `${tag}: hue ${c.h} vs primary ${hue}`);
        }
      }
    }
  }
});

test('derived selection colours meet the distance floors for every shipped theme (#3100)', () => {
  for (const t of shippedThemes()) {
    const d = deriveTheme(t);
    for (const m of ['light', 'dark']) {
      const tag = `${t.id}/${m}`;
      const sel = d[m].action?.selected?.hex;
      const hov = d[m].action?.hover?.hex;
      assert.ok(sel && hov, `${tag}: selection colours not derived`);
      const ds = minGroundDistance(d[m], sel);
      const dh = minGroundDistance(d[m], hov);
      assert.ok(ds >= 0.02, `${tag}: selected ${sel} is ${ds.toFixed(4)} from a ground`);
      assert.ok(dh >= 0.01, `${tag}: hover ${hov} is ${dh.toFixed(4)} from a ground`);
      assert.ok(oklabDistance(sel, hov) >= 0.01, `${tag}: selected vs hover ${oklabDistance(sel, hov)}`);
      // Hover is the quieter state: about half the selected colour's distance.
      assert.ok(dh < ds, `${tag}: hover (${dh}) is not quieter than selected (${ds})`);
    }
  }
});

// In dark modes a selected or hovered row is lighter than every ground (the
// maintainer's call on #3100): a darker-than-page highlight reads as a hole.
test('derived selection colours are lighter than every ground in dark modes (#3100)', () => {
  for (const t of shippedThemes()) {
    const d = deriveTheme(t).dark;
    const maxGroundL = Math.max(...SELECTION_GROUNDS.map((g) => hexToOklab(getPath(d, g).hex)[0]));
    for (const k of ['selected', 'hover'])
      assert.ok(
        hexToOklab(d.action[k].hex)[0] > maxGroundL,
        `${t.id}/dark action.${k} ${d.action[k].hex} is not lighter than every ground`,
      );
  }
});

test('every shipped theme derives a surface.sunken that differs from background.default (#3099)', () => {
  for (const t of shippedThemes()) {
    const d = deriveTheme(t);
    for (const m of ['light', 'dark'])
      assert.notEqual(
        d[m].surface.sunken.hex,
        d[m].background.default.hex,
        `${t.id}/${m}: the inset well collapsed to the page colour`,
      );
  }
});
