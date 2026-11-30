// Pins the colour-vision contract beyond "the checker happened to pass".
//
// The checker already simulates a theme's *declared* vision. These tests make
// the declaration itself explicit, record the margins each shipped theme has
// above the threshold, and pin the Machado simulation maths so a change in the
// matrices or the OKLab conversion cannot quietly move every theme at once.
import assert from 'node:assert/strict';
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';
import { linearToOklab, luminance, oklabToHex, simulateVision } from './color.mjs';
import { MONOCHROMACY_MIN_DELTA_L, VISION_MIN_DELTA } from './standard.mjs';

const here = dirname(fileURLToPath(import.meta.url));
const themesDir = join(here, '..', '..', 'assets', 'themes');
const testdataDir = join(here, 'testdata');
const loadTheme = (id) => JSON.parse(readFileSync(join(themesDir, `${id}.json`), 'utf8'));
const shippedIds = () =>
  readdirSync(themesDir)
    .filter((f) => f.endsWith('.json') && f !== 'theme.schema.json')
    .map((f) => f.replace(/\.json$/, ''))
    .sort();

const STATUS = ['success', 'warning', 'error', 'info'];
const TEXT_ROLES = ['primary', ...STATUS];

/**
 * Every shipped theme's deliberate contract. `undefined` means "no colour-vision
 * declaration" -- the checker then reports advisories only. A new theme must
 * choose one of these on purpose; the id-set assertion below makes adding a
 * theme without updating this table fail.
 */
const TARGETS = {
  deuteranopia: 'deuteranopia',
  graphite: 'monochromacy',
  'high-contrast': undefined,
  'low-contrast': undefined,
  mycorrhizal: undefined,
  professional: undefined,
  protanopia: 'protanopia',
  tritanopia: 'tritanopia',
};

/**
 * The minimum simulated distance each shipped theme currently holds. This is a
 * ratchet: a palette edit that improves a theme may keep these values, but one
 * that erodes the recorded margin fails even while it is still above 0.10.
 */
const MINIMA = {
  protanopia: { light: 0.145, dark: 0.1381 },
  deuteranopia: { light: 0.1325, dark: 0.1386 },
  tritanopia: { light: 0.1437, dark: 0.1189 },
  graphite: { light: 0.0896, dark: 0.0829 },
};

const pairList = (monochromacy) => {
  const pairs = [];
  for (let i = 0; i < STATUS.length; i++)
    for (let j = i + 1; j < STATUS.length; j++) pairs.push([STATUS[i], STATUS[j]]);
  if (!monochromacy) for (const role of STATUS) pairs.push(['primary', role]);
  return pairs;
};

const distance = (a, b, monochromacy) =>
  monochromacy ? Math.abs(a[0] - b[0]) : Math.hypot(a[0] - b[0], a[1] - b[1], a[2] - b[2]);

/** Closest simulated pair for a mode, mirroring standard.mjs's visionReport. */
function closestPair(theme, mode) {
  const monochromacy = theme.vision === 'monochromacy';
  let min = Number.POSITIVE_INFINITY;
  let pair = null;
  for (const [a, b] of pairList(monochromacy)) {
    const x = simulateVision(theme[mode][a].main.hex, theme.vision);
    const y = simulateVision(theme[mode][b].main.hex, theme.vision);
    const d = distance(x, y, monochromacy);
    if (d < min) {
      min = d;
      pair = `${a}/${b}`;
    }
  }
  return { min, pair };
}

test('every shipped theme has an explicit colour-vision contract', () => {
  assert.deepEqual(shippedIds(), Object.keys(TARGETS).sort());
  for (const id of shippedIds()) {
    assert.equal(loadTheme(id).vision, TARGETS[id], `${id}.json vision declaration`);
  }
});

test('the colour-vision themes keep their recorded margins', () => {
  for (const [id, margins] of Object.entries(MINIMA)) {
    const theme = loadTheme(id);
    const monochromacy = theme.vision === 'monochromacy';
    const floor = monochromacy ? MONOCHROMACY_MIN_DELTA_L : VISION_MIN_DELTA;
    for (const mode of ['light', 'dark']) {
      const { min, pair } = closestPair(theme, mode);
      assert.ok(
        min >= floor - 1e-9,
        `${id}/${mode}: ${pair} is ${min.toFixed(4)}, below the ${floor} floor`,
      );
      assert.ok(
        min >= margins[mode] - 1e-6,
        `${id}/${mode}: ${pair} is ${min.toFixed(4)}, below the recorded ${margins[mode]}`,
      );
    }
  }
});

test('the Machado simulation is pinned to known colours', () => {
  const goldens = [
    ['#C44132', 'protanopia', '#665C2F'],
    ['#C44132', 'deuteranopia', '#87792D'],
    ['#C44132', 'tritanopia', '#D81A3E'],
    ['#0E76A4', 'protanopia', '#5F76A6'],
    ['#0E76A4', 'deuteranopia', '#4C69A3'],
    ['#0E76A4', 'tritanopia', '#008286'],
  ];
  for (const [hex, vision, expected] of goldens) {
    assert.equal(
      oklabToHex(simulateVision(hex, vision)),
      expected,
      `${hex} under ${vision}`,
    );
  }
});

test('monochromacy is the colour luminance as an achromatic OKLab value', () => {
  const [l, a, b] = simulateVision('#A34A40', 'monochromacy');
  const expected = linearToOklab([luminance('#A34A40'), luminance('#A34A40'), luminance('#A34A40')]);
  assert.ok(Math.abs(a) < 1e-6 && Math.abs(b) < 1e-6);
  assert.ok(Math.abs(l - expected[0]) < 1e-9);
});

test('the synthetic pass fixtures cover every vision target', () => {
  const visions = readdirSync(testdataDir)
    .filter((f) => f.startsWith('pass-') && f.endsWith('.json'))
    .map((f) => JSON.parse(readFileSync(join(testdataDir, f), 'utf8')).vision)
    .filter(Boolean)
    .sort();
  assert.deepEqual([...new Set(visions)], [
    'deuteranopia',
    'monochromacy',
    'protanopia',
    'tritanopia',
  ]);
});
