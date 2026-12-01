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
