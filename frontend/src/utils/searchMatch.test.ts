import { describe, expect, test } from 'vitest';
import i18n from '../i18n/config';
import { hitReason, matchReason } from './searchMatch';

const t = i18n.t.bind(i18n);

describe('matchReason (#2744)', () => {
  test('is nothing when matched_on is absent or empty', () => {
    expect(matchReason(t, undefined)).toBeUndefined();
    expect(matchReason(t, [])).toBeUndefined();
  });

  test('is nothing for a name-only hit: the title already says why it matched', () => {
    expect(matchReason(t, ['name'])).toBeUndefined();
  });

  test('lists the localized fields in the order given', () => {
    expect(matchReason(t, ['organization'])).toBe('Matches: organisation');
    expect(matchReason(t, ['name', 'email', 'phone', 'address'])).toBe(
      'Matches: name, email, phone, address',
    );
  });

  test('ignores a token this client does not know instead of showing a raw key', () => {
    expect(matchReason(t, ['entity'])).toBeUndefined();
    expect(matchReason(t, ['email', 'entity'])).toBe('Matches: email');
  });
});

describe('hitReason: custom-field matches (#3158)', () => {
  test('normal match names the field label and the excerpt', () => {
    expect(
      hitReason(t, {
        matched_on: ['custom_field'],
        matched_field: 'School',
        matched_field_sensitivity: 'normal',
        excerpt: 'Hogwarts',
      }),
    ).toBe('Matched in School: Hogwarts');
  });

  test('a missing sensitivity is treated as normal (older server) only when an excerpt exists', () => {
    expect(hitReason(t, { matched_field: 'Diet', excerpt: 'vegetarian' })).toBe(
      'Matched in Diet: vegetarian',
    );
  });

  test('private match is label only and never shows an excerpt, even if one is sent', () => {
    expect(
      hitReason(t, {
        matched_field: 'Account number',
        matched_field_sensitivity: 'private',
        excerpt: 'LEAK-123',
      }),
    ).toBe('Matched in Account number (private field)');
  });

  test('label without excerpt or sensitivity shows the label alone', () => {
    expect(hitReason(t, { matched_field: 'School' })).toBe('Matched in School');
  });

  test('old payloads without the fields behave exactly like matchReason', () => {
    expect(hitReason(t, { matched_on: ['email'] })).toBe('Matches: email');
    expect(hitReason(t, {})).toBeUndefined();
    expect(hitReason(t, { matched_on: ['custom_field'] })).toBeUndefined();
  });

  test('combines the built-in reason with the custom-field reason', () => {
    expect(
      hitReason(t, {
        matched_on: ['email', 'custom_field'],
        matched_field: 'School',
        matched_field_sensitivity: 'normal',
        excerpt: 'Hogwarts',
      }),
    ).toBe('Matches: email · Matched in School: Hogwarts');
  });

  test('returns markup as inert text', () => {
    expect(hitReason(t, { matched_field: 'Bio', excerpt: '<img src=x onerror=alert(1)>' })).toBe(
      'Matched in Bio: <img src=x onerror=alert(1)>',
    );
  });
});
