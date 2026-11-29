import assert from 'node:assert/strict';
import { test } from 'node:test';
import { colorFromHex, composite, contrast, oklchToHex, shiftLightness, simulateVision } from './color.mjs';

test('contrast matches the values documented in assets/colors history', () => {
  assert.equal(contrast('#FFFFFF', '#000000').toFixed(2), '21.00');
  assert.equal(contrast('#30271F', '#FAF5EA').toFixed(2), '13.45');
  assert.equal(contrast('#FFFFFF', '#3E543E').toFixed(2), '8.26');
});

test('hex <-> oklch round-trips', () => {
  for (const hex of ['#3E543E', '#FAF5EA', '#A34A40', '#1E1A13', '#FFFFFF', '#000000']) {
    const { oklch } = colorFromHex(hex);
    const back = oklchToHex(oklch);
    assert.ok(contrast(hex, back) < 1.02, `${hex} -> ${back}`);
  }
});

test('shiftLightness moves L and stays in gamut', () => {
  assert.notEqual(shiftLightness('#3E543E', -0.05), '#3E543E');
  assert.match(shiftLightness('#00FF00', 0.2), /^#[0-9A-F]{6}$/);
});

test('composite blends in sRGB', () => {
  assert.equal(composite('#FFFFFF', '#000000', 0.5), '#808080');
});

test('monochromacy simulation is achromatic', () => {
  const [, a, b] = simulateVision('#A34A40', 'monochromacy');
  assert.ok(Math.abs(a) < 1e-3 && Math.abs(b) < 1e-3);
});
