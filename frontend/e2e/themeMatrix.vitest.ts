import { mkdtempSync, readdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve } from 'node:path';
import { expect, test } from 'vitest';
import { DEFAULT_THEME_ID } from '../src/themes/generated/tokens';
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

test('AAA brand surface covers the default theme and the high-contrast tier only', () => {
  const dir = mkdtempSync(join(tmpdir(), 'themes-aaa-'));
  writeFileSync(
    join(dir, 'high-contrast.json'),
    JSON.stringify({ id: 'high-contrast', tier: 'high-contrast' }),
  );
  writeFileSync(
    join(dir, `${DEFAULT_THEME_ID}.json`),
    JSON.stringify({ id: DEFAULT_THEME_ID, tier: 'standard' }),
  );
  writeFileSync(
    join(dir, 'professional.json'),
    JSON.stringify({ id: 'professional', tier: 'standard' }),
  );
  const names = themeVariants(true, dir)
    .filter(claimsAaaBrandSurface)
    .map((v) => v.name);
  expect(names).toEqual([
    'high-contrast light',
    'high-contrast dark',
    `${DEFAULT_THEME_ID} light`,
    `${DEFAULT_THEME_ID} dark`,
  ]);
});

test('the default matrix is always in the AAA brand-surface set', () => {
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
