import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { expect, test } from 'vitest';
import { themeVariants } from './themeMatrix';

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

test('the real theme directory yields at least the default theme', () => {
  expect(themeVariants(true).map((v) => v.themeId)).toContain('mycorrhizal');
});
