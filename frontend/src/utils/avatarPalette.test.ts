import { expect, test } from 'vitest';
import { avatarPaletteIndex, contactInitials, nameInitials } from './avatarPalette';

test('avatar palette indexing is deterministic and in range', () => {
  for (const seed of ['uid-1', 'Beth Brunning', '42', '']) {
    const first = avatarPaletteIndex(seed);
    expect(first).toBeGreaterThanOrEqual(0);
    expect(first).toBeLessThan(8);
    expect(avatarPaletteIndex(seed)).toBe(first);
  }
});

test('different people generally land on different fills', () => {
  const indexes = new Set(
    ['Beth Brunning', 'Hilde Brunning', 'John Rowland', 'Alex Peterson', 'Tracy Reuter'].map(
      avatarPaletteIndex,
    ),
  );
  expect(indexes.size).toBeGreaterThan(2);
});

test('initials use the given and family name, then fall back to the first word', () => {
  expect(contactInitials('Beth', 'Brunning')).toBe('BB');
  expect(contactInitials('Beth')).toBe('B');
  expect(contactInitials('', 'Brunning')).toBe('B');
  expect(contactInitials('Mary Jane', 'Watson')).toBe('MW');
  expect(contactInitials('  ')).toBe('');
});

test('initials keep an emoji whole', () => {
  expect(contactInitials('🇫🇷 Ana', 'Brunning')).toBe('🇫🇷B');
  expect(contactInitials('👍🏽 Sam', '')).toBe('👍🏽');
  expect(contactInitials('👨‍👩‍👧 Family', '')).toBe('👨‍👩‍👧');
});

test('nameInitials mirrors the graph label rule without splitting emoji', () => {
  expect(nameInitials('Beth Brunning')).toBe('BB');
  expect(nameInitials('Ana')).toBe('AN');
  expect(nameInitials('🇫🇷 Ana')).toBe('🇫🇷A');
  expect(nameInitials('👨‍👩‍👧')).toBe('👨‍👩‍👧');
  expect(nameInitials('   ')).toBe('');
});
