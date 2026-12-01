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

const rangeKeys = (rules: Record<string, { min: number; max: number } | number>) =>
  Object.entries(rules)
    .filter(([, value]) => typeof value === 'object')
    .map(([key]) => key)
    .sort();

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
    // Key-set equality, not just matching values: a rule added to the standard
    // but not mirrored here would otherwise silently drop out of the panel.
    expect(rangeKeys(TIER_RULES[tier]), `${tier} key set`).toEqual(rangeKeys(RULES[tier]));
    for (const [key, range] of Object.entries(TIER_RULES[tier])) {
      expect(RULES[tier][key], `${tier}.${key}`).toEqual(range);
    }
  }
});

test('the roles panel covers text, non-text, hover and border rules', () => {
  const roles = Object.values(THEME_TOKENS)[0].light;
  const rows = contrastRows(roles, 'standard').map((r) => r.pair);
  expect(rows).toContain('secondary.main as element on background.default');
  expect(rows).toContain('primary.dark as text on surface.raised');
  expect(rows).toContain('primary.contrastText on primary.dark');
  expect(rows).toContain('border.strong on surface.raised');
});

// #3099: <Surface variant="inset"> paints surface.sunken, so it is the fourth
// checked ground, with every rule family the other three carry.
test('the roles panel checks the sunken ground like the other three', () => {
  const roles = Object.values(THEME_TOKENS)[0].light;
  const rows = contrastRows(roles, 'standard').map((r) => r.pair);
  for (const pair of [
    'text.primary on surface.sunken',
    'text.secondary on surface.sunken',
    'primary.main as text on surface.sunken',
    'warning.dark as text on surface.sunken',
    'secondary.main as element on surface.sunken',
    'focus.ring on surface.sunken',
    'border.strong on surface.sunken',
  ])
    expect(rows).toContain(pair);
  const per = (ground: string) => rows.filter((p) => p.endsWith(` on ${ground}`)).length;
  expect(per('surface.sunken')).toBe(per('surface.raised'));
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
