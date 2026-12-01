import { mkdtempSync, readdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { expect, test } from 'vitest';
import { claimsAaaBrandSurface, themeVariants } from './themeMatrix';

test('default matrix is the default theme in light and dark with unchanged names', () => {
  expect(themeVariants(false).map((v) => v.name)).toEqual(['light', 'dark']);
  expect(themeVariants(false).every((v) => v.themeId === undefined && !v.skipColorContrast)).toBe(
    true,
  );
});

test('all-themes matrix expands every theme file x mode and skips contrast only for low-contrast', () => {
  const dir = mkdtempSync(join(tmpdir(), 'themes-'));
  writeFileSync(join(dir, 'a.json'), JSON.stringify({ id: 'a', tier: 'standard' }));
  writeFileSync(join(dir, 'b-dim.json'), JSON.stringify({ id: 'b-dim', tier: 'low-contrast' }));
  writeFileSync(join(dir, 'theme.schema.json'), '{}');
  const v = themeVariants(true, dir);
  expect(v.map((x) => x.name)).toEqual(['a light', 'a dark', 'b-dim light', 'b-dim dark']);
  expect(v.filter((x) => x.skipColorContrast).map((x) => x.themeId)).toEqual(['b-dim', 'b-dim']);
});

test('AAA brand surface follows each theme claim, not its tier', () => {
  const dir = mkdtempSync(join(tmpdir(), 'themes-aaa-'));
  // A standard-tier theme can claim the narrow AppBar pair...
  writeFileSync(
    join(dir, 'aaa-standard.json'),
    JSON.stringify({ id: 'aaa-standard', tier: 'standard', aaaBrandSurface: true }),
  );
  // ...and a theme that does not declare it is not scanned with the AAA rule.
  writeFileSync(
    join(dir, 'aa-standard.json'),
    JSON.stringify({ id: 'aa-standard', tier: 'standard' }),
  );
  // The tier alone is not the claim: high-contrast can also decline.
  writeFileSync(
    join(dir, 'hc-aaa.json'),
    JSON.stringify({ id: 'hc-aaa', tier: 'high-contrast', aaaBrandSurface: true }),
  );
  writeFileSync(join(dir, 'hc-no.json'), JSON.stringify({ id: 'hc-no', tier: 'high-contrast' }));
  const names = themeVariants(true, dir)
    .filter(claimsAaaBrandSurface)
    .map((v) => v.name);
  expect(names).toEqual(['aaa-standard light', 'aaa-standard dark', 'hc-aaa light', 'hc-aaa dark']);
});

test('the default theme declares the AAA brand surface', () => {
  expect(themeVariants(false).every(claimsAaaBrandSurface)).toBe(true);
});

test('the real theme directory yields exactly the committed theme ids', () => {
  const dir = resolve(process.cwd(), '../assets/themes');
  const ids = readdirSync(dir)
    .filter((f) => f.endsWith('.json') && f !== 'theme.schema.json')
    .map((f) => f.replace(/\.json$/, ''))
    .sort();
  expect([...new Set(themeVariants(true).map((v) => v.themeId))].sort()).toEqual(ids);
});
