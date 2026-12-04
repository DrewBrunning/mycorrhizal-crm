import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { expect, test } from 'vitest';

// The frontend Docker build context is ./frontend, so the shared layout file is
// vendored under src/generated. This pins it byte-for-byte to the repo copy
// (shared/address-formats.json, owned by backend/cmd/addressformats). Refresh
// with: cp shared/address-formats.json frontend/src/generated/ (#3203, #3204).
test('the bundled address-formats.json equals shared/address-formats.json', () => {
  const bundled = readFileSync(resolve(__dirname, 'address-formats.json'), 'utf8');
  const shared = readFileSync(resolve(__dirname, '../../../shared/address-formats.json'), 'utf8');
  expect(bundled).toBe(shared);
});
