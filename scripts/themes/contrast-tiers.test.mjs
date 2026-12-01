// The high- and low-contrast tiers are not just "standard with different
// numbers": the high tier must clear stricter floors with margin, and the low
// tier must sit inside a readable band that explicitly fails the high tier.
//
// These tests read the shipped files directly and recompute the ratios, so a
// palette edit cannot pass by being merely above the checker's bare minimum.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { contrast } from './color.mjs';
import { checkTheme } from './standard.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const themesDir = join(here, '..', '..', 'assets', 'themes');
const testdataDir = join(here, 'testdata');
const loadTheme = (id) => JSON.parse(readFileSync(join(themesDir, `${id}.json`), 'utf8'));
const loadFixture = (name) => JSON.parse(readFileSync(join(testdataDir, `${name}.json`), 'utf8'));

const STATUS = ['success', 'warning', 'error', 'info'];
const TEXT_ROLES = ['primary', ...STATUS];
const COLOR_ROLES = ['primary', 'secondary', ...STATUS];

const grounds = (mode) => [
  ['background.default', mode.background.default.hex],
  ['background.paper', mode.background.paper.hex],
  ['surface.raised', mode.surface.raised.hex],
];

function atLeast(actual, floor, label) {
  assert.ok(actual >= floor - 1e-9, `${label}: ${actual.toFixed(2)} is below ${floor}`);
}

function atMost(actual, ceiling, label) {
  assert.ok(actual <= ceiling + 1e-9, `${label}: ${actual.toFixed(2)} is above ${ceiling}`);
}

function checkPasses(theme) {
  const r = checkTheme(theme);
  assert.equal(r.ok, true, JSON.stringify(r.failures));
  return r;
}

test('high-contrast keeps its stricter floors with recorded margin', () => {
  const t = loadTheme('high-contrast');
  checkPasses(t);
  assert.equal(t.tier, 'high-contrast');
  assert.equal(t.borderWidth, 2);
  assert.equal(t.focusRingWidth, 3);
  assert.equal(t.light.border.subtle.hex, t.light.border.strong.hex);
  assert.equal(t.dark.border.subtle.hex, t.dark.border.strong.hex);

  for (const modeName of ['light', 'dark']) {
    const mode = t[modeName];
    for (const [groundName, ground] of grounds(mode)) {
      const primary = contrast(mode.text.primary.hex, ground);
      atLeast(primary, 13, `${modeName} text.primary on ${groundName}`);
      atMost(primary, 15, `${modeName} text.primary on ${groundName}`);
      atLeast(contrast(mode.text.secondary.hex, ground), 8.7, `${modeName} text.secondary on ${groundName}`);
      for (const role of TEXT_ROLES) {
        atLeast(
          contrast(mode[role].main.hex, ground),
          7.25,
          `${modeName} ${role}.main as text on ${groundName}`,
        );
      }
      atLeast(contrast(mode.border.strong.hex, ground), 4.8, `${modeName} border.strong on ${groundName}`);
      atLeast(contrast(mode.border.subtle.hex, ground), 4.8, `${modeName} border.subtle on ${groundName}`);
      atLeast(contrast(mode.focus.ring.hex, ground), 4.8, `${modeName} focus.ring on ${groundName}`);
    }
    for (const role of COLOR_ROLES) {
      atLeast(
        contrast(mode[role].contrastText.hex, mode[role].main.hex),
        7.4,
        `${modeName} ${role} label on main`,
      );
      atLeast(
        contrast(mode[role].contrastText.hex, mode[role].dark.hex),
        7.4,
        `${modeName} ${role} label on dark`,
      );
    }
  }
});

test('low-contrast sits inside the readable band with recorded margin', () => {
  const t = loadTheme('low-contrast');
  checkPasses(t);
  assert.equal(t.tier, 'low-contrast');

  for (const modeName of ['light', 'dark']) {
    const mode = t[modeName];
    for (const [groundName, ground] of grounds(mode)) {
      const primary = contrast(mode.text.primary.hex, ground);
      // 4.5:1 is WCAG AA for body text. The earlier 5:1 margin left no room for a
      // visible surface.sunken well in Low Contrast dark: text must stay <= 6:1 on the
      // darkest ground, and 5:1 on the raised surface forces more than that on the
      // sunken one. Maintainer decision, 2026-12-01 (#3099).
      atLeast(primary, 4.5, `${modeName} text.primary on ${groundName}`);
      atMost(primary, 6, `${modeName} text.primary on ${groundName}`);
      const secondary = contrast(mode.text.secondary.hex, ground);
      atLeast(secondary, 3.8, `${modeName} text.secondary on ${groundName}`);
      atMost(secondary, 6, `${modeName} text.secondary on ${groundName}`);
      for (const role of TEXT_ROLES) {
        const ratio = contrast(mode[role].main.hex, ground);
        atLeast(ratio, 3.1, `${modeName} ${role}.main as text on ${groundName}`);
        atMost(ratio, 6, `${modeName} ${role}.main as text on ${groundName}`);
      }
      for (const role of COLOR_ROLES) {
        atLeast(
          contrast(mode[role].main.hex, ground),
          3.1,
          `${modeName} ${role}.main as element on ${groundName}`,
        );
      }
      atLeast(contrast(mode.border.strong.hex, ground), 3.1, `${modeName} border.strong on ${groundName}`);
      atLeast(contrast(mode.focus.ring.hex, ground), 3.1, `${modeName} focus.ring on ${groundName}`);
    }
    for (const role of COLOR_ROLES) {
      atLeast(
        contrast(mode[role].contrastText.hex, mode[role].main.hex),
        3.9,
        `${modeName} ${role} label on main`,
      );
      atLeast(
        contrast(mode[role].contrastText.hex, mode[role].dark.hex),
        3.9,
        `${modeName} ${role} label on dark`,
      );
    }
    atLeast(
      contrast(mode.text.onBrandMuted.hex, mode.primary.main.hex),
      3,
      `${modeName} text.onBrandMuted on primary.main`,
    );
  }
});

test('low-contrast explicitly fails the high-contrast floors', () => {
  const t = loadTheme('low-contrast');
  const r = checkTheme({
    ...t,
    tier: 'high-contrast',
    borderWidth: 2,
    focusRingWidth: 3,
  });
  assert.equal(r.ok, false);
  const pairs = r.failures.map((f) => f.pair);
  for (const needle of [
    'text.primary on background.default',
    'text.secondary on background.paper',
    'success.main as text on background.default',
  ]) {
    assert.ok(
      pairs.some((p) => p.includes(needle)),
      `high-contrast check did not reject ${needle}: ${pairs.join(', ')}`,
    );
  }
});

test('the synthetic pass fixtures prove the tier boundary', () => {
  // A low-contrast palette is rejected by the high tier...
  const low = loadFixture('pass-low-contrast');
  const asHigh = checkTheme({ ...low, tier: 'high-contrast', borderWidth: 2, focusRingWidth: 3 });
  assert.equal(asHigh.ok, false);
  assert.ok(asHigh.failures.some((f) => f.pair.includes('text.primary on background.default')));

  // ...and a high-contrast palette is rejected by the low ceiling.
  const high = loadFixture('pass-high-contrast');
  const asLow = checkTheme({ ...high, tier: 'low-contrast' });
  assert.equal(asLow.ok, false);
  assert.ok(
    asLow.failures.some(
      (f) => f.pair === 'text.primary on background.default' && f.required === '3-6',
    ),
  );
});
