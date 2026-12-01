import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { composite, contrast, hexToOklab, shiftLightness } from './color.mjs';
import { COLOR_ROLES, deriveTheme } from './derive.mjs';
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
