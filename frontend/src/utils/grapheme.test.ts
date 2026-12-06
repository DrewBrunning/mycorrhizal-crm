import { afterEach, expect, test, vi } from 'vitest';
import { firstGrapheme, firstGraphemes } from './grapheme';

afterEach(() => {
  vi.unstubAllGlobals();
  vi.resetModules();
});

test('falls back to code points when Intl.Segmenter is unavailable', async () => {
  const realIntl = globalThis.Intl;
  vi.stubGlobal('Intl', { ...realIntl, Segmenter: undefined });
  vi.resetModules();
  const fallback = await import('./grapheme');
  expect(fallback.firstGrapheme('😀 Sam')).toBe('😀');
  expect(fallback.firstGraphemes('Ana', 2)).toBe('An');
});

test('firstGrapheme keeps an astral code point whole', () => {
  expect(firstGrapheme('😀 Sam')).toBe('😀');
  expect(firstGrapheme('👍🏽 Sam')).toBe('👍🏽');
});

test('firstGrapheme keeps a flag whole', () => {
  expect(firstGrapheme('🇫🇷 Ana')).toBe('🇫🇷');
});

test('firstGrapheme keeps a ZWJ sequence whole', () => {
  expect(firstGrapheme('👨‍👩‍👧 Family')).toBe('👨‍👩‍👧');
});

test('firstGrapheme handles plain text and empty input', () => {
  expect(firstGrapheme('Ana')).toBe('A');
  expect(firstGrapheme('')).toBe('');
});

test('firstGraphemes takes at most count user-perceived characters', () => {
  expect(firstGraphemes('Ana', 2)).toBe('An');
  expect(firstGraphemes('🇫🇷🇩🇪 Ada', 2)).toBe('🇫🇷🇩🇪');
  expect(firstGraphemes('👨‍👩‍👧 Family', 1)).toBe('👨‍👩‍👧');
  expect(firstGraphemes('Ana', 0)).toBe('');
});
