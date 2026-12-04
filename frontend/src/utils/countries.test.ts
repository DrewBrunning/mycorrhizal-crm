import { expect, test } from 'vitest';
import { countryCodeForName, countryFilter, countryLabel, listCountryOptions } from './countries';

test('labels come from Intl.DisplayNames in the UI language (#3204)', () => {
  expect(countryLabel('DE', 'en')).toBe('Germany');
  expect(countryLabel('DE', 'de')).toBe('Deutschland');
  expect(countryLabel('JP', 'fr')).toBe('Japon');
});

test('the list is sorted by localized name with favourites first, in their order', () => {
  const opts = listCountryOptions('en', ['JP', 'GB', 'ZZ', 'JP']);
  // Unknown codes and duplicates are ignored.
  expect(opts.slice(0, 2).map((o) => o.code)).toEqual(['JP', 'GB']);
  expect(opts[0].favourite).toBe(true);
  const rest = opts.slice(2).map((o) => o.label);
  expect(rest).toEqual([...rest].sort((a, b) => a.localeCompare(b, 'en')));
  expect(opts.filter((o) => o.code === 'JP')).toHaveLength(1);
});

test('without favourites nothing is flagged', () => {
  expect(listCountryOptions('en', []).some((o) => o.favourite)).toBe(false);
});

test.each([
  ['US', 'United States'],
  ['GB', 'United Kingdom'],
  ['FR', 'France'],
  ['DE', 'Germany'],
  ['JP', 'Japan'],
  ['BR', 'Brazil'],
  ['IN', 'India'],
  ['AE', 'United Arab Emirates'],
])('%s is offered and findable by English name, code and localized name', (code, english) => {
  const opts = listCountryOptions('de', []);
  const opt = opts.find((o) => o.code === code);
  expect(opt).toBeDefined();
  const match = (q: string) => countryFilter(opts, q).some((o) => o.code === code);
  expect(match(english.toLowerCase())).toBe(true);
  expect(match(code.toLowerCase())).toBe(true);
  expect(match(opt?.label.toUpperCase() ?? '')).toBe(true);
});

test('search ignores diacritics', () => {
  const opts = listCountryOptions('fr', []);
  expect(countryFilter(opts, 'cote d').some((o) => o.code === 'CI')).toBe(true);
});

test('an empty query returns every option', () => {
  const opts = listCountryOptions('en', []);
  expect(countryFilter(opts, '')).toEqual(opts);
});

test('free text resolves to a code by localized or English name, else empty', () => {
  expect(countryCodeForName('Deutschland', 'de')).toBe('DE');
  expect(countryCodeForName('germany', 'de')).toBe('DE');
  expect(countryCodeForName('Atlantis', 'en')).toBe('');
  expect(countryCodeForName('', 'en')).toBe('');
});
