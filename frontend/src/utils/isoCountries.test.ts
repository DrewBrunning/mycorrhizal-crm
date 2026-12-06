import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { expect, test } from 'vitest';
import { ISO_COUNTRY_CODES } from './isoCountries';

test('the picker code list equals the backend ISO 3166-1 list', () => {
  const go = readFileSync(resolve(__dirname, '../../../backend/models/iso3166.go'), 'utf8');
  const backend = [...go.matchAll(/"([A-Z]{2})"/g)].map((m) => m[1]);
  expect([...ISO_COUNTRY_CODES]).toEqual(backend);
  expect(ISO_COUNTRY_CODES).toHaveLength(249);
});
