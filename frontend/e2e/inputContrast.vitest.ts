import { describe, expect, test } from 'vitest';
import {
  compositeBackground,
  contrastRatio,
  foregroundContrast,
  inputContrastFailures,
  parseCssColor,
  toEntries,
} from './inputContrast';

// #3102: the maths behind the rendered input-text contrast check. The two
// anchor values come from the issue: the top-bar search field on Graphite
// (white text over a 15% white wash on #6D6D6D) and a known-good dark green.

// The issue's tolerance: within +-0.01 of the stated ratio.
const within = (actual: number, expected: number) =>
  expect(Math.abs(actual - expected)).toBeLessThanOrEqual(0.01);

describe('foregroundContrast', () => {
  test('white text over a 15% white wash on #6D6D6D is 3.79:1 (#3097 Graphite)', () => {
    within(
      foregroundContrast('rgb(255, 255, 255)', ['rgba(255, 255, 255, 0.15)', 'rgb(109, 109, 109)']),
      3.79,
    );
  });

  test('white text on #3E543E is 8.26:1', () => {
    within(foregroundContrast('#FFFFFF', ['#3E543E']), 8.26);
  });

  test('a translucent foreground is blended before measuring (MUI placeholder opacity)', () => {
    // rgba(0,0,0,0.87) at 0.42 opacity on white: effective alpha 0.3654, i.e.
    // grey 161.8 on white = 2.56:1. Ignoring the opacity would give 12.6:1.
    within(foregroundContrast('rgba(0, 0, 0, 0.87)', ['rgb(255, 255, 255)'], 0.42), 2.56);
  });
});

describe('compositeBackground', () => {
  test('stops at the first opaque layer, ignoring everything behind it', () => {
    expect(compositeBackground(['rgba(0, 0, 0, 0)', 'rgb(10, 20, 30)', 'rgb(255, 0, 0)'])).toEqual({
      r: 10,
      g: 20,
      b: 30,
      a: 1,
    });
  });

  test('falls back to a white canvas when no layer is opaque', () => {
    expect(compositeBackground(['rgba(0, 0, 0, 0)', 'rgba(0, 0, 0, 0.5)'])).toEqual({
      r: 127.5,
      g: 127.5,
      b: 127.5,
      a: 1,
    });
    expect(compositeBackground([])).toEqual({ r: 255, g: 255, b: 255, a: 1 });
  });

  test('stacks several translucent layers nearest-last onto the opaque base', () => {
    // 50% black over (50% white over black) = 50% black over grey 127.5.
    const c = compositeBackground(['rgba(0, 0, 0, 0.5)', 'rgba(255, 255, 255, 0.5)', '#000']);
    expect(c.r).toBeCloseTo(63.75, 5);
  });
});

describe('parseCssColor', () => {
  test('reads legacy, modern and hex syntaxes', () => {
    expect(parseCssColor('rgba(1, 2, 3, 0.5)')).toEqual({ r: 1, g: 2, b: 3, a: 0.5 });
    expect(parseCssColor('rgb(1 2 3 / 50%)')).toEqual({ r: 1, g: 2, b: 3, a: 0.5 });
    expect(parseCssColor('#0f0')).toEqual({ r: 0, g: 255, b: 0, a: 1 });
    expect(parseCssColor('transparent').a).toBe(0);
  });

  test('throws rather than passing an unreadable colour', () => {
    expect(() => parseCssColor('color(srgb 1 0 0)')).toThrow(/cannot parse/);
  });
});

test('contrastRatio is symmetric and 21:1 for black on white', () => {
  const black = parseCssColor('#000');
  const white = parseCssColor('#fff');
  expect(contrastRatio(black, white)).toBeCloseTo(21, 5);
  expect(contrastRatio(white, black)).toBeCloseTo(21, 5);
});

test('inputContrastFailures keeps only entries under the AA floor, with selector and ratio', () => {
  const entries = toEntries([
    {
      selector: 'input[aria-label="Search everything"]',
      kind: 'value',
      color: 'rgb(255, 255, 255)',
      opacity: 1,
      backgroundLayers: ['rgba(255, 255, 255, 0.15)', 'rgb(109, 109, 109)'],
    },
    {
      selector: 'input[name="ok"]',
      kind: 'value',
      color: 'rgb(255, 255, 255)',
      opacity: 1,
      backgroundLayers: ['rgb(62, 84, 62)'],
    },
  ]);
  const failures = inputContrastFailures(entries);
  expect(failures).toHaveLength(1);
  expect(failures[0]).toMatchObject({
    selector: 'input[aria-label="Search everything"]',
    kind: 'value',
  });
  within(failures[0].ratio, 3.79);
});
