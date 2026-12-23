import { beforeEach, expect, test, vi } from 'vitest';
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

test('trims surrounding whitespace from a + number before formatting (#3468)', () => {
  expect(formatPhoneDisplay('  +14155552671  ')).toBe('+1 415 555 2671');
});

test('a value without + is unchanged (#3468)', () => {
  expect(formatPhoneDisplay('4155552671')).toBe('4155552671');
});

test('an invalid + number is unchanged (#3468)', () => {
  expect(formatPhoneDisplay('+9999')).toBe('+9999');
});

test('an unmounted hook never updates state when the formatter resolves (#3468)', async () => {
  vi.resetModules();
  let resolveModule!: (m: unknown) => void;
  const deferred = new Promise((resolve) => {
    resolveModule = resolve;
  });
  vi.doMock('libphonenumber-js/min', () => deferred);
  const { act, renderHook } = await import('@testing-library/react');
  const fresh = await import('./phoneFormat');
  fresh.resetPhoneFormatterForTest();

  const { unmount } = renderHook(() => fresh.usePhoneFormatter(['+14155552671']));
  unmount();

  // Resolve after unmount. The effect's `live` guard must drop the update; if
  // it does not, React 19 reports a state update on an unmounted tree through
  // setupTests' framework-warning guard and this test fails.
  resolveModule({
    parsePhoneNumberFromString: () => ({
      isValid: () => true,
      formatInternational: () => '+1 415 555 2671',
    }),
  });
  await act(async () => {});

  vi.doUnmock('libphonenumber-js/min');
  vi.resetModules();
});
