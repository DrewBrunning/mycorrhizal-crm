import { beforeEach, expect, test } from 'vitest';
import { formatPhoneDisplay, loadPhoneFormatter } from './phoneFormat';

// Same phone table as the Android PhoneDisplayTest (#3204 / #3205).
beforeEach(async () => {
  await loadPhoneFormatter();
});

test.each([
  ['+14155552671', '+1 415 555 2671'],
  ['+442071838750', '+44 20 7183 8750'],
  ['+33142685300', '+33 1 42 68 53 00'],
  ['+4930901820', '+49 30 901820'],
  ['+81312345678', '+81 3 1234 5678'],
  ['+551155256325', '+55 11 5525 6325'],
  ['+912212345678', '+91 22 1234 5678'],
])('%s formats as %s', (input, out) => {
  expect(formatPhoneDisplay(input)).toBe(out);
});

test.each(['555-1234', '+9999', '', '  ', '(415) 555-2671', '+1 (415) 555-26'])(
  '%j renders exactly as typed',
  (input) => {
    expect(formatPhoneDisplay(input)).toBe(input);
  },
);

test('before the chunk has loaded everything renders as typed', async () => {
  const mod = await import('./phoneFormat');
  mod.resetPhoneFormatterForTest();
  expect(mod.formatPhoneDisplay('+14155552671')).toBe('+14155552671');
});
