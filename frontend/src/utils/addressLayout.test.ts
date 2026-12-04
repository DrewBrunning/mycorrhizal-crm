import { expect, test } from 'vitest';
import { formatAddressLines, type LayoutAddress } from './addressLayout';

const base: LayoutAddress = {
  street: '',
  pobox: '',
  apartment: '',
  floor: '',
  city: '',
  region: '',
  postal: '',
  country: '',
};
const a = (p: Partial<LayoutAddress>): LayoutAddress => ({ ...base, ...p });

// The same country table the Android JVM tests use (#3204 / #3205).
test.each([
  [
    'US',
    {
      street: '1 Main St',
      city: 'Springfield',
      region: 'IL',
      postal: '62701',
      country: 'United States',
    },
    ['1 Main St', 'Springfield, IL 62701', 'United States'],
  ],
  [
    'GB',
    { street: '10 Downing St', city: 'London', postal: 'SW1A 2AA', country: 'United Kingdom' },
    ['10 Downing St', 'London', 'SW1A 2AA', 'United Kingdom'],
  ],
  [
    'FR',
    { street: '5 Rue de Rivoli', city: 'Paris', postal: '75001', country: 'France' },
    ['5 Rue de Rivoli', '75001 Paris', 'France'],
  ],
  [
    'DE',
    { street: 'Hauptstr. 1', city: 'Berlin', postal: '10115', country: 'Germany' },
    ['Hauptstr. 1', '10115 Berlin', 'Germany'],
  ],
  [
    'JP',
    {
      street: '1-2-3 Chiyoda',
      city: 'Chiyoda',
      region: 'Tokyo',
      postal: '100-0001',
      country: 'Japan',
    },
    ['Japan', '〒100-0001', 'TokyoChiyoda', '1-2-3 Chiyoda'],
  ],
  [
    'BR',
    {
      street: 'Av. Paulista 1',
      city: 'São Paulo',
      region: 'SP',
      postal: '01310-100',
      country: 'Brazil',
    },
    ['Av. Paulista 1', 'São Paulo-SP', '01310-100', 'Brazil'],
  ],
  [
    'IN',
    {
      street: '1 MG Road',
      city: 'Mumbai',
      region: 'Maharashtra',
      postal: '400001',
      country: 'India',
    },
    ['1 MG Road', 'Mumbai 400001', 'Maharashtra', 'India'],
  ],
  [
    'AE',
    { street: 'Sheikh Zayed Rd', city: 'دبي', region: 'دبي', country: 'الإمارات' },
    ['Sheikh Zayed Rd', 'دبي, دبي', 'الإمارات'],
  ],
] as [string, Partial<LayoutAddress>, string[]][])('%s layout', (code, fields, lines) => {
  expect(formatAddressLines({ ...a(fields), countryCode: code }, 'en')).toEqual(lines);
});

test('pobox, apartment and floor follow the street line', () => {
  const lines = formatAddressLines(
    {
      ...a({
        street: '1 Main',
        pobox: 'PO 5',
        apartment: '2B',
        floor: '3',
        city: 'X',
        country: 'France',
      }),
      countryCode: 'FR',
    },
    'en',
  );
  expect(lines.slice(0, 4)).toEqual(['1 Main', 'PO 5', '2B', '3']);
});

test('no countryCode: matches the free-text country by localized or English name', () => {
  const addr = a({
    street: 'Hauptstr. 1',
    city: 'Berlin',
    postal: '10115',
    country: 'Deutschland',
  });
  expect(formatAddressLines(addr, 'de')).toEqual(['Hauptstr. 1', '10115 Berlin', 'Deutschland']);
  expect(formatAddressLines({ ...addr, country: 'Germany' }, 'fr')).toEqual([
    'Hauptstr. 1',
    '10115 Berlin',
    'Germany',
  ]);
});

test('unknown country falls back to the default (street, pobox, ..., country) order', () => {
  const addr = a({ street: 'S', city: 'C', region: 'R', postal: 'P', country: 'Atlantis' });
  expect(formatAddressLines(addr, 'en')).toEqual(['S', 'C', 'R', 'P', 'Atlantis']);
  expect(formatAddressLines({ ...addr, countryCode: 'ZZ' }, 'en')).toEqual([
    'S',
    'C',
    'R',
    'P',
    'Atlantis',
  ]);
});

test('countryCode wins over a contradicting country text and is case-insensitive', () => {
  const addr = a({ street: 'S', city: 'Paris', postal: '75001', country: 'Germany' });
  expect(formatAddressLines({ ...addr, countryCode: 'fr' }, 'en')).toEqual([
    'S',
    '75001 Paris',
    'Germany',
  ]);
});

test('empty address yields no lines', () => {
  expect(formatAddressLines(a({}), 'en')).toEqual([]);
});

test('a separator between empty placeholders is dropped with them', () => {
  const addr = a({ city: 'Mumbai', country: 'India' });
  expect(formatAddressLines({ ...addr, countryCode: 'IN' }, 'en')).toEqual(['Mumbai', 'India']);
});

test('rendering never mutates the stored address (stored values stay byte-identical)', () => {
  const addr = {
    ...a({ street: 'S', city: 'Paris', postal: '75001', country: 'France' }),
    countryCode: 'FR',
  };
  const before = JSON.stringify(addr);
  formatAddressLines(addr, 'en');
  expect(JSON.stringify(addr)).toBe(before);
});
