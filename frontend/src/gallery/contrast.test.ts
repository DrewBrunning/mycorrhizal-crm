// The gallery's contrast maths and tier table are copies of the scripts/themes
// originals; these tests fail if either side moves without the other.
import { createRequire } from 'node:module';
import { resolve } from 'node:path';
import { expect, test } from 'vitest';
import { THEME_TOKENS } from '../themes/generated/tokens';
import { contrast, contrastRows, TIER_RULES } from './contrast';

type Mjs = {
  contrast: (a: string, b: string) => number;
};
type Standard = {
  RULES: Record<string, Record<string, { min: number; max: number } | number>>;
  checkTheme: (t: unknown) => { ok: boolean };
};

// vitest runs from frontend/; the scripts sit at the repo root (outside src/).
const root = resolve(process.cwd(), '../scripts/themes');
// Node 24 can require() an ES module; going through createRequire keeps vite's
// module runner (which refuses paths outside the frontend root) out of the way.
const nodeRequire = createRequire(import.meta.url);
const load = async <T>(file: string): Promise<T> => nodeRequire(resolve(root, file)) as T;

test('contrast ratio matches scripts/themes/color.mjs', async () => {
  const color = await load<Mjs>('color.mjs');
  const samples = ['#FFFFFF', '#000000', '#3E543E', '#FAF5EA', '#A34A40', '#2D68DD', '#1E1A13'];
  for (const a of samples)
    for (const b of samples) expect(contrast(a, b)).toBeCloseTo(color.contrast(a, b), 10);
});

test('tier rules match RULES in scripts/themes/standard.mjs', async () => {
  const { RULES } = await load<Standard>('standard.mjs');
  for (const tier of Object.keys(TIER_RULES) as Array<keyof typeof TIER_RULES>) {
    for (const [key, range] of Object.entries(TIER_RULES[tier])) {
      expect(RULES[tier][key], `${tier}.${key}`).toEqual(range);
    }
  }
});

test('a bounded tier renders an explicit min-max requirement', () => {
  const roles = Object.values(THEME_TOKENS)[0].light;
  const row = contrastRows(roles, 'low-contrast').find(
    (r) => r.pair === 'text.primary on background.default',
  );
  expect(row?.required).toBe('3-6');
});

test('every shipped theme passes its own tier in the roles panel', () => {
  for (const t of Object.values(THEME_TOKENS)) {
    for (const mode of ['light', 'dark'] as const) {
      const failing = contrastRows(t[mode], t.tier).filter((r) => !r.pass);
      expect(failing.map((r) => `${t.id}/${mode} ${r.pair}`)).toEqual([]);
    }
  }
});
