// #3096: buildTheme paints the form-control edges with the theme's own
// `border.strong` role. The rendered ratios are measured by
// e2e/gallery/nonTextContrast.spec.ts; this pins the wiring at the unit layer.
import type { Theme } from '@mui/material/styles';
import { expect, test } from 'vitest';
import { buildTheme } from './buildTheme';
import { THEME_TOKENS } from './generated/tokens';

function staticOverride(theme: Theme, component: string, slot: string): Record<string, unknown> {
  const components = theme.components as unknown as
    | Record<string, { styleOverrides?: Record<string, unknown> }>
    | undefined;
  const override = components?.[component]?.styleOverrides?.[slot];
  if (override === undefined || typeof override === 'function') {
    throw new Error(`${component}.${slot} has no static style override`);
  }
  return override as Record<string, unknown>;
}

for (const def of Object.values(THEME_TOKENS)) {
  for (const mode of ['light', 'dark'] as const) {
    test(`${def.id} ${mode}: the outlined-input outline is border.strong`, () => {
      const roles = def[mode];
      const theme = buildTheme(roles, mode, { borderWidth: def.borderWidth });
      const root = staticOverride(theme, 'MuiOutlinedInput', 'root');
      const outline = root['& .MuiOutlinedInput-notchedOutline'] as
        | { borderColor?: string; borderWidth?: number }
        | undefined;
      expect(outline?.borderColor).toBe(roles.border.strong);
      // The tier width (#3045) is kept alongside the colour.
      expect(outline?.borderWidth).toBe(def.borderWidth);
    });
  }
}

// #3100: the selected-row bar's padding give-back is a function override; call it with
// each ownerState branch (gutters on/off, toggle size set/unset) so content never shifts.
type OverrideFn = (args: { ownerState: Record<string, unknown> }) => Record<string, unknown>;

function fnOverride(theme: Theme, component: string): OverrideFn {
  const components = theme.components as unknown as
    | Record<string, { styleOverrides?: { root?: unknown } }>
    | undefined;
  const root = components?.[component]?.styleOverrides?.root;
  if (typeof root !== 'function') throw new Error(`${component}.root is not a function override`);
  return root as OverrideFn;
}

const sample = THEME_TOKENS.mycorrhizal ?? Object.values(THEME_TOKENS)[0];

for (const component of ['MuiMenuItem', 'MuiListItemButton']) {
  test(`${component}: the row bar gives 3px of the 16px gutter back unless gutters are off`, () => {
    const theme = buildTheme(sample.light, 'light', { borderWidth: sample.borderWidth });
    const root = fnOverride(theme, component);
    expect(root({ ownerState: {} }).paddingInlineStart).toBe(13);
    expect(root({ ownerState: { disableGutters: false } }).paddingInlineStart).toBe(13);
    const flush = root({ ownerState: { disableGutters: true } });
    expect(flush).not.toHaveProperty('paddingInlineStart');
    expect(flush.borderInlineStart).toBe('3px solid transparent');
  });
}

test('MuiToggleButton: the 2px selected bar takes 1px from the size-matched bottom padding', () => {
  const theme = buildTheme(sample.light, 'light', { borderWidth: sample.borderWidth });
  const root = fnOverride(theme, 'MuiToggleButton');
  const selected = (size?: string) =>
    root({ ownerState: size ? { size } : {} })['&.Mui-selected, &.Mui-selected:hover'] as {
      paddingBottom: number;
      borderBottomWidth: number;
    };
  expect(selected('small').paddingBottom).toBe(6);
  expect(selected('medium').paddingBottom).toBe(10);
  expect(selected('large').paddingBottom).toBe(14);
  // No size in ownerState falls back to medium.
  expect(selected().paddingBottom).toBe(10);
  expect(selected().borderBottomWidth).toBe(2);
});
